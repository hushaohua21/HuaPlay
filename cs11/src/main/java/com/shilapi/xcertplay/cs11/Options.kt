package com.shilapi.xcertplay.cs11

import android.content.Context
import com.shilapi.xcertplay.CarPlayPicture
import org.json.JSONObject

internal const val SQUARE_CORNERS = -2

internal enum class Option(
    val group: Int,
    val title: Int,
    val initial: String,
    val range: IntRange? = null,
    val steps: List<Int>? = null,
    val unit: String = "",
    val items: Int = 0,
) {
    START(R.string.settings_connection, R.string.settings_start, "0"),
    RECONNECT(R.string.settings_connection, R.string.settings_retry_link, "0"),
    DEFAULT(R.string.settings_connection, R.string.settings_default, "0", range = 0..2, items = R.string.settings_default_items),
    ASK(R.string.settings_connection, R.string.settings_ask, "0"),
    BLUETOOTH(R.string.settings_connection, R.string.settings_bluetooth, "0"),
    LINK(R.string.settings_connection, R.string.settings_link, "0", range = 0..3, items = R.string.settings_link_items),
    CHANNEL(R.string.settings_connection, R.string.settings_channel, "0",
        steps = listOf(0) + com.shilapi.xcertplay.network.WifiP2pChannels.channels),
    CURRENT(R.string.settings_connection, R.string.settings_current, "2400", steps = listOf(500, 1000, 1500, 2400), unit = "mA"),
    MFI(R.string.settings_connection, R.string.settings_mfi, "0", range = 0..1, items = R.string.settings_mfi_items),
    THEME(R.string.settings_display, R.string.settings_theme, "1", range = 0..2, items = R.string.settings_theme_items),
    NIGHT(R.string.settings_display, R.string.settings_night, "0", range = 0..4, items = R.string.settings_night_items),
    BEGIN(R.string.settings_display, R.string.settings_begin, "1080", range = 0..1439, unit = "time"),
    END(R.string.settings_display, R.string.settings_end, "360", range = 0..1439, unit = "time"),
    LUX(R.string.settings_display, R.string.settings_lux, "30", range = 1..200000, unit = "lx"),
    DELAY(R.string.settings_display, R.string.settings_delay, "2", range = 0..60, unit = "s"),
    SHAPE(R.string.settings_display, R.string.settings_shape, "0", range = 0..2, items = R.string.settings_shapes),
    CORNERS(R.string.settings_display, R.string.settings_corners, "0",
        steps = com.shilapi.xcertplay.CarPlayBlackCornerOverlay.RADII_DP + SQUARE_CORNERS, unit = "dp"),
    SCALE(R.string.settings_display, R.string.settings_scale, "100", range = 30..160, unit = "%"),
    FPS(R.string.settings_display, R.string.settings_fps, "0", steps = listOf(0, 30, 35, 40, 45, 50, 55, 60), unit = "fps"),
    LENGTH(R.string.settings_display, R.string.settings_length, "0", range = 0..400, unit = "mm"),
    BASIS(R.string.settings_display, R.string.settings_basis, "0", range = 0..1, items = R.string.settings_basis_items),
    DOCK(R.string.settings_display, R.string.settings_dock, "0", range = 0..2, items = R.string.settings_dock_items),
    TOP(R.string.settings_display, R.string.settings_top, "0", range = 0..20, unit = "%"),
    BOTTOM(R.string.settings_display, R.string.settings_bottom, "0", range = 0..20, unit = "%"),
    LEFT(R.string.settings_display, R.string.settings_left, "0", range = 0..20, unit = "%"),
    RIGHT(R.string.settings_display, R.string.settings_right, "0", range = 0..20, unit = "%"),
    OUTSIDE(R.string.settings_display, R.string.settings_outside, "1"),
    STATUS(R.string.settings_display, R.string.settings_status, "1"),
    BARS(R.string.settings_display, R.string.settings_bars, "0"),
    BRIGHTNESS(R.string.settings_picture, R.string.settings_brightness, "0", range = -50..50),
    CONTRAST(R.string.settings_picture, R.string.settings_contrast, "100", range = 0..200),
    SATURATION(R.string.settings_picture, R.string.settings_saturation, "100", range = 0..200),
    WARMTH(R.string.settings_picture, R.string.settings_warmth, "0", range = -100..100),
    MEDIA(R.string.settings_audio, R.string.settings_media, "3", range = 0..20),
    NAV(R.string.settings_audio, R.string.settings_nav, "3", range = 0..20),
    NAV_DB(R.string.settings_audio, R.string.settings_nav_db, "0", range = -20..0, unit = "dB"),
    CALL_DB(R.string.settings_audio, R.string.settings_call_db, "0", range = -20..0, unit = "dB"),
    USB_BUFFER(R.string.settings_audio, R.string.settings_usb_buffer, "100", steps = listOf(50, 100, 150, 200, 300, 500), unit = "ms"),
    WIFI_BUFFER(R.string.settings_audio, R.string.settings_wifi_buffer, "100", steps = listOf(50, 100, 150, 200, 300, 500), unit = "ms"),
    MIC(R.string.settings_audio, R.string.settings_mic, "1"),
    ECHO(R.string.settings_audio, R.string.settings_echo, "1"),
    LABEL(R.string.settings_vehicle, R.string.settings_label, "HuaPlay"),
    MAKER(R.string.settings_vehicle, R.string.settings_maker, "HuaPlay"),
    MODEL(R.string.settings_vehicle, R.string.settings_model, "CS11"),
    RHD(R.string.settings_vehicle, R.string.settings_rhd, "0"),
    SWIPE(R.string.settings_vehicle, R.string.settings_swipe, "3", steps = listOf(0, 2, 3, 4)),
    SIRI_DOUBLE(R.string.settings_vehicle, R.string.settings_siri_double, "0",
        steps = listOf(0, 300, 400, 500, 600, 800, 1000), unit = "ms"),
    SIRI_HOLD(R.string.settings_vehicle, R.string.settings_siri_hold, "500", steps = listOf(300, 500, 700, 1000, 1500), unit = "ms"),
    REMOTE(R.string.settings_vehicle, R.string.settings_remote, "0"),
    GPS(R.string.settings_navigation, R.string.settings_gps, "0"),
    GRACE(R.string.settings_advanced, R.string.settings_grace, "0", steps = listOf(0, 15, 30, 60, 120, 300, BackgroundLease.UNTIL_DISCONNECT), unit = "s"),
    SEEK(R.string.settings_advanced, R.string.settings_seek, "0"),
    BUFFERED(R.string.settings_advanced, R.string.settings_buffered, "0"),
    DIRECT(R.string.settings_advanced, R.string.settings_direct, "0"),
    HEVC(R.string.settings_advanced, R.string.settings_hevc, "0"),
    FOCUS(R.string.settings_advanced, R.string.settings_focus, "1"),
    PROMPT(R.string.settings_advanced, R.string.settings_prompt, "1"),
    CLEAR_NAV(R.string.settings_advanced, R.string.settings_clear_nav, "0"),
    CALL_RATE(R.string.settings_advanced, R.string.settings_call_rate, "0"),
    APPEARANCE(R.string.settings_advanced, R.string.settings_appearance, "1"),
    COUNTER(R.string.settings_tools, R.string.settings_counter, "0");

    val text get() = initial.toIntOrNull() == null
    val toggle get() = !text && range == null && steps == null
    val portable get() = group !in listOf(R.string.settings_connection, R.string.settings_advanced,
        R.string.settings_navigation) && !text && this != MIC

    fun valid(value: String): Boolean {
        if (text) return value.isNotBlank() && value.toByteArray().size <= 48 && value.none { it.isISOControl() }
        val n = value.toIntOrNull() ?: return false
        if (this == LENGTH && n != 0 && (n < 100 || n % 5 != 0)) return false
        return value == n.toString() && (range?.contains(n) ?: steps?.contains(n) ?: (n in 0..1))
    }
}

