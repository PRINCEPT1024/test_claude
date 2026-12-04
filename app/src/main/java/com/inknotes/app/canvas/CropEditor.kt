package com.inknotes.app.canvas

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import com.inknotes.app.model.CropMask
import com.inknotes.app.model.CropMath
import com.inknotes.app.model.CropShape
import com.inknotes.app.model.ImageItem
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class CropMode { RECT, OVAL, CIRCLE, FREEHAND }

/**
 * Choosing the crop of one picture: drag the corners/edges of a rectangle, oval or circle
 * (or drag inside it to move it, or drag across the picture to start a new one), or draw a
 * closed outline freehand. Works in the picture's unit square, so rotated and stretched
 * pictures behave naturally. Nothing changes in the note until the canvas applies [region].
 */
internal class CropEditor(val image: ImageItem, private val density: Float, initial: CropMask?) {

    /** Converts between screen pixels and the picture's unit square. */
    interface Mapper {
        fun toUnit(sx: Float, sy: Float, out: FloatArray)
        /** Unit square -> screen. */
        val unitToScreen: Matrix
        /** Screen pixels per unit across / down the picture. */
        val pxPerU: Float
        val pxPerV: Float
    }

    var mode: CropMode = when (initial?.shape) {
        CropShape.OVAL -> CropMode.OVAL
        CropShape.FREEFORM -> CropMode.FREEHAND
        else -> CropMode.RECT
    }
        private set

    /** The crop being chosen; null keeps the whole picture. */
    var region: CropMask? = initial
        private set

    private enum class Drag { NONE, CORNER, EDGE, MOVE, NEW, DRAW }

    private var drag = Drag.NONE
    private var dragIndex = 0
    private var startRegion: CropMask? = null
    private var startBounds = FULL
    private var anchorU = 0f
    private var anchorV = 0f
    private var grabDu = 0f
    private var grabDv = 0f
    private var downU = 0f
    private var downV = 0f
    private var downX = 0f
    private var downY = 0f
    private var live = FloatArray(512)
    private var liveSize = 0

    private val p = FloatArray(2)
    private val q = FloatArray(8)
    private val path = Path()

    private val touchRadius = 24f * density
    private val minPx = 24f * density

