package com.inknotes.app.model

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/** Editing ink: partial erasing, lasso hit-testing, moving/scaling/rotating and recolouring. */
object InkEdit {

    /**
     * Rub out the part of a stroke inside a circle (centre cx, cy; [radius] should include
     * half the pen width). [points] is packed x, y, pressure. Returns null when the circle
     * doesn't touch the stroke; otherwise the pieces left over (possibly none), split
     * exactly where the stroke crosses the circle.
     */
    fun erase(points: FloatArray, cx: Float, cy: Float, radius: Float): List<FloatArray>? {
        val n = points.size / 3
        if (n == 0) return null
        val rSq = radius * radius
        fun inside(i: Int): Boolean {
            val dx = points[3 * i] - cx
            val dy = points[3 * i + 1] - cy
            return dx * dx + dy * dy <= rSq
        }
        if (n == 1) return if (inside(0)) emptyList() else null

        val pieces = ArrayList<FloatArray>()
        val cur = ArrayList<Float>()
        var touched = false
        fun add(i: Int) { cur += points[3 * i]; cur += points[3 * i + 1]; cur += points[3 * i + 2] }
        fun addAt(i: Int, t: Float) {
            val a = 3 * (i - 1)
            val b = 3 * i
            cur += points[a] + t * (points[b] - points[a])
            cur += points[a + 1] + t * (points[b + 1] - points[a + 1])
            cur += points[a + 2] + t * (points[b + 2] - points[a + 2])
        }
        fun flush() {
            if (cur.size >= 6) pieces += cur.toFloatArray()
            cur.clear()
        }

        if (inside(0)) touched = true else add(0)
        for (i in 1 until n) {
            val ax = points[3 * (i - 1)]; val ay = points[3 * (i - 1) + 1]
            val dx = points[3 * i] - ax; val dy = points[3 * i + 1] - ay
            val fx = ax - cx; val fy = ay - cy
            val qa = dx * dx + dy * dy
            val qb = 2f * (fx * dx + fy * dy)
            val qc = fx * fx + fy * fy - rSq
            val disc = qb * qb - 4f * qa * qc
            val inA = inside(i - 1)
            val inB = inside(i)
            if (qa == 0f || disc < 0f) {
                // No crossing: the segment is wholly outside (or wholly inside).
                if (inB) touched = true else add(i)
                continue
            }
            val sq = sqrt(disc)
            val t1 = ((-qb - sq) / (2f * qa)).coerceIn(0f, 1f) // where it enters the circle
            val t2 = ((-qb + sq) / (2f * qa)).coerceIn(0f, 1f) // where it leaves
            when {
                !inA && !inB -> {
                    if (t1 > 0f && t2 < 1f && t2 > t1) {
                        // Passes right through: cut out the middle.
                        addAt(i, t1); flush()
                        addAt(i, t2); add(i)
                        touched = true
                    } else add(i)
                }
                !inA && inB -> { addAt(i, t1); flush(); touched = true }
                inA && !inB -> { addAt(i, t2); add(i); touched = true }
                else -> touched = true
            }
        }
        flush()
        if (!touched) return null
        // Drop slivers too short to see.
        return pieces.filter { length(it) > 0.5f }
    }

    private fun length(p: FloatArray): Float {
        var sum = 0f
        for (i in 3 until p.size step 3) {
            val dx = p[i] - p[i - 3]; val dy = p[i + 1] - p[i - 2]
            sum += sqrt(dx * dx + dy * dy)
        }
        return sum
    }

    /**
     * Is a stroke (page-space points, packed x, y, pressure) caught by a lasso (closed
     * polygon x0, y0, x1, y1, ...)? At least half of it must be inside.
     */
    fun inLasso(lasso: FloatArray, points: FloatArray): Boolean {
        val n = points.size / 3
        if (n == 0 || lasso.size < 6) return false
        val lb = CropMath.bounds(lasso)
        // Long strokes: test an even sample of their points.
        val step = max(1, ceil(n / 64f).toInt())
        var tested = 0
        var hits = 0
        var i = 0
        while (i < n) {
            val x = points[3 * i]; val y = points[3 * i + 1]
            tested++
            if (x >= lb[0] && x <= lb[2] && y >= lb[1] && y <= lb[3] && CropMath.pointInPolygon(lasso, x, y)) hits++
            i += step
        }
        return hits * 2 >= tested
    }

    /**
     * Apply an affine transform to a page-space stroke: x' = a·x + c·y + e,
     * y' = b·x + d·y + f (the layout of android.graphics.Matrix). The pen width follows the
     * overall scale. The result is a free (page-space) stroke.
     */
    fun transform(s: Stroke, a: Float, b: Float, c: Float, d: Float, e: Float, f: Float, id: String = s.id): Stroke {
        val out = s.points.copyOf()
        for (i in 0 until out.size - 1 step 3) {
            val x = out[i]; val y = out[i + 1]
            out[i] = a * x + c * y + e
            out[i + 1] = b * x + d * y + f
        }
        val scale = sqrt(abs(a * d - b * c))
        return Stroke(id, s.tool, s.color, s.width * scale, out, audio = s.audio)
    }

    /** New colour, keeping the stroke's own transparency (highlighters stay see-through). */
    fun recolored(s: Stroke, color: Int): Stroke {
        val c = (color and 0x00FFFFFF) or (s.color and 0xFF000000.toInt())
        return if (c == s.color) s else Stroke(s.id, s.tool, c, s.width, s.points, s.anchorId, s.audio)
    }
}

/**
 * Colours for showing pages dark. A "smart invert": brightness is inverted while the hue is
 * kept, so black ink turns white, dark blue turns light blue, pale paper turns dark. Only
 * used for display; notes and PDFs keep their real colours.
 */
object DarkInk {

    /** 4×5 colour matrix (android.graphics.ColorMatrix layout): invert, then hue-rotate 180°. */
    val MATRIX = floatArrayOf(
        0.574f, -1.430f, -0.144f, 0f, 255f,
        -0.426f, -0.430f, -0.144f, 0f, 255f,
        -0.426f, -1.430f, 0.856f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    )

    fun map(argb: Int): Int {
        val a = argb ushr 24
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        fun ch(row: Int): Int {
            val o = row * 5
            val v = MATRIX[o] * r + MATRIX[o + 1] * g + MATRIX[o + 2] * b + MATRIX[o + 4]
            return v.toInt().coerceIn(0, 255)
        }
        return (a shl 24) or (ch(0) shl 16) or (ch(1) shl 8) or ch(2)
    }

    /** Dark paper keeping a hint of the chosen colour (never pitch black). */
    fun paper(argb: Int): Int = blend(map(argb or 0xFF000000.toInt()), BASE, 0.7f)

    /** Gaps between dark sheets. */
    const val DESK = 0xFF0E0F11.toInt()

    private const val BASE = 0xFF232427.toInt()

    private fun blend(c1: Int, c2: Int, t: Float): Int {
        fun mix(shift: Int): Int {
            val x = (c1 shr shift) and 0xFF
            val y = (c2 shr shift) and 0xFF
            return (x + (y - x) * t).toInt().coerceIn(0, 255) shl shift
        }
        return (0xFF shl 24) or mix(16) or mix(8) or mix(0)
    }
}
