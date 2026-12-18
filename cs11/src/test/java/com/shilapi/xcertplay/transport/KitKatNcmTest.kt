package com.shilapi.xcertplay.transport

import com.shilapi.xcertplay.network.UsbDiscovery
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class KitKatNcmTest {
    @Test fun kitkatSelectsOnlyTls12AndNeverFallsBackToTls10() {
        val offered = arrayOf("TLSv1", "TLSv1.2", "TLSv1.3")
        assertEquals(listOf("TLSv1.2"), LockdownTlsEngineFactory.protocols(19, offered).toList())
        assertTrue(LockdownTlsEngineFactory.protocols(19, arrayOf("TLSv1")).isEmpty())
        assertEquals(listOf("TLSv1.3", "TLSv1.2"), LockdownTlsEngineFactory.protocols(28, offered).toList())
    }

    private fun descriptors(union: Int = 3) = buildList {
        fun intf(id: Int, alt: Int, count: Int, type: Int, sub: Int = 0) {
            addAll(listOf(9, 4, id, alt, count, type, sub, 0, 0))
        }
        fun pipe(id: Int, type: Int) { addAll(listOf(7, 5, id, type, 0, 2, 0)) }
        addAll(listOf(9, 2, 0, 0, 4, 6, 0, 128, 0))
        for (id in listOf(5, 3)) {
            intf(id, 0, if (id == 3) 1 else 0, 2, 13)
            addAll(listOf(5, 36, 6, if (id == 3) union else id, id + 1))
            addAll(listOf(13, 36, 15, 9, 0, 0, 0, 0, 0, 6, 0, 0, 0))
            addAll(listOf(6, 36, 26, 0, 1, 17))
            if (id == 3) pipe(135, 3)
            intf(id + 1, 0, 0, 10)
            intf(id + 1, 1, 2, 10)
            pipe(id + 3, 2)
            pipe(133 + id, 2)
        }
        set(2, size)
    }.map { it.toByte() }.toByteArray()

    @Test fun reversedFunctionsStillUseTheNotifyingUnionAndItsOwnMac() {
        val records = parseInterfaces(descriptors())
        val (control, data) = requireNotNull(ncmPair(records))
        assertEquals(3, control.number)
        assertEquals(9, control.macIndex)
        assertEquals(17, control.capabilities)
        assertEquals(4, data.number)
        assertEquals(listOf(6, 136), data.endpoints)
        assertNull(ncmPair(parseInterfaces(descriptors(5))))
        assertNull(ncmPair(records + control))
        assertNull(ncmPair(records - data))
        assertNull(ncmPair(records.filterNot { it.number == 4 && it.alt == 0 }))
    }

    private fun params() = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
        .putShort(0, 28).putShort(2, 3).putInt(4, 65536).putInt(16, 16384)
        .putShort(20, 4).putShort(22, 0).putShort(24, 8)

    @Test fun negotiateWhileIdleThenActivateAndFilter() {
        val calls = mutableListOf<Int>()
        val layout = negotiateNcm(17, 1, { calls += it; true }) { request, value, bytes ->
            calls += request
            if (request == 128) params().array().copyInto(requireNotNull(bytes))
            if (request == 134) assertArrayEquals(byteArrayOf(0, 64, 0, 0), bytes)
            if (request == 67) assertEquals(14, value)
            bytes?.size ?: 0
        }
        assertEquals(listOf(0, 128, 132, 138, 134, 1, 67), calls)
        assertEquals(16384, layout.input)
        val frame = ByteArray(1514) { it.toByte() }
        val block = Ntb16Codec.build(frame, 5, layout, 512)
        val buf = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        val ndp = buf.getShort(10).toInt()
        assertEquals(0, ndp % 8)
        assertEquals(0, (buf.getShort(ndp + 8) + 14) % 4)
        assertArrayEquals(frame, Ntb16Codec.parse(block).single())
        assertThrows(IllegalArgumentException::class.java) { Ntb16Codec.build(ByteArray(16384), 0, layout, 512) }
    }

    @Test fun neverActivateAfterShortOrInvalidControlReply() {
        for (fault in listOf("short", "alignment", "oversize", "format", "input")) {
            val settings = mutableListOf<Int>()
            assertThrows(IphoneUsbException.Protocol::class.java) {
                negotiateNcm(0, 1, { settings += it; true }) { request, _, bytes ->
                    if (request == 128) {
                        val response = params()
                        if (fault == "oversize") response.putShort(24, 16384)
                        if (fault == "alignment") response.putShort(24, 3)
                        if (fault == "format") response.putShort(2, 2)
                        response.array().copyInto(requireNotNull(bytes))
                        if (fault == "short") 27 else 28
                    } else if (request == 134) -1 else 0
                }
            }
            assertEquals(listOf(0), settings)
        }
    }

    private fun ip(value: String) = InetAddress.getByName(value).address
    private val host = usbLinkLocal(byteArrayOf(2, 3, 4, 5, 6, 7))
    private val phone = ip("fe80::10")
    private val group = ip("ff02::fb")
    private val query = byteArrayOf(0,0,0,0,0,1,0,0,0,0,0,0) +
        "\u0008_airplay\u0004_tcp\u0005local".toByteArray() + byteArrayOf(0,0,12,0,1)
    private val dns = UsbDiscovery(host, "HuaPlay", 7123, mapOf("pk" to "a".repeat(64)))

    @Test fun addressAndDnsResponsesMatchTheListener() {
        assertArrayEquals(ip("fe80::3:4ff:fe05:607"), host)
        val packet = UsbDiscovery.packet(phone, group, query)
        val answer = requireNotNull(dns.answer(packet, 0))
        assertArrayEquals(group, answer.copyOfRange(24, 40))
        assertArrayEquals(host, answer.takeLast(16).toByteArray())
        assertTrue(String(answer, Charsets.ISO_8859_1).contains("pk=" + "a".repeat(64)))
        assertTrue(answer.toList().windowed(2).contains(listOf(0x1b.toByte(), 0xd3.toByte())))
        assertNull(dns.answer(packet, 50))
        val qu = query.copyOf().apply { this[lastIndex - 1] = -128 }
        val reply = requireNotNull(dns.answer(UsbDiscovery.packet(phone, group, qu), 200))
        assertArrayEquals(phone, reply.copyOfRange(24, 40))
    }

    @Test fun dnsRejectsResponsesLoopsBadChecksumAndUnrelatedTraffic() {
        assertNull(dns.answer(dns.announcement, 0))
        assertNull(dns.answer(UsbDiscovery.packet(phone, group, query).apply { this[lastIndex] = 4 }, 200))
        for (input in listOf(query.copyOf(16), query.copyOf().apply { this[13] = 65 },
            query.copyOf().apply { this[12] = -64; this[13] = 12 })) {
            assertNull(dns.answer(UsbDiscovery.packet(phone, group, input), 400))
        }
        assertNull(dns.answer(UsbDiscovery.packet(ip("2001:db8::1"), group, query), 600))
    }
}
