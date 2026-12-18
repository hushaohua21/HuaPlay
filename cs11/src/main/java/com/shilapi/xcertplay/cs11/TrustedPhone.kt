package com.shilapi.xcertplay.cs11

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/** Persist one successful wireless pairing. Never reuse its password with a different phone or link. */
internal class TrustedPhone(context: Context) {
    private val prefs = context.getSharedPreferences("cs11_last_phone", Context.MODE_PRIVATE)
    val address get() = prefs.getString("phone", null)
    val network get() = prefs.getString("network", null)
    fun used(link: Int) = prefs.getInt("link", -1) == link
    val lastUsb get() = prefs.getBoolean("usb", false)

    fun connected(phone: String?, name: String, link: Int, password: String?) {
        val edit = prefs.edit().putBoolean("usb", phone == null)
        if (phone != null) edit.putString("phone", phone).putString("network", name)
            .putInt("link", link).putString("password", password)
        edit.apply()
    }

    fun password(phone: String, name: String, link: Int): String? =
        if (phone == address && name == network && prefs.getInt("link", -1) == link)
            prefs.getString("password", null) else null

    fun forget() = prefs.edit().clear().apply()
}

class Cs11BluetoothReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        if (android.os.Build.VERSION.SDK_INT >= 21 || intent.action != BluetoothDevice.ACTION_ACL_CONNECTED ||
            Cs11Activity.busy || !Options(context).enabled(Option.BLUETOOTH)) return
        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
        if (device.address != TrustedPhone(context).address) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunch in 0L until 15_000L) return
        runCatching {
            context.startActivity(Intent(context, Cs11Activity::class.java)
                .putExtra(EXTRA_WAKE, token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }.onSuccess { lastLaunch = now }
    }

    internal companion object {
        // Only the receiver can request Bluetooth auto-connect through the exported launcher.
        private const val EXTRA_WAKE = "cs11.phoneWake"
        private val token = java.util.UUID.randomUUID().toString()
        private var lastLaunch = -15_000L
        fun matches(intent: Intent) = intent.getStringExtra(EXTRA_WAKE) == token
    }
}
