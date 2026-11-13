package com.blindassist.app.ui

import com.blindassist.app.guide.Obstacle
import com.blindassist.app.guide.ObstacleAnnouncer

/**
 * How an obstacle box looks, shared by the on-screen overlay and the frames sent to the family
 * dashboard, so both show the same thing. Plain values only, so it is unit-testable.
 */
object ObstacleStyle {
    const val RED = 0xFFEF4444.toInt()      // closer than 1 m
    const val ORANGE = 0xFFF59E0B.toInt()   // closer than 2.5 m
    const val GREEN = 0xFF22C55E.toInt()    // further, or distance unknown

    fun colorFor(distanceM: Float?): Int = when {
        distanceM != null && distanceM < 1.0f -> RED
        distanceM != null && distanceM < 2.5f -> ORANGE
        else -> GREEN
    }

    fun labelFor(o: Obstacle): String = buildString {
        append(o.label ?: "障礙物")
        o.distanceM?.let { append(" ").append(ObstacleAnnouncer.formatDistance(it)).append("m") }
    }
}
