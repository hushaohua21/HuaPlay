package com.shilapi.xcertplay.transport

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager

internal object KitKatUsb {
    init { System.loadLibrary("cs11usb") }
    external fun configure(fd: Int, configuration: Int): Int
    external fun select(fd: Int, number: Int, alternate: Int): Int
    external fun blocking(fd: Int): Boolean
}

// Android 4.4 exposes a flat list. Recover configuration boundaries and alternate
// settings from the device, retaining the framework's actual endpoint handles.
internal data class Descriptor(
    val config: Int, val number: Int, val alt: Int, val type: Int, val subclass: Int,
    val protocol: Int, val endpoints: List<Int>,
    val endpointTypes: MutableList<Int> = mutableListOf(),
    var unionData: Int? = null, var macIndex: Int? = null, var capabilities: Int? = null,
)

internal fun parseInterfaces(raw: ByteArray): List<Descriptor> {
    fun u(offset: Int) = raw[offset].toInt() and 255
    val result = mutableListOf<Descriptor>()
    var pos = 0
    var end = 0
    var config = 0
    var count = 0
    var endpoints = mutableListOf<Int>()
    while (pos < raw.size) {
        val size = u(pos)
        require(size >= 2 && pos + size <= raw.size)
        if (pos < end) require(pos + size <= end)
        when (u(pos + 1)) {
            2 -> {
                require(size >= 9 && pos >= end && endpoints.size == count)
                end = pos + u(pos + 2) + 256 * u(pos + 3)
                require(end in pos + size..raw.size)
                config = u(pos + 5)
                require(config != 0)
            }
            4 -> {
                require(size >= 9 && pos + size <= end && endpoints.size == count)
                count = u(pos + 4)
                endpoints = mutableListOf()
                result += Descriptor(config, u(pos + 2), u(pos + 3), u(pos + 5), u(pos + 6), u(pos + 7), endpoints)
            }
            5 -> {
                require(size >= 7 && pos + size <= end && endpoints.size < count)
                endpoints += u(pos + 2)
                result.last().endpointTypes += u(pos + 3) and 3
            }
            0x24 -> {
                val intf = result.lastOrNull()
                if (size >= 3 && intf != null && intf.config == config && intf.type == 2 && intf.subclass == 13) {
                    when (u(pos + 2)) {
                        6 -> intf.unionData = if (size == 5 && intf.unionData == null &&
                            u(pos + 3) == intf.number) u(pos + 4) else -1
                        15 -> if (size >= 13) intf.macIndex = u(pos + 3)
                        26 -> if (size >= 6) intf.capabilities = u(pos + 5)
                    }
                }
            }
        }
        pos += size
    }
    require(endpoints.size == count)
    return result
}

class UsbConfiguration internal constructor(val id: Int, private val entries: List<Pair<UsbInterface, Int>>,
    internal val records: List<Descriptor>) {
    val interfaceCount get() = entries.size
    fun getInterface(index: Int) = entries[index].first
    fun alternateId(intf: UsbInterface) = entries.first { it.first === intf }.second
}

internal fun UsbDevice.configurations(manager: UsbManager?, connection: UsbDeviceConnection? = null): List<UsbConfiguration> {
    val handle = connection ?: manager?.openDevice(this) ?: return emptyList()
    val raw = try { handle.rawDescriptors } finally { if (connection == null) handle.close() }
    val descriptors = runCatching { parseInterfaces(raw ?: return emptyList()) }.getOrNull() ?: return emptyList()
    val flat = (0 until interfaceCount).map(::getInterface)
    return descriptors.groupBy { it.config }.map { (id, records) ->
        UsbConfiguration(id, records.mapNotNull { record ->
            fun matches(intf: UsbInterface) =
                intf.id == record.number && intf.interfaceClass == record.type &&
                    intf.interfaceSubclass == record.subclass && intf.interfaceProtocol == record.protocol &&
                    (0 until intf.endpointCount).map { intf.getEndpoint(it).address } == record.endpoints
            val position = descriptors.indexOfFirst { it === record }
            (flat.getOrNull(position)?.takeIf(::matches) ?: flat.firstOrNull(::matches))?.let { it to record.alt }
        }, records)
    }
}

internal fun UsbDeviceConnection.selectUsbConfiguration(config: UsbConfiguration) =
    KitKatUsb.configure(fileDescriptor, config.id) == 0

internal fun UsbDeviceConnection.selectUsbInterface(function: NcmFunctionDiscovery.NcmFunction) =
    KitKatUsb.select(fileDescriptor, function.data.id, function.dataAlternate) == 0

// The stock KitKat SSLEngine on CS11 has no TLS 1.2. Scope this provider to USB pairing.
internal fun lockdownSslContext(): javax.net.ssl.SSLContext =
    javax.net.ssl.SSLContext.getInstance("TLS", org.conscrypt.Conscrypt.newProvider())
