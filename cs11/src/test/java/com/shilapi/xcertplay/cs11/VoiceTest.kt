package com.shilapi.xcertplay.cs11

import android.app.Application
import android.view.KeyEvent
import com.shilapi.xcertplay.airplay.*
import com.shilapi.xcertplay.hud.CarPlayCallCard.Phase
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [19], application = Application::class)
class VoiceTest {
    private val host = InetAddress.getByName("127.0.0.1")
    private val key = ByteArray(32) { it.toByte() }

    private fun open(wire: ByteArray): ByteArray {
        val tail = wire.size - 8
        val nonce = ByteArray(4) + wire.copyOfRange(tail, wire.size)
        return wire.copyOf(12) + AirPlayCrypto.chachaOpen(key, nonce, wire.copyOfRange(12, tail),
            wire.copyOfRange(4, 12))
    }

    @Test fun restartingRecorderKeepsPacketSequence() {
        val config = MicrophoneConfig("telephony", 16000, 1, 100, 20, host, 7000, key)
        val counters = MicrophoneCounters()
        repeat(2) { i ->
            val packet = VoicePackets(config, counters).use { it.encode(ByteArray(config.frameBytes))!! }
            assertEquals(i, packet[packet.size - 8].toInt())
            assertEquals(i * config.samplesPerPacket, ByteBuffer.wrap(packet).getInt(4))
            assertArrayEquals(ByteArray(config.frameBytes), pcm16le(open(packet)))
        }
    }

    @Test fun encryptedVoiceRoundTripUsesNegotiatedClock() {
        for (bits in listOf(0x10L, 0x40L, 0x4000L, 0x10000000L, 0x20000000L, 0x40000000L)) {
            val format = AudioStreamCodec.fromFormatBits(bits, 100, "telephony")
            val frameMillis = if (format.codec == AudioCodecKind.OPUS) 20
                else MicrophoneConfig.pcmFrameMillis(format.sampleRate, 1)
            val config = MicrophoneConfig("telephony", format.sampleRate, 1, 100, frameMillis,
                host, 7000, key, format.codec, opusClockRate = format.rtpClockRate)
            val voice = VoiceDecoder()
            val pcm = ByteArray(config.frameBytes)
            val tone = ShortArray(config.samplesPerPacket) { (sin(it * 0.14) * 16000).toInt().toShort() }
            monoPcm(tone, tone.size, pcm)
            VoicePackets(config).use { encoder ->
                repeat(3) { index ->
                    val wire = encoder.encode(pcm)!!
                    assertTrue(wire.size <= 1452)
                    assertEquals(index * format.rtpClockRate * frameMillis / 1000, ByteBuffer.wrap(wire).getInt(4))
                    assertEquals(index, wire[wire.size - 8].toInt())
                    val packet = open(wire)
                    if (format.codec == AudioCodecKind.OPUS) {
                        val decoded = voice.decode(packet)
                        assertEquals(pcm.size, decoded.size)
                        assertTrue(decoded.any { it != 0.toByte() })
                    } else assertArrayEquals(pcm, pcm16le(packet))
                }
            }
        }
    }

    // Robolectric's built-in AudioRecord shadow starts at API 21. Stub only KitKat's native HAL.
    @Implements(android.media.AudioRecord::class)
    class KitKatRecorder {
        companion object {
            @JvmStatic @Implementation
            fun native_get_min_buff_size(rate: Int, channels: Int, bits: Int): Int =
                if (rate == 16000 && channels == 1 && bits == 2) 640 else -2
        }

        @Implementation
        fun native_read_in_short_array(buffer: ShortArray, offset: Int, size: Int): Int {
            Thread.sleep(3)
            val amount = minOf(80, size)
            buffer.fill(0x1234, offset, offset + amount)
            return amount
        }
    }

