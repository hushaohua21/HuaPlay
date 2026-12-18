package com.shilapi.xcertplay.cs11

import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig

internal enum class DisplayMode(val width: Int, val height: Int, val fps: Int) {
    STANDARD(800, 480, 30),
    WIDE(1024, 600, 30),
    HD(1280, 720, 30),
    HD_PLUS(1600, 900, 30),
    FULL_HD(1920, 1080, 30),
    SMOOTH(800, 480, 60),
    HD_SMOOTH(1280, 720, 60);

    val label get() = "$width×$height · $fps 帧"
    fun display() = AirPlayDisplayConfig(width, height, fps = fps)

    companion object {
        val DEFAULT = HD
    }
}
