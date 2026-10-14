package com.blindassist.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.blindassist.app.guide.ObstacleAnnouncer
import com.blindassist.app.guide.Obstacle

/**
 * Draws detection boxes for sighted helpers, judges and debugging. Uses the same
 * fit-centre mapping as the camera preview so boxes line up with the image.
 * When [showFrame] is on (glasses mode) it also draws the received frame itself.
 */
class DetectionOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var showFrame = false

    private var frame: Bitmap? = null
    private var frameW = 0
    private var frameH = 0
    private var obstacles: List<Obstacle> = emptyList()

    private val dp = resources.displayMetrics.density
    private val boxPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 3 * dp
        isAntiAlias = true
    }
    private val labelBg = Paint().apply { style = Paint.Style.FILL }
    private val textPaint = Paint().apply {
        color = Color.WHITE
        textSize = 15 * dp
        isAntiAlias = true
    }
    private val dst = RectF()

    /** Thread-safe: posts to the UI thread. */
    fun update(frame: Bitmap, obstacles: List<Obstacle>) {
        post {
            this.frame = if (showFrame) frame else null
            frameW = frame.width
            frameH = frame.height
            this.obstacles = obstacles
            invalidate()
        }
    }

    fun clear() {
        frame = null
        obstacles = emptyList()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (frameW == 0 || frameH == 0) return
        val scale = minOf(width.toFloat() / frameW, height.toFloat() / frameH)
        val w = frameW * scale
        val h = frameH * scale
        val ox = (width - w) / 2f
        val oy = (height - h) / 2f

        frame?.let {
            dst.set(ox, oy, ox + w, oy + h)
            canvas.drawBitmap(it, null, dst, null)
        }

        for (o in obstacles) {
            val b = o.box ?: continue
            val color = when {
                o.distanceM != null && o.distanceM < 1.0f -> Color.rgb(239, 68, 68)
                o.distanceM != null && o.distanceM < 2.5f -> Color.rgb(245, 158, 11)
                else -> Color.rgb(34, 197, 94)
            }
            boxPaint.color = color
            labelBg.color = color
            val l = ox + b.left * w
            val t = oy + b.top * h
            canvas.drawRect(l, t, ox + b.right * w, oy + b.bottom * h, boxPaint)

            val label = buildString {
                append(o.label ?: "障礙物")
                o.distanceM?.let { append(" ").append(ObstacleAnnouncer.formatDistance(it)).append("m") }
            }
            val tw = textPaint.measureText(label)
            val th = textPaint.textSize
            val ty = if (t - th - 6 * dp < oy) t else t - th - 6 * dp
            canvas.drawRect(l, ty, l + tw + 8 * dp, ty + th + 6 * dp, labelBg)
            canvas.drawText(label, l + 4 * dp, ty + th, textPaint)
        }
    }
}
