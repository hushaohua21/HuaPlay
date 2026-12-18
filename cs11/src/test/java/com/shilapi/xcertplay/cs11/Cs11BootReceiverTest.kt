package com.shilapi.xcertplay.cs11

import android.app.Application
import android.bluetooth.BluetoothDevice
import android.content.ContextWrapper
import android.content.Intent
import android.view.View
import android.widget.CheckBox
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [19], application = Application::class)
class Cs11BootReceiverTest {
    private val boot = Intent(Intent.ACTION_BOOT_COMPLETED)

    @Test fun onlySelectedPhoneWakesOnceAndLaunchIsBoundToReceiver() {
        val app = RuntimeEnvironment.getApplication()
        val receiver = Cs11BluetoothReceiver()
        val phone = android.bluetooth.BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:AA:BB:CC")
        val event = Intent(BluetoothDevice.ACTION_ACL_CONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, phone)
        receiver.onReceive(app, event)
        assertNull(shadowOf(app).nextStartedActivity)
        Options(app).save(Option.BLUETOOTH, "1")
        TrustedPhone(app).connected("other", "home", 0, null)
        receiver.onReceive(app, event)
        assertNull(shadowOf(app).nextStartedActivity)
        TrustedPhone(app).connected(phone.address, "home", 0, null)
        receiver.onReceive(app, event)
        assertTrue(Cs11BluetoothReceiver.matches(shadowOf(app).nextStartedActivity))
        assertFalse(Cs11BluetoothReceiver.matches(event))
        receiver.onReceive(app, event)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun bootOnlyOpensHomeAfterOptInAndCanBeDisabled() {
        val app = RuntimeEnvironment.getApplication()
        val receiver = Cs11BootReceiver()
        receiver.onReceive(app, boot)
        assertNull(shadowOf(app).nextStartedActivity)

        fun toggle(expected: Boolean) {
            val screen = Robolectric.buildActivity(Cs11Activity::class.java).setup()
            val matches = arrayListOf<View>()
            screen.get().window.decorView.findViewsWithText(matches,
                app.getString(R.string.settings_open_after_boot), View.FIND_VIEWS_WITH_TEXT)
            val check = matches.single() as CheckBox
            assertEquals(expected, check.isChecked)
            check.performClick()
            screen.pause().stop().destroy()
        }

        toggle(false)
        receiver.onReceive(app, Intent(Intent.ACTION_SCREEN_ON))
        assertNull(shadowOf(app).nextStartedActivity)
        receiver.onReceive(app, boot)
        val launch = requireNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Cs11Activity::class.java.name, launch.component?.className)
        assertEquals(Intent.ACTION_MAIN, launch.action)
        assertTrue(launch.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertEquals(0, launch.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK)
        assertNull(launch.extras)

        toggle(true)
        receiver.onReceive(app, boot)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun blockedLaunchDoesNotCrashOrDisableTheSetting() {
        val app = RuntimeEnvironment.getApplication()
        Cs11BootReceiver.setEnabled(app, true)
        var requests = 0
        val blocked = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                requests++
                throw SecurityException("Blocked by head unit")
            }
        }
        Cs11BootReceiver().onReceive(blocked, boot)
        assertEquals(1, requests)
        assertTrue(Cs11BootReceiver.enabled(app))
    }
}
