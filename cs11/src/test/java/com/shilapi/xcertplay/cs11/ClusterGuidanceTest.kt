package com.shilapi.xcertplay.cs11

import android.app.Application
import android.graphics.Bitmap
import com.ecarx.xui.adaptapi.diminteraction.DimInteraction
import com.shilapi.xcertplay.hud.BydAppleManeuver
import com.shilapi.xcertplay.hud.BydHudRouteState
import com.shilapi.xcertplay.hud.LegacyGuidance
import com.shilapi.xcertplay.iap2.message.Iap2Messages
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [19], application = Application::class)
class ClusterGuidanceTest {
    private val turn = BydAppleManeuver(350, 30, 0, "中山大道", 1380, 12800)
    private fun render(value: BydAppleManeuver, at: Long = 0L) =
        requireNotNull(ClusterGuidance.from(LegacyGuidance(value, 0L), at, TimeZone.getTimeZone("GMT+08:00")))

    @Test fun exitNumberAndRoadTakePriorityOverClock() {
        assertEquals("环岛第3出口 中山大道 · 08:23到", render(turn).label)
        for (type in 28..46) {
            val frame = render(turn.copy(type = type))
            assertEquals(111, frame.arrow)
            assertTrue(frame.label.startsWith("环岛第${type - 27}出口 "))
        }
        assertEquals(111, render(turn.copy(type = 6)).arrow)
        assertEquals(112, render(turn.copy(type = 7)).arrow)
        val road = "中山大道东延长线往人民广场方向辅路"
        assertEquals("环岛第3出口 $road", render(turn.copy(road = road)).label)
        assertEquals("右转", render(turn.copy(type = 2, road = " ", remainingSeconds = null)).label)
        assertNull(ClusterGuidance.from(LegacyGuidance(turn.copy(distanceMeters = Int.MAX_VALUE))))
    }

    @Test fun durationCountsDownWithoutMovingClockAndEpochWins() {
        assertEquals(render(turn).label, render(turn, 61_000).label)
        assertEquals(1319, render(turn, 61_000).seconds)
        assertNull(render(turn, 1_381_000).seconds)
        assertNull(render(turn, -60_000).seconds)
        assertEquals(3599, render(turn.copy(arrivalEpochSeconds = 3600), 1000).seconds)
        assertTrue(render(turn.copy(arrivalEpochSeconds = 3600)).label.endsWith("09:00到"))
        val invalid = render(turn.copy(remainingSeconds = -1, remainingMeters = 4294967295))
        assertNull(invalid.seconds)
        assertNull(invalid.remainingMeters)
        assertFalse(invalid.label.contains("到"))
    }

    private var nanos = 0L
    private val state = BydHudRouteState(nanoTime = { nanos }, staleRouteNs = 20_000_000_000L,
        wallMillis = { nanos / 1_000_000 })
    private fun send(frame: Iap2Frame) { state.accept(frame.messageId, frame.payload) }
    private fun start() {
        for (index in 7..8) send(Iap2Messages.buildRaw(0x5202) {
            u16(1, index)
            u8(3, 30)
            string(4, "中山大道")
        })
        send(Iap2Messages.buildRaw(0x5201) {
            u8(1, 1)
            u32(10, 350)
            u16(13, 7)
            u64(6, 1380)
            u32(7, 12800)
        })
    }

    @Test fun newTurnWaitsForItsOwnDistanceAndSilenceExpires() {
        start()
        assertEquals(LegacyGuidance(turn, 0L), state.legacyGuidance())
        nanos += 1_000_000_000L
        send(Iap2Messages.buildRaw(0x5201) { u16(13, 8) })
        assertNull(state.legacyGuidance().turn)
        send(Iap2Messages.buildRaw(0x5201) { u32(10, 500) })
        assertEquals(LegacyGuidance(turn.copy(distanceMeters = 500), 0L), state.legacyGuidance())
        nanos += 20_000_000_000L
        assertNull(state.legacyGuidance().turn)
        send(Iap2Messages.buildRaw(0x5201) { u8(1, 2) })
        assertFalse(state.legacyGuidance().arrived)
    }

    @Test fun cancellationNeverReportsArrivalAndRepeatedArrivalDoesNotExtendIt() {
        start()
        send(Iap2Messages.buildRaw(0x5201) { u8(1, 0) })
        assertEquals(LegacyGuidance(), state.legacyGuidance())
        start()
        send(Iap2Messages.buildRaw(0x5201) { u8(1, 2) })
        assertEquals(LegacyGuidance(arrived = true), state.legacyGuidance())
        nanos += 4_000_000_000
        send(Iap2Messages.buildRaw(0x5201) { u8(1, 2) })
        nanos += 1_000_000_000
        assertEquals(LegacyGuidance(), state.legacyGuidance())
    }

    @Test fun arrivalRequiresOwnershipAndStaleTotalsAreCleared() {
        val output = DimOutput(RuntimeEnvironment.getApplication())
        val target = DimInteraction.output
        val before = target.arrivals
        val stops = target.stopped
        output.arrive()
        assertEquals(before, target.arrivals)
        assertTrue(output.send(render(turn)))
        assertTrue(output.send(render(turn.copy(remainingSeconds = null, remainingMeters = null))))
        assertEquals(stops + 1, target.stopped)
        repeat(3) { output.arrive() }
        assertEquals(before + 1, target.arrivals)
        output.clear()
        assertEquals(stops + 2, target.stopped)
    }

    interface BitmapOnly { fun updateTurnByTurnArrow(bitmap: Bitmap) }
    interface ColorApi : BitmapOnly {
        fun setArrowColor(color: Int)
        fun getCurrentTheme(): String
    }

    @Test fun colorProbeReadsOnlySignaturesAndDoesNotInferColorFromBitmap() {
        assertEquals(NavigationColors(emptyList(), true), NavigationColors.inspect(BitmapOnly::class.java))
        assertEquals(NavigationColors(listOf("setArrowColor"), true), NavigationColors.inspect(ColorApi::class.java))
    }
}