internal class Options(private val context: Context) {
    private val prefs = context.getSharedPreferences("cs11_options", Context.MODE_PRIVATE)
    private val picture get() = CarPlayPicture.preferences(context)

    operator fun get(o: Option): String = if (o.group == R.string.settings_picture)
        CarPlayPicture.value(picture, o.name.lowercase()).toString()
    else prefs.getString(o.name, null)?.takeIf(o::valid) ?: o.initial

    fun number(o: Option) = get(o).toInt()
    fun enabled(o: Option) = number(o) == 1
    fun save(o: Option, value: String) {
        require(o.valid(value))
        if (o.group == R.string.settings_picture) {
            picture.edit().putInt(o.name.lowercase(), value.toInt()).apply()
        } else prefs.edit().putString(o.name, value).apply()
    }

    fun export(): String = JSONObject().apply {
        put("format", "huaplay-cs11-1")
        for (key in Option.entries.filter { it.portable }) put(key.name, get(key))
    }.toString(2)

    // Validate the complete document before applying anything. Never accept permissions or secrets.
    fun restore(json: String) {
        val doc = JSONObject(json)
        require(doc.getString("format") == "huaplay-cs11-1")
        val values = Option.entries.filter { it.portable && doc.has(it.name) }.associateWith {
            val value = doc.get(it.name)
            require(value is String && it.valid(value))
            value
        }
        require(values.isNotEmpty())
        values.forEach { (key, value) -> save(key, value) }
    }
}
