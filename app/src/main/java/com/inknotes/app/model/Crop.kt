package com.inknotes.app.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class CropShape { RECT, OVAL, FREEFORM }

/**
 * The visible part of a picture. Coordinates are in the picture's unit square
 * (0..1 across its width and height), so the crop stretches, moves and rotates with the
 * picture; the picture's own box is unchanged and is still what you move, resize and
 * rotate. Everything outside the mask is hidden.
 *
 * [points]: for [CropShape.RECT] and [CropShape.OVAL] the bounds (left, top, right, bottom);
 * for [CropShape.FREEFORM] the outline as x0, y0, x1, y1, ... (closed automatically).
 */
class CropMask private constructor(val shape: CropShape, val points: FloatArray) {

    /** (left, top, right, bottom) in the unit square. */
    val bounds: FloatArray = if (shape == CropShape.FREEFORM) CropMath.bounds(points) else points.copyOf()

    val width: Float get() = bounds[2] - bounds[0]
    val height: Float get() = bounds[3] - bounds[1]

    /** A rectangle over the whole picture hides nothing. */
    val coversWholePicture: Boolean
        get() = shape == CropShape.RECT && bounds[0] <= EDGE && bounds[1] <= EDGE &&
            bounds[2] >= 1f - EDGE && bounds[3] >= 1f - EDGE

    /** Is the unit-square point (u, v) visible? */
    fun contains(u: Float, v: Float): Boolean = when (shape) {
        CropShape.RECT -> u >= bounds[0] && u <= bounds[2] && v >= bounds[1] && v <= bounds[3]
        CropShape.OVAL -> {
            val rx = width / 2f
            val ry = height / 2f
            if (rx <= 0f || ry <= 0f) false
            else {
                val dx = (u - (bounds[0] + rx)) / rx
                val dy = (v - (bounds[1] + ry)) / ry
                dx * dx + dy * dy <= 1f
            }
        }
        CropShape.FREEFORM -> CropMath.pointInPolygon(points, u, v)
    }

    override fun equals(other: Any?): Boolean =
        other is CropMask && other.shape == shape && other.points.contentEquals(points)

    override fun hashCode(): Int = shape.hashCode() * 31 + points.contentHashCode()

    override fun toString(): String = "CropMask($shape, ${points.size / 2} points)"

    companion object {
        private const val EDGE = 0.001f

        fun rect(l: Float, t: Float, r: Float, b: Float) = CropMask(CropShape.RECT, CropMath.sortedClamped(l, t, r, b))

        fun oval(l: Float, t: Float, r: Float, b: Float) = CropMask(CropShape.OVAL, CropMath.sortedClamped(l, t, r, b))

        /** Rectangle or oval with the given bounds. */
        fun box(shape: CropShape, b: FloatArray): CropMask =
            if (shape == CropShape.OVAL) oval(b[0], b[1], b[2], b[3]) else rect(b[0], b[1], b[2], b[3])

        /**
         * A freehand outline (clamped to the picture). With [simplify], nearly straight runs
         * of points are thinned out. Null when it doesn't enclose a usable area.
         */
        fun freeform(pts: FloatArray, simplify: Boolean = true, minArea: Float = 0f): CropMask? {
            if (pts.size < 6) return null
            var p = FloatArray(pts.size) { pts[it].coerceIn(0f, 1f) }
            if (simplify) p = CropMath.simplify(p, SIMPLIFY_EPSILON)
            if (p.size < 6) return null
            val area = CropMath.polygonArea(p)
            if (area <= 0f || area < minArea) return null
            return CropMask(CropShape.FREEFORM, p)
        }

        /** Rebuild a stored mask, or null if the data is unusable. */
        fun fromStored(shape: CropShape, pts: FloatArray): CropMask? = when (shape) {
            CropShape.RECT, CropShape.OVAL -> {
                if (pts.size != 4) null
                else box(shape, pts).takeIf { it.width > 0f && it.height > 0f }
            }
            CropShape.FREEFORM -> if (pts.size % 2 != 0) null else freeform(pts, simplify = false)
        }

        private const val SIMPLIFY_EPSILON = 0.0015f
    }
}

/** Geometry used to edit crop masks (unit-square coordinates). */
object CropMath {

    fun sortedClamped(l: Float, t: Float, r: Float, b: Float): FloatArray = floatArrayOf(
        min(l, r).coerceIn(0f, 1f), min(t, b).coerceIn(0f, 1f),
        max(l, r).coerceIn(0f, 1f), max(t, b).coerceIn(0f, 1f),
    )

