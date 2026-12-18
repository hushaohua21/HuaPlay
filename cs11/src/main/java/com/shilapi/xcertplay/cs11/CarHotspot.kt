@file:Suppress("DEPRECATION")
package com.shilapi.xcertplay.cs11

import android.content.Context
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import java.io.Closeable

internal const val AUTO_HOTSPOT = 3

/** Only used after the driver chooses the CS11 hotspot option. Never replace the car's profile. */
internal class CarHotspot(private val backend: Radio, private val pause: () -> Unit = { Thread.sleep(250) }) : Closeable {
    interface Radio {
        fun credentials(): Credentials?
        fun state(): Int
        fun setEnabled(enabled: Boolean): Boolean
    }

    // Do not expose the password through a generated toString().
    class Credentials(val name: String, val key: String) {
        init {
            require(name.isNotBlank() && name.toByteArray().size <= 32 && name.none { it.isISOControl() })
            require(key.length in 8..63 && key.all { it.code in 32..126 } && key.any { it != '*' })
        }
    }

    private var owned: Credentials? = null

    fun prepare(expectedName: String? = null, cancelled: () -> Boolean): Credentials {
        // A previous attempt may still be shutting down. Do not toggle it mid-transition.
        var state = backend.state()
        var waits = 0
        while (state == DISABLING && waits < 12) {
            check(!cancelled())
            pause()
            waits++
            state = backend.state()
        }
        val profile = requireNotNull(backend.credentials())
        check(expectedName == null || expectedName == profile.name)
        check(!cancelled())
        when (state) {
            ENABLED -> return profile
            ENABLING -> Unit
            DISABLED -> {
                check(backend.setEnabled(true))
                owned = profile
            }
            else -> error("Hotspot busy or unavailable")
        }
        repeat(40) {
            if (cancelled()) error("Cancelled")
            when (backend.state()) {
                ENABLED -> return requireNotNull(backend.credentials()).also {
                    check(it.name == profile.name && it.key == profile.key)
                }
                FAILED -> error("Hotspot failed")
            }
            pause()
        }
        error("Hotspot timeout")
    }

    override fun close() {
        val profile = owned ?: return
        owned = null
        runCatching {
            val current = backend.credentials()
            if (current?.name == profile.name && current.key == profile.key &&
                backend.state() in ENABLING..ENABLED) backend.setEnabled(false)
        }
    }

    companion object {
        const val DISABLING = 10
        const val DISABLED = 11
        const val ENABLING = 12
        const val ENABLED = 13
        const val FAILED = 14

        fun create(app: Context): CarHotspot {
            check(Build.VERSION.SDK_INT == 19 && Build.MODEL.equals("CS11", true))
            val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val api = WifiManager::class.java
            return CarHotspot(object : Radio {
                override fun credentials(): Credentials? {
                    val config = api.getMethod("getWifiApConfiguration").invoke(wifi) as? WifiConfiguration
                        ?: return null
                    val name = config.SSID?.removeSurrounding("\"") ?: return null
                    val key = config.preSharedKey?.removeSurrounding("\"") ?: return null
                    if (config.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.NONE)) return null
                    return Credentials(name, key)
                }

                override fun state() = api.getMethod("getWifiApState").invoke(wifi) as Int

                override fun setEnabled(enabled: Boolean): Boolean {
                    // Never disconnect the driver's current Wi-Fi connection.
                    if (enabled && wifi.isWifiEnabled) return false
                    return api.getMethod("setWifiApEnabled", WifiConfiguration::class.java, java.lang.Boolean.TYPE)
                        .invoke(wifi, null, enabled) == true
                }
            })
        }
    }
}
