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
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.ColorUtils
import com.inknotes.app.model.CropMask
import com.inknotes.app.model.DarkInk
import com.inknotes.app.model.TextAlign
import com.inknotes.app.model.Geometry
import com.inknotes.app.model.ImageItem
import com.inknotes.app.model.ShapeItem
import com.inknotes.app.model.PageObject
import com.inknotes.app.model.InkStyle
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.PageBackground
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.PaperColors
import com.inknotes.app.model.Stroke
import com.inknotes.app.model.StrokeTool
import com.inknotes.app.model.TextItem
import com.inknotes.app.model.TextLists
import com.inknotes.app.text.ListDecor
import com.inknotes.app.model.TextSpan
import com.inknotes.app.text.RichText
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Supplies decoded bitmaps for image items, keyed by file name. */
fun interface BitmapProvider {
    fun bitmapFor(fileName: String): Bitmap?
}

/** Pages of a note's imported PDF, rendered as bitmaps. */
interface PdfPages {
    /**
     * Page [index] about [widthPx] pixels wide. May return a lower-resolution copy (or null)
     * while a sharper one is being made; the owner redraws when it is ready.
     */
    fun page(index: Int, widthPx: Int): Bitmap?

    /** Page [index] at [widthPx], rendered now if needed (export, off the main thread). */
    fun pageNow(index: Int, widthPx: Int): Bitmap? = page(index, widthPx)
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
        if (darkPages && !tool.isHighlighter) DarkInk.map(color) else color

    private fun displayPaper(doc: NoteDocument): Int =
        if (darkPages) DarkInk.paper(doc.paperColor) else doc.paperColor

    private val displayDesk: Int get() = if (darkPages) DarkInk.DESK else deskColor

    /** Strokes shown faded: written later in a recording that is being replayed. */
    var fadedStrokeIds: Set<String> = emptySet()

    private fun faded(s: Stroke, color: Int): Int =
        if (fadedStrokeIds.isNotEmpty() && s.id in fadedStrokeIds) ColorUtils.setAlphaComponent(color, (Color.alpha(color) * FADED_ALPHA).toInt())
        else color

    /** Pages of the note's PDF, if it has one. */
    var pdfPages: PdfPages? = null

    /** Screen (or output) pixels per page unit, to pick the PDF page resolution. */
    var pdfScale: Float = 1f

    /** Render PDF pages right away (export) instead of using what is cached. */
    var pdfSync: Boolean = false

    private val pdfPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val darkPdfFilter by lazy { android.graphics.ColorMatrixColorFilter(DarkInk.MATRIX) }
    private val pdfDst = RectF()

    /** Draw page [index] of the note's PDF on [sheet] (under everything else on it). */
    fun drawPdfPage(canvas: Canvas, doc: NoteDocument, index: Int, sheet: RectF) {
        val pdf = doc.pdf ?: return
        val pages = pdfPages ?: return
        val r = pdf.fit(index, sheet.left, sheet.top, sheet.width(), sheet.height()) ?: return
        pdfDst.set(r[0], r[1], r[2], r[3])
        val px = (pdfDst.width() * pdfScale).toInt().coerceIn(64, MAX_PDF_PX)
        val bmp = (if (pdfSync) pages.pageNow(index, px) else pages.page(index, px)) ?: return
        // Dark pages: show the PDF with the same colour mapping as the ink (display only).
        pdfPaint.colorFilter = if (darkPages) darkPdfFilter else null
        canvas.drawBitmap(bmp, null, pdfDst, pdfPaint)
    }

    /** Text box currently open in the on-canvas editor; it is drawn by the editor instead. */
    var hiddenTextId: String? = null

    /** Picture being cropped; the crop editor draws it instead. */
    var croppingImageId: String? = null
    private val layoutCache = HashMap<String, CachedLayout>()

    // ---------------------------------------------------------------- paper

