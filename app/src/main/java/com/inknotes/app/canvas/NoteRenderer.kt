package com.inknotes.app.canvas

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.ColorUtils
import com.inknotes.app.model.CropMask
import com.inknotes.app.model.DarkInk
import com.inknotes.app.model.TextAlign
import com.inknotes.app.model.Geometry
import com.inknotes.app.model.ImageItem
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.PageBackground
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.PaperColors
import com.inknotes.app.model.Stroke
import com.inknotes.app.model.StrokeTool
import com.inknotes.app.model.TextItem
import com.inknotes.app.model.TextSpan
import com.inknotes.app.text.RichText
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Supplies decoded bitmaps for image items, keyed by file name. */
fun interface BitmapProvider {
    fun bitmapFor(fileName: String): Bitmap?
}

/**
 * Draws note content in page coordinates. The caller sets up the page->screen transform.
 *
 * Layer order (bottom to top):
 *   paper -> pinned pictures (+ ink written on them) -> pinned shapes -> pinned text -> free ink
 *   -> unpinned pictures (+ their ink) -> unpinned shapes -> unpinned text
 *
 * Unpinned pictures float above everything so they can be grabbed and arranged; once pinned
 * they sink into the page and can be written over.
 *
 * Not thread-safe: use one instance per thread.
 */
class NoteRenderer {

