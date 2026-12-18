package com.shilapi.xcertplay.transport

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager

// KitKat supplies its own descriptor adapter. Keep the framework types on API 24+.
typealias UsbConfiguration = android.hardware.usb.UsbConfiguration

@Suppress("UNUSED_PARAMETER")
internal fun UsbDevice.configurations(manager: UsbManager?, connection: UsbDeviceConnection? = null) =
    (0 until configurationCount).map(::getConfiguration)

internal fun UsbConfiguration.alternateId(intf: UsbInterface) = intf.alternateSetting
internal fun UsbDeviceConnection.selectUsbConfiguration(config: UsbConfiguration) = setConfiguration(config)
internal fun UsbDeviceConnection.selectUsbInterface(function: NcmFunctionDiscovery.NcmFunction) = setInterface(function.data)

internal fun lockdownSslContext(): javax.net.ssl.SSLContext = javax.net.ssl.SSLContext.getInstance("TLS")

internal fun UsbConfiguration.platformNcm() = NcmFunctionDiscovery.findCdcNcm(this)

@Suppress("UNUSED_PARAMETER")
internal fun UsbDeviceConnection.prepareNcm(function: NcmFunctionDiscovery.NcmFunction,
    diagnostic: (String) -> Unit): NtbLayout? = null

@Suppress("UNUSED_PARAMETER")
internal fun wiredAddress(configured: String, mac: ByteArray) = configured