    /**
     * Fill with the note's paper colour and draw its ruling/grid/dots or template. [page] is
     * the whole sheet in page mode (templates are laid out on it); null on the infinite canvas.
     * With [doc], the Cornell template shows the note's topic and date, and in page mode the
     * header / footer chosen in [NoteDocument.pageHeader] is printed on sheet [pageIndex].
     */
    fun drawPaper(
        canvas: Canvas, style: PageBackground, visible: RectF, color: Int, page: RectF? = null,
        doc: NoteDocument? = null, pageIndex: Int = 0,
    ) {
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
            PageBackground.TODO, PageBackground.CORNELL, PageBackground.PLANNER, PageBackground.MUSIC -> {
                templatePaint.color = linePaint.color
                labelPaint.color = ColorUtils.blendARGB(linePaint.color, Color.BLACK, 0.15f)
                if (page != null) {
                    drawTemplate(canvas, style, page, visible, doc)
                } else {
                    // Infinite canvas: the template repeats on A4-sized blocks down the page.
                    val w = PageLayout.A4_PORTRAIT.width
                    val h = PageLayout.A4_PORTRAIT.height
                    if (visible.right >= 0f && visible.left <= w) {
                        var k = floor(visible.top / h).toInt()
                        while (k * h <= visible.bottom) {
                            sheetRect.set(0f, k * h, w, (k + 1) * h)
                            drawTemplate(canvas, style, sheetRect, visible, doc)
                            k++
                        }
                    }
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
        if (page != null && doc != null) drawHeaderFooter(canvas, style, page, visible, doc, pageIndex)
    }

    private val templatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f
        isFakeBoldText = true
    }
    private val sheetRect = RectF()
    private val cellRect = RectF()
    private val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f }
    private val smallPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f }
    private val dateFormat: java.text.DateFormat = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)

    /** Readable text colour on paper [paper]. */
    private fun sheetTextColor(paper: Int): Int =
        if (ColorUtils.calculateLuminance(paper) > 0.45) 0xFF3C3C3C.toInt() else 0xFFE2E2E2.toInt()

    private fun formatDate(millis: Long): String = dateFormat.format(java.util.Date(millis))

    private fun fit(text: String, paint: TextPaint, width: Float): String =
        if (width <= 0f) "" else TextUtils.ellipsize(text, paint, width, TextUtils.TruncateAt.END).toString()

    /**
     * Cornell header band: "Topic" (the note's topic or title) on the left and "Date" on the
     * right, so every sheet says what it is about.
     */
    private fun drawCornellHeading(canvas: Canvas, s: RectF, bandBottom: Float, doc: NoteDocument?) {
        val m = PageLayout.PAGE_MARGIN
        val left = s.left + m
        val right = s.right - m
        val base = bandBottom - 14f
        val topicLabel = "Topic"
        val dateLabel = "Date"
        headerPaint.color = sheetTextColor(linePaper)
        headerPaint.isFakeBoldText = true
        val topic = doc?.let { it.pageHeader.topicOr(it.title) }.orEmpty()
        val date = doc?.let { formatDate(it.pageHeader.dateOr(it.createdAt)) }.orEmpty()
        // Date block on the right.
        val dateW = headerPaint.measureText(date)
        val dateLabelW = labelPaint.measureText(dateLabel)
        val dateX = right - max(dateW, 150f)
        canvas.drawText(dateLabel, dateX - dateLabelW - 8f, base, labelPaint)
        canvas.drawText(date, dateX, base, headerPaint)
        // Topic fills the rest.
        val topicLabelW = labelPaint.measureText(topicLabel)
        val topicX = left + topicLabelW + 8f
        canvas.drawText(topicLabel, left, base, labelPaint)
        canvas.drawText(fit(topic, headerPaint, dateX - dateLabelW - 24f - topicX), topicX, base, headerPaint)
        headerPaint.isFakeBoldText = false
    }

    /** The optional header (topic and date) and footer (text and page number) of a sheet. */
    private fun drawHeaderFooter(canvas: Canvas, style: PageBackground, s: RectF, visible: RectF, doc: NoteDocument, index: Int) {
        val h = doc.pageHeader
        val m = PageLayout.PAGE_MARGIN
        val left = s.left + m
        val right = s.right - m
        smallPaint.color = sheetTextColor(linePaper)
        if (h.showHeader && style != PageBackground.CORNELL && visible.top <= s.top + m) {
            val y = s.top + m * 0.6f
            val date = if (h.showDate) formatDate(h.dateOr(doc.createdAt)) else ""
            val dateW = smallPaint.measureText(date)
            if (date.isNotEmpty()) canvas.drawText(date, right - dateW, y, smallPaint)
            val topic = fit(h.topicOr(doc.title), smallPaint, right - left - dateW - 24f)
            smallPaint.isFakeBoldText = true
            canvas.drawText(topic, left, y, smallPaint)
            smallPaint.isFakeBoldText = false
        }
        if (h.showFooter && visible.bottom >= s.bottom - m) {
            val y = s.bottom - m * 0.35f
            val number = h.pageLabel(index)
            val numberW = smallPaint.measureText(number)
            if (number.isNotEmpty()) canvas.drawText(number, right - numberW, y, smallPaint)
            val text = h.footerText.trim()
            if (text.isNotEmpty()) canvas.drawText(fit(text, smallPaint, right - left - numberW - 24f), left, y, smallPaint)
        }
    }

    /** Lay out a template on sheet [s] (only what's inside [visible] is drawn). */
    private fun drawTemplate(canvas: Canvas, style: PageBackground, s: RectF, visible: RectF, doc: NoteDocument?) {
        if (!RectF.intersects(s, visible)) return
        canvas.save()
        canvas.clipRect(s)
        val m = PageLayout.PAGE_MARGIN
        val left = s.left + m
        val right = s.right - m
        val top = s.top + m
        val bottom = s.bottom - m
        val sp = LINE_SPACING
        fun hLine(y: Float, x0: Float = left, x1: Float = right, p: Paint = linePaint) {
            if (y >= visible.top - 2f && y <= visible.bottom + 2f) canvas.drawLine(x0, y, x1, y, p)
        }
        fun ruled(from: Float, to: Float, x0: Float = left, x1: Float = right) {
            var y = from
            while (y <= to) { hLine(y, x0, x1); y += sp }
        }
        when (style) {
            PageBackground.TODO -> {
                // A box at the start of every line.
                val row = sp * 1.25f
                val box = row * 0.46f
                var y = top + row
                while (y <= bottom) {
                    hLine(y)
                    if (y >= visible.top - row && y <= visible.bottom + row) {
                        val by = y - (row + box) / 2f
                        canvas.drawRoundRect(left + 4f, by, left + 4f + box, by + box, 3f, 3f, templatePaint)
                    }
                    y += row
                }
                canvas.drawLine(left + box + 14f, top, left + box + 14f, bottom, linePaint)
            }
            PageBackground.CORNELL -> {
                // Title band, cue column on the left, summary box at the bottom.
                val header = top + sp * 2f
                val summary = bottom - s.height() * 0.2f
                val cue = s.left + s.width() * 0.3f
                ruled(header + sp, summary - sp * 0.5f)
                ruled(summary + sp, bottom)
                hLine(header, s.left + m * 0.5f, s.right - m * 0.5f, templatePaint)
                hLine(summary, s.left + m * 0.5f, s.right - m * 0.5f, templatePaint)
                canvas.drawLine(cue, header, cue, summary, templatePaint)
                if (header >= visible.top - 2f && top <= visible.bottom) drawCornellHeading(canvas, s, header, doc)
            }
            PageBackground.PLANNER -> {
                // A week: Monday–Thursday on the left, Friday–Sunday and a notes box on the right.
                val head = top + sp * 2f
                hLine(head, left, right, templatePaint)
                val rows = 4
                val rowH = (bottom - head - 8f) / rows
                val colW = (right - left - 12f) / 2f
                val days = weekdayNames()
                for (c in 0 until 2) for (r in 0 until rows) {
                    val x0 = left + c * (colW + 12f)
                    val y0 = head + 8f + r * rowH
                    cellRect.set(x0, y0, x0 + colW, y0 + rowH - 8f)
                    if (cellRect.bottom < visible.top || cellRect.top > visible.bottom) continue
                    canvas.drawRoundRect(cellRect, 6f, 6f, templatePaint)
                    val label = days.getOrNull(c * rows + r)
                    if (label != null) canvas.drawText(label, cellRect.left + 8f, cellRect.top + 18f, labelPaint)
                    var y = cellRect.top + 26f + sp * 0.75f
                    while (y < cellRect.bottom - 6f) { hLine(y, cellRect.left + 8f, cellRect.right - 8f); y += sp * 0.9f }
                }
            }
            PageBackground.MUSIC -> {
                // Staves of five lines, spread evenly down the sheet.
                val gap = 9f
                val staffH = gap * 4f
                val count = max(1, ((bottom - top + 44f) / (staffH + 44f)).toInt())
                val pitch = if (count > 1) (bottom - top - staffH) / (count - 1) else 0f
                for (i in 0 until count) {
                    val y0 = top + i * pitch
                    if (y0 + staffH < visible.top || y0 > visible.bottom) continue
                    for (j in 0 until 5) canvas.drawLine(left, y0 + j * gap, right, y0 + j * gap, templatePaint)
                    canvas.drawLine(left, y0, left, y0 + staffH, templatePaint)
                    canvas.drawLine(right, y0, right, y0 + staffH, templatePaint)
                }
            }
            else -> Unit
        }
        canvas.restore()
    }

    /** Monday … Sunday in the device language. */
    private fun weekdayNames(): List<String> {
        val w = java.text.DateFormatSymbols.getInstance().weekdays
        return listOf(
            java.util.Calendar.MONDAY, java.util.Calendar.TUESDAY, java.util.Calendar.WEDNESDAY,
            java.util.Calendar.THURSDAY, java.util.Calendar.FRIDAY, java.util.Calendar.SATURDAY,
            java.util.Calendar.SUNDAY,
        ).map { w[it] }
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
            drawPaper(canvas, doc.background, visible, displayPaper(doc), doc = doc)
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
            drawPaper(canvas, doc.background, tmpRect, displayPaper(doc), page, doc, index)
            drawPdfPage(canvas, doc, index, page)
            drawContent(canvas, doc, bitmaps)
            canvas.restore()
            if (showPageNumbers) {
                canvas.drawText("${index + 1} / $pageCount", page.centerX(), page.bottom + 26f, pageNumberPaint)
            }
        }
    }

    /** Pinned pictures (with their ink), pinned text and free ink — no paper. */
    fun drawContent(canvas: Canvas, doc: NoteDocument, bitmaps: BitmapProvider) {
        drawStack(canvas, doc, doc.stack(pinned = true), bitmaps)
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
        val pdfPages = doc.pdf?.pageCount ?: 0
        val b = contentBounds(doc) ?: return max(1, pdfPages)
        return max(doc.layout.pageIndexAt(b.bottom - 1f) + 1, pdfPages)
    }

    /** Unpinned pictures, shapes and text boxes, which float above the page (text on top). */
    fun drawFloatingLayer(canvas: Canvas, doc: NoteDocument, bitmaps: BitmapProvider) {
        drawStack(canvas, doc, doc.stack(pinned = false), bitmaps)
    }

    /** Pictures, shapes and text boxes, bottom to top. */
    private fun drawStack(canvas: Canvas, doc: NoteDocument, stack: List<PageObject>, bitmaps: BitmapProvider) {
        for (o in stack) when (o) {
            is ImageItem -> if (o.id != croppingImageId) drawImageWithInk(canvas, doc, o, bitmaps)
            is ShapeItem -> shapePainter.draw(canvas, o, darkPages)
            is TextItem -> if (o.id != hiddenTextId) drawText(canvas, o)
        }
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

    /** Outline of anchored ink in page space, kept while its picture doesn't move. */
    private class AnchoredPath(val x: Float, val y: Float, val w: Float, val h: Float, val path: Path)
    private var mappedPoints = FloatArray(0)

    private fun drawAnchoredStroke(canvas: Canvas, s: Stroke, img: ImageItem) {
        val n = s.pointCount
        if (n == 0) return
        val width = s.width * sqrt(img.width * img.height)
        val cached = s.renderCache as? AnchoredPath
        val path = if (cached != null && cached.x == img.x && cached.y == img.y && cached.w == img.width && cached.h == img.height) {
            cached.path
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
            buildInkPath(s.tool, width, mappedPoints, n).also {
                s.renderCache = AnchoredPath(img.x, img.y, img.width, img.height, it)
            }
        }
        paintInk(canvas, s.tool, faded(s, s.color), width, path)
    }

    // ---------------------------------------------------------------- ink

    fun drawStroke(canvas: Canvas, s: Stroke) {
        if (s.pointCount == 0) return
        val path = (s.renderCache as? Path)
            ?: buildInkPath(s.tool, s.width, s.points, s.pointCount).also { s.renderCache = it }
        paintInk(canvas, s.tool, faded(s, inkColor(s.tool, s.color)), s.width, path)
    }

    /** Draws a stroke from raw packed (x, y, pressure) points, e.g. one still being written. */
    fun drawInk(
        canvas: Canvas, tool: StrokeTool, color: Int, width: Float,
        pts: FloatArray, n: Int, path: Path? = null,
    ) {
        if (n <= 0) return
        paintInk(canvas, tool, color, width, path ?: buildInkPath(tool, width, pts, n))
    }

    private val inkFillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        style = Paint.Style.FILL
    }

    private fun paintInk(canvas: Canvas, tool: StrokeTool, color: Int, width: Float, path: Path) {
        if (tool.isHighlighter) {
            strokePaint.color = color
            strokePaint.strokeWidth = width
            canvas.drawPath(path, strokePaint)
            return
        }
        inkFillPaint.color = color
        if (tool == StrokeTool.PENCIL) {
            // Graphite: grainy and a little see-through.
            inkFillPaint.shader = pencilGrain
            inkFillPaint.alpha = (Color.alpha(color) * 0.85f).toInt()
        } else {
            inkFillPaint.shader = null
        }
        canvas.drawPath(path, inkFillPaint)
    }

    // Scratch buffers for outlines (the renderer is single-threaded).
    private var halfBuf = FloatArray(0)
    private var leftBuf = FloatArray(0)
    private var rightBuf = FloatArray(0)

    /**
     * Path for a stroke. Highlighters: the smoothed centre line (drawn with a wide flat
     * stroke). Pens: a filled outline whose width follows pressure (and, for the fountain
     * pen, direction), so width changes flow smoothly without beads at the joints.
     */
    fun buildInkPath(tool: StrokeTool, width: Float, pts: FloatArray, n: Int): Path {
        val path = Path()
        if (n <= 0) return path
        if (tool.isHighlighter) {
            path.moveTo(pts[0], pts[1])
            if (n == 1) { path.lineTo(pts[0] + 0.01f, pts[1]); return path }
            if (n == 2) { path.lineTo(pts[3], pts[4]); return path }
            for (i in 1 until n - 1) {
                val x = pts[i * 3]; val y = pts[i * 3 + 1]
                path.quadTo(x, y, (x + pts[(i + 1) * 3]) / 2f, (y + pts[(i + 1) * 3 + 1]) / 2f)
            }
            path.lineTo(pts[(n - 1) * 3], pts[(n - 1) * 3 + 1])
            return path
        }
        if (halfBuf.size < n) {
            halfBuf = FloatArray(n * 2); leftBuf = FloatArray(n * 4); rightBuf = FloatArray(n * 4)
        }
        val h = InkStyle.halfWidths(tool, width, pts, n, halfBuf)
        if (n == 1) {
            path.addCircle(pts[0], pts[1], max(h[0], MIN_HALF_WIDTH), Path.Direction.CCW)
            return path
        }
        val l = leftBuf
        val r = rightBuf
        var nx = 0f
        var ny = -1f
        for (i in 0 until n) {
            val a = max(0, i - 1)
            val b = min(n - 1, i + 1)
            val dx = pts[b * 3] - pts[a * 3]
            val dy = pts[b * 3 + 1] - pts[a * 3 + 1]
            val len = hypot(dx, dy)
            if (len > 1e-4f) { nx = -dy / len; ny = dx / len }
            val hw = max(h[i], MIN_HALF_WIDTH)
            val x = pts[i * 3]; val y = pts[i * 3 + 1]
            l[i * 2] = x + nx * hw; l[i * 2 + 1] = y + ny * hw
            r[i * 2] = x - nx * hw; r[i * 2 + 1] = y - ny * hw
        }
        // One side forwards, the other back, each smoothed through segment midpoints.
        path.moveTo(l[0], l[1])
        for (i in 1 until n - 1) {
            path.quadTo(l[i * 2], l[i * 2 + 1], (l[i * 2] + l[i * 2 + 2]) / 2f, (l[i * 2 + 1] + l[i * 2 + 3]) / 2f)
        }
        path.lineTo(l[(n - 1) * 2], l[(n - 1) * 2 + 1])
        path.lineTo(r[(n - 1) * 2], r[(n - 1) * 2 + 1])
        for (i in n - 2 downTo 1) {
            path.quadTo(r[i * 2], r[i * 2 + 1], (r[i * 2] + r[i * 2 - 2]) / 2f, (r[i * 2 + 1] + r[i * 2 - 1]) / 2f)
        }
        path.lineTo(r[0], r[1])
        path.close()
        // Round ends (same winding as the outline, so they merge instead of cutting holes).
        path.addCircle(pts[0], pts[1], max(h[0], MIN_HALF_WIDTH), Path.Direction.CCW)
        path.addCircle(pts[(n - 1) * 3], pts[(n - 1) * 3 + 1], max(h[n - 1], MIN_HALF_WIDTH), Path.Direction.CCW)
        path.fillType = Path.FillType.WINDING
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
        val content = displayText(t, if (darkPages) DarkInk::map else null)
        // Settings mirror the on-canvas EditText so text wraps identically in both.
        val builder = StaticLayout.Builder.obtain(content, 0, content.length, TextPaint(textPaint), w)
            .setAlignment(layoutAlignment(t.align))
            .setIncludePad(false)
            .setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE)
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
        return Layout.getDesiredWidth(displayText(t, null), TextPaint(textPaint))
    }

    /** Styled text as shown: formatting, plus drawn checkboxes and list indents. */
    private fun displayText(t: TextItem, mapColor: ((Int) -> Int)?): CharSequence {
        val content = RichText.toSpannable(t.text, t.spans, mapColor)
        if (!TextLists.hasAny(t.text)) return content
        val sp = SpannableString(content)
        textPaint.textSize = t.size
        ListDecor.decorate(sp, textPaint)
        return sp
    }

    /**
     * If the page point (px, py) is on the checkbox of a list item in [t], the start of that
     * item's paragraph; otherwise -1.
     */
    fun checkboxAt(t: TextItem, localX: Float, localY: Float, slop: Float): Int {
        if (!TextLists.hasAny(t.text)) return -1
        val layout = textLayout(t)
        if (localY < -slop || localY > layout.height + slop) return -1
        val line = layout.getLineForVertical(localY.toInt())
        val ls = layout.getLineStart(line)
        // Only the first line of a paragraph carries its checkbox.
        if (ls != TextLists.lineStart(t.text, ls)) return -1
        val kind = TextLists.kindAt(t.text, ls) ?: return -1
        if (!kind.isChecklist) return -1
        val x0 = layout.getPrimaryHorizontal(ls)
        val x1 = layout.getPrimaryHorizontal(ls + 1)
        return if (localX >= minOf(x0, x1) - slop && localX <= maxOf(x0, x1) + slop) ls else -1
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
            drawPaper(canvas, doc.background, page, displayPaper(doc), page, doc, 0)
            pdfScale = s
            drawPdfPage(canvas, doc, 0, page)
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
        /** Thinnest half-width of a pen line, so fine strokes never vanish. */
        private const val MIN_HALF_WIDTH = 0.3f

        /** Paper-grain texture for pencil strokes. */
        private val pencilGrain: BitmapShader by lazy {
            val size = 64
            val rnd = java.util.Random(7)
            val px = ByteArray(size * size) {
                // Mostly solid graphite with scattered lighter flecks where the paper shows.
                val v = if (rnd.nextFloat() < 0.18f) 40 + rnd.nextInt(90) else 165 + rnd.nextInt(91)
                v.toByte()
            }
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8)
            bmp.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(px))
            BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                setLocalMatrix(Matrix().apply { setScale(0.45f, 0.45f) })
            }
        }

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
        /** Widest PDF page bitmap (memory: 2048 × 2900 × 4 bytes ≈ 24 MB). */
        const val MAX_PDF_PX = 2048
        /** Strength of ink not yet written at the replay position. */
        private const val FADED_ALPHA = 0.18f
    }
}
