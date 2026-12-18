@file:Suppress("DEPRECATION")
package com.shilapi.xcertplay.cs11

import android.media.AudioFormat as Pcm
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import java.util.concurrent.Executors
import com.shilapi.xcertplay.airplay.VideoCodec
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.media.AudioChannelMapper
import com.shilapi.xcertplay.media.NavigationAudioGain
import com.shilapi.xcertplay.cs11.Option.*
import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.AudioFormat
import com.shilapi.xcertplay.airplay.AudioStreamId
import com.shilapi.xcertplay.airplay.MediaSink
import com.shilapi.xcertplay.airplay.MicrophoneConfig
import com.shilapi.xcertplay.airplay.MicrophoneCounters
import org.concentus.OpusDecoder
import com.shilapi.xcertplay.media.MediaCodecSupport
import java.io.Closeable
import java.nio.ByteBuffer

/** API 19 uses buffer arrays. Output arrays become invalid on INFO_OUTPUT_BUFFERS_CHANGED. */
private class Decoder(format: MediaFormat, surface: Surface?, val output: ((ByteArray) -> Unit)? = null) : Closeable {
    private val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
    private val info = MediaCodec.BufferInfo()
    init {
        try {
            codec.configure(format, surface, null, 0)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw e
        }
    }
    private val inputs = codec.inputBuffers
    private var outputs = if (output != null) codec.outputBuffers else null

    var accepted = false
        private set

    fun submit(bytes: ByteArray, waitForPicture: Boolean = false): Boolean {
        val index = codec.dequeueInputBuffer(10_000)
        accepted = index >= 0
        if (accepted) {
            val input = inputs[index]
            input.clear()
            input.put(bytes)
            codec.queueInputBuffer(index, 0, bytes.size, System.nanoTime() / 1000, 0)
        }
        var rendered = false
        // The last picture on a static map may be the only input for seconds.
        var waitUs = if (waitForPicture && accepted) 8000L else 0L
        while (true) {
            when (val slot = codec.dequeueOutputBuffer(info, waitUs)) {
                MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> if (output != null) outputs = codec.outputBuffers
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> continue
                MediaCodec.INFO_TRY_AGAIN_LATER -> return rendered
                else -> {
                    if (slot < 0) return rendered
                    try {
                        if (output != null) {
                            val data = outputs!![slot]
                            data.position(info.offset)
                            data.limit(info.offset + info.size)
                            output(ByteArray(info.size).also { data.get(it) })
                        }
                    } finally {
                        codec.releaseOutputBuffer(slot, output == null)
                    }
                    rendered = true
                    waitUs = 0L
                }
            }
        }
    }

    override fun close() { codec.release() }
}

internal fun pcm16le(packet: ByteArray): ByteArray {
    require(packet.size >= 12 && packet.size % 2 == 0)
    return ByteArray(packet.size - 12) { packet[12 + (it xor 1)] }
}

internal class VoiceDecoder {
    private val codec = OpusDecoder(48000, 1)
    private val buffer = ByteArray(5760 * 2) // maximum 120 ms of mono PCM

    fun decode(packet: ByteArray): ByteArray {
        require(packet.size > 12)
        val samples = codec.decode(packet, 12, packet.size - 12, buffer, 0, buffer.size / 2, false)
        return buffer.copyOf(samples * 2)
    }
}

