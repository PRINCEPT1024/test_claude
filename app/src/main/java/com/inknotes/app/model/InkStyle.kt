package com.inknotes.app.model

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sin

/**
 * How each kind of pen turns pressure and direction into line width, and the smoothing that
 * takes the jitter out of hand-drawn lines. Pure maths, so it can be unit-tested.
 */
object InkStyle {

    /** Fountain nib angle: thinnest when moving up-right / down-left (page y points down). */
    private const val NIB_ANGLE = -Math.PI / 4.0

    /**
     * Smooth a packed (x, y, pressure) stroke: [passes] rounds of a 1-2-1 average over each
     * point and its neighbours. The two ends stay exactly where they were.
     */
    fun smooth(points: FloatArray, passes: Int = 2): FloatArray {
        val n = points.size / 3
        if (n < 3 || passes <= 0) return points.copyOf()
        var src = points.copyOf()
        var dst = points.copyOf()
        repeat(passes) {
            for (i in 1 until n - 1) {
                for (k in 0 until 3) {
                    dst[i * 3 + k] = (src[(i - 1) * 3 + k] + 2f * src[i * 3 + k] + src[(i + 1) * 3 + k]) * 0.25f
                }
            }
            val t = src; src = dst; dst = t
            // Ends are never changed, so both buffers already agree on them.
        }
        return src
    }

    /** Width multiplier from pen pressure (0..1). Finger input reports a steady 0.6. */
    fun pressureFactor(tool: StrokeTool, pressure: Float): Float {
        val p = pressure.coerceIn(0f, 1f)
        return when (tool) {
            StrokeTool.HIGHLIGHTER -> 1f
            StrokeTool.PEN -> 0.45f + 0.55f * p
            StrokeTool.FOUNTAIN -> 0.5f + 0.5f * p
            StrokeTool.PENCIL -> 0.7f + 0.3f * p
        }
    }

    /** Fountain pen: how wide the nib is when moving in direction (dx, dy). */
    fun nibFactor(dx: Float, dy: Float): Float {
        if (dx == 0f && dy == 0f) return 0.6f
        val a = atan2(dy.toDouble(), dx.toDouble()) - NIB_ANGLE
        return (0.22 + 0.78 * abs(sin(a))).toFloat()
    }

    /**
     * Half the drawn width at each of the first [n] points of [pts] (packed x, y, pressure),
     * for a pen of nominal [width].
     */
    fun halfWidths(tool: StrokeTool, width: Float, pts: FloatArray, n: Int, out: FloatArray? = null): FloatArray {
        val h = if (out != null && out.size >= n) out else FloatArray(n)
        for (i in 0 until n) h[i] = width * 0.5f * pressureFactor(tool, pts[i * 3 + 2])
        if (tool == StrokeTool.FOUNTAIN && n >= 2) {
            // Direction at each point from its neighbours; averaged so the width flows.
            var prevF = -1f
            for (i in 0 until n) {
                val a = max(0, i - 1)
                val b = minOf(n - 1, i + 1)
                val f = nibFactor(pts[b * 3] - pts[a * 3], pts[b * 3 + 1] - pts[a * 3 + 1])
                val g = if (prevF < 0f) f else prevF * 0.4f + f * 0.6f
                prevF = g
                // A fountain pen's broad strokes are bolder than a ballpoint's.
                h[i] *= 1.5f * g
            }
        }
        return h
    }
}
