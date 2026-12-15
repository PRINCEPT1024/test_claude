package com.inknotes.app.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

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
     * stroke's own space (for anchored ink, convert with [anchoredToPage] first).
     */
    /** How far (x, y) is from the edge of [stroke]'s ink (0 when on it). */
    fun strokeDistance(stroke: Stroke, x: Float, y: Float): Float {
        val p = stroke.points
        val n = stroke.pointCount
        if (n == 0) return Float.MAX_VALUE
        var best = Float.MAX_VALUE
        if (n == 1) {
            val dx = p[0] - x
            val dy = p[1] - y
            best = dx * dx + dy * dy
        }
        for (i in 1 until n) {
            val a = (i - 1) * 3
            val c = i * 3
            best = minOf(best, distToSegmentSq(x, y, p[a], p[a + 1], p[c], p[c + 1]))
        }
        return (kotlin.math.sqrt(best) - stroke.width / 2f).coerceAtLeast(0f)
    }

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

    // ------------------------------------------------------------------ rotation

    /** Rotate (x, y) about (cx, cy) by [degrees] clockwise (y axis points down, like Canvas). */
    fun rotatePoint(x: Float, y: Float, cx: Float, cy: Float, degrees: Float, out: FloatArray = FloatArray(2)): FloatArray {
        if (degrees == 0f) {
            out[0] = x; out[1] = y; return out
        }
        val r = Math.toRadians(degrees.toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        val dx = x - cx
        val dy = y - cy
        out[0] = cx + dx * c - dy * s
        out[1] = cy + dx * s + dy * c
        return out
    }

    /** Page point -> box-local point (relative to the unrotated top-left). */
    fun toLocal(
        px: Float, py: Float, x: Float, y: Float, w: Float, h: Float, rotation: Float,
        out: FloatArray = FloatArray(2),
    ): FloatArray {
        rotatePoint(px, py, x + w / 2f, y + h / 2f, -rotation, out)
        out[0] -= x
        out[1] -= y
        return out
    }

    /** Box-local point -> page point. */
    fun localToPage(
        lx: Float, ly: Float, x: Float, y: Float, w: Float, h: Float, rotation: Float,
        out: FloatArray = FloatArray(2),
    ): FloatArray = rotatePoint(x + lx, y + ly, x + w / 2f, y + h / 2f, rotation, out)

    fun normalizeDegrees(d: Float): Float {
        var r = d % 360f
        if (r < 0f) r += 360f
        return if (r >= 360f) 0f else r
    }

    /** Snap to the nearest right angle when within [tolerance] degrees of it. */
    fun snapRotation(d: Float, tolerance: Float = 5f): Float {
        val n = normalizeDegrees(d)
        val nearest = round(n / 90f) * 90f
        return if (abs(n - nearest) <= tolerance) normalizeDegrees(nearest) else n
    }

    /**
     * New top-left for a box resized from (w, h) to (newW, newH) such that the anchor point at
     * fraction (ax, ay) of the box (e.g. 0,0 = top-left corner) stays where it is on the page,
     * even when the box is rotated.
     */
    fun resizeKeepingAnchor(
        x: Float, y: Float, w: Float, h: Float, rotation: Float,
        newW: Float, newH: Float, ax: Float, ay: Float,
    ): FloatArray {
        val anchor = localToPage(ax * w, ay * h, x, y, w, h, rotation)
        val off = rotatePoint(ax * newW - newW / 2f, ay * newH - newH / 2f, 0f, 0f, rotation)
        val cx = anchor[0] - off[0]
        val cy = anchor[1] - off[1]
        return floatArrayOf(cx - newW / 2f, cy - newH / 2f)
    }

    /** New top-left of a (w × h) box after rotating it by [delta] degrees about (fx, fy). */
    fun rotateBoxAbout(x: Float, y: Float, w: Float, h: Float, delta: Float, fx: Float, fy: Float): FloatArray {
        val c = rotatePoint(x + w / 2f, y + h / 2f, fx, fy, delta)
        return floatArrayOf(c[0] - w / 2f, c[1] - h / 2f)
    }

    /** Axis-aligned bounds of a rotated box: [left, top, right, bottom]. */
    fun rotatedBounds(x: Float, y: Float, w: Float, h: Float, rotation: Float): FloatArray {
        if (rotation == 0f) return floatArrayOf(x, y, x + w, y + h)
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        val p = FloatArray(2)
        for ((lx, ly) in arrayOf(0f to 0f, w to 0f, 0f to h, w to h)) {
            localToPage(lx, ly, x, y, w, h, rotation, p)
            l = min(l, p[0]); t = min(t, p[1]); r = max(r, p[0]); b = max(b, p[1])
        }
        return floatArrayOf(l, t, r, b)
    }

    // ------------------------------------------------------------------ ink on pictures
    //
    // Anchored ink is stored in the picture's unit square: u = local x / width,
    // v = local y / height, and its width divided by sqrt(width × height). So the ink
    // stretches, moves and rotates with the picture, and its thickness follows the
    // picture's overall scale.

    /** Does the whole stroke lie on the visible part of the picture (inside its crop)? */
    fun isOnImage(points: FloatArray, img: ImageItem): Boolean {
        val p = FloatArray(2)
        val crop = img.crop
        var i = 0
        while (i + 1 < points.size) {
            toLocal(points[i], points[i + 1], img.x, img.y, img.width, img.height, img.rotation, p)
            if (p[0] < 0f || p[1] < 0f || p[0] > img.width || p[1] > img.height) return false
            if (crop != null && !crop.contains(p[0] / img.width, p[1] / img.height)) return false
            i += 3
        }
        return true
    }

    /**
     * If a freshly drawn page-space stroke lies entirely on a pinned picture, return it
     * anchored to that picture (topmost wins). Otherwise return it unchanged.
     */
    fun anchorIfOnPinnedImage(stroke: Stroke, images: List<ImageItem>): Stroke {
        if (stroke.anchorId != null) return stroke
        for (i in images.indices.reversed()) {
            val img = images[i]
            if (!img.pinned || img.width <= 0f || img.height <= 0f) continue
            if (!isOnImage(stroke.points, img)) continue
            return anchorTo(stroke, img)
        }
        return stroke
    }

    /** A page-space stroke expressed in [img]'s unit square, attached to it. */
    fun anchorTo(stroke: Stroke, img: ImageItem): Stroke {
        val out = stroke.points.copyOf()
        val p = FloatArray(2)
        var j = 0
        while (j + 1 < out.size) {
            toLocal(out[j], out[j + 1], img.x, img.y, img.width, img.height, img.rotation, p)
            out[j] = p[0] / img.width
            out[j + 1] = p[1] / img.height
            j += 3
        }
        return stroke.withAnchor(img.id, out, stroke.width / sqrt(img.width * img.height))
    }

    /** Page-space copy of an anchored stroke (for hit-testing). */
    fun anchoredToPage(stroke: Stroke, img: ImageItem): Stroke {
        val out = stroke.points.copyOf()
        val p = FloatArray(2)
        var j = 0
        while (j + 1 < out.size) {
            localToPage(out[j] * img.width, out[j + 1] * img.height, img.x, img.y, img.width, img.height, img.rotation, p)
            out[j] = p[0]
            out[j + 1] = p[1]
            j += 3
        }
        return Stroke(stroke.id, stroke.tool, stroke.color, stroke.width * sqrt(img.width * img.height), out, audio = stroke.audio)
    }

    /**
     * Version 1 files stored anchored ink as (x / width, y / width) with width / width.
     * Convert to the current unit-square form.
     */
    fun migrateAnchoredV1(stroke: Stroke, img: ImageItem): Stroke {
        if (img.width <= 0f || img.height <= 0f) return stroke
        val ratio = img.width / img.height
        val out = stroke.points.copyOf()
        var j = 1
        while (j < out.size) {
            out[j] *= ratio
            j += 3
        }
        return stroke.withAnchor(stroke.anchorId, out, stroke.width * sqrt(ratio))
    }

    // ------------------------------------------------------------------ moving & scaling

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
                doc.strokes[i] = Stroke(s.id, s.tool, s.color, s.width, translated(s.points, dx, dy), audio = s.audio)
            }
        }
        for (img in doc.images) { img.x += dx; img.y += dy }
        for (t in doc.texts) { t.x += dx; t.y += dy }
        for (sh in doc.shapes) { sh.x += dx; sh.y += dy }
    }

    /** Scale a picture or shape about a fixed point (fx, fy), keeping its aspect ratio. */
    fun scaleBoxAbout(img: BoxObject, factor: Float, fx: Float, fy: Float, minWidth: Float, maxWidth: Float) {
        val newW = (img.width * factor).coerceIn(minWidth, maxWidth)
        val f = newW / img.width
        val aspect = img.aspect
        img.x = fx - (fx - img.x) * f
        img.y = fy - (fy - img.y) * f
        img.width = newW
        img.height = newW * aspect
    }
}
