package com.shilapi.xcertplay.cs11

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/** Some KitKat drivers report KEYCODE_UNKNOWN and distinguish the keys only by scan code. */
internal data class SiriKey(val code: Int, val scan: Int) {
    fun matches(event: KeyEvent) = code == event.keyCode && (scan == 0 || scan == event.scanCode)

    fun save(prefs: SharedPreferences) {
        prefs.edit().putInt(CODE, code).putInt(SCAN, scan).apply()
    }

    companion object {
        private const val CODE = "siri_key_code"
        private const val SCAN = "siri_scan_code"

        fun read(prefs: SharedPreferences): SiriKey? =
            candidate(prefs.getInt(CODE, -1), prefs.getInt(SCAN, 0))

        fun reset(prefs: SharedPreferences) {
            prefs.edit().remove(CODE).remove(SCAN).apply()
        }

        fun candidate(code: Int, scan: Int): SiriKey? {
            if (scan < 0 || code < 0 || (code == KeyEvent.KEYCODE_UNKNOWN && scan == 0)) return null
            // Never replace call, navigation, volume, power or dedicated transport controls.
            return when (code) {
                KeyEvent.KEYCODE_UNKNOWN, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_SEARCH,
                KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_ASSIST -> SiriKey(code, scan)
                else -> if (code > KeyEvent.getMaxKeyCode() || KeyEvent.keyCodeToString(code).toIntOrNull() == code)
                    SiriKey(code, scan) else null
            }
        }
    }
}

/** Run on release or after a hold, whichever comes first. Some wheel drivers send only DOWN. */
internal class SiriPress {
    var holdMillis = 500L
    private val handler = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null
    private var key: SiriKey? = null
    private var owner: Any? = null
    private var downTime = -1L

    fun clear() {
        pending?.let(handler::removeCallbacks)
        pending = null
        key = null
        owner = null
        downTime = -1L
    }

    fun handle(event: KeyEvent, session: Any, voice: Boolean, invoke: () -> Unit): Boolean {
        if (owner !== session) clear()
        val matches = key?.matches(event) == true
        if (event.action == KeyEvent.ACTION_UP && matches) {
            val task = pending
            clear()
            if (voice && !event.isCanceled) task?.run()
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN || !voice || event.isCanceled) return false
        if (event.repeatCount > 0 || (matches && downTime == event.downTime)) return true
        clear()
        key = SiriKey(event.keyCode, event.scanCode)
        owner = session
        downTime = event.downTime
        val task = Runnable {
            pending = null
            invoke()
        }
        pending = task
        handler.postDelayed(task, holdMillis)
        return true
    }
}
