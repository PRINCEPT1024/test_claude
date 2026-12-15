package com.inknotes.app.export

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.TextPaint
import com.inknotes.app.canvas.BitmapProvider
import com.inknotes.app.canvas.NoteRenderer
import com.inknotes.app.canvas.PdfPages
import com.inknotes.app.model.BookLayout
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.PageLayout
import java.io.OutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Writes a note as a PDF. Ink and shapes stay vector, typed text stays real (selectable) text,
 * and pictures are embedded.
 *
 *  - Page mode (A4 / Letter): one PDF page per sheet, up to the last sheet with content.
 *  - Infinite canvas: a single page sized to fit all the content.
 */
object PdfExporter {

    /** PDF pages can't be larger than 200 inches (14 400 pt) on a side. */
    private const val MAX_PT = 14_400f
    private const val INFINITE_MARGIN = 32f

    /** Sharpness of an imported PDF's pages when written out (bitmap pixels per page unit). */
    private const val PDF_PAGE_SCALE = 2f

    /** One note to write: its content, its pictures and the pages of its imported PDF. */
    class Source(val doc: NoteDocument, val bitmaps: BitmapProvider, val pdfPages: PdfPages? = null)

    /**
     * A notebook (or note) printed as a book. [parts] are in reading order: sections (a title
     * page each) and notes (a chapter title page, then the note). [labels] words the extra pages.
     */
    class Book(val title: String, val author: String, val color: Int, val parts: List<Part>, val labels: Labels)

    sealed class Part {
        abstract val title: String
        abstract val level: Int
        class Section(override val title: String, override val level: Int) : Part()
        class Note(override val title: String, override val level: Int, val doc: NoteDocument) : Part()
    }

    /** Words printed on the book's own pages, in the reader's language. */
    class Labels(val contents: String, val section: String, val by: String)

    /** Returns the number of pages written. Call on a background thread with a snapshot copy. */
    fun export(doc: NoteDocument, bitmaps: BitmapProvider, out: OutputStream, pdfPages: PdfPages? = null): Int =
        exportAll(listOf(Source(doc, bitmaps, pdfPages)), out)

    /** Several notes, one after another, in one PDF (a whole notebook). */
    fun exportAll(sources: List<Source>, out: OutputStream): Int {
        val pdf = PdfDocument()
        try {
            var pages = 0
            for (src in sources) {
                val renderer = NoteRenderer().apply {
                    pdfPages = src.pdfPages
                    pdfSync = true
                    pdfScale = PDF_PAGE_SCALE
                }
                pages += if (src.doc.layout.isPaged) writePaged(pdf, src.doc, renderer, src.bitmaps, pages)
                else writeSinglePage(pdf, src.doc, renderer, src.bitmaps, pages)
            }
            pdf.writeTo(out)
            return pages
        } finally {
            pdf.close()
        }
    }

    /**
     * [book] as a PDF: cover, contents (with page numbers), then each section's title page and
     * each note's chapter page followed by its pages, numbered at the foot. [sources] holds the
     * notes' pictures and PDF pages, by note id. Returns the number of pages written.
     */
    fun exportBook(book: Book, sources: Map<String, Source>, out: OutputStream): Int {
        val pdf = PdfDocument()
        try {
            val renderers = HashMap<String, NoteRenderer>()
            fun renderer(src: Source) = renderers.getOrPut(src.doc.id) {
                NoteRenderer().apply { pdfPages = src.pdfPages; pdfSync = true; pdfScale = PDF_PAGE_SCALE }
            }
            // The book's own pages take the size of the first note on sheets (A4 otherwise).
            val sheet = book.parts.filterIsInstance<Part.Note>().map { it.doc.layout }.firstOrNull { it.isPaged }
            val pw = ((sheet?.width ?: PageLayout.A4_PORTRAIT.width) * PageLayout.PT_PER_UNIT).roundToInt()
            val ph = ((sheet?.height ?: PageLayout.A4_PORTRAIT.height) * PageLayout.PT_PER_UNIT).roundToInt()
            val items = book.parts.map { part ->
                val pages = when (part) {
                    is Part.Section -> 0
                    is Part.Note -> sources[part.doc.id]?.let { src ->
                        if (src.doc.layout.isPaged) renderer(src).contentPageCount(src.doc) else 1
                    } ?: 0
                }
                BookLayout.Item(part.title, part is Part.Section, part.level, pages)
            }
            val linesPerPage = BookPages.contentsLinesPerPage(ph.toFloat())
            val plan = BookLayout.plan(items, linesPerPage)
            var n = 0
            fun page(draw: (Canvas) -> Unit) {
                n++
                val p = pdf.startPage(PdfDocument.PageInfo.Builder(pw, ph, n).create())
                draw(p.canvas)
                pdf.finishPage(p)
            }
            page { BookPages.cover(it, pw.toFloat(), ph.toFloat(), book) }
            val chunks = plan.contentsChunks(linesPerPage)
            chunks.forEachIndexed { i, chunk -> page { BookPages.contents(it, pw.toFloat(), ph.toFloat(), book, chunk, first = i == 0, n) } }
            for ((part, entry) in book.parts.zip(plan.entries)) {
                page { BookPages.titlePage(it, pw.toFloat(), ph.toFloat(), book, part, entry.titlePage) }
                if (part is Part.Note) {
                    val src = sources[part.doc.id] ?: continue
                    n += if (src.doc.layout.isPaged) writePaged(pdf, src.doc, renderer(src), src.bitmaps, n, folio = true)
                    else writeSinglePage(pdf, src.doc, renderer(src), src.bitmaps, n, folio = true)
                }
            }
            pdf.writeTo(out)
            return n
        } finally {
            pdf.close()
        }
    }

