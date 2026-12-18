package com.shilapi.xcertplay.network

import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.shilapi.xcertplay.transport.KitKatUsb
import java.io.IOException

/** Only the API 19 app offers this device-wide link-local route after explicit confirmation. */
internal fun VpnService.Builder.establishUsbTunnel(packageName: String): ParcelFileDescriptor? {
    if (Build.VERSION.SDK_INT >= 21) return setBlocking(true).addAllowedApplication(packageName).establish()
    val tun = establish() ?: return null
    try {
        if (!KitKatUsb.blocking(tun.fd)) throw IOException("无法设置 USB 隧道阻塞模式")
        return tun
    } catch (error: Throwable) {
        tun.close()
        throw error
    }
}