private class Speaker(private val format: AudioFormat, stream: Int, bufferMs: Int,
    music: Boolean, private val health: AudioHealth) : Closeable {
    private val buffer = if (music) MusicBuffer(bufferMs) else null
    private val handler = Handler(Looper.getMainLooper())
    private val bytesPerFrame = format.channels * 2
    private var writtenFrames = 0L
    private var previousFrames = 0L
    private var resumeAt = 0L
    private val resume = Runnable {
        synchronized(this) {
            if (!closed && resumeAt > 0) runCatching { resumeMusic() }.onFailure { health.error() }
        }
    }
    private fun resumeMusic() {
        handler.removeCallbacks(resume)
        track.play()
        resumeAt = 0
    }

    private val mask = if (format.channels == 1) Pcm.CHANNEL_OUT_MONO else Pcm.CHANNEL_OUT_STEREO
    private val minimum = AudioTrack.getMinBufferSize(format.sampleRate, mask, Pcm.ENCODING_PCM_16BIT)
    private val track = AudioTrack(stream, format.sampleRate, mask, Pcm.ENCODING_PCM_16BIT,
        maxOf(minimum, format.sampleRate * format.channels * 2 * bufferMs / 1000), AudioTrack.MODE_STREAM)
    private val decoder: Decoder?
    private val voice: VoiceDecoder?
    private var closed = false
    init {
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED)
            voice = if (format.codec == AudioCodecKind.OPUS) VoiceDecoder() else null
            track.play()
            decoder = when (format.codec) {
                AudioCodecKind.LPCM, AudioCodecKind.OPUS -> null
                AudioCodecKind.AAC_LC -> {
                    val config = MediaFormat.createAudioFormat("audio/mp4a-latm", format.sampleRate, format.channels)
                    val bits = (2 shl 11) or (MediaCodecSupport.aacFrequencyIndex(format.sampleRate) shl 7) or
                        (format.channels shl 3)
                    config.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf((bits shr 8).toByte(), bits.toByte())))
                    Decoder(config, null, ::play)
                }
            }
        } catch (e: Exception) {
            track.release()
            throw e
        }
    }

    private fun play(data: ByteArray) {
        val frames = data.size / bytesPerFrame
        if (buffer != null && frames > 0) {
            val head = track.playbackHeadPosition.toLong() and 0xffffffffL
            val refill = buffer.prefillMillis(SystemClock.elapsedRealtime(),
                resumeAt == 0L && writtenFrames > 0 && head == (writtenFrames and 0xffffffffL),
                previousFrames * 1000 / format.sampleRate)
            previousFrames = frames.toLong()
            if (refill > 0) {
                val target = format.sampleRate * refill / 1000
                if (target > frames) {
                    track.pause()
                    resumeAt = writtenFrames + target
                    health.refill(refill)
                    handler.postDelayed(resume, 120)
                }
            }
            // Never issue a potentially blocking write to a paused, full track.
            if (resumeAt > 0 && writtenFrames + frames > resumeAt) resumeMusic()
        }
        var offset = 0
        while (offset < data.size) {
            val written = track.write(data, offset, data.size - offset)
            check(written > 0)
            offset += written
        }
        writtenFrames += frames
        if (resumeAt > 0 && writtenFrames >= resumeAt) resumeMusic()
    }

    @Synchronized fun submit(packet: ByteArray) {
        if (closed || packet.size <= 12) return
        when {
            voice != null -> play(voice.decode(packet))
            decoder != null -> decoder.submit(packet.copyOfRange(12, packet.size))
            else -> play(pcm16le(packet))
        }
    }

    fun volume(level: Float) { track.setStereoVolume(level, level) }

    @Synchronized override fun close() {
        closed = true
        handler.removeCallbacks(resume)
        try { decoder?.close() } finally { track.release() }
    }
}

