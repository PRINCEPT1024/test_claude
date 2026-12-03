package com.inknotes.app.model

import kotlin.math.cos
import kotlin.math.sin

/** Outlines of the basic shapes, in a unit box (0..1 on both axes) that is stretched to fit. */
object ShapeGeometry {

    /**
     * Corner points (x0, y0, x1, y1, ...) of a polygon shape, filling the unit box exactly;
     * null for shapes that are not polygons (ellipse, rounded rectangle, line, arrow).
     */
    fun polygon(kind: ShapeKind): FloatArray? = when (kind) {
        ShapeKind.RECTANGLE -> floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
        ShapeKind.TRIANGLE -> floatArrayOf(0.5f, 0f, 1f, 1f, 0f, 1f)
        ShapeKind.RIGHT_TRIANGLE -> floatArrayOf(0f, 0f, 1f, 1f, 0f, 1f)
        ShapeKind.DIAMOND -> floatArrayOf(0.5f, 0f, 1f, 0.5f, 0.5f, 1f, 0f, 0.5f)
        ShapeKind.PARALLELOGRAM -> floatArrayOf(0.25f, 0f, 1f, 0f, 0.75f, 1f, 0f, 1f)
        ShapeKind.PENTAGON -> regular(5, -90.0, 1f)
        ShapeKind.HEXAGON -> regular(6, 0.0, 1f)
        ShapeKind.STAR -> regular(10, -90.0, STAR_INNER)
        ShapeKind.ROUNDED_RECT, ShapeKind.ELLIPSE, ShapeKind.LINE, ShapeKind.ARROW -> null
    }

    /**
     * Regular polygon (or star when [innerRatio] < 1: every other point is pulled in),
     * scaled so its bounds are exactly the unit box.
     */
    private fun regular(n: Int, startDeg: Double, innerRatio: Float): FloatArray {
        val pts = FloatArray(n * 2)
        for (i in 0 until n) {
            val a = Math.toRadians(startDeg + 360.0 * i / n)
            val r = if (i % 2 == 1) innerRatio else 1f
            pts[2 * i] = (r * cos(a)).toFloat()
            pts[2 * i + 1] = (r * sin(a)).toFloat()
        }
        return normalized(pts)
    }

    /** Scale and shift points so their bounds become the unit box. */
    fun normalized(pts: FloatArray): FloatArray {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE; var bt = -Float.MAX_VALUE
        for (i in pts.indices step 2) {
            l = minOf(l, pts[i]); r = maxOf(r, pts[i])
            t = minOf(t, pts[i + 1]); bt = maxOf(bt, pts[i + 1])
        }
        val b = floatArrayOf(l, t, r, bt)
        val w = (b[2] - b[0]).takeIf { it > 0f } ?: 1f
        val h = (b[3] - b[1]).takeIf { it > 0f } ?: 1f
        return FloatArray(pts.size) { i -> if (i % 2 == 0) (pts[i] - b[0]) / w else (pts[i] - b[1]) / h }
    }

    /** Arrow head length for a line of [length] and pen [width] (page units). */
    fun arrowHead(length: Float, width: Float): Float =
        minOf(length * 0.45f, maxOf(14f, width * 4f))

    /** Corner radius of a rounded rectangle. */
    fun cornerRadius(w: Float, h: Float): Float = minOf(w, h) * 0.18f

    private const val STAR_INNER = 0.45f
}
