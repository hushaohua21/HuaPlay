package com.shilapi.xcertplay.cs11

import android.app.Application
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import com.ecarx.dim_interaction.bussiness.bean.Adapter
import com.ecarx.dim_interaction.bussiness.bean.Navigation
import com.ecarx.xui.adaptapi.diminteraction.DimInteraction
import com.shilapi.xcertplay.hud.BydAppleManeuver
import com.shilapi.xcertplay.hud.LegacyGuidance
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [19], application = Application::class)
class Cs11TurnServiceTest {
    private val turn = BydAppleManeuver(180, 2, 0, "平安路", 540, 3800)
    private val frame = requireNotNull(ClusterGuidance.from(LegacyGuidance(turn)))

    private class Host(val service: IBinder?) : ContextWrapper(RuntimeEnvironment.getApplication()) {
        var releases = 0
        lateinit var connection: ServiceConnection
        lateinit var component: ComponentName
        override fun bindService(intent: Intent, conn: ServiceConnection, flags: Int): Boolean {
            check(intent.action == "$packageName.DIM_NAVIGATION")
            check(intent.getStringExtra("app_type") == "com.ecarx.di_server")
            component = requireNotNull(intent.component)
            check(component.className == "com.ecarx.dim_interaction.server.DiServer")
            connection = conn
            if (service == null) return false
            conn.onServiceConnected(component, service)
            return true
        }
        override fun unbindService(conn: ServiceConnection) {
            assertSame(connection, conn)
            releases++
        }
    }

    @Test fun serviceArrowVocabularyStaysSeparateFromTheAdapter() {
        for ((type, icon) in mapOf(1 to 7, 2 to 6, 3 to 1, 4 to 2, 5 to 1, 6 to 15, 7 to 29,
            10 to 17, 13 to 11, 14 to 10, 22 to 19, 23 to 12, 47 to 7, 48 to 6)) {
            assertEquals(icon, turnServiceArrow(turn.copy(type = type)))
        }
        for (type in 28..46) assertEquals(29, turnServiceArrow(turn.copy(type = type)))
        for (type in listOf(4, 18, 26)) {
            assertEquals(3, turnServiceArrow(turn.copy(type = type, drivingSide = 1)))
            assertNull(turnServiceArrow(turn.copy(type = type, drivingSide = 2)))
        }
        assertNull(turnServiceArrow(turn.copy(type = 19)))
        assertNull(turnServiceArrow(turn.copy(type = 255)))
        assertEquals(103, frame.arrow)
        assertEquals(6, frame.serviceArrow)
    }

    @Test fun bothBinderShapesDeliverOneCompleteTurnAndClearOnce() {
        for (wrapped in listOf(true, false)) {
            val nav = Navigation()
            val host = Host(if (wrapped) Adapter(nav) else nav)
            val service = Cs11TurnService(host)
            service.use {
                it.clear()
                assertTrue(it.send(frame))
                val value = nav.messages.single()
                assertEquals(1, value.turnState)
                assertEquals(6, value.arrow2)
                assertEquals("平安路", value.streetName3)
                assertEquals("180", value.distanceToNextGuidance9)
                assertEquals("3800", value.distance5)
                assertEquals("540", value.timeEstimated7)
                it.arrive()
                it.clear()
            }
            service.close()
            assertFalse(service.send(frame))
            assertEquals(listOf(1, 3), nav.messages.map { it.turnState })
            assertEquals(1, host.releases)
        }
    }

    @Test fun unavailableAndUnsupportedServicesKeepOriginalAdapterIds() {
        for (endpoint in listOf(null, Binder(), Navigation().apply { fail = true })) {
            val host = Host(endpoint)
            DimInteraction.output.icon = 0
            Cs11TurnService(host).use {
                assertTrue(it.send(frame))
                assertEquals(103, DimInteraction.output.icon)
            }
            assertEquals(if (endpoint == null) 0 else 1, host.releases)
        }
    }

    @Test fun partialDataAndReconnectReleaseThePreviousOutput() {
        val nav = Navigation()
        val host = Host(nav)
        val adapter = DimInteraction.output
        val stops = adapter.stopped
        Cs11TurnService(host).use {
            assertTrue(it.send(frame))
            assertTrue(it.send(frame.copy(seconds = null)))
            assertEquals(listOf(1, 3), nav.messages.map { it.turnState })
            assertEquals(103, adapter.icon)
            host.connection.onServiceDisconnected(host.component)
            assertTrue(it.send(frame))
            host.connection.onServiceConnected(host.component, nav)
            assertTrue(it.send(frame))
            assertEquals(stops + 1, adapter.stopped)
        }
        assertEquals(listOf(1, 3, 1, 3), nav.messages.map { it.turnState })
    }

    @Test fun lateConnectionDoesNotResurrectGuidanceAfterClose() {
        val original = Navigation()
        val replacement = Navigation()
        val host = Host(original)
        val service = Cs11TurnService(host)
        assertTrue(service.send(frame))
        service.close()
        host.connection.onServiceConnected(host.component, replacement)
        assertFalse(service.send(frame))
        assertEquals(listOf(1, 3), original.messages.map { it.turnState })
        assertTrue(replacement.messages.isEmpty())
        assertEquals(1, host.releases)
    }
}
