package com.blindassist.app.nav

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Turns Google's compass words in a walking instruction (「往南走上德明路」) into directions relative
 * to where the wearer is facing (「往前走上德明路」), using the glasses' compass heading.
 * A blind user cannot tell which way is south.
 */
object RelativeDirection {
    private val COMPASS = Regex("(往|朝|向)(東北|東南|西北|西南|北|南|東|西)(方)?")

    /** Initial bearing from [a] to [b] in degrees, 0 = north, 90 = east. */
    fun bearing(a: LatLng, b: LatLng): Double {
        val la1 = Math.toRadians(a.lat)
        val la2 = Math.toRadians(b.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val y = sin(dLng) * cos(la2)
        val x = cos(la1) * sin(la2) - sin(la1) * cos(la2) * cos(dLng)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** 前 / 右 / 後 / 左 for walking at [bearing] while facing [heading] (both 0 = north). */
    fun word(bearing: Double, heading: Double): String {
        val rel = ((bearing - heading) % 360.0 + 360.0) % 360.0
        return when {
            rel < 45 || rel >= 315 -> "前"
            rel < 135 -> "右"
            rel < 225 -> "後"
            else -> "左"
        }
    }

    /** Where the step goes first: a point about 15 m along it (the start alone has no direction). */
    fun stepBearing(step: RouteStep): Double {
        val target = step.path.firstOrNull { Geo.distanceM(step.start, it) >= 15.0 } ?: step.end
        return bearing(step.start, target)
    }

    /**
     * Where to walk from [here] along [step]: the first point of its path that is at least
     * [aheadM] away, past the point nearest to [here] (so a curving path is followed, not cut).
     */
    fun aimPoint(here: LatLng, step: RouteStep, aheadM: Double = 15.0): LatLng {
        val path = step.path
        val nearest = path.indices.minByOrNull { Geo.distanceM(here, path[it]) } ?: return step.end
        return (nearest until path.size).map { path[it] }.firstOrNull { Geo.distanceM(here, it) >= aheadM }
            ?: step.end
    }

    /**
     * The 5-second reminder while navigating, e.g. 「往前走，還有80公尺」 or 「往右，還有80公尺」.
     * [toStepEndM] is the distance left on this step. Null without a heading.
     */
    fun reminder(here: LatLng, step: RouteStep, heading: Float?, toStepEndM: Int): String? {
        heading ?: return null
        val w = word(bearing(here, aimPoint(here, step)), heading.toDouble())
        val go = when (w) {
            "前" -> "往前走"
            "後" -> "請向後轉"
            else -> "往$w"
        }
        return if (toStepEndM > 0) "$go，還有${toStepEndM}公尺" else go
    }

    /**
     * [instruction] with every compass phrase replaced by 往前/往右/往後/往左. Without a heading
     * (glasses not connected) the instruction is returned unchanged.
     */
    fun localize(instruction: String, step: RouteStep, heading: Float?): String {
        if (heading == null || !COMPASS.containsMatchIn(instruction)) return instruction
        val w = word(stepBearing(step), heading.toDouble())
        return COMPASS.replace(instruction) { "往$w" }
    }
}
