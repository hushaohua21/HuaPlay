@file:Suppress("DEPRECATION")
package com.shilapi.xcertplay.cs11

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import com.shilapi.xcertplay.airplay.AirPlayKnobState
import android.media.AudioManager
import android.view.KeyEvent
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.hud.CarPlayCallCard.Phase
import com.shilapi.xcertplay.orchestration.CarPlayController
import java.lang.ref.WeakReference

internal enum class WheelAction { ANSWER, END, SIRI, NEXT, PREVIOUS, TOGGLE, FORWARD, BACKWARD, SELECT, BACK }

internal val learnable = listOf(WheelAction.TOGGLE, WheelAction.NEXT, WheelAction.PREVIOUS,
    WheelAction.FORWARD, WheelAction.BACKWARD, WheelAction.SELECT, WheelAction.BACK)

/** Only Android key codes. Do not assume a BYD vendor key has the same meaning on a Lynk. */
internal fun wheelAction(code: Int, call: Phase?): WheelAction? = when (code) {
    KeyEvent.KEYCODE_CALL -> if (call == Phase.RINGING) WheelAction.ANSWER else null
    KeyEvent.KEYCODE_ENDCALL -> if (call != null) WheelAction.END else null
    KeyEvent.KEYCODE_HEADSETHOOK -> when (call) {
        Phase.RINGING -> WheelAction.ANSWER
        Phase.DIALING, Phase.ACTIVE -> WheelAction.END
        null -> WheelAction.TOGGLE
    }
    KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH ->
        if (call == null) WheelAction.SIRI else null
    KeyEvent.KEYCODE_MEDIA_NEXT -> if (call == null) WheelAction.NEXT else null
    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (call == null) WheelAction.PREVIOUS else null
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE ->
        if (call == null) WheelAction.TOGGLE else null
    else -> null
}

/** Some CS11 firmware sends both a window event and a media broadcast for one press. */
internal class WheelSources {
    private data class Down(val broadcast: Boolean, val time: Long)
    private val accepted = mutableMapOf<Int, Down>()
    private val ignored = mutableSetOf<Pair<Int, Boolean>>()

    fun clear() {
        accepted.clear()
        ignored.clear()
    }

    fun dispatch(event: KeyEvent, broadcast: Boolean, handle: () -> Boolean): Boolean {
        val code = event.keyCode
        val source = code to broadcast
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            ignored.remove(source)
            val previous = accepted[code]
            if (previous != null && previous.broadcast != broadcast &&
                kotlin.math.abs(event.eventTime - previous.time) <= 150) {
                ignored.add(source)
                return true
            }
            return handle().also { if (it) accepted[code] = Down(broadcast, event.eventTime) }
        }
        if (source in ignored) {
            if (event.action == KeyEvent.ACTION_UP) ignored.remove(source)
            return true
        }
        return handle()
    }
}

/** Release once, only if the same action is still appropriate for this session. */
internal class WheelKeys {
    private val sources = WheelSources()
    private val bindings = mutableMapOf<WheelAction, SiriKey>()
    private val held = mutableMapOf<SiriKey, Pair<Any, WheelAction>>()
    private val handler = Handler(Looper.getMainLooper())
    private var seek: Runnable? = null
    private var seeking: SiriKey? = null
    private var release: (() -> Unit)? = null
    private val releaseTimeout = Runnable { releaseSeek() }

    private fun releaseSeek() {
        handler.removeCallbacks(releaseTimeout)
        seek?.let { handler.removeCallbacks(it) }
        seek = null
        seeking = null
        release?.invoke()
        release = null
    }

    fun reload(prefs: SharedPreferences) {
        customVoice = SiriKey.read(prefs)
        bindings.clear()
        for (action in learnable) {
            val key = SiriKey.candidate(prefs.getInt("code_$action", -1), prefs.getInt("scan_$action", 0))
            if (key != null) bindings[action] = key
        }
    }

    fun bind(prefs: SharedPreferences, target: WheelAction, key: SiriKey) {
        require(target == WheelAction.SIRI || target in learnable)
        require(SiriKey.candidate(key.code, key.scan) != null)
        fun conflicts(other: SiriKey) = other.code == key.code &&
            (other.scan == 0 || key.scan == 0 || other.scan == key.scan)
        val edit = prefs.edit()
        for ((action, other) in bindings) if (conflicts(other)) edit.remove("code_$action").remove("scan_$action")
        if (target == WheelAction.SIRI) key.save(prefs)
        else {
            if (customVoice?.let(::conflicts) == true) SiriKey.reset(prefs)
            edit.putInt("code_$target", key.code).putInt("scan_$target", key.scan)
        }
        edit.apply()
        reload(prefs)
    }

    fun resetButtons(prefs: SharedPreferences) {
        val edit = prefs.edit()
        learnable.forEach { edit.remove("code_$it").remove("scan_$it") }
        edit.apply()
        reload(prefs)
    }

    fun assigned(target: WheelAction) = bindings[target]
    private val siri = SiriPress()
    fun setHold(millis: Int) { siri.holdMillis = millis.toLong() }
    var doubleMillis = 0
    private class FirstTap(val session: Any, val key: SiriKey, val time: Long)
    private var firstTap: FirstTap? = null
    private var secondTap: FirstTap? = null
    var customVoice: SiriKey? = null

