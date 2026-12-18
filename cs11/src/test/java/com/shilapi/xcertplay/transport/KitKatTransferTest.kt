package com.shilapi.xcertplay.transport

import com.shilapi.xcertplay.network.MdnsBindFailure
import com.shilapi.xcertplay.network.bindKitKatMdns
import java.io.IOException
import java.net.BindException
import org.junit.Assert.*
import org.junit.Test

class KitKatTransferTest {
    @Test fun shortWritesContinueAtTheFirstUnsentByte() {
        val offsets = mutableListOf<Int>()
        var time = 0L
        writeKitKatUsbMux(20000, 100, { time }) { offset, length, left ->
            assertEquals(100 - offsets.size * 20, left)
            offsets += offset
            time += 20_000_000
            assertTrue(length in 1..16384)
            if (offset == 0) 100 else length
        }
        assertEquals(listOf(0, 100, 16484), offsets)
    }

    @Test fun timeoutsAndUnconfirmedWritesNeverReplayPayload() {
        var time = 0L
        var calls = 0
        assertThrows(IphoneUsbException.TimedOut::class.java) {
            writeKitKatUsbMux(16, 1, { time }) { _, _, _ -> calls++; time += 1_000_000; 8 }
        }
        assertEquals(1, calls)
        for (invalid in listOf(-1, 0, 17)) {
            assertThrows(IphoneUsbException.DeviceUnavailable::class.java) {
                writeKitKatUsbMux(16, 10, { 0 }) { _, _, _ -> invalid }
            }
        }
    }

    @Test fun transientPrimaryBindRetriesButSecondaryConflictKeepsTheFirstRegistry() {
        var calls = 0
        var pauses = 0
        val result = bindKitKatMdns(false, { pauses++ }) {
            if (++calls == 1) throw IOException("wrapper", BindException())
            "active"
        }
        assertEquals("active", result)
        assertEquals(2, calls)
        assertEquals(1, pauses)
        assertNull(bindKitKatMdns<String>(true, { fail() }) { throw BindException() })
    }

    @Test fun persistentConflictAndOtherErrorsRemainDistinct() {
        var calls = 0
        assertThrows(MdnsBindFailure::class.java) {
            bindKitKatMdns<String>(false, {}) { calls++; throw IOException("EADDRINUSE") }
        }
        assertEquals(2, calls)
        val failure = IOException("no network")
        assertSame(failure, assertThrows(IOException::class.java) {
            bindKitKatMdns<String>(true, { fail() }) { throw failure }
        })
    }
}