    /** Paper shown before a note has loaded. */
    val paperColor = PaperColors.DEFAULT

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    /** Fills a crop outline with the picture, so its edge is anti-aliased (a clip is not). */
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val maskPath = Path()
    private val maskMatrix = Matrix()
    private val shaderMatrix = Matrix()
    private val bitmapRect = RectF()
    private val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.LTGRAY }
    private val linePaint = Paint().apply { strokeWidth = 0f }
    private var linePaper = 0
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val tmpRect = RectF()
    private val shapePainter = ShapePainter()

    val deskColor = Color.rgb(0xE4, 0xE6, 0xEA)
    private val shadowPaint = Paint().apply { color = Color.argb(40, 0, 0, 0) }
    private val pageNumberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x75, 0x75, 0x75)
        textSize = 14f
        textAlign = Paint.Align.CENTER
    }

    private class CachedLayout(
        val text: String, val spans: List<TextSpan>, val width: Int, val size: Float, val color: Int,
        val dark: Boolean, val align: TextAlign, val layout: StaticLayout,
    )

    /**
     * Show pages dark: paper, pen ink, text and shapes get brightness-inverted colours
     * ([DarkInk]). Pictures, highlighter and ink written on pictures keep their colours.
     * Display only: the note itself is unchanged.
     */
    var darkPages = false

    /** Strokes drawn elsewhere for now (ink being moved with the lasso). */
    var hiddenStrokeIds: Set<String> = emptySet()

    /** Colour to draw free ink with. */
    fun inkColor(tool: StrokeTool, color: Int): Int =
        if (darkPages && tool == StrokeTool.PEN) DarkInk.map(color) else color

    private fun displayPaper(doc: NoteDocument): Int =
        if (darkPages) DarkInk.paper(doc.paperColor) else doc.paperColor

    private val displayDesk: Int get() = if (darkPages) DarkInk.DESK else deskColor

    /** Text box currently open in the on-canvas editor; it is drawn by the editor instead. */
    var hiddenTextId: String? = null

    /** Picture being cropped; the crop editor draws it instead. */
    var croppingImageId: String? = null
    private val layoutCache = HashMap<String, CachedLayout>()

    // ---------------------------------------------------------------- paper

    /** Fill with the note's paper colour and draw its ruling/grid/dots. */
    fun drawPaper(canvas: Canvas, style: PageBackground, visible: RectF, color: Int) {
        canvas.drawColor(color)
        if (color != linePaper) {
            linePaper = color
            linePaint.color = lineColorFor(color)
        }
        val spacing = LINE_SPACING
        when (style) {
            PageBackground.PLAIN -> Unit
            PageBackground.RULED -> {
                var y = floor(visible.top / spacing) * spacing
                while (y <= visible.bottom) {
                    canvas.drawLine(visible.left, y, visible.right, y, linePaint)
                    y += spacing
                }
            }
            PageBackground.GRID -> {
                var y = floor(visible.top / spacing) * spacing
                while (y <= visible.bottom) {
                    canvas.drawLine(visible.left, y, visible.right, y, linePaint); y += spacing
                }
                var x = floor(visible.left / spacing) * spacing
                while (x <= visible.right) {
                    canvas.drawLine(x, visible.top, x, visible.bottom, linePaint); x += spacing
                }
            }
            PageBackground.DOTS -> {
                linePaint.style = Paint.Style.FILL
                val r = 1.6f
                val cols = ceil((visible.width()) / spacing).toInt() + 1
                val rows = ceil((visible.height()) / spacing).toInt() + 1
                if (cols * rows < 40_000) {
                    var y = floor(visible.top / spacing) * spacing
                    while (y <= visible.bottom) {
                        var x = floor(visible.left / spacing) * spacing
                        while (x <= visible.right) {
                            canvas.drawCircle(x, y, r, linePaint); x += spacing
                        }
                        y += spacing
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- layers

    /**
     * Everything that is "stuck" to the page. In page mode this draws [pageCount] sheets on a
     * grey desk, each clipped so content never spills into the gaps.
     */
    fun drawPageLayer(
        canvas: Canvas, doc: NoteDocument, bitmaps: BitmapProvider, visible: RectF,
        pageCount: Int = 1, showPageNumbers: Boolean = true,
    ) {
        val layout = doc.layout
        if (!layout.isPaged) {
            drawPaper(canvas, doc.background, visible, displayPaper(doc))
            drawContent(canvas, doc, bitmaps)
            return
        }
        canvas.drawColor(displayDesk)
        forEachVisiblePage(layout, pageCount, visible) { index, page ->
            tmpRect.set(page)
            tmpRect.offset(0f, 3f)
            canvas.drawRect(tmpRect, shadowPaint)
            canvas.save()
            canvas.clipRect(page)
            tmpRect.setIntersect(page, visible)
            drawPaper(canvas, doc.background, tmpRect, displayPaper(doc))
            drawContent(canvas, doc, bitmaps)
            canvas.restore()
            if (showPageNumbers) {
                canvas.drawText("${index + 1} / $pageCount", page.centerX(), page.bottom + 26f, pageNumberPaint)
            }
        }
    }

    /** Pinned pictures (with their ink), pinned text and free ink — no paper. */
    fun drawContent(canvas: Canvas, doc: NoteDocument, bitmaps: BitmapProvider) {
        for (img in doc.images) if (img.pinned && img.id != croppingImageId) drawImageWithInk(canvas, doc, img, bitmaps)
        for (sh in doc.shapes) if (sh.pinned) shapePainter.draw(canvas, sh, darkPages)
        for (t in doc.texts) if (t.pinned && t.id != hiddenTextId) drawText(canvas, t)
        for (s in doc.strokes) if (s.anchorId == null && s.id !in hiddenStrokeIds) drawStroke(canvas, s)
    }

    /** Calls [block] with each sheet that intersects [visible]. The RectF is reused. */
    inline fun forEachVisiblePage(layout: PageLayout, pageCount: Int, visible: RectF, block: (Int, RectF) -> Unit) {
        if (!layout.isPaged) return
        val first = layout.pageIndexAt(visible.top).coerceIn(0, pageCount - 1)
        val last = layout.pageIndexAt(visible.bottom).coerceIn(0, pageCount - 1)
        val page = RectF()
        for (i in first..last) {
            val top = layout.pageTop(i)
            page.set(0f, top, layout.width, top + layout.height)
            if (RectF.intersects(page, visible)) block(i, page)
        }
    }

    /** Number of sheets that contain content (at least 1). */
    fun contentPageCount(doc: NoteDocument): Int {
        val b = contentBounds(doc) ?: return 1
        return doc.layout.pageIndexAt(b.bottom - 1f) + 1
    }

    /** Unpinned pictures, shapes and text boxes, which float above the page (text on top). */
    fun drawFloatingLayer(canvas: Canvas, doc: NoteDocument, bitmaps: BitmapProvider) {
        for (img in doc.images) if (!img.pinned && img.id != croppingImageId) drawImageWithInk(canvas, doc, img, bitmaps)
        for (sh in doc.shapes) if (!sh.pinned) shapePainter.draw(canvas, sh, darkPages)
        for (t in doc.texts) if (!t.pinned && t.id != hiddenTextId) drawText(canvas, t)
    }

    fun drawImageWithInk(canvas: Canvas, doc: NoteDocument, img: ImageItem, bitmaps: BitmapProvider) =
        drawImageWithInk(canvas, doc, img, bitmaps, img.crop)

    /**
     * Draw a picture and the ink written on it, showing only what is inside [mask] (null:
     * the whole picture), at [alpha] (the crop editor dims the parts being cut away).
     */
    fun drawImageWithInk(
        canvas: Canvas, doc: NoteDocument, img: ImageItem, bitmaps: BitmapProvider, mask: CropMask?, alpha: Int = 255,
    ) {
        val saved = canvas.save()
        if (img.rotation != 0f) canvas.rotate(img.rotation, img.x + img.width / 2f, img.y + img.height / 2f)
        tmpRect.set(img.x, img.y, img.x + img.width, img.y + img.height)
        if (alpha < 255) canvas.saveLayerAlpha(tmpRect, alpha)
        val bmp = bitmaps.bitmapFor(img.fileName)
        if (mask == null) {
            if (bmp != null) canvas.drawBitmap(bmp, null, tmpRect, imagePaint)
            else canvas.drawRect(tmpRect, placeholderPaint)
        } else {
            cropPath(mask, img, maskPath)
            if (bmp != null) {
                bitmapRect.set(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
                shaderMatrix.setRectToRect(bitmapRect, tmpRect, Matrix.ScaleToFit.FILL)
                val shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                shader.setLocalMatrix(shaderMatrix)
                maskPaint.shader = shader
                canvas.drawPath(maskPath, maskPaint)
                maskPaint.shader = null
            } else {
                canvas.drawPath(maskPath, placeholderPaint)
            }
        }

        // Ink written on the picture, stored in its unit square: map it onto the current
        // (possibly stretched) box; the pen width follows the picture's overall scale.
        var clipped = false
        for (s in doc.strokes) {
            if (s.anchorId != img.id || s.id in hiddenStrokeIds) continue
            if (!clipped) {
                if (mask == null) canvas.clipRect(tmpRect) else canvas.clipPath(maskPath)
                clipped = true
            }
            drawAnchoredStroke(canvas, s, img)
        }
        canvas.restoreToCount(saved)
    }

    /** Page-space outline (before rotation) of [mask] on [img]. */
    fun cropPath(mask: CropMask, img: ImageItem, out: Path) {
        CropPaths.build(mask, out)
        maskMatrix.setScale(img.width, img.height)
        maskMatrix.postTranslate(img.x, img.y)
        out.transform(maskMatrix)
    }

    private val anchorMatrix = Matrix()
    private val anchorPath = Path()
    private var mappedPoints = FloatArray(0)

    private fun drawAnchoredStroke(canvas: Canvas, s: Stroke, img: ImageItem) {
        val n = s.pointCount
        if (n == 0) return
        val penScale = sqrt(img.width * img.height)
        val width = s.width * penScale
        if (n >= 2 && (s.tool == StrokeTool.HIGHLIGHTER || s.uniformPressure)) {
            val local = (s.renderCache as? Path) ?: buildSmoothPath(s.points, n).also { s.renderCache = it }
            anchorMatrix.setScale(img.width, img.height)
            anchorMatrix.postTranslate(img.x, img.y)
            local.transform(anchorMatrix, anchorPath)
            drawInk(canvas, s.tool, s.color, width, s.points, n, anchorPath)
        } else {
            if (mappedPoints.size < s.points.size) mappedPoints = FloatArray(s.points.size)
            val src = s.points
            var i = 0
            while (i + 2 < src.size) {
                mappedPoints[i] = img.x + src[i] * img.width
                mappedPoints[i + 1] = img.y + src[i + 1] * img.height
                mappedPoints[i + 2] = src[i + 2]
                i += 3
            }
            drawInk(canvas, s.tool, s.color, width, mappedPoints, n)
        }
    }

    // ---------------------------------------------------------------- ink

    fun drawStroke(canvas: Canvas, s: Stroke) {
        val path = if (s.pointCount >= 2 && (s.tool == StrokeTool.HIGHLIGHTER || s.uniformPressure)) {
            (s.renderCache as? Path) ?: buildSmoothPath(s.points, s.pointCount).also { s.renderCache = it }
        } else null
        drawInk(canvas, s.tool, inkColor(s.tool, s.color), s.width, s.points, s.pointCount, path)
    }

    /**
     * Draws a stroke from raw packed points. If [path] is given it is used for a constant-width
     * stroke; otherwise pen strokes are drawn segment by segment with pressure-based width.
     */
    fun drawInk(
        canvas: Canvas, tool: StrokeTool, color: Int, width: Float,
        pts: FloatArray, n: Int, path: Path? = null,
    ) {
        if (n <= 0) return
        strokePaint.color = color
        if (n == 1) {
            strokePaint.style = Paint.Style.FILL
            canvas.drawCircle(pts[0], pts[1], width * widthFactor(tool, pts[2]) / 2f, strokePaint)
            strokePaint.style = Paint.Style.STROKE
            return
        }
        val uniform = tool == StrokeTool.HIGHLIGHTER || isUniform(pts, n)
        if (uniform) {
            strokePaint.strokeWidth = width * widthFactor(tool, pts[2])
            canvas.drawPath(path ?: buildSmoothPath(pts, n), strokePaint)
        } else {
            for (i in 1 until n) {
                val a = (i - 1) * 3
                val b = i * 3
                strokePaint.strokeWidth = width * widthFactor(tool, (pts[a + 2] + pts[b + 2]) * 0.5f)
                canvas.drawLine(pts[a], pts[a + 1], pts[b], pts[b + 1], strokePaint)
            }
        }
    }

    private fun isUniform(pts: FloatArray, n: Int): Boolean {
        val p0 = pts[2]
        for (i in 1 until n) if (kotlin.math.abs(pts[i * 3 + 2] - p0) > 0.02f) return false
        return true
    }

    private fun widthFactor(tool: StrokeTool, pressure: Float): Float =
        if (tool == StrokeTool.HIGHLIGHTER) 1f else 0.35f + 0.65f * pressure.coerceIn(0f, 1f)

    /** Quadratic smoothing through segment midpoints. */
    private fun buildSmoothPath(pts: FloatArray, n: Int): Path {
        val path = Path()
        path.moveTo(pts[0], pts[1])
        if (n == 2) {
            path.lineTo(pts[3], pts[4]); return path
        }
        for (i in 1 until n - 1) {
            val x = pts[i * 3]
            val y = pts[i * 3 + 1]
            val nx = pts[(i + 1) * 3]
            val ny = pts[(i + 1) * 3 + 1]
            path.quadTo(x, y, (x + nx) / 2f, (y + ny) / 2f)
        }
        path.lineTo(pts[(n - 1) * 3], pts[(n - 1) * 3 + 1])
        return path
    }

    // ---------------------------------------------------------------- text

    fun textLayout(t: TextItem): StaticLayout {
        val w = max(1, t.width.toInt())
        layoutCache[t.id]?.let {
            if (it.text == t.text && it.spans == t.spans && it.width == w && it.size == t.size &&
                it.color == t.color && it.dark == darkPages && it.align == t.align
            ) {
                return it.layout
            }
        }
        textPaint.textSize = t.size
        textPaint.color = if (darkPages) DarkInk.map(t.color) else t.color
        val content = RichText.toSpannable(t.text, t.spans, if (darkPages) DarkInk::map else null)
        // Settings mirror the on-canvas EditText so text wraps identically in both.
        val builder = StaticLayout.Builder.obtain(content, 0, content.length, TextPaint(textPaint), w)
            .setAlignment(layoutAlignment(t.align))
            .setIncludePad(false)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) builder.setUseLineSpacingFromFallbacks(true)
        // Justified: wrapped lines are stretched to both edges (the last line of each
        // paragraph stays left-aligned, as in a book).
        builder.setJustificationMode(justificationMode(t.align))
        val layout = builder.build()
        layoutCache[t.id] = CachedLayout(t.text, t.spans, w, t.size, t.color, darkPages, t.align, layout)
        return layout
    }

    /** Width of the text's longest line without wrapping (with its formatting). */
    fun naturalTextWidth(t: TextItem): Float {
        textPaint.textSize = t.size
        textPaint.color = t.color
        return Layout.getDesiredWidth(RichText.toSpannable(t.text, t.spans), TextPaint(textPaint))
    }

    /** Height of a text box (its laid-out text, at least one line). */
    fun textHeight(t: TextItem): Float = max(textLayout(t).height.toFloat(), t.size)

    fun drawText(canvas: Canvas, t: TextItem) {
        val layout = textLayout(t)
        canvas.save()
        if (t.rotation != 0f) canvas.rotate(t.rotation, t.x + t.width / 2f, t.y + textHeight(t) / 2f)
        canvas.translate(t.x, t.y)
        layout.draw(canvas)
        canvas.restore()
    }

    // ---------------------------------------------------------------- bounds & thumbnails

    fun contentBounds(doc: NoteDocument): RectF? {
        var r: RectF? = null
        fun add(l: Float, t: Float, rt: Float, b: Float) {
            if (r == null) r = RectF(l, t, rt, b) else r!!.union(l, t, rt, b)
        }
        for (img in doc.images) {
            val b = Geometry.rotatedBounds(img.x, img.y, img.width, img.height, img.rotation)
            add(b[0], b[1], b[2], b[3])
        }
        for (t in doc.texts) {
            val b = Geometry.rotatedBounds(t.x, t.y, t.width, textHeight(t), t.rotation)
            add(b[0], b[1], b[2], b[3])
        }
        for (sh in doc.shapes) {
            val b = Geometry.rotatedBounds(sh.x, sh.y, sh.width, sh.height, sh.rotation)
            val m = sh.style.outlineWidth / 2f
            add(b[0] - m, b[1] - m, b[2] + m, b[3] + m)
        }
        for (s in doc.strokes) {
            if (s.anchorId != null) continue
            val b = s.bounds
            val h = s.width / 2f
            add(b[0] - h, b[1] - h, b[2] + h, b[3] + h)
        }
        return r
    }

    fun renderThumbnail(doc: NoteDocument, bitmaps: BitmapProvider, outW: Int, outH: Int): Bitmap {
        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        if (doc.layout.isPaged) {
            // Preview the first sheet.
            val layout = doc.layout
            canvas.drawColor(displayDesk)
            val page = RectF(0f, 0f, layout.width, layout.height)
            val s = min(outW / layout.width, outH / layout.height) * 0.94f
            canvas.translate((outW - layout.width * s) / 2f, (outH - layout.height * s) / 2f)
            canvas.scale(s, s)
            canvas.clipRect(page)
            drawPaper(canvas, doc.background, page, displayPaper(doc))
            drawContent(canvas, doc, bitmaps)
            drawFloatingLayer(canvas, doc, bitmaps)
            return bmp
        }
        val content = contentBounds(doc)
        // Show at least a reasonable slice of page so a tiny doodle isn't blown up.
        val minW = 600f
        val area = RectF(content ?: RectF(0f, 0f, minW, minW * outH / outW))
        area.inset(-24f, -24f)
        if (area.width() < minW) area.inset(-(minW - area.width()) / 2f, 0f)
        val s = min(outW / area.width(), outH / area.height())
        val visible = RectF(
            area.centerX() - outW / s / 2f, area.centerY() - outH / s / 2f,
            area.centerX() + outW / s / 2f, area.centerY() + outH / s / 2f,
        )
        canvas.scale(s, s)
        canvas.translate(-visible.left, -visible.top)
        drawPageLayer(canvas, doc, bitmaps, visible)
        drawFloatingLayer(canvas, doc, bitmaps)
        return bmp
    }

    companion object {
        /** Layout alignment for a text box (the on-canvas editor uses the same). */
        fun layoutAlignment(a: TextAlign): Layout.Alignment = when (a) {
            TextAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlign.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            TextAlign.LEFT, TextAlign.JUSTIFY -> Layout.Alignment.ALIGN_NORMAL
        }

        /** Layout.JUSTIFICATION_MODE_INTER_WORD (1) or _NONE (0). */
        fun justificationMode(a: TextAlign): Int = if (a == TextAlign.JUSTIFY) 1 else 0

        const val LINE_SPACING = 32f

        /** Soft blue-grey lines, tinted by the paper so they suit any colour. */
        fun lineColorFor(paper: Int): Int = ColorUtils.blendARGB(paper, LINE_INK, 0.28f)

        private val LINE_INK = Color.rgb(0x5C, 0x7C, 0xA8)
        const val MAX_TEXT_WIDTH = 720f
    }
}