internal class KitKatMedia(
    private var surface: Surface?,
    private val mode: AirPlayDisplayConfig,
    private val options: Options,
    private val wireless: Boolean,
    private val audio: AudioManager,
    private val notice: (String) -> Unit,
    private val failure: (String) -> Unit,
    private val requestKeyFrame: () -> Unit = {},
) : MediaSink, Closeable {
    private val audioHealth = AudioHealth()
    private val speakers = mutableMapOf<AudioStreamId, Speaker>()
    private var microphone: Pair<AudioStreamId, KitKatMicrophone>? = null
    private var ducked = false
    private var focusLevel = 1f
    private var focus = 0
    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        synchronized(this) {
            if (!closed && focus != 0) {
                focusLevel = when (change) {
                    AudioManager.AUDIOFOCUS_GAIN -> 1f
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> 0.2f
                    else -> 0f
                }
                volumes()
            }
        }
    }
    private var video: Decoder? = null
    private var rendered = false
    private var closed = false
    private var diagnostic: ((String) -> Unit)? = null

    @Synchronized override fun setVideoDiagnosticHandler(type: Int, handler: (String) -> Unit) {
        diagnostic = handler
    }

    private var codec = VideoCodec.H264
    private var config: ByteArray? = null
    private var waitingForKeyFrame = false
    private var visible = true
    private var attachments = if (surface == null) 0L else 1L
    private var frames = 0L
    private val recovery = VideoRecovery()
    private val pending = PendingPictures()
    private val decoderWorker = Executors.newSingleThreadExecutor { work ->
        Thread(work, "cs11-video").apply { isDaemon = true }
    }
    private var recoveries = 0
    private var resyncs = 0
    private var skipped = 0L
    private var lastRefresh = -1000L
    private var textureStart = 0L

    @Synchronized fun needsPicture() = !closed && surface != null &&
        (if (texture) updates <= textureStart else !rendered)
    @Synchronized fun statistics() = pending.summary() +
        " output=$frames textureUpdates=$updates resync=$resyncs skipped=$skipped recoveries=$recoveries\n" +
        audioHealth.summary()
    private var texture = false
    @Volatile private var updates = 0L
    private var seen = 0L

    // Texture callbacks are on the UI thread. Never wait on MediaCodec here.
    fun textureUpdated() { updates++ }

    private class Capture(val id: AudioStreamId, val config: MicrophoneConfig) {
        val counters = MicrophoneCounters()
    }
    private var capture: Capture? = null

    @Synchronized fun frameCount() = frames
    @Synchronized override fun hasVideoOutput(type: Int) = surface != null && !closed
    @Synchronized override fun videoOutputAttachments(type: Int) = attachments

    @Synchronized fun attach(target: Surface?, texture: Boolean = false) {
        if (closed || target === surface) return
        pending.reset(false)
        rendered = false
        textureStart = updates
        this.texture = texture
        recovery.reset()
        seen = updates
        surface = target
        video?.close()
        video = null
        if (target != null) {
            attachments++
            waitingForKeyFrame = true
            config?.let { configure(it) }
        }
    }

    @Synchronized fun foreground(active: Boolean) {
        if (visible != active) recovery.reset()
        visible = active
        if (!active) {
            microphone?.second?.close()
            microphone = null
        } else if (microphone == null) capture?.let(::record)
    }

    @Synchronized override fun onScreenStreamActive(type: Int, active: Boolean) {
        if (!active && !closed && type == 110) {
            pending.reset(false)
            recovery.reset()
            video?.close()
            video = null
            config = null
            rendered = false
            textureStart = updates
        }
    }

    @Synchronized override fun onVideoCodec(type: Int, codec: VideoCodec) {
        if (this.codec != codec) {
            pending.reset(false)
            config = null
        }
        this.codec = codec
    }

    @Synchronized override fun onVideoConfig(type: Int, codecData: ByteArray) {
        if (closed) return
        if (video != null && config?.contentEquals(codecData) == true) return
        config = codecData.copyOf()
        if (surface != null) configure(codecData)
    }

    private fun configure(codecData: ByteArray) {
        pending.reset(false)
        textureStart = updates
        waitingForKeyFrame = true
        try {
            video?.close()
            video = null
            rendered = false
            val hevc = codec == VideoCodec.H265
            val format = MediaFormat.createVideoFormat(if (hevc) "video/hevc" else "video/avc",
                mode.widthPixels, mode.heightPixels)
            if (hevc) {
                val csd = MediaCodecSupport.hevcCodecSpecificData(codecData)
                require(csd.isNotEmpty())
                format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
            } else {
                val (sps, pps) = MediaCodecSupport.avcParameterSets(codecData)
                require(sps.isNotEmpty() && pps.isNotEmpty())
                val prefix = byteArrayOf(0, 0, 0, 1)
                format.setByteBuffer("csd-0", ByteBuffer.wrap(prefix + sps))
                format.setByteBuffer("csd-1", ByteBuffer.wrap(prefix + pps))
            }
            video = Decoder(format, surface)
            pending.reset(true)
        } catch (e: Exception) { failure("$codec · ${e.javaClass.simpleName}") }
    }

    override fun onVideoFrame(type: Int, naluBytes: ByteArray) {
        // ScreenStream supplies a new Annex-B array. Only the short queue operation runs on its reader.
        if (!pending.offer(naluBytes, SystemClock.elapsedRealtime())) return
        try {
            decoderWorker.execute {
                while (true) decode(pending.poll() ?: break)
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // close() won the race after offer.
        }
    }

    private fun refreshReference(now: Long) {
        waitingForKeyFrame = true
        if (now - lastRefresh < 1000) return
        lastRefresh = now
        resyncs++
        requestKeyFrame()
    }

    @Synchronized private fun decode(picture: PendingPictures.Picture) {
        if (closed || !pending.current(picture)) return
        val decoder = video ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            val submit = !(waitingForKeyFrame || picture.resync) ||
                MediaCodecSupport.isRandomAccess(picture.bytes, codec)
            val output = submit && decoder.submit(picture.bytes, waitForPicture = pending.idle())
            if (submit && decoder.accepted) waitingForKeyFrame = false
            else {
                skipped++
                if (picture.resync || submit) refreshReference(now)
            }
            if (output) {
                frames++
                if (!rendered) {
                    rendered = true
                    diagnostic?.invoke("first frame rendered")
                }
            }
            val current = updates
            val progress = if (texture) current != seen else output
            seen = current
            if (visible && recovery.stalled(android.os.SystemClock.elapsedRealtime(), progress)) {
                val data = config ?: return
                diagnostic?.invoke("video stalled frames=$frames texture=$texture updates=$current")
                waitingForKeyFrame = true
                recoveries++
                configure(data)
                if (video != null) refreshReference(now)
            }
        } catch (e: Exception) { failure("画面解码失败 · ${e.javaClass.simpleName}") }
    }

    private fun AudioStreamId.navigation() = AudioChannelMapper.usesNavigationStream(audioType, type, false)

    @Synchronized override fun onAudioStarted(id: AudioStreamId, format: AudioFormat, firstSample: Int) {
        if (closed) return
        speakers.remove(id)?.close()
        try {
            val stream = when {
                id.navigation() -> options.number(NAV)
                id.audioType == "media" -> options.number(MEDIA)
                else -> AudioManager.STREAM_MUSIC
            }
            val buffer = if (id.audioType == "media") options.number(if (wireless) WIFI_BUFFER else USB_BUFFER) else 100
            speakers[id] = try {
                Speaker(format, stream, buffer, id.audioType == "media", audioHealth)
            } catch (e: Exception) {
                if (stream == AudioManager.STREAM_MUSIC) throw e
                notice("Audio $stream → STREAM_MUSIC")
                Speaker(format, AudioManager.STREAM_MUSIC, buffer, id.audioType == "media", audioHealth)
            }
        } catch (e: Exception) {
            audioHealth.error()
            notice("车机无法播放 ${format.codec} 音频 · ${format.sampleRate} Hz")
        }
        refreshFocus()
    }

    override fun onAudioRtp(id: AudioStreamId, format: AudioFormat, rtp: ByteArray, sample: Int) {
        val speaker = synchronized(this) { speakers[id] } ?: return
        try {
            speaker.submit(rtp)
        } catch (_: org.concentus.OpusException) {
            // One corrupt packet must not silence the rest of a call.
        } catch (_: AssertionError) {
            // Concentus uses assertions for some malformed packets.
        } catch (e: Exception) {
            synchronized(this) {
                if (speakers[id] === speaker) {
                    onAudioStopped(id)
                    audioHealth.error()
                    notice("音频播放失败 · ${e.javaClass.simpleName}")
                }
            }
        }
    }

    @Synchronized override fun onAudioStopped(id: AudioStreamId) {
        speakers.remove(id)?.close()
        refreshFocus()
    }

    @Synchronized override fun onMicrophoneStarted(id: AudioStreamId, config: MicrophoneConfig) {
        if (closed || config.audioType !in VOICE_INPUTS || config.channels != 1) return
        if (capture?.id?.audioType == "telephony" && id.audioType != "telephony") return
        val stream = capture?.takeIf { it.config === config && it.id == id } ?: Capture(id, config)
        capture = stream
        if (visible) record(stream)
    }

    private fun record(stream: Capture) {
        if (closed) return
        microphone?.second?.close()
        val next = KitKatMicrophone(options.enabled(ECHO), audioHealth, notice)
        microphone = stream.id to next
        next.start(stream.config, stream.counters)
    }

    @Synchronized override fun onMicrophoneStopped(id: AudioStreamId) {
        if (capture?.id == id) capture = null
        if (microphone?.first == id) {
            microphone?.second?.close()
            microphone = null
        }
    }

    @Synchronized override fun onAudioDuck(ducked: Boolean) {
        this.ducked = ducked
        volumes()
    }

    private fun refreshFocus() {
        val target = when {
            !options.enabled(FOCUS) || speakers.isEmpty() -> 0
            speakers.keys.any { it.audioType == "telephony" } -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            speakers.keys.any { it.audioType == "media" } -> AudioManager.AUDIOFOCUS_GAIN
            !options.enabled(PROMPT) && speakers.keys.all { it.navigation() } -> 0
            else -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        }
        if (target != focus) {
            if (focus != 0) runCatching { audio.abandonAudioFocus(listener) }
            focus = target
            focusLevel = 1f
            if (target != 0) runCatching {
                audio.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, target)
            }
        }
        volumes()
    }

    private fun volumes() {
        val calling = speakers.keys.any { it.audioType == "telephony" }
        for ((id, speaker) in speakers) {
            val level = when {
                id.navigation() -> NavigationAudioGain.linear(options.number(NAV_DB))
                id.audioType == "telephony" -> NavigationAudioGain.linear(options.number(CALL_DB))
                id.audioType != "media" -> 1f
                calling -> 0f
                ducked -> 0.2f
                else -> 1f
            }
            runCatching { speaker.volume(level * focusLevel) }
        }
    }

    @Synchronized fun stopCapture() {
        // Block late audio callbacks immediately, before the worker closes the session.
        closed = true
        pending.reset(false)
        decoderWorker.shutdown()
        microphone?.second?.close()
        microphone = null
    }

    @Synchronized fun stopAudio() {
        capture = null
        microphone?.second?.close()
        microphone = null
        speakers.values.forEach { runCatching { it.close() } }
        speakers.clear()
        ducked = false
        refreshFocus()
    }

    @Synchronized override fun close() {
        stopCapture()
        stopAudio()
        video?.close()
        video = null
    }

    companion object {
        private val VOICE_INPUTS = setOf("telephony", "speechrecognition", "default", "compatibility")
    }
}
