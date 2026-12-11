package com.inknotes.app.model

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Smart ink: rough drawing into clean shapes (lines, arrows, rectangles, ellipses,
 * triangles, diamonds), sketched tables into straight grids, boxes lined up, and handwriting
 * tidied (lines levelled, sizes and margins evened out). Everything is in page coordinates.
 */
object SmartInk {

    /** A recognised shape: its box (before rotation) and rotation in degrees. */
    data class Fit(val kind: ShapeKind, val x: Float, val y: Float, val w: Float, val h: Float, val rotation: Float) {
        val cx: Float get() = x + w / 2f
        val cy: Float get() = y + h / 2f

        /** For lines and arrows: the two ends (start, then the end an arrow points to). */
        fun ends(): FloatArray {
            val a = Math.toRadians(rotation.toDouble())
            val dx = (cos(a) * w / 2).toFloat()
            val dy = (sin(a) * w / 2).toFloat()
            return floatArrayOf(cx - dx, cy - dy, cx + dx, cy + dy)
        }

        fun toShape(id: String, style: ShapeStyle, z: Int) =
            ShapeItem(id, kind, x, y, w, h, style, pinned = true, rotation = rotation, z = z)
    }

    /** Height of the box a line sits in (lines run across its middle). */
    const val LINE_BOX = 40f

    private class P(val x: Float, val y: Float)

    private fun pointsOf(s: FloatArray): List<P> {
        val out = ArrayList<P>(s.size / 3)
        var i = 0
        while (i + 1 < s.size) { out += P(s[i], s[i + 1]); i += 3 }
        return out
    }

    private fun pathLength(p: List<P>): Float {
        var l = 0f
        for (i in 1 until p.size) l += hypot(p[i].x - p[i - 1].x, p[i].y - p[i - 1].y)
        return l
    }

