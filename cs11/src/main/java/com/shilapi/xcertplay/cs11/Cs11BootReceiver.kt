package com.shilapi.xcertplay.cs11

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

internal const val OUTPUT_PREFS = "cs11_output"

class Cs11BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED || !enabled(context)) return

        // The driver may already have opened HuaPlay while Android was starting.
        val launch = Intent(context, Cs11Activity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try {
            context.startActivity(launch)
        } catch (error: RuntimeException) {
            Log.w("Cs11BootReceiver", "Could not open HuaPlay after boot", error)
        }
    }

    internal companion object {
        private const val OPEN_AFTER_BOOT = "open_after_boot"

        fun enabled(context: Context) = context.getSharedPreferences(OUTPUT_PREFS, Context.MODE_PRIVATE)
            .getBoolean(OPEN_AFTER_BOOT, false)

        fun setEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(OUTPUT_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(OPEN_AFTER_BOOT, enabled).apply()
        }
    }
}
