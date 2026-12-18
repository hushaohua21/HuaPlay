package com.shilapi.xcertplay.cs11

import android.app.Application
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCrypto
import android.media.MediaFormat
import android.os.Looper
import android.view.Surface
import com.shilapi.xcertplay.airplay.*
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [19], application = Application::class)
class MediaRecoveryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun media(surface: Surface? = null, refresh: () -> Unit = {}) =
        KitKatMedia(surface, DisplayMode.HD.display(), Options(app), false,
            app.getSystemService(Context.AUDIO_SERVICE) as AudioManager, { fail(it) }, { fail(it) }, refresh)

    @Implements(MediaCodec::class)
    class Codec {
        companion object {
            val gate = CountDownLatch(1)
            val entered = CountDownLatch(1)
            val pictures = CountDownLatch(2)
            @JvmStatic @Implementation fun createDecoderByType(mime: String): MediaCodec =
                Shadow.newInstanceOf(MediaCodec::class.java)
        }

        private var output = false
        @Implementation fun configure(format: MediaFormat, surface: Surface?, crypto: MediaCrypto?, flags: Int) = Unit
        @Implementation fun start() = Unit
        @Implementation fun getInputBuffers() = arrayOf(ByteBuffer.allocate(512))
        @Implementation fun dequeueInputBuffer(timeout: Long) = 0
        @Implementation fun queueInputBuffer(index: Int, start: Int, size: Int, nanos: Long, flags: Int) {
            entered.countDown()
            check(gate.await(3, TimeUnit.SECONDS))
            output = true
        }
        @Implementation fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeout: Long): Int {
            if (!output) return MediaCodec.INFO_TRY_AGAIN_LATER
            output = false
            return 0
        }
        @Implementation fun releaseOutputBuffer(slot: Int, render: Boolean) { if (render) pictures.countDown() }
        @Implementation fun release() = Unit
    }

    @Test @Config(shadows = [Codec::class])
    fun stalledHardwareDoesNotBlockNetworkAndLostReferencesWaitForIdr() {
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        val refresh = CountDownLatch(1)
        val sink = media(surface) { refresh.countDown() }
        val key = byteArrayOf(0, 0, 0, 1, 0x65)
        val delta = byteArrayOf(0, 0, 0, 1, 0x41)
        try {
            sink.onVideoConfig(110, byteArrayOf(1, 0, 0, 0, 0, 1, 0, 1, 103, 1, 0, 1, 104))
            sink.onVideoFrame(110, key)
            assertTrue(Codec.entered.await(2, TimeUnit.SECONDS))
            repeat(16) { sink.onVideoFrame(110, delta) }
            Codec.gate.countDown()
            assertTrue(refresh.await(2, TimeUnit.SECONDS))
            sink.onVideoFrame(110, key)
            assertTrue(Codec.pictures.await(2, TimeUnit.SECONDS))
            assertEquals(2L, sink.frameCount())
            assertTrue(sink.statistics().contains("discarded=12"))
            sink.attach(null)
            sink.onVideoFrame(110, key)
            assertFalse(sink.needsPicture())
        } finally {
            Codec.gate.countDown()
            sink.close()
            surface.release()
            texture.release()
        }
    }

    @Implements(AudioTrack::class)
    class Track {
        companion object {
            var playing = false
            var paused = 0
            var head = 0
            @JvmStatic @Implementation fun getMinBufferSize(rate: Int, channels: Int, bits: Int) = 2048
        }
        @Implementation fun getState() = AudioTrack.STATE_INITIALIZED
        @Implementation fun getPlaybackHeadPosition() = head
        @Implementation fun pause() { playing = false; paused++ }
        @Implementation fun play() { playing = true }
        @Implementation fun write(bytes: ByteArray, offset: Int, size: Int): Int {
            if (playing) head += size / 4
            return size
        }
        @Implementation fun release() = Unit
    }

    @Test @Config(shadows = [Track::class])
    fun starvedMusicResumesEvenWithoutMorePacketsAndCloseCancelsTimer() {
        val format = AudioFormat(AudioCodecKind.LPCM, 48000, 2, 96)
        val music = AudioStreamId(100, "media")
        val main = shadowOf(Looper.getMainLooper())
        for (closeEarly in listOf(false, true)) {
            Track.head = 0
            Track.paused = 0
            media().use { output ->
                output.onAudioStarted(music, format, 0)
                repeat(3) {
                    main.idleFor(60, TimeUnit.MILLISECONDS)
                    output.onAudioRtp(music, format, ByteArray(12 + 480 * 4), it * 480)
                }
                assertEquals(1, Track.paused)
                assertFalse(Track.playing)
                if (closeEarly) output.onAudioStopped(music)
                main.idleFor(150, TimeUnit.MILLISECONDS)
                assertEquals(!closeEarly, Track.playing)
                assertTrue(output.statistics().contains("refills=1"))
            }
        }
    }
}
