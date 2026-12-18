@file:Suppress("DEPRECATION")
package com.shilapi.xcertplay.cs11

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.RemoteControlClient
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import com.shilapi.xcertplay.hud.LegacyGuidance
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.transport.Iap2ArtworkTransfer
import java.io.Closeable

private const val DIM = "com.ecarx.xui.adaptapi.diminteraction."

internal fun hasNavigationAdapter(): Boolean = Build.VERSION.SDK_INT == 19 &&
    Build.MODEL.equals("CS11", ignoreCase = true) && runCatching {
        Class.forName(DIM + "DimInteraction", false, ClusterLink::class.java.classLoader)
        Class.forName(DIM + "INaviInteraction", false, ClusterLink::class.java.classLoader)
    }.isSuccess

/** Resolve the complete interface before sending any guidance. No raw vehicle bus writes. */
internal class DimOutput(private val context: Context) {
    private val factory = Class.forName(DIM + "DimInteraction")
    private val api = Class.forName(DIM + "INaviInteraction")
    private val arrow = api.getMethod("updateTurnByTurnArrow", Integer.TYPE)
    private val road = api.getMethod("updateNextGuidancePointName", String::class.java)
    private val distance = api.getMethod("updateDistanceToNextGuidancePoint", Integer.TYPE)
    private val remaining = api.getMethod("updateDistanceToDestination", Integer.TYPE)
    private val eta = api.getMethod("updateETA", Integer.TYPE)
    private val stop = api.getMethod("notifyTurnByTurnStopped")
    private val navigation = factory.getMethod("getNaviInteraction")
    private val adapter = factory.getMethod("create", Context::class.java).invoke(null, context)
    private val reached = runCatching {
        api.getMethod("notifyDestinationReached", String::class.java, Integer.TYPE)
    }.getOrNull()
    private var owner: Any? = null
    private var sentArrival = false
    private var last: ClusterGuidance? = null

    fun send(turn: ClusterGuidance): Boolean {
        val target = navigation.invoke(adapter)
        if (!api.isInstance(target)) {
            clear()
            return false
        }
        val previous = last
        if (sentArrival || (previous?.seconds != null && turn.seconds == null) ||
            (previous?.remainingMeters != null && turn.remainingMeters == null)) clear()
        owner = target
        arrow.invoke(target, turn.arrow)
        road.invoke(target, turn.label)
        distance.invoke(target, turn.meters)
        turn.remainingMeters?.let { remaining.invoke(target, it) }
        turn.seconds?.let { eta.invoke(target, it) }
        last = turn
        return true
    }

    // Only report an explicit iPhone arrival, once, for guidance this app actually displayed.
    fun arrive() {
        val previous = owner ?: return
        if (sentArrival) return
        if (reached == null) return clear()
        reached.invoke(previous, "已到达目的地", 0)
        sentArrival = true
    }

    fun clear() {
        val previous = owner ?: return
        stop.invoke(previous)
        owner = null
        sentArrival = false
        last = null
    }
}

internal data class Track(val title: String, val artist: String, val album: String, val playing: Boolean) {
    companion object {
        fun from(song: CarPlayNowPlaying) = Track(song.title.orEmpty().take(128),
            song.artist.orEmpty().take(128), song.album.orEmpty().take(128), song.playing)
    }
}

/** Sample before allocation on the cluster thread. Bad artwork must not suppress text. */
internal fun decodeCover(bytes: ByteArray): Bitmap? {
    if (bytes.isEmpty() || bytes.size > 1024 * 1024) return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeStream(bytes.inputStream(), null, options)
    if (options.outWidth !in 1..4096 || options.outHeight !in 1..4096 ||
        options.outMimeType !in listOf("image/jpeg", "image/png")) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) > 192 * options.inSampleSize) options.inSampleSize *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}

