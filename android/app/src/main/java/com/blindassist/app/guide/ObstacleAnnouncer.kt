package com.blindassist.app.guide

import java.util.Locale

data class Announcement(val text: String, val urgent: Boolean)

/**
 * Turns obstacles into short spoken warnings (≤ 20 characters, per the proposal) and keeps
 * them from turning into a constant stream of speech.
 *
 * The proposal plans Gemma to phrase these; this rule-based composer is the offline baseline
 * and fallback, and is what runs today.
 */
class ObstacleAnnouncer(
    private val maxWarnDistanceM: Float = 4f,
    private val urgentDistanceM: Float = 1.0f,
    private val repeatAfterMs: Long = 4000,
    private val minGapMs: Long = 1500,
) {
    private var lastKey: String? = null
    private var lastKeyAt = 0L
    private var lastKeyDistance = Float.MAX_VALUE
    private var lastSpokenAt = Long.MIN_VALUE / 2

    fun evaluate(obstacles: List<Obstacle>, nowMs: Long): Announcement? {
        val target = obstacles
            .filter { it.distanceM != null && it.distanceM <= maxWarnDistanceM && inPath(it) }
            .minByOrNull { it.distanceM!! }
            ?: return null
        val distance = target.distanceM!!
        val urgent = distance < urgentDistanceM

        val key = "${target.label}|${zoneName(target.centerX)}"
        val sameAsBefore = key == lastKey && nowMs - lastKeyAt < repeatAfterMs
        val gotMuchCloser = distance < lastKeyDistance * 0.7f
        if (sameAsBefore && !(urgent && gotMuchCloser)) return null
        if (!urgent && nowMs - lastSpokenAt < minGapMs) return null

        lastKey = key
        lastKeyAt = nowMs
        lastKeyDistance = distance
        lastSpokenAt = nowMs
        return Announcement(compose(target), urgent)
    }

    /** Objects straight ahead always matter; ones off to the side only when close. */
    private fun inPath(o: Obstacle) = o.centerX in 0.2f..0.8f || (o.distanceM ?: Float.MAX_VALUE) < 1.2f

    private fun compose(o: Obstacle): String {
        val d = o.distanceM!!
        val what = o.label ?: "障礙物"
        val advice = when {
            o.centerX < 0.42f -> "請稍向右"
            o.centerX > 0.58f -> "請稍向左"
            d < urgentDistanceM -> "請停下"
            else -> "請小心"
        }
        return "${zoneName(o.centerX)}${formatDistance(d)}公尺有$what，$advice"
    }

    companion object {
        fun zoneName(centerX: Float) = when {
            centerX < 0.33f -> "左前方"
            centerX > 0.67f -> "右前方"
            else -> "前方"
        }

        /** One decimal below 3 m, whole metres beyond (e.g. "0.8", "2.5", "3", "4"). */
        fun formatDistance(m: Float): String {
            val tenths = Math.round(m * 10f) / 10f
            return if (tenths >= 3f) Math.round(m).toString() else String.format(Locale.US, "%.1f", tenths)
        }

        /** Answer to "前面有什麼". Lists up to three things, nearest first. */
        fun describe(obstacles: List<Obstacle>): String {
            if (obstacles.isEmpty()) return "前方目前沒有偵測到東西"
            val parts = obstacles
                .sortedBy { it.distanceM ?: Float.MAX_VALUE }
                .take(3)
                .map { o ->
                    val what = o.label ?: "障礙物"
                    val where = zoneName(o.centerX)
                    if (o.distanceM != null) "${where}約${formatDistance(o.distanceM)}公尺有$what"
                    else "${where}有$what"
                }
            return parts.joinToString("，")
        }
    }
}
