package com.blindassist.app.guide

/**
 * Remembers what was seen over the last moment, for answering "前面有什麼".
 *
 * Detections flicker: at ~0.35 confidence in a dim room an object can be boxed in one frame and
 * missed in the next. In the 2026-10-22 screen recording the screen showed obstacle boxes, yet
 * "前面有什麼" answered "前方目前沒有偵測到東西", because the answer used only the single newest
 * frame. Telling a blind user "nothing ahead" when something is there is the dangerous mistake,
 * so if the newest frame is empty we fall back to the most recent non-empty result, as long as it
 * is younger than [holdMs].
 *
 * [holdMs] is kept short (1 s ≈ 7–10 frames at the measured 98–145 ms per inference, about
 * 1.2 m of walking) so the answer does not describe things that are long gone.
 */
class RecentObstacles(private val holdMs: Long = 1000) {
    private var latest: List<Obstacle> = emptyList()
    private var lastNonEmpty: List<Obstacle> = emptyList()
    private var lastNonEmptyAt = Long.MIN_VALUE / 2

    @Synchronized
    fun update(obstacles: List<Obstacle>, nowMs: Long) {
        latest = obstacles
        if (obstacles.isNotEmpty()) {
            lastNonEmpty = obstacles
            lastNonEmptyAt = nowMs
        }
    }

    @Synchronized
    fun forDescription(nowMs: Long): List<Obstacle> = when {
        latest.isNotEmpty() -> latest
        nowMs - lastNonEmptyAt <= holdMs -> lastNonEmpty
        else -> emptyList()
    }
}
