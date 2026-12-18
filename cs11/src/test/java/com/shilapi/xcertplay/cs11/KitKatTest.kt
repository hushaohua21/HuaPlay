package com.shilapi.xcertplay.cs11

import com.shilapi.xcertplay.network.stationAddress
import com.shilapi.xcertplay.network.StationChanged
import com.shilapi.xcertplay.network.StationWatch
import com.shilapi.xcertplay.transport.parseInterfaces
import org.junit.Assert.*
import org.junit.Test

class KitKatTest {
    @Test fun sixHoursOfWifiPollsIgnoreIsolatedReadFailuresButDetectSustainedLoss() {
        val watch = StationWatch()
        repeat(6 * 3600 / 3) { poll ->
            assertFalse(watch.shouldRestart {
                if (poll % 1200 < 2) stationAddress(0)
            })
        }
        assertFalse(watch.shouldRestart { stationAddress(0) })
        assertFalse(watch.shouldRestart { error("address unavailable") })
        assertTrue(watch.shouldRestart { stationAddress(0) })
    }

    @Test fun confirmedWifiSwitchRestartsImmediately() {
        assertTrue(StationWatch().shouldRestart { throw StationChanged() })
    }

    @Test fun wifiInfoStoresIpv4LittleEndian() {
        assertEquals("192.168.1.42", stationAddress(0x2a01a8c0).hostAddress)
        assertThrows(java.io.IOException::class.java) { stationAddress(0) }
    }

    @Test fun usbRetainsConfigurationsAndDataAlternate() {
        val raw = byteArrayOf(
            9, 2, 18, 0, 1, 2, 0, 0, 0,
            9, 4, 1, 0, 0, -1, -2, 2, 0,
            9, 2, 41, 0, 1, 6, 0, 0, 0,
            9, 4, 4, 0, 0, 10, 0, 0, 0,
            9, 4, 4, 1, 2, 10, 0, 0, 0,
            7, 5, -123, 2, 0, 2, 0, 7, 5, 4, 2, 0, 2, 0,
        )
        val interfaces = parseInterfaces(raw)
        assertEquals(listOf(2, 6, 6), interfaces.map { it.config })
        assertEquals(listOf(0, 0, 1), interfaces.map { it.alt })
        assertEquals(listOf(133, 4), interfaces.last().endpoints)
        assertThrows(IllegalArgumentException::class.java) { parseInterfaces(raw.dropLast(1).toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { parseInterfaces(byteArrayOf(0, 4)) }
    }

    @Test fun pcmIsBigEndianAfterTheRtpHeader() {
        assertArrayEquals(byteArrayOf(2, 1, 4, 3), pcm16le(ByteArray(12) + byteArrayOf(1, 2, 3, 4)))
    }
}