/** KitKat's media service and optional notification readers use the same retained track. */
internal class MusicOutput(private val app: Context, private val audio: AudioManager) : Closeable {
    private val notifications = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val client = RemoteControlClient(PendingIntent.getBroadcast(app, 0,
        Intent(Intent.ACTION_MEDIA_BUTTON).setClass(app, WheelReceiver::class.java),
        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
    private var last: Track? = null
    private var seen: Iap2ArtworkTransfer? = null
    private var hasCover = false
    init {
        client.setTransportControlFlags(RemoteControlClient.FLAG_KEY_MEDIA_NEXT or
            RemoteControlClient.FLAG_KEY_MEDIA_PREVIOUS or RemoteControlClient.FLAG_KEY_MEDIA_PLAY_PAUSE)
        audio.registerRemoteControlClient(client)
    }

    // Only API 19 publishes this notification. POST_NOTIFICATIONS exists from API 33.
    @android.annotation.SuppressLint("NotificationPermission")
    fun send(track: Track, transfer: Iap2ArtworkTransfer? = null) {
        val previous = last
        val fresh = transfer != null && transfer !== seen
        if (previous == track && !fresh && (transfer != null || !hasCover)) return
        // A transfer ID can survive a track change. Do not carry old pixels to a new song.
        val sameSong = previous?.title == track.title && previous.artist == track.artist
        val bitmap = if (transfer != null && track.title.isNotBlank() && (fresh || (sameSong && hasCover)))
            runCatching { decodeCover(transfer.bytes) }.getOrNull() else null
        val editor = client.editMetadata(true)
            .putString(MediaMetadataRetriever.METADATA_KEY_TITLE, track.title)
            .putString(MediaMetadataRetriever.METADATA_KEY_ARTIST, track.artist)
            .putString(MediaMetadataRetriever.METADATA_KEY_ALBUM, track.album)
        if (bitmap != null) editor.putBitmap(RemoteControlClient.MetadataEditor.BITMAP_KEY_ARTWORK, bitmap)
        editor.apply()
        client.setPlaybackState(when {
            track.playing -> RemoteControlClient.PLAYSTATE_PLAYING
            track.title.isNotBlank() -> RemoteControlClient.PLAYSTATE_PAUSED
            else -> RemoteControlClient.PLAYSTATE_STOPPED
        })
        if (track.title.isBlank() || !track.playing) notifications.cancel(MUSIC)
        else if (Build.VERSION.SDK_INT == 19) notifications.notify(MUSIC, Notification.Builder(app)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .apply { if (bitmap != null) setLargeIcon(bitmap) }
            .setContentTitle(track.title).setContentText(track.artist)
            .setOnlyAlertOnce(true).setOngoing(true).setShowWhen(false).build())
        if (transfer != null && track.title.isNotBlank()) seen = transfer
        hasCover = bitmap != null
        last = track
    }

    override fun close() {
        runCatching { notifications.cancel(MUSIC) }
        runCatching { client.setPlaybackState(RemoteControlClient.PLAYSTATE_STOPPED) }
        runCatching { audio.unregisterRemoteControlClient(client) }
    }

    companion object { const val MUSIC = 1102 }
}

/** Serial poll coalesces iAP2 deltas, refreshes distances and expires stale turns even on silence. */
internal class ClusterLink(context: Context, audio: AudioManager, private val controller: CarPlayController,
    navigation: Boolean, music: Boolean) : Closeable {
    private val app = context.applicationContext
    private var songs: MusicOutput? = null
    private val navigationEnabled = navigation && hasNavigationAdapter()
    // Some ECARX adapters create a Handler during initialization. Serialize cleanup and reconnect.
    private companion object {
        val handler by lazy { Handler(HandlerThread("cs11-cluster").also { it.start() }.looper) }
    }
    private var output: Cs11TurnService? = null
    @Volatile private var closed = false
    @Volatile private var songStatus = if (!music) "关闭" else "未收到曲名"
    @Volatile private var turnStatus = if (!navigationEnabled) "关闭或无接口" else "未收到转向"

    private val poll = object : Runnable {
        override fun run() {
            if (closed) return
            if (controller.activeAirPlaySession() != null) {
                val music = songs
                if (music != null) runCatching {
                    val song = controller.nowPlayingSnapshot()
                    val track = Track.from(song)
                    music.send(track, controller.matchingArtworkSnapshot(song.artworkTransferId))
                    if (track.title.isNotBlank()) songStatus = "已提交系统"
                }.onFailure { songStatus = "媒体接口失败" }
                if (navigationEnabled) runCatching {
                    val snapshot = controller.legacyGuidance() ?: LegacyGuidance()
                    val frame = ClusterGuidance.from(snapshot)
                    when {
                        snapshot.arrived -> output?.arrive()
                        frame == null -> {
                            output?.clear()
                            if (snapshot.turn != null) turnStatus = "未识别转向"
                        }
                        else -> {
                            val dim = checkNotNull(output)
                            turnStatus = if (dim.send(frame)) "已调用仪表接口" else "仪表接口未就绪"
                        }
                    }
                }.onFailure {
                    runCatching { output?.clear() }
                    turnStatus = "仪表接口失败"
                }
            } else {
                runCatching { songs?.send(Track("", "", "", false)) }
                runCatching { output?.clear() }
            }
            if (!closed) handler.postDelayed(this, 1000)
        }
    }

    init {
        handler.post {
            if (!closed) {
                if (music) runCatching { songs = MusicOutput(app, audio) }.onFailure { songStatus = "注册失败" }
                if (navigationEnabled) output = Cs11TurnService(app)
                poll.run()
            }
        }
    }

    fun report() = "上次连接 · 导航 $turnStatus · 音乐 $songStatus（需核对仪表）"

    override fun close() {
        if (closed) return
        closed = true
        handler.removeCallbacks(poll)
        handler.post {
            songs?.close()
            runCatching { output?.close() }
        }
    }
}

/** Read method signatures only. A bitmap overload alone says nothing about instrument colors. */
internal data class NavigationColors(val candidates: List<String>, val bitmapArrow: Boolean) {
    companion object {
        fun detect(): NavigationColors? = runCatching {
            inspect(Class.forName(DIM + "INaviInteraction", false, ClusterLink::class.java.classLoader))
        }.getOrNull()

        fun inspect(api: Class<*>): NavigationColors {
            val methods = api.methods
            val candidates = methods.filter { method ->
                val name = method.name.lowercase()
                method.parameterTypes.isNotEmpty() &&
                    (name.startsWith("set") || name.startsWith("update") || name.startsWith("change")) &&
                    listOf("color", "colour", "tint", "theme", "palette").any { it in name }
            }.map { it.name }.distinct().sorted()
            val bitmap = methods.any {
                it.name == "updateTurnByTurnArrow" && it.parameterTypes.singleOrNull() == android.graphics.Bitmap::class.java
            }
            return NavigationColors(candidates, bitmap)
        }
    }
}
