package com.shilapi.xcertplay.cs11

import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.ConnectionFailureCause
import com.shilapi.xcertplay.orchestration.StartupIssue
import org.junit.Assert.*
import org.junit.Test

class SessionHealthTest {
    @Test fun historyStoresTimesAndStagesButNoPhoneOrNetworkData() {
        var now = 700L
        val history = ConnectionHealth { now }
        history.mark(ConnectionHealth.Event.PREPARING)
        now += 300
        history.stage(CarPlayStatus.HotspotReady("private", "band", 5, "address", "address", "interface"))
        now += 500
        history.stage(CarPlayStatus.Failed("private detail", issue = StartupIssue.MDNS_BIND))
        assertEquals("+0ms PREPARING → +300ms HotspotReady → +800ms Failed/MDNS_BIND", history.summary())
        repeat(200) {
            history.mark(ConnectionHealth.Event.ACTIVE)
            history.mark(ConnectionHealth.Event.REQUEST_FRAME)
        }
        assertEquals(24, history.summary().split(" → ").size)
    }

    @Test fun onlyTransientStartupFailuresCanRetry() {
        val state = ConnectionHealth { 0 }
        val timeout = CarPlayStatus.Failed("timeout", issue = StartupIssue.USB_TIMEOUT)
        val wireless = CarPlayStatus.Failed("startup", startupFailure = WirelessStartupFailure.FIRST_TCP_TIMEOUT)
        val mdns = CarPlayStatus.Failed("internal", issue = StartupIssue.MDNS_BIND)
        state.stage(CarPlayStatus.ConnectingControl)
        assertTrue(state.retryable(timeout))
        assertTrue(state.retryable(wireless))
        assertFalse(state.retryable(mdns))
        assertTrue(state.explain(mdns).contains("5353"))
        assertFalse(state.retryable(wireless.copy(wifiResetRequired = true)))
        assertFalse(state.retryable(wireless.copy(knownCause = ConnectionFailureCause.NO_PAIRED_IPHONE)))
        assertFalse(state.retryable(wireless.copy(startupFailure = WirelessStartupFailure.BLUETOOTH_UNUSABLE)))
        assertFalse(state.retryable(CarPlayStatus.Failed("denied")))
        for (prompt in listOf(CarPlayStatus.RequestingIphonePermission, CarPlayStatus.Pairing,
            CarPlayStatus.RequestingMfiPermission, CarPlayStatus.WaitingForMfi)) {
            state.stage(prompt)
            assertNull(state.timeoutMillis())
            assertFalse(state.retryable(timeout))
        }
        state.stage(CarPlayStatus.WaitingForIphone)
        assertEquals(45000L, state.timeoutMillis())
        state.stage(CarPlayStatus.RunningControl)
        assertTrue(state.timeoutMillis()!! > 45000L)
    }

    @Test fun boundedBurstUsesOneWorkerAndFlagsLostReferenceChain() {
        val queue = PendingPictures(maxFrames = 3, maxBytes = 8)
        val frame = byteArrayOf(1, 2)
        assertFalse(queue.offer(frame, 0))
        queue.reset(true)
        assertTrue(queue.offer(frame, 1))
        for (at in 2L..4L) assertFalse(queue.offer(frame, at))
        assertEquals(3L, queue.discarded)
        val fresh = requireNotNull(queue.poll())
        assertTrue(fresh.resync)
        assertEquals(4L, fresh.arrived)
        assertFalse(queue.offer(frame, 5))
        assertFalse(requireNotNull(queue.poll()).resync)
        assertNull(queue.poll())
        assertTrue(queue.offer(frame, 6))
        assertFalse(queue.offer(ByteArray(9), 7))
        assertNull(queue.poll())
        assertTrue(queue.offer(frame, 8))
        assertTrue(requireNotNull(queue.poll()).resync)
    }

    @Test fun invalidatesInFlightFramesAcrossSurfacesAndLimitsDelayedBursts() {
        val queue = PendingPictures()
        queue.reset(true)
        repeat(4) { queue.offer(byteArrayOf(1), it * 90L) }
        queue.offer(byteArrayOf(1), 351)
        val picture = requireNotNull(queue.poll())
        assertTrue(queue.current(picture))
        assertTrue(picture.resync)
        queue.reset(false)
        assertFalse(queue.current(picture))
        assertFalse(queue.offer(byteArrayOf(1), 352))
        assertNull(queue.poll())
        queue.reset(true)
        assertTrue(queue.offer(byteArrayOf(1), 4000))
        assertFalse(requireNotNull(queue.poll()).resync)
    }

    @Test fun musicOnlyRefillsAfterRepeatedDrainAndBacksOffAfterPauses() {
        val buffer = MusicBuffer(100)
        fun write(time: Long, drained: Boolean = true) = buffer.prefillMillis(time, drained, 20)
        assertEquals(0, write(0))
        assertEquals(0, write(100, false))
        assertEquals(0, write(200))
        assertEquals(20, write(300))
        assertEquals(0, write(400))
        for (time in 420L..3300L step 20L) assertEquals(0, write(time))
        assertEquals(40, write(3400))
        for (time in 3420L..6400L step 20L) assertEquals(0, write(time))
        assertEquals(50, write(6500))
        assertEquals(0, write(11000))
        assertEquals(0, write(11100))
        assertEquals(20, write(11200))
    }

    @Test fun silenceAlarmCountsSamplesAndRearmsOnlyAfterSignal() {
        val meter = SilenceMeter()
        repeat(299) { assertFalse(meter.observe(0, 160, 16000)) }
        assertTrue(meter.observe(0, 160, 16000))
        repeat(300) { assertFalse(meter.observe(0, 160, 16000)) }
        assertFalse(meter.observe(1, 160, 16000))
        repeat(149) { assertFalse(meter.observe(0, 960, 48000)) }
        assertTrue(meter.observe(0, 960, 48000))
    }
}
