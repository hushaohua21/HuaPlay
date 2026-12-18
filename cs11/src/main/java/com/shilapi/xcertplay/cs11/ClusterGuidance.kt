package com.shilapi.xcertplay.cs11

import com.shilapi.xcertplay.hud.BydAppleManeuver
import com.shilapi.xcertplay.hud.BydClusterFrame
import com.shilapi.xcertplay.hud.BydManeuverCodes
import com.shilapi.xcertplay.hud.LegacyGuidance
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The firmware has one text field. Keep exit numbers first, then the road, then the clock. */
internal data class ClusterGuidance(
    val arrow: Int,
    val label: String,
    val meters: Int,
    val remainingMeters: Int?,
    val seconds: Int?,
    val serviceArrow: Int?,
) {
    companion object {
        private const val MAX_SECONDS = 7 * 86400L
        private val whitespace = Regex("[\\p{Cntrl}\\s]+")
        private val fallback = mapOf(
            102 to "左转", 103 to "右转", 104 to "向左前方", 105 to "向右前方",
            106 to "向左后方", 107 to "向右后方", 108 to "掉头", 109 to "直行",
            111 to "进入环岛", 112 to "驶出环岛", 115 to "目的地",
        )

        fun from(snapshot: LegacyGuidance, now: Long = System.currentTimeMillis(),
            zone: TimeZone = TimeZone.getDefault()): ClusterGuidance? {
            val turn = snapshot.turn ?: return null
            val arrow = clusterArrow(turn) ?: return null
            if (turn.distanceMeters !in 0 until Int.MAX_VALUE) return null
            val roundabout = BydClusterFrame.from(turn).roundaboutExit
            val road = turn.road.replace(whitespace, " ").trim()
            val prefix = when {
                roundabout > 0 -> "环岛第${roundabout}出口"
                arrow == 111 || arrow == 112 || arrow == 115 -> fallback[arrow]
                else -> null
            }
            val instruction = listOfNotNull(prefix, road.takeIf { it.isNotBlank() && it != prefix })
                .joinToString(" ").ifEmpty { fallback.getValue(arrow) }
            // Only use plausible timestamps and anchor a duration to its receipt, not each poll.
            val nowSeconds = now / 1000
            val duration = turn.remainingSeconds?.takeIf { it in 0..MAX_SECONDS }
            val arrival = turn.arrivalEpochSeconds?.takeIf { it in nowSeconds..(nowSeconds + MAX_SECONDS) }
                ?: snapshot.remainingAtMillis?.takeIf { it <= now }?.let { received ->
                    duration?.let { received / 1000 + it }
                }?.takeIf { it >= nowSeconds }
            val clock = arrival?.let {
                val fmt = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = zone }
                fmt.format(Date(it * 1000))
            }
            val label = if (clock != null && instruction.length <= 16) "$instruction · ${clock}到" else instruction
            return ClusterGuidance(arrow, label.take(80).trimEnd { it.isHighSurrogate() }, turn.distanceMeters,
                turn.remainingMeters?.takeIf { it in 0 until Int.MAX_VALUE.toLong() }?.toInt(),
                // A changed head-unit clock or an expired estimate is not evidence of arrival.
                arrival?.let { (it - nowSeconds).toInt() }
                    ?: duration?.takeIf { snapshot.remainingAtMillis == null }?.toInt(),
                turnServiceArrow(turn))
        }
    }
}

internal fun clusterArrow(turn: BydAppleManeuver): Int? {
    if (turn.type in 28..46) return 111
    return when (BydManeuverCodes.gaode(turn.type, turn.drivingSide)) {
        BydManeuverCodes.LEFT -> 102
        BydManeuverCodes.RIGHT -> 103
        BydManeuverCodes.SLIGHT_LEFT -> 104
        BydManeuverCodes.SLIGHT_RIGHT -> 105
        BydManeuverCodes.SHARP_LEFT -> 106
        BydManeuverCodes.SHARP_RIGHT -> 107
        BydManeuverCodes.U_TURN_LEFT, BydManeuverCodes.U_TURN_RIGHT -> 108
        BydManeuverCodes.STRAIGHT -> 109
        BydManeuverCodes.ROUNDABOUT_ENTER -> 111
        BydManeuverCodes.ROUNDABOUT_EXIT -> 112
        BydManeuverCodes.DESTINATION -> 115
        else -> null
    }
}
