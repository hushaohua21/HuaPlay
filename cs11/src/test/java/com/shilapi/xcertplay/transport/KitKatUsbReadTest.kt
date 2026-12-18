package com.shilapi.xcertplay.transport

import android.app.Application
import android.hardware.usb.*
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** CS11 can keep a USBMUX read pending while the phone is waiting for a trust decision. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [19], application = Application::class,
    shadows = [KitKatUsbReadTest.Request::class, KitKatUsbReadTest.Connection::class])
class KitKatUsbReadTest {
    private companion object {
        val ready = CountDownLatch(1)
        val sent = java.io.ByteArrayOutputStream()
        var queues = 0
        var cancelled = 0
        var released = 0
        lateinit var pending: UsbRequest
        lateinit var data: ByteBuffer
    }

    @Implements(UsbRequest::class)
    class Request {
        @RealObject lateinit var request: UsbRequest
        @Implementation fun initialize(connection: UsbDeviceConnection, endpoint: UsbEndpoint) = true
        @Implementation fun queue(buffer: ByteBuffer, length: Int): Boolean {
            queues++
            pending = request
            data = buffer
            return true
        }
        @Implementation fun cancel(): Boolean { cancelled++; return false }
        @Implementation fun close() { released++ }
    }

    @Implements(UsbDeviceConnection::class)
    class Connection {
        @Implementation fun bulkTransfer(endpoint: UsbEndpoint, buffer: ByteArray, offset: Int,
            length: Int, timeout: Int): Int {
            require(endpoint.address == 4 && length <= 16384 && timeout > 0)
            val prefix = minOf(length, 501)
            sent.write(buffer, offset, prefix)
            return prefix
        }
        @Implementation fun requestWait(): UsbRequest? {
            if (!ready.await(5, TimeUnit.SECONDS)) return null
            data.put(byteArrayOf(5, 6, 7))
            return pending
        }
        @Implementation fun close() = Unit
    }

    @Test fun twoTimeoutsKeepOneRequestAndDeliverLateBytes() {
        val connection = ReflectionHelpers.callConstructor(UsbDeviceConnection::class.java,
            ClassParameter.from(UsbDevice::class.java, null))
        fun endpoint(address: Int) = ReflectionHelpers.callConstructor(UsbEndpoint::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType, address),
            ClassParameter.from(Int::class.javaPrimitiveType, 2),
            ClassParameter.from(Int::class.javaPrimitiveType, 512),
            ClassParameter.from(Int::class.javaPrimitiveType, 0))
        Iap2UsbSession(connection, endpoint(4), endpoint(0x85)).use { pipe ->
            val bytes = ByteArray(20000) { it.toByte() }
            pipe.write(bytes, 2000)
            assertArrayEquals(bytes, sent.toByteArray())
            repeat(2) { assertNull(pipe.read(10)) }
            assertEquals(1, queues)
            assertEquals(0, cancelled)
            assertEquals(0, released)
            ready.countDown()
            assertArrayEquals(byteArrayOf(5, 6, 7), pipe.read(2000))
            assertEquals(1, released)
            assertArrayEquals(byteArrayOf(5, 6, 7), pipe.read(2000))
            assertEquals(2, queues)
            assertEquals(2, released)
        }
    }
}
