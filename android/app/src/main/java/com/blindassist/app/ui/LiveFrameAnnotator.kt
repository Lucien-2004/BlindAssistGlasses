package com.blindassist.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.blindassist.app.guide.Obstacle

/**
 * Draws the obstacle boxes into a copy of a frame for the family dashboard, which only receives
 * images. Same colours and labels as [DetectionOverlayView] (see [ObstacleStyle]).
 */
object LiveFrameAnnotator {

    /**
     * Returns a new bitmap at most [maxWidth] wide with [obstacles] drawn on it. Never returns
     * [frame] itself, so the caller may recycle the result.
     */
    fun annotate(frame: Bitmap, obstacles: List<Obstacle>, maxWidth: Int): Bitmap {
        val out = if (frame.width > maxWidth) {
            val scaled = Bitmap.createScaledBitmap(frame, maxWidth, frame.height * maxWidth / frame.width, true)
            if (scaled.isMutable) scaled else scaled.copy(Bitmap.Config.ARGB_8888, true).also { scaled.recycle() }
        } else {
            frame.copy(Bitmap.Config.ARGB_8888, true)
        }
        if (obstacles.none { it.box != null }) return out

        val w = out.width.toFloat()
        val h = out.height.toFloat()
        val unit = w / 320f   // sizes below are tuned for the glasses' 320 px frames
        val boxPaint = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f * unit; isAntiAlias = true }
        val labelBg = Paint().apply { style = Paint.Style.FILL }
        val textPaint = Paint().apply { color = Color.WHITE; textSize = 12f * unit; isAntiAlias = true }
        val canvas = Canvas(out)
        for (o in obstacles) {
            val b = o.box ?: continue
            val color = ObstacleStyle.colorFor(o.distanceM)
            boxPaint.color = color
            labelBg.color = color
            val l = b.left * w
            val t = b.top * h
            canvas.drawRect(l, t, b.right * w, b.bottom * h, boxPaint)
            val label = ObstacleStyle.labelFor(o)
            val tw = textPaint.measureText(label)
            val th = textPaint.textSize
            val pad = 3f * unit
            val ty = if (t - th - 2 * pad < 0f) t else t - th - 2 * pad
            canvas.drawRect(l, ty, l + tw + 2 * pad, ty + th + 2 * pad, labelBg)
            canvas.drawText(label, l + pad, ty + th, textPaint)
        }
        return out
    }
}
