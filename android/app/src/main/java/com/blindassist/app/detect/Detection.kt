package com.blindassist.app.detect

/** Box in normalised image coordinates (0..1), origin top-left. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2f
    val area get() = maxOf(0f, width) * maxOf(0f, height)

    fun iou(other: Box): Float {
        val l = maxOf(left, other.left)
        val t = maxOf(top, other.top)
        val r = minOf(right, other.right)
        val b = minOf(bottom, other.bottom)
        val inter = maxOf(0f, r - l) * maxOf(0f, b - t)
        val union = area + other.area - inter
        return if (union <= 0f) 0f else inter / union
    }
}

data class Detection(val classId: Int, val score: Float, val box: Box) {
    val label: String get() = CocoLabels.nameOf(classId)
}