    private fun distToSegment(p: P, a: P, b: P): Float {
        val dx = b.x - a.x; val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        if (len2 == 0f) return hypot(p.x - a.x, p.y - a.y)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0f, 1f)
        return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }

    /** Ramer–Douglas–Peucker simplification. */
    private fun simplify(p: List<P>, eps: Float): List<P> {
        if (p.size < 3) return p
        var maxD = 0f; var idx = 0
        for (i in 1 until p.size - 1) {
            val d = distToSegment(p[i], p[0], p[p.size - 1])
            if (d > maxD) { maxD = d; idx = i }
        }
        if (maxD <= eps) return listOf(p[0], p[p.size - 1])
        val left = simplify(p.subList(0, idx + 1), eps)
        val right = simplify(p.subList(idx, p.size), eps)
        return left.dropLast(1) + right
    }

    /** Line from (x1, y1) to (x2, y2) as a box. */
    fun lineFit(x1: Float, y1: Float, x2: Float, y2: Float, kind: ShapeKind = ShapeKind.LINE): Fit {
        val len = max(hypot(x2 - x1, y2 - y1), 1f)
        val cx = (x1 + x2) / 2f; val cy = (y1 + y2) / 2f
        val rot = Math.toDegrees(atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())).toFloat()
        return Fit(kind, cx - len / 2f, cy - LINE_BOX / 2f, len, LINE_BOX, rot)
    }

    /** Snap an angle (degrees) to the nearest multiple of 45° when within [tol]. */
    fun snapAngle(deg: Float, tol: Float = 6f): Float {
        val k = (deg / 45f).roundToInt() * 45f
        return if (abs(deg - k) <= tol) k else deg
    }

    private fun snappedLine(a: P, b: P, kind: ShapeKind): Fit {
        val raw = Math.toDegrees(atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())).toFloat()
        val deg = snapAngle(raw)
        val len = hypot(b.x - a.x, b.y - a.y)
        val cx = (a.x + b.x) / 2f; val cy = (a.y + b.y) / 2f
        val r = Math.toRadians(deg.toDouble())
        val dx = (cos(r) * len / 2).toFloat(); val dy = (sin(r) * len / 2).toFloat()
        return lineFit(cx - dx, cy - dy, cx + dx, cy + dy, kind)
    }

    /** What shape a stroke ([points]: x, y, pressure triples) was meant to be; null for anything else. */
    fun recognize(points: FloatArray): Fit? {
        val p = pointsOf(points)
        if (p.size < 2) return null
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (q in p) { l = min(l, q.x); r = max(r, q.x); t = min(t, q.y); b = max(b, q.y) }
        val diag = hypot(r - l, b - t)
        if (diag < 16f) return null
        val len = pathLength(p)
        val gap = hypot(p.last().x - p[0].x, p.last().y - p[0].y)

        if (gap > len * 0.12f && gap > diag * 0.25f) return openShape(p, len, diag)
        return closedShape(p, diag)
    }

    private fun openShape(p: List<P>, len: Float, diag: Float): Fit? {
        val a = p.first(); val b = p.last()
        val chord = hypot(b.x - a.x, b.y - a.y)
        // Straight line: every point close to the chord, and not much longer than it.
        val maxDev = p.maxOf { distToSegment(it, a, b) }
        if (maxDev < max(chord * 0.07f, 3f) && len < chord * 1.15f) return snappedLine(a, b, ShapeKind.LINE)
        // Arrow in one stroke: a long shaft with a small head at one end.
        val v = simplify(p, diag * 0.06f)
        if (v.size < 4) return null
        var longest = 0; var longestLen = 0f
        for (i in 0 until v.size - 1) {
            val sl = hypot(v[i + 1].x - v[i].x, v[i + 1].y - v[i].y)
            if (sl > longestLen) { longestLen = sl; longest = i }
        }
        if (longestLen < len * 0.5f) return null
        val s0 = v[longest]; val s1 = v[longest + 1]
        val headReach = longestLen * 0.4f
        val after = v.subList(longest + 1, v.size)
        val before = v.subList(0, longest + 1)
        val headAtEnd = after.size >= 3 && after.all { hypot(it.x - s1.x, it.y - s1.y) <= headReach } && before.size <= 2
        val headAtStart = before.size >= 3 && before.all { hypot(it.x - s0.x, it.y - s0.y) <= headReach } && after.size <= 2
        return when {
            headAtEnd -> snappedLine(s0, s1, ShapeKind.ARROW)
            headAtStart -> snappedLine(s1, s0, ShapeKind.ARROW)
            else -> null
        }
    }

    private fun closedShape(p: List<P>, diag: Float): Fit? {
        // Orientation from the spread of the points (principal axis).
        var mx = 0.0; var my = 0.0
        for (q in p) { mx += q.x; my += q.y }
        mx /= p.size; my /= p.size
        var sxx = 0.0; var syy = 0.0; var sxy = 0.0
        for (q in p) {
            val dx = q.x - mx; val dy = q.y - my
            sxx += dx * dx; syy += dy * dy; sxy += dx * dy
        }
        var angle = 0.5 * atan2(2 * sxy, sxx - syy)
        var deg = Math.toDegrees(angle).toFloat()
        // Nearly square-on shapes are kept square-on.
        val snapped = snapAngle(deg, 10f)
        deg = if (snapped % 90f == 0f) 0f else deg
        angle = Math.toRadians(deg.toDouble())
        val ca = cos(-angle); val sa = sin(-angle)
        // Points in the shape's own frame.
        val local = p.map { q ->
            val dx = q.x - mx; val dy = q.y - my
            P((dx * ca - dy * sa).toFloat(), (dx * sa + dy * ca).toFloat())
        }
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (q in local) { l = min(l, q.x); r = max(r, q.x); t = min(t, q.y); b = max(b, q.y) }
        val w = r - l; val h = b - t
        if (w < 8f || h < 8f) return null
        val fill = abs(area(local)) / (w * h)
        val closedLoop = local + local.first()
        var corners = simplify(closedLoop, (w + h) * 0.06f).dropLast(1)
        corners = dropStraight(corners)

        fun boxFit(kind: ShapeKind): Fit {
            // Centre of the local box, back in page coordinates.
            val lcx = (l + r) / 2f; val lcy = (t + b) / 2f
            val c2 = cos(angle); val s2 = sin(angle)
            val cx = (mx + lcx * c2 - lcy * s2).toFloat()
            val cy = (my + lcx * s2 + lcy * c2).toFloat()
            return Fit(kind, cx - w / 2f, cy - h / 2f, w, h, deg)
        }

        return when {
            corners.size == 3 -> triangleFit(corners.map { lp -> toPage(lp, mx, my, angle) })
            corners.size == 4 && fill >= 0.78f -> boxFit(ShapeKind.RECTANGLE)
            corners.size == 4 && fill < 0.7f -> diamondFit(p)
            fill in 0.66f..0.9f && corners.size >= 4 -> boxFit(ShapeKind.ELLIPSE)
            fill > 0.9f -> boxFit(ShapeKind.RECTANGLE)
            else -> null
        }
    }

    private fun toPage(q: P, mx: Double, my: Double, angle: Double): P {
        val c = cos(angle); val s = sin(angle)
        return P((mx + q.x * c - q.y * s).toFloat(), (my + q.x * s + q.y * c).toFloat())
    }

    /** Drop corners where the outline carries straight on (start point in mid-edge, wobbles). */
    private fun dropStraight(c: List<P>): List<P> {
        if (c.size <= 3) return c
        val out = c.toMutableList()
        var changed = true
        while (changed && out.size > 3) {
            changed = false
            for (i in out.indices) {
                val a = out[(i - 1 + out.size) % out.size]; val m = out[i]; val b = out[(i + 1) % out.size]
                val v1x = m.x - a.x; val v1y = m.y - a.y; val v2x = b.x - m.x; val v2y = b.y - m.y
                val cosT = (v1x * v2x + v1y * v2y) / (hypot(v1x, v1y) * hypot(v2x, v2y) + 1e-6f)
                if (cosT > 0.9f) { out.removeAt(i); changed = true; break }
            }
        }
        return out
    }

    private fun area(p: List<P>): Float {
        var a = 0f
        for (i in p.indices) {
            val q = p[i]; val n = p[(i + 1) % p.size]
            a += q.x * n.y - n.x * q.y
        }
        return a / 2f
    }

    private fun diamondFit(p: List<P>): Fit {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (q in p) { l = min(l, q.x); r = max(r, q.x); t = min(t, q.y); b = max(b, q.y) }
        return Fit(ShapeKind.DIAMOND, l, t, r - l, b - t, 0f)
    }

    private fun triangleFit(v: List<P>): Fit {
        fun d(a: P, b: P) = hypot(a.x - b.x, a.y - b.y)
        // A right angle (within 12°) gives a right triangle.
        for (i in 0 until 3) {
            val rv = v[i]; var a = v[(i + 1) % 3]; var b = v[(i + 2) % 3]
            val ux = a.x - rv.x; val uy = a.y - rv.y; val wx = b.x - rv.x; val wy = b.y - rv.y
            val cosA = (ux * wx + uy * wy) / (hypot(ux, uy) * hypot(wx, wy) + 1e-6f)
            if (abs(cosA) < 0.2f) {
                // Box x runs from the right angle to b; the other leg (to a) is "up".
                var bx = b.x - rv.x; var by = b.y - rv.y
                var ax = a.x - rv.x; var ay = a.y - rv.y
                if (bx * ay - by * ax > 0) { val tmp = a; a = b; b = tmp; bx = b.x - rv.x; by = b.y - rv.y; ax = a.x - rv.x; ay = a.y - rv.y }
                val w = hypot(bx, by); val h = hypot(ax, ay)
                val rot = Math.toDegrees(atan2(by.toDouble(), bx.toDouble())).toFloat()
                val cx = rv.x + bx / 2f + ax / 2f
                val cy = rv.y + by / 2f + ay / 2f
                return Fit(ShapeKind.RIGHT_TRIANGLE, cx - w / 2f, cy - h / 2f, w, h, snapAngle(rot, 8f))
            }
        }
        // Otherwise: base = longest side, apex opposite it, drawn as an isosceles triangle.
        var bi = 0; var best = -1f
        for (i in 0 until 3) { val s = d(v[i], v[(i + 1) % 3]); if (s > best) { best = s; bi = i } }
        var p0 = v[bi]; var p1 = v[(bi + 1) % 3]; val apex = v[(bi + 2) % 3]
        // Base direction such that the apex is on the "up" side (negative local y).
        var bx = p1.x - p0.x; var by = p1.y - p0.y
        if (bx * (apex.y - p0.y) - by * (apex.x - p0.x) > 0) { val tmp = p0; p0 = p1; p1 = tmp; bx = -bx; by = -by }
        val w = hypot(bx, by)
        val ux = bx / w; val uy = by / w
        val h = abs((apex.x - p0.x) * uy - (apex.y - p0.y) * ux)
        val rot = snapAngle(Math.toDegrees(atan2(uy.toDouble(), ux.toDouble())).toFloat(), 8f)
        // Up (towards the apex) is (uy, -ux) in a y-down frame.
        val mxb = (p0.x + p1.x) / 2f; val myb = (p0.y + p1.y) / 2f
        val cx = mxb + uy * h / 2f
        val cy = myb - ux * h / 2f
        return Fit(ShapeKind.TRIANGLE, cx - w / 2f, cy - h / 2f, w, h, rot)
    }

    // ------------------------------------------------------------------ diagrams and tables

    class Diagram(
        /** Shapes that replace strokes. */
        val shapes: List<Fit>,
        /** For each shape, the stroke it was drawn as (for its colour and width). */
        val sources: List<String>,
        /** Strokes they replace (ids). */
        val replaced: Set<String>,
    )

    /**
     * Clean up a rough sketch: strokes that are shapes become shapes, a small "V" near a
     * line's end turns it into an arrow, sketched tables get straight, even, joined-up rules,
     * and boxes roughly in a row or column are lined up and given matching sizes.
     */
    fun tidyDiagram(strokes: List<Stroke>): Diagram {
        val fits = LinkedHashMap<String, Fit>()
        for (s in strokes) if (!s.tool.isHighlighter) recognize(s.points)?.let { fits[s.id] = it }
        val replaced = LinkedHashSet(fits.keys)

        // Arrow heads drawn as a separate "V" at the end of a line.
        val lines = fits.filterValues { it.kind == ShapeKind.LINE }.toMutableMap()
        for (s in strokes) {
            if (s.id in fits || s.tool.isHighlighter) continue
            val v = simplify(pointsOf(s.points), 4f)
            if (v.size != 3) continue
            val apex = v[1]
            val size = max(hypot(v[0].x - apex.x, v[0].y - apex.y), hypot(v[2].x - apex.x, v[2].y - apex.y))
            for ((id, f) in lines) {
                val e = f.ends()
                val toEnd = hypot(apex.x - e[2], apex.y - e[3])
                val toStart = hypot(apex.x - e[0], apex.y - e[1])
                if (size > f.w * 0.5f) continue
                val near = max(12f, f.w * 0.2f)
                if (toEnd < near) {
                    fits[id] = lineFit(e[0], e[1], e[2], e[3], ShapeKind.ARROW); replaced += s.id; lines.remove(id); break
                }
                if (toStart < near) {
                    fits[id] = lineFit(e[2], e[3], e[0], e[1], ShapeKind.ARROW); replaced += s.id; lines.remove(id); break
                }
            }
        }

        tidyTable(fits)
        alignBoxes(fits)
        return Diagram(fits.values.toList(), fits.keys.toList(), replaced)
    }

    private fun isHorizontal(f: Fit) = f.kind == ShapeKind.LINE && (abs(f.rotation) < 8f || abs(abs(f.rotation) - 180f) < 8f)
    private fun isVertical(f: Fit) = f.kind == ShapeKind.LINE && abs(abs(f.rotation) - 90f) < 8f

    /** Rules of a sketched table: run every rule edge to edge and space them evenly when close. */
    private fun tidyTable(fits: MutableMap<String, Fit>) {
        val hs = fits.filterValues { isHorizontal(it) }
        val vs = fits.filterValues { isVertical(it) }
        val frame = fits.entries.firstOrNull { it.value.kind == ShapeKind.RECTANGLE && it.value.rotation == 0f }
        if (hs.size + vs.size < 2 || (hs.isEmpty() || vs.isEmpty()) && frame == null) return
        val hEnds = hs.values.map { it.ends() }
        val vEnds = vs.values.map { it.ends() }
        var left = (hEnds.map { min(it[0], it[2]) } + vEnds.map { it[0] }).minOrNull() ?: return
        var right = (hEnds.map { max(it[0], it[2]) } + vEnds.map { it[0] }).maxOrNull() ?: return
        var top = (vEnds.map { min(it[1], it[3]) } + hEnds.map { it[1] }).minOrNull() ?: return
        var bottom = (vEnds.map { max(it[1], it[3]) } + hEnds.map { it[1] }).maxOrNull() ?: return
        frame?.value?.let { f -> left = f.x; right = f.x + f.w; top = f.y; bottom = f.y + f.h }
        val ys = evenly(hs.values.map { it.ends()[1] }.sorted(), top, bottom, frame != null)
        val xs = evenly(vs.values.map { it.ends()[0] }.sorted(), left, right, frame != null)
        hs.keys.sortedBy { hs.getValue(it).ends()[1] }.forEachIndexed { i, id -> fits[id] = lineFit(left, ys[i], right, ys[i]) }
        vs.keys.sortedBy { vs.getValue(it).ends()[0] }.forEachIndexed { i, id -> fits[id] = lineFit(xs[i], top, xs[i], bottom) }
    }

    /**
     * Positions of [v] (sorted) evened out when they are already roughly even (within 25% of
     * the average gap). [lo]..[hi] are the table edges; inner rules split it into equal parts.
     */
    private fun evenly(v: List<Float>, lo: Float, hi: Float, inner: Boolean): List<Float> {
        if (v.size < 2 && !inner) return v
        val all = if (inner) listOf(lo) + v + listOf(hi) else v
        val gap = (all.last() - all.first()) / (all.size - 1)
        if (gap <= 0f) return v
        for (i in 1 until all.size) if (abs(all[i] - all[i - 1] - gap) > gap * 0.25f) return v
        val even = all.indices.map { all.first() + gap * it }
        return if (inner) even.subList(1, even.size - 1) else even
    }

    /** Boxes roughly in a row share a centre line (columns likewise) and similar sizes match. */
    private fun alignBoxes(fits: MutableMap<String, Fit>) {
        val boxes = fits.filterValues { !it.kind.isLine && it.rotation == 0f }.keys.toList()
        if (boxes.size < 2) return
        fun group(key: (Fit) -> Float, size: (Fit) -> Float): List<List<String>> {
            val sorted = boxes.sortedBy { key(fits.getValue(it)) }
            val out = ArrayList<MutableList<String>>()
            for (id in sorted) {
                val f = fits.getValue(id)
                val last = out.lastOrNull()
                val ref = last?.let { fits.getValue(it.last()) }
                if (last != null && ref != null && abs(key(f) - key(ref)) < min(size(f), size(ref)) * 0.3f) last.add(id) else out += mutableListOf(id)
            }
            return out.filter { it.size > 1 }
        }
        // Rows: same centre y; matching heights when within 20%.
        for (row in group({ it.cy }, { it.h })) {
            val cy = row.map { fits.getValue(it).cy }.average().toFloat()
            val hs = row.map { fits.getValue(it).h }
            val h = if (hs.max() <= hs.min() * 1.2f) hs.average().toFloat() else null
            for (id in row) {
                val f = fits.getValue(id)
                val nh = h ?: f.h
                fits[id] = f.copy(y = cy - nh / 2f, h = nh)
            }
        }
        // Columns: same centre x; matching widths when within 20%.
        for (col in group({ it.cx }, { it.w })) {
            val cx = col.map { fits.getValue(it).cx }.average().toFloat()
            val ws = col.map { fits.getValue(it).w }
            val w = if (ws.max() <= ws.min() * 1.2f) ws.average().toFloat() else null
            for (id in col) {
                val f = fits.getValue(id)
                val nw = w ?: f.w
                fits[id] = f.copy(x = cx - nw / 2f, w = nw)
            }
        }
    }

    // ------------------------------------------------------------------ handwriting

    /**
     * Tidy handwriting: each line is levelled (its slope taken out), lines are scaled to a
     * common writing size when they are close to it, and left edges that nearly line up are
     * lined up. Returns the moved strokes (same ids).
     */
    fun tidyHandwriting(strokes: List<Stroke>): List<Stroke> {
        val lines = InkLines.group(strokes)
        if (lines.isEmpty()) return emptyList()
        // Writing size of a line: its typical letter height (not skewed by a sloping line).
        fun size(l: InkLines.Line): Float {
            val hs = l.strokes.map { it.bounds[3] - it.bounds[1] }.sorted()
            return hs[hs.size / 2]
        }
        val sizes = lines.map { size(it) }.sorted()
        val typical = max(sizes[sizes.size / 2], 1f)
        val margin = lines.minOf { it.left }
        val out = ArrayList<Stroke>()
        for (line in lines) {
            // Slope from a straight-line fit through the strokes' lowest points (the baseline).
            val xs = line.strokes.map { (it.bounds[0] + it.bounds[2]) / 2f }
            val ys = line.strokes.map { it.bounds[3] }
            val slope = if (line.strokes.size >= 3) fitSlope(xs, ys) else 0f
            val angle = atan2(slope.toDouble(), 1.0)
            val rot = if (abs(Math.toDegrees(angle)) in 0.5..20.0) -angle else 0.0
            val own = size(line)
            val scale = if (own in typical * 0.7f..typical * 1.4f && own > 0f) typical / own else 1f
            val align = abs(line.left - margin) < typical * 1.2f && abs(line.left - margin) >= 1f
            if (rot == 0.0 && abs(scale - 1f) < 0.03f && !align) continue
            // Rotate and scale about the line's baseline at its left edge.
            val mxs = xs.average().toFloat(); val mys = ys.average().toFloat()
            val ox = line.left
            val oy = mys + slope * (ox - mxs)
            val c = (cos(rot) * scale).toFloat(); val s = (sin(rot) * scale).toFloat()
            var moved = line.strokes.map { st -> InkEdit.transform(st, c, s, -s, c, ox - c * ox + s * oy, oy - s * ox - c * oy) }
            if (align) {
                // Then line its left edge up with the margin.
                val shift = margin - moved.minOf { it.bounds[0] }
                moved = moved.map { InkEdit.transform(it, 1f, 0f, 0f, 1f, shift, 0f) }
            }
            out += moved
        }
        return out
    }

    private fun fitSlope(xs: List<Float>, ys: List<Float>): Float {
        val n = xs.size
        val mx = xs.average(); val my = ys.average()
        var num = 0.0; var den = 0.0
        for (i in 0 until n) { num += (xs[i] - mx) * (ys[i] - my); den += (xs[i] - mx) * (xs[i] - mx) }
        return if (den < 1e-6) 0f else (num / den).toFloat()
    }

    /** A straight highlighter stroke from [f] (a recognised line), keeping the pen settings. */
    fun straightened(s: Stroke, f: Fit): Stroke {
        val e = f.ends()
        val n = max(2, (f.w / 6f).toInt())
        val pts = FloatArray(n * 3)
        val pressure = if (s.points.size >= 3) s.points[2] else 0.5f
        for (i in 0 until n) {
            val tt = i / (n - 1f)
            pts[i * 3] = e[0] + (e[2] - e[0]) * tt
            pts[i * 3 + 1] = e[1] + (e[3] - e[1]) * tt
            pts[i * 3 + 2] = pressure
        }
        return Stroke(s.id, s.tool, s.color, s.width, pts, s.anchorId, s.audio)
    }

    /** Is the stroke's line long enough relative to its pen to be worth straightening? */
    fun worthSnapping(f: Fit, width: Float): Boolean = !f.kind.isLine || f.w > max(24f, width * 4f)

    @Suppress("unused")
    private fun rms(v: List<Float>): Float = sqrt(v.map { it * it }.average()).toFloat()
}
