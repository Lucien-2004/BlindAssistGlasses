package com.blindassist.app.detect

/**
 * Decodes the raw YOLOv8 head output: shape [4 + numClasses][numAnchors], rows 0..3 are
 * cx, cy, w, h and the rest are per-class scores (already sigmoid-ed in the export).
 */
class YoloPostProcessor(
    private val scoreThreshold: Float = 0.35f,
    private val iouThreshold: Float = 0.45f,
    private val maxDetections: Int = 20,
) {
    /**
     * @param output channel-major tensor, `output[channel][anchor]`.
     * @param inputSize model input side in pixels; used when the export emits pixel
     *        coordinates instead of normalised ones.
     */
    fun process(output: Array<FloatArray>, inputSize: Int): List<Detection> {
        val numClasses = output.size - 4
        val numAnchors = output[0].size
        val candidates = ArrayList<Detection>()

        for (i in 0 until numAnchors) {
            var bestClass = -1
            var bestScore = scoreThreshold
            for (c in 0 until numClasses) {
                val s = output[4 + c][i]
                if (s > bestScore) {
                    bestScore = s
                    bestClass = c
                }
            }
            if (bestClass < 0) continue
            candidates += Detection(bestClass, bestScore, toBox(output, i))
        }

        // Ultralytics TFLite exports normally emit 0..1 coordinates, but some versions emit pixels.
        val pixelCoords = candidates.any { it.box.centerX > 1.5f || (it.box.top + it.box.bottom) / 2f > 1.5f }
        val normalised = if (pixelCoords) {
            val s = inputSize.toFloat()
            candidates.map { d ->
                d.copy(box = Box(d.box.left / s, d.box.top / s, d.box.right / s, d.box.bottom / s))
            }
        } else candidates

        return nms(normalised.map { it.copy(box = clamp(it.box)) })
    }

    private fun toBox(o: Array<FloatArray>, i: Int): Box {
        val cx = o[0][i]
        val cy = o[1][i]
        val w = o[2][i]
        val h = o[3][i]
        return Box(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
    }

    private fun clamp(b: Box) = Box(
        b.left.coerceIn(0f, 1f), b.top.coerceIn(0f, 1f),
        b.right.coerceIn(0f, 1f), b.bottom.coerceIn(0f, 1f),
    )

    /** Per-class non-maximum suppression. */
    private fun nms(detections: List<Detection>): List<Detection> {
        val kept = ArrayList<Detection>()
        for (d in detections.sortedByDescending { it.score }) {
            if (kept.size >= maxDetections) break
            if (kept.none { it.classId == d.classId && it.box.iou(d.box) > iouThreshold }) kept += d
        }
        return kept
    }
}
