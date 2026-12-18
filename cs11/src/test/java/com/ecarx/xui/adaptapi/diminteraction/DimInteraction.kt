package com.ecarx.xui.adaptapi.diminteraction

import android.content.Context

/** Test fixture only. No vendor classes are shipped in the APK. */
class DimInteraction {
    companion object {
        val output = INaviInteraction()
        @JvmStatic fun create(context: Context) = DimInteraction()
    }
    fun getNaviInteraction() = output
}

class INaviInteraction {
    var icon = 0
    var road = ""
    var distance = 0
    var remaining = 0
    var seconds = 0
    var stopped = 0
    var arrivals = 0
    fun notifyDestinationReached(name: String, icon: Int) { arrivals++ }
    fun updateTurnByTurnArrow(value: Int) { icon = value }
    fun updateNextGuidancePointName(value: String) { road = value }
    fun updateDistanceToNextGuidancePoint(value: Int) { distance = value }
    fun updateDistanceToDestination(value: Int) { remaining = value }
    fun updateETA(value: Int) { seconds = value }
    fun notifyTurnByTurnStopped() { stopped++ }
}
