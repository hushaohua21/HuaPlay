package com.shilapi.xcertplay.cs11

import android.app.Application
import android.content.Intent
import android.os.Looper
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import java.util.concurrent.TimeUnit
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
class BackgroundTest {
    private fun advance(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(seconds, TimeUnit.SECONDS)

    @Test fun onlyDeepSleepQualifiesForWakeReconnect() {
        val link = SleepingLink(true, 12000, 8000)
        assertFalse(link.slept(32000, 28000))
        assertFalse(link.slept(32000, 23001))
        assertTrue(link.slept(32000, 23000))
        assertFalse(link.slept(100, 50))
    }

    @Test fun startupTimeoutCannotEndAReplacementOrInterruptPairing() {
        val activity = Robolectric.buildActivity(Cs11Activity::class.java).setup()
        val old = requireNotNull(Cs11Session.begin(activity.get(), "USB"))
        old.report(CarPlayStatus.WaitingForIphone)
        advance(40)
        old.end()
        val current = requireNotNull(Cs11Session.begin(activity.get(), "USB"))
        try {
            current.report(CarPlayStatus.WaitingForIphone)
            advance(6)
            assertSame(current, Cs11Session.current)
            old.report(CarPlayStatus.Failed("stale"))
            current.report(CarPlayStatus.Pairing)
            advance(100)
            assertSame(current, Cs11Session.current)
            current.report(CarPlayStatus.ConnectingControl)
            advance(74)
            assertSame(current, Cs11Session.current)
            advance(2)
            assertNull(Cs11Session.current)
            assertTrue(Cs11Session.previousReport.contains("TIMEOUT"))
            assertFalse(Cs11Session.previousReport.contains("stale"))
        } finally {
            current.end()
            activity.pause().stop().destroy()
        }
    }

    @Test fun resumeCancelsTimeoutAndSecondStopDoesNotExtendDeadline() {
        var stops = 0
        val lease = BackgroundLease { stops++ }
        lease.leave(15)
        advance(14)
        assertTrue(lease.resume())
        advance(5)
        assertEquals(0, stops)
        lease.leave(15)
        advance(12)
        lease.leave(15)
        advance(3)
        assertEquals(1, stops)
        advance(20)
        assertEquals(1, stops)
    }

    @Test fun indefiniteModeIsOptInAndNeverRestoredByBackup() {
        val options = Options(RuntimeEnvironment.getApplication())
        assertEquals(0, options.number(Option.GRACE))
        options.save(Option.GRACE, "-1")
        assertFalse(options.export().contains("GRACE"))
        assertFalse(Option.GRACE.valid("-2"))
        var stopped = false
        val lease = BackgroundLease { stopped = true }
        lease.leave(options.number(Option.GRACE))
        advance(3600)
        assertFalse(stopped)
        lease.leave(0)
        assertTrue(stopped)
    }

    @Test fun destroyedScreenCanRejoinWithoutStartingASecondSession() {
        val options = Options(RuntimeEnvironment.getApplication())
        options.save(Option.GRACE, "15")
        val first = Robolectric.buildActivity(Cs11Activity::class.java).setup()
        val session = requireNotNull(Cs11Session.begin(first.get(), "USB"))
        try {
            assertFalse(session.canLeave)
            session.linkActive()
            assertTrue(session.canLeave)
            first.pause().stop().destroy()
            assertNull(session.screen)
            advance(10)
            val second = Robolectric.buildActivity(Cs11Activity::class.java).setup()
            assertSame(second.get(), session.screen)
            assertNull(Cs11Session.begin(second.get(), "Wi-Fi"))
            advance(10)
            assertSame(session, Cs11Session.current)
            second.pause().stop()
            advance(16)
            assertNull(Cs11Session.current)
            second.destroy()
        } finally { session.end() }
    }

    @Test fun defaultStopsOnExitAndBackAlwaysDisconnects() {
        val app = RuntimeEnvironment.getApplication()
        val first = Robolectric.buildActivity(Cs11Activity::class.java).setup()
        val ordinary = requireNotNull(Cs11Session.begin(first.get(), "USB"))
        ordinary.linkActive()
        first.pause().stop().destroy()
        assertNull(Cs11Session.current)
        Options(app).save(Option.GRACE, "-1")
        val next = Robolectric.buildActivity(Cs11Activity::class.java).setup()
        val ongoing = requireNotNull(Cs11Session.begin(next.get(), "Wi-Fi"))
        ongoing.linkActive()
        ordinary.end()
        assertSame(ongoing, Cs11Session.current)
        next.get().onBackPressed()
        assertNull(Cs11Session.current)
        next.pause().stop().destroy()
    }

    @Test fun onlyTheCurrentNotificationCanDisconnect() {
        val app = RuntimeEnvironment.getApplication()
        val service = Robolectric.buildService(SessionService::class.java).create()
        var stopped = 0
        val old = requireNotNull(SessionService.start(app) { fail("obsolete notification") })
        val stale = service.get().notification(old.token)
        val entry = requireNotNull(SessionService.start(app) { stopped++ })
        try {
            SessionService.release(app, old)
            val notification = service.get().notification(entry.token)
            assertEquals(Cs11Activity::class.java.name, shadowOf(notification.contentIntent).savedIntent.component?.className)
            service.get().onStartCommand(shadowOf(stale.actions.single().actionIntent).savedIntent, 0, 1)
            assertEquals(0, stopped)
            service.get().onStartCommand(shadowOf(notification.actions.single().actionIntent).savedIntent, 0, 2)
            assertEquals(1, stopped)
        } finally {
            SessionService.release(app, entry)
            service.destroy()
        }
    }

    @Test fun removingTheTaskEndsTheRegisteredSession() {
        val app = RuntimeEnvironment.getApplication()
        val service = Robolectric.buildService(SessionService::class.java).create()
        var stopped = false
        val entry = requireNotNull(SessionService.start(app) { stopped = true })
        try {
            val intent = shadowOf(app).nextStartedService
            service.get().onStartCommand(intent, 0, 1)
            assertFalse(stopped)
            service.get().onTaskRemoved(Intent())
            assertTrue(stopped)
        } finally {
            SessionService.release(app, entry)
            service.destroy()
        }
    }
}
