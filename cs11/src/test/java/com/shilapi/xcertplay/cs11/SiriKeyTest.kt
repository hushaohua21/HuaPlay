package com.shilapi.xcertplay.cs11

import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import com.shilapi.xcertplay.hud.CarPlayCallCard.Phase
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [19], application = Application::class)
class SiriKeyTest {
    private val keys = WheelKeys()
    private val sent = mutableListOf<WheelAction>()
    private val session = Any()
    private fun press(code: Int, up: Boolean = false, scan: Int = 0, repeat: Int = 0, flags: Int = 0,
        call: Phase? = null, owner: Any = session): Boolean {
        val event = KeyEvent(1, 2, if (up) KeyEvent.ACTION_UP else KeyEvent.ACTION_DOWN,
            code, repeat, 0, 0, scan, flags)
        return keys.handle(event, owner, call) { sent += it }
    }

    private fun waitForHold() = shadowOf(Looper.getMainLooper()).idleFor(510, TimeUnit.MILLISECONDS)

    @Test fun learnedActionsSurviveReloadAndResolveConflictsByScanCode() {
        val prefs = org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("cs11_output", 0)
        keys.bind(prefs, WheelAction.TOGGLE, SiriKey(0, 342))
        keys.bind(prefs, WheelAction.SELECT, SiriKey(0, 343))
        keys.reload(prefs)
        assertTrue(press(0, scan = 342))
        assertTrue(press(0, up = true, scan = 342))
        assertFalse(press(0, scan = 342, call = Phase.ACTIVE))
        keys.bind(prefs, WheelAction.SIRI, SiriKey(0, 342))
        assertNull(keys.assigned(WheelAction.TOGGLE))
        assertTrue(press(0, scan = 343))
        assertTrue(press(0, up = true, scan = 343))
        keys.bind(prefs, WheelAction.BACK, SiriKey(0, 342))
        assertNull(keys.customVoice)
        assertEquals(listOf(WheelAction.TOGGLE, WheelAction.SELECT), sent)
        keys.resetButtons(prefs)
        assertFalse(press(0, scan = 342))
        assertFalse(press(0, scan = 343))
    }

    @Test fun doubleTapRequiresSameSessionAndMatchingKeyWithinInterval() {
        keys.doubleMillis = 400
        fun tap(time: Long, owner: Any = session, scan: Int = 3) {
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                keys.handle(KeyEvent(time, time + action, action, KeyEvent.KEYCODE_ASSIST, 0, 0, 0, scan),
                    owner, null) { sent += it }
            }
        }
        tap(1)
        tap(600)
        tap(700, Any())
        tap(800)
        tap(900, scan = 4)
        keys.clear()
        tap(1000, scan = 4)
        assertTrue(sent.isEmpty())
        tap(1250, scan = 4)
        waitForHold()
        assertEquals(listOf(WheelAction.SIRI), sent)
    }

    @Test fun configurableHoldOnlyFiresOnce() {
        keys.setHold(1000)
        press(KeyEvent.KEYCODE_ASSIST)
        waitForHold()
        assertTrue(sent.isEmpty())
        waitForHold()
        press(KeyEvent.KEYCODE_ASSIST, up = true)
        assertEquals(listOf(WheelAction.SIRI), sent)
    }

    @Test fun standardShortPressRequestsSiriOnce() {
        for (code in listOf(KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH)) {
            assertTrue(press(code))
            assertTrue(press(code, up = true))
            waitForHold()
            assertEquals(listOf(WheelAction.SIRI), sent)
            sent.clear()
        }
    }

    @Test fun vendorHoldFiresBeforeReleaseAndDoesNotRepeat() {
        keys.customVoice = SiriKey.candidate(3001, 99)
        assertFalse(press(3001, scan = 88))
        assertTrue(press(3001, scan = 99))
        waitForHold()
        assertEquals(listOf(WheelAction.SIRI), sent)
        assertTrue(press(3001, scan = 99, repeat = 2))
        assertTrue(press(3001, up = true, scan = 99))
        waitForHold()
        assertEquals(listOf(WheelAction.SIRI), sent)
    }

    @Test fun cancellationSessionChangeAndLossOfFocusCancelPendingVoice() {
        val code = KeyEvent.KEYCODE_ASSIST
        press(code)
        press(code, up = true, flags = KeyEvent.FLAG_CANCELED)
        press(code)
        press(code, up = true, owner = Any())
        press(code)
        keys.clear()
        waitForHold()
        assertTrue(sent.isEmpty())
    }

    @Test fun answeringAndHangingUpHavePriorityOverALearnedHeadsetKey() {
        val hook = KeyEvent.KEYCODE_HEADSETHOOK
        keys.customVoice = SiriKey.candidate(hook, 0)
        for (phase in listOf(null, Phase.RINGING, Phase.ACTIVE)) {
            press(hook, call = phase)
            press(hook, up = true, call = phase)
        }
        assertEquals(listOf(WheelAction.SIRI, WheelAction.ANSWER, WheelAction.END), sent)
        for (code in listOf(KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_CALL, KeyEvent.KEYCODE_ENDCALL,
            KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MEDIA_NEXT)) {
            assertNull(SiriKey.candidate(code, 7))
        }
    }

    @Test fun learnUnknownScanOnlyInDiagnosticsAndRestoreDefaults() {
        val activity = Robolectric.buildActivity(Cs11Activity::class.java).setup()
        val screen = activity.get()
        val prefs = screen.getSharedPreferences("cs11_output", 0)
        val down = KeyEvent(1, 2, KeyEvent.ACTION_DOWN, 0, 0, 0, 0, 342)
        assertFalse(screen.handleWheel(down))
        fun click(root: View, label: String) {
            val views = arrayListOf<View>()
            root.findViewsWithText(views, label, View.FIND_VIEWS_WITH_TEXT)
            (views.single() as Button).performClick()
        }
        click(screen.window.decorView, "音频与方向盘")
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(dialog.dispatchKeyEvent(down))
        assertNull(SiriKey.read(prefs))
        click(dialog.window!!.decorView, "绑定 Siri ·")
        keys.customVoice = SiriKey.read(prefs)
        assertEquals(SiriKey(0, 342), keys.customVoice)
        assertFalse(press(0, scan = 343))
        assertTrue(press(0, scan = 342))
        assertTrue(press(0, up = true, scan = 342))
        assertEquals(listOf(WheelAction.SIRI), sent)
        click(dialog.window!!.decorView, "恢复默认语音键")
        assertNull(SiriKey.read(prefs))
        dialog.dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(screen.handleWheel(down))
        activity.pause().stop().destroy()
    }
}
