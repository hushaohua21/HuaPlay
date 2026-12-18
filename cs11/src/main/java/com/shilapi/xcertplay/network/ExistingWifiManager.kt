package com.shilapi.xcertplay.network

import android.content.Context
import android.net.wifi.WifiManager
import com.shilapi.xcertplay.transport.Iap2WirelessSecurity
import java.io.IOException
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** KitKat has no NetworkCallback. Follow only the station interface owning WifiInfo's address. */
internal class ExistingWifiManager(
    context: Context,
    private val ssid: String,
    private val passphrase: String,
    private val onDiagnostic: (String) -> Unit,
    private val onNetworkChanged: () -> Unit,
    private val preferredInterface: String?,
) : WirelessHotspotManager {
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val monitor = Executors.newSingleThreadScheduledExecutor()
    private var initial: WirelessHotspotInfo? = null

    @Suppress("DEPRECATION")
    private fun snapshot(): WirelessHotspotInfo {
        val info = wifi.connectionInfo ?: throw IOException("请先连接 Wi-Fi")
        val address = stationAddress(info.ipAddress)
        val name = info.ssid?.removeSurrounding("\"")
        if (name.isNullOrBlank() || name == WifiManager.UNKNOWN_SSID) throw IOException("暂时无法读取 Wi-Fi 名称")
        if (name != ssid) throw StationChanged()
        val iface = NetworkInterface.getByInetAddress(address) ?: throw IOException("找不到 Wi-Fi 网络接口")
        check(preferredInterface == null || preferredInterface == iface.name)
        val addresses = existingWifiHostAddresses(Collections.list(iface.inetAddresses), iface.index)
        check(address in addresses)
        val bssid = info.bssid?.takeIf { it.matches(Regex("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")) }
            ?.split(':')?.map { it.toInt(16).toByte() }?.toByteArray()
        return WirelessHotspotInfo(ssid, passphrase, Iap2WirelessSecurity.WPA_WPA2, 0, null,
            null, iface.name, address, "Auto", WirelessHotspotBackend.EXISTING_WIFI, addresses, bssid)
    }

    override fun start(timeoutMillis: Long): WirelessHotspotInfo {
        require(passphrase.length in 8..63)
        val state = snapshot()
        initial = state
        onDiagnostic("KitKat Wi-Fi iface=${state.interfaceName}")
        val watch = StationWatch()
        monitor.scheduleWithFixedDelay({
            if (watch.shouldRestart(::validateReady) && !monitor.isShutdown) {
                monitor.shutdown()
                onNetworkChanged()
            }
        }, 3, 3, TimeUnit.SECONDS)
        return state
    }

    override fun validateReady() {
        val current = snapshot()
        if (current.interfaceName != initial?.interfaceName || current.hostAddress != initial?.hostAddress) {
            throw StationChanged()
        }
        check(current.hostAddresses == initial?.hostAddresses)
    }

    override fun close() { monitor.shutdownNow() }
}

internal class StationChanged : IOException("车机连接的 Wi-Fi 已改变")

/** Only the periodic monitor tolerates missing station data. Startup checks remain strict. */
internal class StationWatch {
    private var failures = 0

    fun shouldRestart(validate: () -> Unit): Boolean = try {
        validate()
        failures = 0
        false
    } catch (_: StationChanged) {
        true
    } catch (_: Exception) {
        // Three consecutive polls, about 6–9 seconds after losing the link.
        ++failures >= 3
    }
}

internal fun stationAddress(ip: Int): InetAddress {
    if (ip == 0) throw IOException("Wi-Fi 尚未获得 IPv4 地址")
    return InetAddress.getByAddress(ByteArray(4) { (ip ushr (8 * it)).toByte() })
}
