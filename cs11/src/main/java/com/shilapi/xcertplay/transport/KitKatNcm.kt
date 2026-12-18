package com.shilapi.xcertplay.transport

import android.hardware.usb.UsbDeviceConnection
import android.os.Build
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Some iPhones expose two CDC functions. Only the CarPlay control has a notification pipe.
// Never associate the first data endpoint from another configuration with this control.
internal fun ncmPair(records: List<Descriptor>): Pair<Descriptor, Descriptor>? {
    val control = records.singleOrNull {
        it.type == 2 && it.subclass == 13 && it.alt == 0 &&
            it.endpoints.singleOrNull()?.let { ep -> ep and 128 != 0 } == true &&
            it.endpointTypes.singleOrNull() == 3
    } ?: return null
    val slave = control.unionData ?: return null
    if (slave < 0 || control.capabilities == null || control.macIndex == null) return null
    val data = records.filter { it.config == control.config && it.type == 10 && it.number == slave }
    if (data.singleOrNull { it.alt == 0 && it.endpoints.isEmpty() } == null) return null
    val active = data.singleOrNull { it.alt > 0 && it.endpointTypes == listOf(2, 2) &&
        it.endpoints.count { ep -> ep and 128 != 0 } == 1 } ?: return null
    return control to active
}

internal fun UsbConfiguration.platformNcm(): NcmFunctionDiscovery.NcmFunction? {
    if (Build.VERSION.SDK_INT >= 21) return NcmFunctionDiscovery.findCdcNcm(this)
    val (master, slave) = ncmPair(records) ?: return null
    fun resolve(d: Descriptor) = (0 until interfaceCount).map(::getInterface).singleOrNull {
        it.id == d.number && it.interfaceClass == d.type && alternateId(it) == d.alt &&
            (0 until it.endpointCount).map { i -> it.getEndpoint(i).address } == d.endpoints
    }
    val control = resolve(master) ?: return null
    val data = resolve(slave) ?: return null
    val pipes = NcmFunctionDiscovery.bulkEndpoints(data) ?: return null
    return NcmFunctionDiscovery.NcmFunction(control, data, control.getEndpoint(0), pipes.first,
        pipes.second, master.alt, slave.alt, master.macIndex, master.capabilities)
}

internal fun negotiateNcm(capabilities: Int, active: Int, select: (Int) -> Boolean,
    transfer: (request: Int, value: Int, data: ByteArray?) -> Int): NtbLayout {
    fun selectOrFail(alt: Int) {
        if (!select(alt)) throw IphoneUsbException.DeviceUnavailable("NCM alternate $alt unavailable")
    }
    fun command(request: Int, value: Int = 0, data: ByteArray? = null) {
        if (transfer(request, value, data) != (data?.size ?: 0))
            throw IphoneUsbException.Protocol("NCM control 0x${request.toString(16)} failed")
    }
    selectOrFail(0)
    val params = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
    command(0x80, data = params.array())
    fun word(at: Int) = params.getShort(at).toInt() and 65535
    fun limit(at: Int) = minOf(16384L, params.getInt(at).toLong() and 0xffffffffL).toInt()
    val formats = word(2)
    val layout = NtbLayout(limit(4), limit(16), word(20), word(22), word(24))
    fun powerOfTwo(n: Int) = n in 1..16384 && (n and (n - 1)) == 0
    if (word(0) != 28 || formats and 1 == 0 || layout.input < 2048 || layout.output < 2048 ||
        !powerOfTwo(layout.divisor) || !powerOfTwo(layout.alignment) || layout.remainder >= layout.divisor)
        throw IphoneUsbException.Protocol("Unsupported NCM transfer parameters")
    if (runCatching { Ntb16Codec.build(ByteArray(1514), 0, layout, 512) }.isFailure)
        throw IphoneUsbException.Protocol("NCM alignment leaves no room for an Ethernet frame")
    if (formats and 2 != 0) command(0x84) // select NTB16
    if (capabilities and 16 != 0) command(0x8a) // disable optional CRC
    command(0x86, data = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(layout.input).array())
    selectOrFail(active)
    if (capabilities and 1 != 0) command(0x43, 14)
    return layout
}

internal fun UsbDeviceConnection.prepareNcm(function: NcmFunctionDiscovery.NcmFunction,
    diagnostic: (String) -> Unit): NtbLayout? {
    val flags = function.capabilities ?: return null
    return negotiateNcm(flags, function.dataAlternate, { alt ->
        KitKatUsb.select(fileDescriptor, function.data.id, alt) == 0
    }) { request, value, bytes ->
        controlTransfer(if (request == 0x80) 0xa1 else 0x21, request, value,
            function.control.id, bytes, bytes?.size ?: 0, 1000)
    }.also { diagnostic("NCM ready control=${function.control.id} data=${function.data.id} input=${it.input} output=${it.output}") }
}

internal fun usbLinkLocal(mac: ByteArray): ByteArray {
    require(mac.size == 6 && mac[0].toInt() and 1 == 0 && mac.any { it.toInt() != 0 })
    return byteArrayOf(-2, -128, 0, 0, 0, 0, 0, 0, (mac[0].toInt() xor 2).toByte(),
        mac[1], mac[2], -1, -2, mac[3], mac[4], mac[5])
}

internal fun wiredAddress(configured: String, mac: ByteArray): String =
    if (Build.VERSION.SDK_INT < 21) requireNotNull(InetAddress.getByAddress(usbLinkLocal(mac)).hostAddress)
    else configured