    private val outlineUnder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f * density; color = Color.argb(200, 255, 255, 255)
    }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f * density; color = ACCENT
        pathEffect = DashPathEffect(floatArrayOf(8f * density, 5f * density), 0f)
    }
    private val livePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * density; color = ACCENT
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * density; color = ACCENT
    }

    // ------------------------------------------------------------------ mode & region

    fun setMode(m: CropMode) {
        if (m == mode) return
        mode = m
        val b = region?.bounds ?: FULL
        region = when (m) {
            CropMode.RECT -> CropMask.rect(b[0], b[1], b[2], b[3]).takeUnless { it.coversWholePicture }
            CropMode.OVAL -> CropMask.box(CropShape.OVAL, b)
            CropMode.CIRCLE -> CropMask.box(CropShape.OVAL, CropMath.squareIn(b, image.width, image.height))
            CropMode.FREEHAND -> region // keep showing it until a new outline is drawn
        }
    }

    /** Back to the whole picture (in the current mode's shape). */
    fun reset() {
        liveSize = 0
        region = when (mode) {
            CropMode.RECT, CropMode.FREEHAND -> null
            CropMode.OVAL -> CropMask.box(CropShape.OVAL, FULL)
            CropMode.CIRCLE -> CropMask.box(CropShape.OVAL, CropMath.squareIn(FULL, image.width, image.height))
        }
    }

    /** What to show right now (the outline being drawn, while drawing). */
    fun previewMask(): CropMask? {
        if (drag == Drag.DRAW && liveSize >= 6) {
            CropMask.freeform(live.copyOf(liveSize), simplify = false)?.let { return it }
        }
        return region
    }

    private val bounds: FloatArray get() = region?.bounds ?: FULL

    private fun setBox(b: FloatArray) {
        if (b[2] - b[0] < MIN_UNIT || b[3] - b[1] < MIN_UNIT) return // never crop to nothing
        val shape = if (mode == CropMode.OVAL || mode == CropMode.CIRCLE) CropShape.OVAL else CropShape.RECT
        region = CropMask.box(shape, b).takeUnless { it.coversWholePicture }
    }

    private fun minU(m: Mapper) = min(0.5f, minPx / max(m.pxPerU, 1f))
    private fun minV(m: Mapper) = min(0.5f, minPx / max(m.pxPerV, 1f))

    // ------------------------------------------------------------------ touch

    /** Start a drag at a screen point. False when it isn't for the crop (the canvas pans). */
    fun down(sx: Float, sy: Float, m: Mapper): Boolean {
        m.toUnit(sx, sy, p)
        val u = p[0]
        val v = p[1]
        downU = u; downV = v; downX = sx; downY = sy
        startRegion = region
        val slopU = touchRadius / max(m.pxPerU, 1f)
        val slopV = touchRadius / max(m.pxPerV, 1f)
        val onPicture = u >= -slopU && v >= -slopV && u <= 1f + slopU && v <= 1f + slopV

        if (mode == CropMode.FREEHAND) {
            if (!onPicture) return false
            liveSize = 0
            addLive(u, v)
            drag = Drag.DRAW
            return true
        }

        val b = bounds
        startBounds = b
        // Corners: the opposite corner stays put.
        val corners = floatArrayOf(b[0], b[1], b[2], b[1], b[2], b[3], b[0], b[3])
        for (i in 0 until 4) {
            if (screenDist(corners[2 * i], corners[2 * i + 1], sx, sy, m) <= touchRadius) {
                drag = Drag.CORNER
                val o = (i + 2) % 4
                anchorU = corners[2 * o]; anchorV = corners[2 * o + 1]
                grabDu = corners[2 * i] - u; grabDv = corners[2 * i + 1] - v
                return true
            }
        }
        // Edges (not for circles, which must stay round).
        if (mode != CropMode.CIRCLE) {
            val cu = (b[0] + b[2]) / 2f
            val cv = (b[1] + b[3]) / 2f
            val edges = floatArrayOf(b[0], cv, cu, b[1], b[2], cv, cu, b[3])
            for (i in 0 until 4) {
                if (screenDist(edges[2 * i], edges[2 * i + 1], sx, sy, m) <= touchRadius) {
                    drag = Drag.EDGE
                    dragIndex = i
                    grabDu = edges[2 * i] - u; grabDv = edges[2 * i + 1] - v
                    return true
                }
            }
        }
        if (u in b[0]..b[2] && v in b[1]..b[3] && region != null) {
            drag = Drag.MOVE
            return true
        }
        if (onPicture) {
            drag = Drag.NEW
            anchorU = u.coerceIn(0f, 1f); anchorV = v.coerceIn(0f, 1f)
            grabDu = 0f; grabDv = 0f
            return true
        }
        return false
    }

    fun move(sx: Float, sy: Float, m: Mapper) {
        m.toUnit(sx, sy, p)
        val u = p[0]
        val v = p[1]
        when (drag) {
            Drag.DRAW -> {
                val i = liveSize - 2
                if (i >= 0 && hypot((u - live[i]) * m.pxPerU, (v - live[i + 1]) * m.pxPerV) < 2f * density) return
                addLive(u, v)
            }
            Drag.NEW, Drag.CORNER -> {
                // A tap on the picture shouldn't replace the crop with a tiny one.
                if (drag == Drag.NEW && hypot(sx - downX, sy - downY) < 8f * density) return
                val pu = u + grabDu
                val pv = v + grabDv
                setBox(
                    if (mode == CropMode.CIRCLE) {
                        CropMath.squareFromAnchor(anchorU, anchorV, pu, pv, image.width, image.height, minPx / max(m.pxPerU / image.width, 1e-3f))
                    } else {
                        CropMath.fromAnchor(anchorU, anchorV, pu, pv, minU(m), minV(m))
                    }
                )
            }
            Drag.EDGE -> {
                val value = if (dragIndex == 0 || dragIndex == 2) u + grabDu else v + grabDv
                setBox(CropMath.withEdge(startBounds, dragIndex, value, minU(m), minV(m)))
            }
            Drag.MOVE -> setBox(CropMath.moved(startBounds, u - downU, v - downV))
            Drag.NONE -> Unit
        }
    }

    /** Finish the drag. */
    fun up(m: Mapper) {
        if (drag == Drag.DRAW) {
            // Close the outline; too small (or just a tap) keeps the previous crop.
            val minArea = minU(m) * minV(m)
            CropMask.freeform(live.copyOf(liveSize), simplify = true, minArea = minArea)?.let { region = it }
            liveSize = 0
        }
        drag = Drag.NONE
    }

    /** Abandon the drag (e.g. a second finger turned it into a zoom). */
    fun cancelDrag() {
        if (drag != Drag.NONE) region = startRegion
        liveSize = 0
        drag = Drag.NONE
    }

    private fun addLive(u: Float, v: Float) {
        if (liveSize + 2 > live.size) live = live.copyOf(live.size * 2)
        live[liveSize++] = u.coerceIn(0f, 1f)
        live[liveSize++] = v.coerceIn(0f, 1f)
    }

    private fun screenDist(u: Float, v: Float, sx: Float, sy: Float, m: Mapper): Float {
        q[0] = u; q[1] = v
        m.unitToScreen.mapPoints(q, 0, q, 0, 1)
        return hypot(q[0] - sx, q[1] - sy)
    }

    // ------------------------------------------------------------------ drawing

    /** Outline and handles, in screen coordinates. */
    fun drawOverlay(canvas: Canvas, m: Mapper) {
        val matrix = m.unitToScreen
        if (drag == Drag.DRAW && liveSize >= 4) {
            path.rewind()
            path.moveTo(live[0], live[1])
            for (i in 2 until liveSize step 2) path.lineTo(live[i], live[i + 1])
            path.transform(matrix)
            canvas.drawPath(path, outlineUnder)
            canvas.drawPath(path, livePaint)
            return
        }
        val mask = region ?: CropMask.rect(0f, 0f, 1f, 1f)
        CropPaths.build(mask, path)
        path.transform(matrix)
        canvas.drawPath(path, outlineUnder)
        canvas.drawPath(path, outline)
        if (mode == CropMode.FREEHAND) return

        val b = mask.bounds
        // For ovals, a light frame shows where the corner handles act.
        if (mask.shape == CropShape.OVAL) {
            path.rewind()
            path.addRect(b[0], b[1], b[2], b[3], Path.Direction.CW)
            path.transform(matrix)
            canvas.drawPath(path, outline)
        }
        val cu = (b[0] + b[2]) / 2f
        val cv = (b[1] + b[3]) / 2f
        val r = 9f * density
        drawHandles(canvas, matrix, floatArrayOf(b[0], b[1], b[2], b[1], b[2], b[3], b[0], b[3]), r)
        if (mode != CropMode.CIRCLE) {
            drawHandles(canvas, matrix, floatArrayOf(b[0], cv, cu, b[1], b[2], cv, cu, b[3]), r * 0.75f)
        }
    }

    private fun drawHandles(canvas: Canvas, matrix: Matrix, pts: FloatArray, r: Float) {
        matrix.mapPoints(pts)
        for (i in pts.indices step 2) {
            canvas.drawCircle(pts[i], pts[i + 1], r, handleFill)
            canvas.drawCircle(pts[i], pts[i + 1], r, handleRing)
        }
    }

    companion object {
        private val FULL = floatArrayOf(0f, 0f, 1f, 1f)
        private const val MIN_UNIT = 0.01f
        private val ACCENT = Color.rgb(0x1E, 0x88, 0xE5)
    }
}