    fun bounds(pts: FloatArray): FloatArray {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in 0 until pts.size - 1 step 2) {
            l = min(l, pts[i]); r = max(r, pts[i])
            t = min(t, pts[i + 1]); b = max(b, pts[i + 1])
        }
        return if (pts.size < 2) floatArrayOf(0f, 0f, 0f, 0f) else floatArrayOf(l, t, r, b)
    }

    /** Area enclosed by a closed polygon (always positive). */
    fun polygonArea(pts: FloatArray): Float {
        val n = pts.size / 2
        if (n < 3) return 0f
        var sum = 0.0
        for (i in 0 until n) {
            val j = (i + 1) % n
            sum += pts[2 * i].toDouble() * pts[2 * j + 1] - pts[2 * j].toDouble() * pts[2 * i + 1]
        }
        return abs(sum / 2.0).toFloat()
    }

    /** Even-odd rule, so a self-crossing outline still behaves predictably. */
    fun pointInPolygon(pts: FloatArray, x: Float, y: Float): Boolean {
        val n = pts.size / 2
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = pts[2 * i]; val yi = pts[2 * i + 1]
            val xj = pts[2 * j]; val yj = pts[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** Ramer–Douglas–Peucker: drop points closer than [epsilon] to the simplified line. */
    fun simplify(pts: FloatArray, epsilon: Float): FloatArray {
        val n = pts.size / 2
        if (n <= 3) return pts.copyOf()
        val keep = BooleanArray(n)
        keep[0] = true; keep[n - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to n - 1)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var maxD = -1f
            var idx = -1
            for (i in a + 1 until b) {
                val d = Geometry.distToSegmentSq(
                    pts[2 * i], pts[2 * i + 1], pts[2 * a], pts[2 * a + 1], pts[2 * b], pts[2 * b + 1],
                )
                if (d > maxD) { maxD = d; idx = i }
            }
            if (idx >= 0 && maxD > epsilon * epsilon) {
                keep[idx] = true
                stack.addLast(a to idx)
                stack.addLast(idx to b)
            }
        }
        val out = ArrayList<Float>()
        for (i in 0 until n) if (keep[i]) { out += pts[2 * i]; out += pts[2 * i + 1] }
        return out.toFloatArray()
    }

    /**
     * Rectangle spanned by a fixed corner (ax, ay) and the pointer (u, v), inside the unit
     * square and at least minW × minH.
     */
    fun fromAnchor(ax: Float, ay: Float, u: Float, v: Float, minW: Float, minH: Float): FloatArray {
        val dirX = if (u >= ax) 1f else -1f
        val dirY = if (v >= ay) 1f else -1f
        val ex = (ax + dirX * max(abs(u - ax), minW)).coerceIn(0f, 1f)
        val ey = (ay + dirY * max(abs(v - ay), minH)).coerceIn(0f, 1f)
        return sortedClamped(ax, ay, ex, ey)
    }

    /**
     * Square (in page units) spanned by a fixed corner and the pointer, for a picture of
     * [w] × [h] page units, inside the picture and at least [minSide] page units.
     */
    fun squareFromAnchor(ax: Float, ay: Float, u: Float, v: Float, w: Float, h: Float, minSide: Float): FloatArray {
        val dirX = if (u >= ax) 1f else -1f
        val dirY = if (v >= ay) 1f else -1f
        val room = min(if (dirX > 0) (1f - ax) * w else ax * w, if (dirY > 0) (1f - ay) * h else ay * h)
        val side = max(abs(u - ax) * w, abs(v - ay) * h).coerceAtLeast(minSide).coerceAtMost(room)
        return sortedClamped(ax, ay, ax + dirX * side / w, ay + dirY * side / h)
    }

    /** Largest square (in page units) centred on (cu, cv) that fits in [b] and the picture. */
    fun squareIn(b: FloatArray, w: Float, h: Float): FloatArray {
        val cu = (b[0] + b[2]) / 2f
        val cv = (b[1] + b[3]) / 2f
        val side = min((b[2] - b[0]) * w, (b[3] - b[1]) * h)
        val hu = side / w / 2f
        val hv = side / h / 2f
        return sortedClamped(cu - hu, cv - hv, cu + hu, cv + hv)
    }

    /** Move [b] by (du, dv), keeping it inside the unit square. */
    fun moved(b: FloatArray, du: Float, dv: Float): FloatArray {
        val dx = du.coerceIn(-b[0], 1f - b[2])
        val dy = dv.coerceIn(-b[1], 1f - b[3])
        return floatArrayOf(b[0] + dx, b[1] + dy, b[2] + dx, b[3] + dy)
    }

    /**
     * Drag one edge of [b] (0 = left, 1 = top, 2 = right, 3 = bottom) to [value], keeping the
     * opposite edge and a minimum size.
     */
    fun withEdge(b: FloatArray, edge: Int, value: Float, minW: Float, minH: Float): FloatArray {
        val out = b.copyOf()
        when (edge) {
            0 -> out[0] = value.coerceIn(0f, b[2] - minW)
            1 -> out[1] = value.coerceIn(0f, b[3] - minH)
            2 -> out[2] = value.coerceIn(b[0] + minW, 1f)
            3 -> out[3] = value.coerceIn(b[1] + minH, 1f)
        }
        return out
    }
}
