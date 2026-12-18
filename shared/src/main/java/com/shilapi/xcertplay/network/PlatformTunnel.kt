package com.shilapi.xcertplay.network

import android.net.VpnService

// A failed per-app restriction must never result in an unscoped retry.
internal fun VpnService.Builder.establishUsbTunnel(packageName: String) =
    setBlocking(true).addAllowedApplication(packageName).establish()

// The standard Android application always uses its app-scoped VPN.
@Suppress("UNUSED_PARAMETER")
internal fun directUsbStack(
    ncm: com.shilapi.xcertplay.transport.NcmUsbBridge,
    mac: ByteArray,
    address: ByteArray,
    onError: (Throwable) -> Unit,
): UsbIpStack? = null
