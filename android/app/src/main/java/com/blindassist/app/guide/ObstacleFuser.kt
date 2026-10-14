package com.blindassist.app.guide

import com.blindassist.app.detect.Box
import com.blindassist.app.detect.CocoLabels
import com.blindassist.app.detect.Detection
import kotlin.math.abs
import kotlin.math.tan

/**
 * @property label object name, or null when the system is not confident enough to name it
 *                 (the proposal's "only say 前方有障礙物" rule).
 * @property distanceM null when no distance source covers this object.
 * @property centerX horizontal position, 0 = far left, 1 = far right.
 */
data class Obstacle(
    val label: String?,
    val distanceM: Float?,
    val centerX: Float,
    val box: Box? = null,
)

/**
 * Combines camera detections with ultrasonic readings ("雙模測距感知").
 *
 * Camera distance is a single-lens estimate from each class's typical height. When an
 * ultrasonic sensor covers the same direction the two are cross-checked: if they agree the
 * ultrasonic value (more precise) wins, if they disagree the nearer one wins (safer).
 * The stereo-camera disparity estimate slots in here once the glasses have both lenses.
 */
class ObstacleFuser(
    verticalFovDeg: Float = 60f,
    private val minNamingScore: Float = 0.55f,
    private val ultrasonicMaxM: Float = 4.0f,
    private val ultrasonicOnlyMaxM: Float = 2.5f,
    private val agreeTolerance: Float = 0.35f,
) {
    private val twoTanHalfFov = 2f * tan(Math.toRadians(verticalFovDeg / 2.0)).toFloat()

    fun fuse(detections: List<Detection>, ultrasonicCm: IntArray?, lowLight: Boolean): List<Obstacle> {
        val sensorsM = ultrasonicCm?.map { cm ->
            if (cm <= 0) null else (cm / 100f).takeIf { it <= ultrasonicMaxM }
        }
        val coveredZones = HashSet<Int>()
        val result = ArrayList<Obstacle>()

        for (d in detections) {
            val zone = sensorsM?.let { zoneOf(d.box.centerX, it.size) }
            val sonar = zone?.let { sensorsM[it] }
            val mono = monocularDistance(d)
            val distance = when {
                mono != null && sonar != null ->
                    if (abs(mono - sonar) / sonar <= agreeTolerance) sonar else minOf(mono, sonar)
                else -> sonar ?: mono
            }
            if (sonar != null && zone != null) coveredZones += zone
            val confident = d.score >= minNamingScore && !lowLight
            result += Obstacle(if (confident) d.label else null, distance, d.box.centerX, d.box)
        }

        // Anything the sonar sees that the camera did not explain is still an obstacle.
        sensorsM?.forEachIndexed { zone, m ->
            if (m != null && m <= ultrasonicOnlyMaxM && zone !in coveredZones) {
                result += Obstacle(null, m, (zone + 0.5f) / sensorsM.size)
            }
        }
        return result
    }

    /** distance = realHeight / (2·tan(vFov/2) · boxHeightFraction) */
    fun monocularDistance(d: Detection): Float? {
        val h = CocoLabels.obstacleHeightM(d.classId) ?: return null
        if (d.box.height < 0.02f) return null
        return h / (twoTanHalfFov * d.box.height)
    }

    private fun zoneOf(centerX: Float, zones: Int): Int =
        (centerX * zones).toInt().coerceIn(0, zones - 1)
}
