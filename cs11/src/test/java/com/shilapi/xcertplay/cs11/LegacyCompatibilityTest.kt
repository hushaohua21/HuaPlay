package com.shilapi.xcertplay.cs11

import android.media.MediaRecorder.AudioSource
import org.junit.Assert.*
import org.junit.Test

class LegacyCompatibilityTest {
    private class Radio(var status: Int) : CarHotspot.Radio {
        var profile = CarHotspot.Credentials("car", "12345678")
        val changes = mutableListOf<Boolean>()
        override fun credentials() = profile
        override fun state() = status
        override fun setEnabled(enabled: Boolean): Boolean {
            changes += enabled
            status = if (enabled) CarHotspot.ENABLING else CarHotspot.DISABLED
            return true
        }
    }

    @Test fun waitForShutdownButNeverToggleDuringATransition() {
        val radio = Radio(CarHotspot.DISABLING)
        CarHotspot(radio) {}.use {
            assertThrows(IllegalStateException::class.java) { it.prepare { false } }
        }
        assertTrue(radio.changes.isEmpty())
        CarHotspot(radio) {
            radio.status = if (radio.status == CarHotspot.DISABLING) CarHotspot.DISABLED else CarHotspot.ENABLED
        }.use { it.prepare { false } }
        assertEquals(listOf(true, false), radio.changes)
    }

    @Test fun leaveExistingHotspotAndChangedProfilesAlone() {
        val radio = Radio(CarHotspot.ENABLED)
        CarHotspot(radio).use { assertSame(radio.profile, it.prepare { false }) }
        assertTrue(radio.changes.isEmpty())
        radio.status = CarHotspot.DISABLED
        CarHotspot(radio) { radio.status = CarHotspot.ENABLED }.use {
            it.prepare("car") { false }
            radio.profile = CarHotspot.Credentials("car", "98765432")
        }
        assertEquals(listOf(true), radio.changes)
    }

    @Test fun cancelAndTimeoutReleaseOurRadioExactlyOnce() {
        for (cancel in listOf(true, false)) {
            val radio = Radio(CarHotspot.DISABLED)
            var pauses = 0
            val hotspot = CarHotspot(radio) { pauses++ }
            assertThrows(IllegalStateException::class.java) {
                hotspot.use { it.prepare { cancel && pauses > 0 } }
            }
            hotspot.close()
            assertEquals(if (cancel) 1 else 40, pauses)
            assertEquals(listOf(true, false), radio.changes)
        }
    }

    @Test fun doNotAutomaticallyOfferADifferentNetworkOrMaskedKey() {
        val radio = Radio(CarHotspot.DISABLED)
        assertThrows(IllegalStateException::class.java) { CarHotspot(radio).prepare("another") { false } }
        assertTrue(radio.changes.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { CarHotspot.Credentials("car", "********") }
        assertFalse(radio.profile.toString().contains(radio.profile.key))
    }

    @Test fun sustainedStallHasOneRetryAndAResetOnOutput() {
        val monitor = VideoRecovery()
        val recoveries = (0L..10000L step 100L).filter { monitor.stalled(it, false) }
        assertEquals(listOf(1500L, 4500L), recoveries)
        assertFalse(monitor.stalled(10100, true))
        assertEquals(listOf(11700L), (10200L..12000L step 100L).filter { monitor.stalled(it, false) })
    }

    @Test fun gapsProgressAndSurfaceChangesNeverTriggerRecovery() {
        val monitor = VideoRecovery()
        for (time in 0L..10000L step 1000L) assertFalse(monitor.stalled(time, false))
        for (time in 10000L..20000L step 100L) {
            assertFalse(monitor.stalled(time, time % 1000 == 0L))
        }
        for (time in 20100L..30000L step 100L) {
            if (time % 1000 == 0L) monitor.reset()
            assertFalse(monitor.stalled(time, false))
        }
    }

    @Test fun insertionRequiresAnObservedUnplugAndExactlyOnePhone() {
        val watcher = UsbInsertion()
        assertFalse(watcher.observe(1))
        assertFalse(watcher.observe(0))
        assertTrue(watcher.observe(1))
        watcher.reset()
        assertFalse(watcher.observe(1))
        assertFalse(watcher.observe(null))
        assertFalse(watcher.observe(1))
        assertFalse(watcher.observe(0))
        assertFalse(watcher.observe(2))
        assertFalse(watcher.observe(1))
    }

    @Test fun micFirstOnlyOnKitKatCs11() {
        assertEquals(listOf(AudioSource.MIC, AudioSource.VOICE_COMMUNICATION), microphoneSources(19, "CS11"))
        assertEquals(AudioSource.VOICE_COMMUNICATION, microphoneSources(21, "CS11").first())
        assertEquals(AudioSource.VOICE_COMMUNICATION, microphoneSources(19, "Other").first())
    }
}