    fun clear() {
        releaseSeek()
        sources.clear()
        held.clear()
        firstTap = null
        secondTap = null
        siri.clear()
    }

    fun handle(event: KeyEvent, session: Any, call: Phase?, send: (WheelAction) -> Unit): Boolean {
        val code = event.keyCode
        val key = SiriKey(code, event.scanCode)
        val learned = if (call == null) bindings.entries.firstOrNull { it.value.matches(event) }?.key else null
        val action = learned ?: wheelAction(code, call)
        val voice = call == null && (action == WheelAction.SIRI || customVoice?.matches(event) == true)
        if (doubleMillis > 0) {
            if (!voice || event.isCanceled) {
                firstTap = null
                secondTap = null
            } else {
                // Leave a single press to Android. Consume only a matching second press.
                val first = firstTap
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    val tap = FirstTap(session, key, event.eventTime)
                    if (first?.session === session && first.key == key &&
                        event.eventTime - first.time in 1L..doubleMillis.toLong()) {
                        secondTap = tap
                        firstTap = null
                    } else {
                        firstTap = tap
                        secondTap = null
                    }
                }
                val second = secondTap ?: return false
                if (second.session !== session || second.key != key) return false
                if (event.action == KeyEvent.ACTION_UP) {
                    secondTap = null
                    send(WheelAction.SIRI)
                }
                return true
            }
        }
        if (siri.handle(event, session, voice) { send(WheelAction.SIRI) }) return true
        if (voice) return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    held.remove(key)
                    if (action != null) held[key] = session to action
                }
                key in held
            }
            KeyEvent.ACTION_UP -> {
                val press = held.remove(key) ?: return false
                if (!event.isCanceled && press.first === session && press.second == action) send(press.second)
                true
            }
            else -> false
        }
    }

    fun dispatch(event: KeyEvent, controller: CarPlayController, broadcast: Boolean): Boolean =
        sources.dispatch(event, broadcast) { dispatchOnce(event, controller) }

    private fun dispatchOnce(event: KeyEvent, controller: CarPlayController): Boolean {
        val session = controller.activeAirPlaySession() ?: return false
        val key = SiriKey(event.keyCode, event.scanCode)
        if (event.action == KeyEvent.ACTION_UP && key == seeking) {
            val longPress = release != null
            releaseSeek()
            if (longPress) {
                held.remove(key)
                return true
            }
        }
        val handled = handle(event, session, controller.legacyCallPhase()) { action ->
            when (action) {
                WheelAction.ANSWER -> controller.answerCall()
                WheelAction.END -> controller.endCall()
                WheelAction.SIRI -> {
                    // A held key may outlive the session or overlap a new incoming call.
                    if (controller.activeAirPlaySession() === session && controller.legacyCallPhase() == null) {
                        controller.requestSiri()
                    }
                }
                WheelAction.NEXT -> controller.sendMediaButton(CarPlayMediaButton.NEXT)
                WheelAction.PREVIOUS -> controller.sendMediaButton(CarPlayMediaButton.PREVIOUS)
                WheelAction.TOGGLE -> controller.sendMediaButton(CarPlayMediaButton.PLAY_PAUSE)
                WheelAction.FORWARD -> controller.sendKnob(AirPlayKnobState(wheel = 1))
                WheelAction.BACKWARD -> controller.sendKnob(AirPlayKnobState(wheel = -1))
                WheelAction.SELECT -> controller.sendKnob(AirPlayKnobState(select = true))
                WheelAction.BACK -> controller.sendKnob(AirPlayKnobState(back = true))
            }
        }
        if (handled && controller.mediaSeekKeysDeclared() && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val index = when (held[key]?.second) {
                WheelAction.NEXT -> CarPlayMediaButton.FAST_FORWARD
                WheelAction.PREVIOUS -> CarPlayMediaButton.REWIND
                else -> return handled
            }
            releaseSeek()
            seeking = key
            seek = Runnable {
                if (controller.activeAirPlaySession() === session && controller.legacyCallPhase() == null &&
                    controller.holdMediaButton(index)) {
                    release = { if (controller.activeAirPlaySession() === session) controller.releaseMediaButton() }
                    held.remove(key)
                    handler.postDelayed(releaseTimeout, 2500)
                }
            }.also { handler.postDelayed(it, 600) }
        }
        return handled
    }
}

/** KitKat may route media buttons through AudioManager instead of the focused window. */
class WheelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MEDIA_BUTTON) return
        val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return
        if (owner?.get()?.handleWheel(event, broadcast = true) == true && isOrderedBroadcast) abortBroadcast()
    }

    internal companion object {
        private var owner: WeakReference<Cs11Activity>? = null

        fun listen(activity: Cs11Activity, audio: AudioManager, enabled: Boolean) {
            val component = ComponentName(activity, WheelReceiver::class.java)
            if (enabled && owner?.get() !== activity) {
                runCatching { audio.registerMediaButtonEventReceiver(component) }
                owner = WeakReference(activity)
            } else if (!enabled && owner?.get() === activity) {
                owner = null
                runCatching { audio.unregisterMediaButtonEventReceiver(component) }
            }
        }
    }
}
