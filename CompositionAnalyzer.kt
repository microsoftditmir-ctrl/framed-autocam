package com.framed.autocam

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Picks a zoom level and a rule-of-thirds target point for a subject.
 * All coordinates are normalized 0..1 in the (portrait) viewfinder.
 */
object CompositionAnalyzer {

    data class Plan(
        val zoom: Float,
        val subjectAfterZoom: PointF, // where the subject will sit after zooming about the center
        val target: PointF            // the rule-of-thirds point it should be moved to
    )

    fun plan(anchor: RectF, maxZoom: Float, isFace: Boolean = false): Plan {
        val cx = anchor.centerX()
        val cy = anchor.centerY()
        val span = max(anchor.width(), anchor.height()).coerceIn(0.08f, 0.9f)

        // Zoom so the subject fills roughly 40% of the frame (a face: head-and-shoulders)...
        var zoom = (if (isFace) 0.30f else 0.42f) / span
        // ...but never so far that the subject leaves the frame (zoom is about the center)
        val dx = abs(cx - 0.5f)
        val dy = abs(cy - 0.5f)
        if (dx > 0.01f) zoom = min(zoom, 0.38f / dx)
        if (dy > 0.01f) zoom = min(zoom, 0.38f / dy)
        zoom = zoom.coerceIn(1f, max(1f, min(maxZoom, 5f)))

        val sx = 0.5f + (cx - 0.5f) * zoom
        val sy = 0.5f + (cy - 0.5f) * zoom
        val tx = if (sx < 0.5f) 0.333f else 0.667f
        // faces go on the upper third line, like a classic portrait
        val ty = if (isFace || sy < 0.5f) 0.333f else 0.667f
        return Plan(zoom, PointF(sx, sy), PointF(tx, ty))
    }

    /**
     * Fallback when no object is detected (landscapes, buildings, street corners):
     * finds the busiest, highest-contrast area. Expects a small (~160px wide) bitmap.
     */
    fun findSaliencyHotspot(bitmap: Bitmap): RectF {
        val gridCols = 6
        val gridRows = 8
        val cellW = max(1, bitmap.width / gridCols)
        val cellH = max(1, bitmap.height / gridRows)
        var bestScore = -1f
        var bestCol = 2
        var bestRow = 3

        for (r in 1 until gridRows - 1) {
            for (c in 1 until gridCols - 1) {
                var energy = 0f
                val startX = c * cellW
                val startY = r * cellH
                var y = startY
                while (y < startY + cellH && y < bitmap.height) {
                    var x = startX
                    while (x < startX + cellW && x < bitmap.width) {
                        val p = bitmap.getPixel(x, y)
                        val pr = bitmap.getPixel(min(x + 2, bitmap.width - 1), y)
                        val pd = bitmap.getPixel(x, min(y + 2, bitmap.height - 1))
                        val lum = lum(p)
                        energy += abs(lum - lum(pr)) + abs(lum - lum(pd))
                        x += 2
                    }
                    y += 2
                }
                if (energy > bestScore) {
                    bestScore = energy
                    bestCol = c
                    bestRow = r
                }
            }
        }
        val cx = (bestCol + 0.5f) / gridCols
        val cy = (bestRow + 0.5f) / gridRows
        return RectF(
            (cx - 0.18f).coerceAtLeast(0f), (cy - 0.18f).coerceAtLeast(0f),
            (cx + 0.18f).coerceAtMost(1f), (cy + 0.18f).coerceAtMost(1f)
        )
    }

    private fun lum(p: Int): Float =
        (((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3f
}
