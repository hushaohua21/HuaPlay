package com.shilapi.xcertplay.cs11

import com.shilapi.xcertplay.network.DirectUsb
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Process
import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.MicrophoneConfig
import com.shilapi.xcertplay.airplay.MicrophoneCounters
import com.shilapi.xcertplay.airplay.MicrophonePacketizer
import com.shilapi.xcertplay.media.SoftwareOpusEncoder
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import kotlin.math.abs

/** One counter sequence and one encoder per negotiated input stream. */
internal class VoicePackets(
    private val config: MicrophoneConfig,
    private val counters: MicrophoneCounters = MicrophoneCounters(),
) : Closeable {
    private val encoder = when (config.codec) {
        AudioCodecKind.OPUS -> SoftwareOpusEncoder(config.bitrate ?: 48_000).also { check(it.available) }
        AudioCodecKind.LPCM -> null
        else -> error("Unsupported microphone codec")
    }

    fun encode(pcm: ByteArray): ByteArray? {
        require(pcm.size == config.frameBytes)
        val body = if (encoder == null) MicrophonePacketizer.toWirePcm(pcm)
            else encoder.encode(pcm).singleOrNull() ?: return null
        // A recorder being released and its successor share one negotiated stream.
        return synchronized(counters) {
            MicrophonePacketizer.sealPacket(config.key, config.payloadType, counters, body,
                config.rtpSamplesPerPacket)
        }
    }

    override fun close() { encoder?.close() }
}

/** Some KitKat HALs only capture at 16 or 48 kHz. Keep the phone's packet size and clock. */
internal fun monoPcm(input: ShortArray, count: Int, output: ByteArray) {
    require(count in 1..input.size && output.isNotEmpty() && output.size % 2 == 0)
    val samples = output.size / 2
    for (i in 0 until samples) {
        val index = i * count / samples
        val a = input[index].toInt()
        val value = if (count == samples || index == count - 1) a
            else a + (input[index + 1] - a) * (i * count % samples) / samples
        output[2 * i] = value.toByte()
        output[2 * i + 1] = (value shr 8).toByte()
    }
}

/** Only the worker releases the recorder. stop() also wakes a blocking API 19 read. */
internal class KitKatMicrophone(private val cancelEcho: Boolean = true,
    private val health: AudioHealth = AudioHealth(), private val notice: (String) -> Unit) : Closeable {
    @Volatile private var closed = false
    private var active: AudioRecord? = null

    fun start(config: MicrophoneConfig, counters: MicrophoneCounters = MicrophoneCounters()) = launch {
        require(config.channels == 1 && config.sampleRate in 8000..48000)
        VoicePackets(config, counters).use { packets ->
            DatagramSocket().use { socket ->
                fun transmit(port: Int) {
                    val frame = ByteArray(config.frameBytes)
                    var missed = 0
                    val silence = SilenceMeter()
                    capture(config.sampleRate, config.samplesPerPacket) { buffer, count, peak ->
                        // Respect system mute. Do not change input sources based on silence alone.
                        if (silence.observe(peak, config.samplesPerPacket, config.sampleRate)) {
                            health.silence()
                            notice("麦克风持续无信号，请检查车机静音和蓝牙电话占用")
                        }
                        monoPcm(buffer, count, frame)
                        val packet = packets.encode(frame)
                        if (packet == null) {
                            check(++missed < 5)
                        } else if (!closed) {
                            missed = 0
                            socket.send(DatagramPacket(packet, packet.size, config.host, port))
                        }
                        true
                    }
                }
                if (config.useUsbRelay) DirectUsb.microphone(socket.localPort, config.port, ::transmit)
                else transmit(config.port)
            }
        }
    }

    // A local level meter only. No encoder, socket, file or speaker loopback.
    fun checkLevel() = launch {
        var maximum = 0
        var frames = 0
        capture(48000, 960) { _, _, peak ->
            maximum = maxOf(maximum, peak)
            frames++
            if (frames % 10 == 0) notice("请说话 · 麦克风峰值 $maximum / 32768")
            if (frames == 150) {
                notice(if (maximum == 0) "麦克风无信号，请检查静音或占用" else "检测到声音 · 峰值 $maximum / 32768")
            }
            frames < 150
        }
    }

    private fun launch(block: () -> Unit) {
        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            try {
                block()
            } catch (error: Exception) {
                if (!closed) {
                    health.error()
                    notice("麦克风或语音上行不可用 · ${error.javaClass.simpleName}")
                }
            }
        }, "cs11-mic").apply { isDaemon = true }.start()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun capture(rate: Int, samples: Int, accept: (ShortArray, Int, Int) -> Boolean) {
        // The Lynk/Geely HAL can return silence for VOICE_RECOGNITION.
        for (source in microphoneSources(android.os.Build.VERSION.SDK_INT, android.os.Build.MODEL)) {
            for (hz in listOf(rate, 48000, 16000, 44100).distinct()) {
                if (closed) return
                val mask = AudioFormat.CHANNEL_IN_MONO
                val bits = AudioFormat.ENCODING_PCM_16BIT
                val minimum = AudioRecord.getMinBufferSize(hz, mask, bits)
                if (minimum <= 0) continue
                val size = (samples * hz + rate - 1) / rate
                val record = runCatching { AudioRecord(source, hz, mask, bits, maxOf(minimum * 2, size * 8)) }
                    .getOrNull() ?: continue
                var echo: AcousticEchoCanceler? = null
                try {
                    if (record.state != AudioRecord.STATE_INITIALIZED) continue
                    if (cancelEcho) echo = runCatching { AcousticEchoCanceler.create(record.audioSessionId) }.getOrNull()
                    runCatching { echo?.enabled = true }
                    synchronized(this) {
                        if (closed) return
                        active = record
                    }
                    if (!runCatching {
                            record.startRecording()
                            record.recordingState == AudioRecord.RECORDSTATE_RECORDING
                        }.getOrDefault(false)) continue
                    health.record(source, hz, runCatching { echo?.enabled == true }.getOrDefault(false))
                    val frame = ShortArray(size)
                    var fraction = 0
                    while (!closed) {
                        fraction += samples * hz
                        val count = fraction / rate
                        fraction %= rate
                        var offset = 0
                        while (offset < count && !closed) {
                            val read = record.read(frame, offset, count - offset)
                            if (read <= 0) break
                            offset += read
                        }
                        if (closed) return
                        if (offset != count) break
                        var peak = 0
                        for (i in 0 until count) peak = maxOf(peak, abs(frame[i].toInt()))
                        if (!accept(frame, count, peak)) return
                    }
                } finally {
                    synchronized(this) { active = null }
                    runCatching { record.stop() }
                    runCatching { echo?.release() }
                    record.release()
                }
            }
        }
        if (!closed) error("No working input")
    }

    @Synchronized override fun close() {
        closed = true
        runCatching { active?.stop() }
    }
}

internal fun microphoneSources(sdk: Int, model: String): List<Int> {
    val sources = listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.MIC)
    return if (sdk == 19 && model.equals("CS11", true)) sources.reversed() else sources
}