    /** The page number, small and grey, centred at the foot of a [w] x [h] pt page. */
    private fun drawFolio(c: Canvas, w: Float, h: Float, number: Int) {
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
            textSize = 9f
            color = 0xFF6B6B6B.toInt()
            textAlign = Paint.Align.CENTER
        }
        c.drawText(number.toString(), w / 2f, h - 16f, p)
    }

    private fun writePaged(pdf: PdfDocument, doc: NoteDocument, r: NoteRenderer, bitmaps: BitmapProvider, before: Int, folio: Boolean = false): Int {
        val layout = doc.layout
        val count = r.contentPageCount(doc)
        val wPt = (layout.width * PageLayout.PT_PER_UNIT).roundToInt()
        val hPt = (layout.height * PageLayout.PT_PER_UNIT).roundToInt()
        for (i in 0 until count) {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(wPt, hPt, before + i + 1).create())
            val c = page.canvas
            val top = layout.pageTop(i)
            val sheet = RectF(0f, top, layout.width, top + layout.height)
            c.save()
            c.scale(PageLayout.PT_PER_UNIT, PageLayout.PT_PER_UNIT)
            c.translate(0f, -top)
            c.clipRect(sheet)
            r.drawPaper(c, doc.background, sheet, doc.paperColor, sheet, doc, i)
            r.drawPdfPage(c, doc, i, sheet)
            r.drawContent(c, doc, bitmaps)
            r.drawFloatingLayer(c, doc, bitmaps)
            c.restore()
            if (folio) drawFolio(c, wPt.toFloat(), hPt.toFloat(), before + i + 1)
            pdf.finishPage(page)
        }
        return count
    }

    private fun writeSinglePage(pdf: PdfDocument, doc: NoteDocument, r: NoteRenderer, bitmaps: BitmapProvider, before: Int, folio: Boolean = false): Int {
        val area = r.contentBounds(doc)
            ?: RectF(0f, 0f, PageLayout.A4_PORTRAIT.width, PageLayout.A4_PORTRAIT.height)
        area.inset(-INFINITE_MARGIN, -INFINITE_MARGIN)
        var s = PageLayout.PT_PER_UNIT
        val longest = max(area.width(), area.height()) * s
        if (longest > MAX_PT) s *= MAX_PT / longest
        val wPt = max(1, ceil(area.width() * s).toInt())
        val hPt = max(1, ceil(area.height() * s).toInt())
        val page = pdf.startPage(PdfDocument.PageInfo.Builder(wPt, hPt, before + 1).create())
        val c = page.canvas
        c.save()
        c.scale(s, s)
        c.translate(-area.left, -area.top)
        r.drawPaper(c, doc.background, area, doc.paperColor, doc = doc)
        r.drawContent(c, doc, bitmaps)
        r.drawFloatingLayer(c, doc, bitmaps)
        c.restore()
        if (folio) drawFolio(c, wPt.toFloat(), hPt.toFloat(), before + 1)
        pdf.finishPage(page)
        return 1
    }
}
