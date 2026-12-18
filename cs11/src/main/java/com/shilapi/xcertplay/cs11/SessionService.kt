@file:Suppress("DEPRECATION")
package com.shilapi.xcertplay.cs11

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID

/** One deadline per continuous absence. A delayed callback must never stop a later connection. */
internal class BackgroundLease(private val end: () -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var deadline: Long? = null
    private val expire = Runnable { finish() }

    fun leave(seconds: Int) {
        if (seconds == 0) return finish()
        if (seconds == UNTIL_DISCONNECT || deadline != null) return
        deadline = SystemClock.elapsedRealtime() + seconds * 1000L
        handler.postDelayed(expire, seconds * 1000L)
    }

    fun resume(): Boolean {
        // Handler delays exclude deep sleep. Also check elapsed time when the car wakes.
        val expired = deadline?.let { SystemClock.elapsedRealtime() >= it } == true
        cancel()
        if (expired) end()
        return !expired
    }

    fun cancel() {
        handler.removeCallbacks(expire)
        deadline = null
    }

    private fun finish() {
        cancel()
        end()
    }

    companion object { const val UNTIL_DISCONNECT = -1 }
}

/** Runs only on the KitKat build's supported platform. No session restoration after process death. */
class SessionService : Service() {
    private var owner: String? = null
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val active = current
        if (active == null) {
            stopSelf(startId)
        } else if (intent?.getStringExtra(TOKEN) == active.token) {
            if (intent.action == STOP) active.finish()
            else {
                owner = active.token
                runCatching { startForeground(NOTIFICATION, notification(active.token)) }
                    .onFailure { active.finish() }
            }
        }
        return START_NOT_STICKY
    }

    internal fun notification(token: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, Cs11Activity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags)
        val stop = PendingIntent.getService(this, 0, Intent(this, SessionService::class.java)
            .setAction(STOP).setData(android.net.Uri.parse("huaplay:session/$token")).putExtra(TOKEN, token), flags)
        return Notification.Builder(this)
            .setSmallIcon(R.mipmap.ic_huaplay)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.settings_running))
            .setContentIntent(open).setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.settings_exit), stop)
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        current?.takeIf { it.token == owner }?.finish()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        current?.takeIf { it.token == owner }?.finish()
        stopForeground(true)
        super.onDestroy()
    }

    internal class Registration(val token: String, val finish: () -> Unit)

    internal companion object {
        private const val NOTIFICATION = 1103
        private const val TOKEN = "session"
        private const val STOP = "com.shihab.diplay.cs11.DISCONNECT"
        private var current: Registration? = null

        fun start(app: Context, end: () -> Unit): Registration? {
            if (Build.VERSION.SDK_INT >= 21) return null
            val entry = Registration(UUID.randomUUID().toString(), end)
            current = entry
            val started = runCatching {
                app.startService(Intent(app, SessionService::class.java).putExtra(TOKEN, entry.token))
            }.getOrNull()
            if (started != null) return entry
            current = null
            return null
        }

        fun release(app: Context, entry: Registration) {
            if (current !== entry) return
            current = null
            runCatching { app.stopService(Intent(app, SessionService::class.java)) }
        }
    }
}
