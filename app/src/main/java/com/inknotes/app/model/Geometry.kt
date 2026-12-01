package com.inknotes.app.model

import kotlin.math.max
import kotlin.math.min

/** Pure-Kotlin geometry helpers (no android.* types, so they are unit-testable). */
object Geometry {

    fun pointBounds(points: FloatArray): FloatArray {
        if (points.size < 3) return floatArrayOf(0f, 0f, 0f, 0f)
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        var i = 0
        while (i + 1 < points.size) {
            val x = points[i]
            val y = points[i + 1]
            l = min(l, x); t = min(t, y); r = max(r, x); b = max(b, y)
            i += 3
        }
        return floatArrayOf(l, t, r, b)
    }

    fun distToSegmentSq(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        var t = if (lenSq == 0f) 0f else ((px - ax) * dx + (py - ay) * dy) / lenSq
        t = t.coerceIn(0f, 1f)
        val cx = ax + t * dx - px
        val cy = ay + t * dy - py
        return cx * cx + cy * cy
    }

    /**
     * Does a circle of [radius] at (x, y) touch the stroke? Coordinates must be in the
     * stroke's own space (page space, or image-local space for anchored strokes).
     */
    fun strokeHit(stroke: Stroke, x: Float, y: Float, radius: Float): Boolean {
        val reach = radius + stroke.width / 2f
        val b = stroke.bounds
        if (x < b[0] - reach || x > b[2] + reach || y < b[1] - reach || y > b[3] + reach) return false
        val p = stroke.points
        val n = stroke.pointCount
        val reachSq = reach * reach
        if (n == 1) {
            val dx = p[0] - x
            val dy = p[1] - y
            return dx * dx + dy * dy <= reachSq
        }
        for (i in 1 until n) {
            val a = (i - 1) * 3
            val c = i * 3
            if (distToSegmentSq(x, y, p[a], p[a + 1], p[c], p[c + 1]) <= reachSq) return true
        }
        return false
    }

    /** Page -> image-local (normalised by image width). */
    fun toImageLocal(points: FloatArray, img: ImageItem): FloatArray {
        val out = points.copyOf()
        var i = 0
        while (i + 1 < out.size) {
            out[i] = (out[i] - img.x) / img.width
            out[i + 1] = (out[i + 1] - img.y) / img.width
            i += 3
        }
        return out
    }

    /** Image-local -> page. */
    fun toPage(points: FloatArray, img: ImageItem): FloatArray {
        val out = points.copyOf()
        var i = 0
        while (i + 1 < out.size) {
            out[i] = img.x + out[i] * img.width
            out[i + 1] = img.y + out[i + 1] * img.width
            i += 3
        }
        return out
    }

    /**
     * If a freshly drawn page-space stroke lies entirely on a pinned image, return the
     * stroke re-expressed in that image's local space (anchored). Otherwise return it as is.
     * The topmost matching pinned image wins.
     */
    fun anchorIfOnPinnedImage(stroke: Stroke, images: List<ImageItem>): Stroke {
        if (stroke.anchorId != null) return stroke
        val b = stroke.bounds
        for (i in images.indices.reversed()) {
            val img = images[i]
            if (!img.pinned || img.width <= 0f) continue
            if (img.containsRect(b[0], b[1], b[2], b[3])) {
                return stroke.withAnchor(img.id, toImageLocal(stroke.points, img), stroke.width / img.width)
            }
        }
        return stroke
    }

    fun translated(points: FloatArray, dx: Float, dy: Float): FloatArray {
        val out = points.copyOf()
        var i = 0
        while (i + 1 < out.size) {
            out[i] += dx
            out[i + 1] += dy
            i += 3
        }
        return out
    }

    /**
     * Move all content by (dx, dy). Ink anchored to pictures moves with its picture, so only
     * free strokes are rewritten.
     */
    fun translateContent(doc: NoteDocument, dx: Float, dy: Float) {
        if (dx == 0f && dy == 0f) return
        for (i in doc.strokes.indices) {
            val s = doc.strokes[i]
            if (s.anchorId == null) {
                doc.strokes[i] = Stroke(s.id, s.tool, s.color, s.width, translated(s.points, dx, dy))
            }
        }
        for (img in doc.images) { img.x += dx; img.y += dy }
        for (t in doc.texts) { t.x += dx; t.y += dy }
    }

    /** Scale an image about a fixed point (fx, fy), keeping its aspect ratio. */
    fun scaleImageAbout(img: ImageItem, factor: Float, fx: Float, fy: Float, minWidth: Float, maxWidth: Float) {
        val newW = (img.width * factor).coerceIn(minWidth, maxWidth)
        val f = newW / img.width
        val aspect = img.aspect
        img.x = fx - (fx - img.x) * f
        img.y = fy - (fy - img.y) * f
        img.width = newW
        img.height = newW * aspect
    }
}