    @Test @Config(shadows = [KitKatRecorder::class])
    fun partialRecorderReadsReachTheNegotiatedUdpPort() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        val errors = java.util.concurrent.CopyOnWriteArrayList<String>()
        DatagramSocket(0, host).use { receiver ->
            receiver.soTimeout = 3000
            KitKatMicrophone { errors += it }.use { mic ->
                mic.start(MicrophoneConfig("telephony", 16000, 1, 100, 20, host, receiver.localPort, key))
                val packet = DatagramPacket(ByteArray(1500), 1500)
                try {
                    receiver.receive(packet)
                } catch (e: java.net.SocketTimeoutException) {
                    fail("No microphone packet, notices=$errors")
                }
                val received = open(packet.data.copyOf(packet.length))
                assertArrayEquals(ByteArray(640) { if (it % 2 == 0) 0x12 else 0x34 }, received.copyOfRange(12, received.size))
            }
            assertTrue(errors.toString(), errors.isEmpty())
        }

    }

    @Test fun resampleMonoFromSixteenToFortyEight() {
        val frame = ByteArray(12)
        monoPcm(shortArrayOf(-3000, 3000), 2, frame)
        val decoded = ByteBuffer.wrap(frame).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        assertEquals(listOf(-3000, -1000, 1000, 3000, 3000, 3000), List(6) { decoded.get().toInt() })
    }

    @Test fun callStartsOnAuthenticatedDownlinkAndStopsOnLossOfControlConnection() {
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        var mic: MicrophoneConfig? = null
        val engine = CarPlayMediaEngine(object : MediaSink {
            override fun onMicrophoneStarted(id: AudioStreamId, config: MicrophoneConfig) {
                mic = config
                started.countDown()
            }
            override fun onMicrophoneStopped(id: AudioStreamId) { stopped.countDown() }
        }, microphoneEnabled = true)
        ServerSocket(0, 1, host).use { server ->
            Socket(host, server.localPort).use {
                val session = AirPlaySession(server.accept(),
                    AirPlayConfig("test", "02:00:00:00:00:02", "02:00:00:00:00:01", "1",
                        AirPlayDisplayConfig(800, 480), microphone = true),
                    AirPlayIdentity.generate(), PairingStore(), null, object : AirPlaySessionListener {}, engine)
                session.pairVerify.javaClass.getDeclaredField("sharedSecret").apply { isAccessible = true }
                    .set(session.pairVerify, key)
                try {
                    val stream = mapOf("audioType" to "telephony", "audioFormat" to 0x10L,
                        "streamConnectionID" to 42L, "dataPort" to 57000)
                    val port = engine.onAudio(session, 100, stream)!!["dataPort"] as Int
                    assertEquals(1L, started.count)
                    fun derive(direction: String) = AirPlayCrypto.hkdfSha512(key, "DataStream-Salt42".toByteArray(),
                        "DataStream-$direction-Encryption-Key".toByteArray(), 32)
                    val wire = MicrophonePacketizer.sealPacket(derive("Output"), 100, MicrophoneCounters(),
                        ByteArray(640), 320)
                    DatagramSocket().use { it.send(DatagramPacket(wire, wire.size, host, port)) }
                    assertTrue(started.await(3, TimeUnit.SECONDS))
                    assertEquals(57000, mic!!.port)
                    assertArrayEquals(derive("Input"), mic!!.key)
                    assertEquals(host, mic!!.host)
                } finally { session.close() }
                assertTrue(stopped.await(1, TimeUnit.SECONDS))
            }
        }
    }

    @Test fun callAndMediaKeysRespectCallPhase() {
        assertEquals(WheelAction.ANSWER, wheelAction(KeyEvent.KEYCODE_CALL, Phase.RINGING))
        assertEquals(WheelAction.END, wheelAction(KeyEvent.KEYCODE_ENDCALL, Phase.RINGING))
        assertEquals(WheelAction.END, wheelAction(KeyEvent.KEYCODE_HEADSETHOOK, Phase.ACTIVE))
        assertEquals(WheelAction.ANSWER, wheelAction(KeyEvent.KEYCODE_HEADSETHOOK, Phase.RINGING))
        assertEquals(WheelAction.TOGGLE, wheelAction(KeyEvent.KEYCODE_HEADSETHOOK, null))
        assertEquals(WheelAction.SIRI, wheelAction(KeyEvent.KEYCODE_ASSIST, null))
        assertEquals(WheelAction.PREVIOUS, wheelAction(KeyEvent.KEYCODE_MEDIA_PREVIOUS, null))
        assertEquals(WheelAction.NEXT, wheelAction(KeyEvent.KEYCODE_MEDIA_NEXT, null))
        assertNull(wheelAction(KeyEvent.KEYCODE_VOLUME_UP, Phase.ACTIVE))
        assertNull(wheelAction(KeyEvent.KEYCODE_MEDIA_NEXT, Phase.RINGING))
        assertNull(wheelAction(KeyEvent.KEYCODE_CALL, null))
        assertNull(wheelAction(KeyEvent.KEYCODE_ENDCALL, null))
    }

    @Test fun repeatsOrCallChangingDuringPressNeverCauseSecondAction() {
        val wheel = WheelKeys()
        val session = Any()
        val sent = mutableListOf<WheelAction>()
        fun key(action: Int, phase: Phase, repeats: Int = 0, owner: Any = session, flags: Int = 0) =
            wheel.handle(KeyEvent(1, 2, action, KeyEvent.KEYCODE_HEADSETHOOK, repeats, 0, 0, 0, flags),
                owner, phase) { sent += it }
        assertTrue(key(KeyEvent.ACTION_DOWN, Phase.RINGING))
        assertTrue(key(KeyEvent.ACTION_DOWN, Phase.RINGING, 2))
        assertTrue(key(KeyEvent.ACTION_UP, Phase.RINGING))
        assertFalse(key(KeyEvent.ACTION_UP, Phase.ACTIVE))
        key(KeyEvent.ACTION_DOWN, Phase.RINGING)
        key(KeyEvent.ACTION_UP, Phase.ACTIVE)
        key(KeyEvent.ACTION_DOWN, Phase.ACTIVE)
        key(KeyEvent.ACTION_UP, Phase.ACTIVE, owner = Any())
        key(KeyEvent.ACTION_DOWN, Phase.ACTIVE)
        key(KeyEvent.ACTION_UP, Phase.ACTIVE, flags = KeyEvent.FLAG_CANCELED)
        assertEquals(listOf(WheelAction.ANSWER), sent)
    }
}
