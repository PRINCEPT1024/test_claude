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
import com.inknotes.app.model.Geometry
import com.inknotes.app.model.LinkSpot
import com.inknotes.app.model.Links
import com.inknotes.app.model.NoteLink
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
    class Book(
        val title: String, val author: String, val color: Int, val parts: List<Part>, val labels: Labels,
        /** The notebook printed (links to it go to the cover). */
        val folderId: String? = null,
    )

    sealed class Part {
        abstract val title: String
        abstract val level: Int
        class Section(override val title: String, override val level: Int, val folderId: String? = null) : Part()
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
        val links = LinkPlan()
        try {
            var pages = 0
            for (src in sources) {
                val renderer = NoteRenderer().apply {
                    pdfPages = src.pdfPages
                    pdfSync = true
                    pdfScale = PDF_PAGE_SCALE
                }
                pages += if (src.doc.layout.isPaged) writePaged(pdf, src.doc, renderer, src.bitmaps, pages, links = links)
                else writeSinglePage(pdf, src.doc, renderer, src.bitmaps, pages, links = links)
            }
            links.write(pdf, out)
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
        val links = LinkPlan()
        book.folderId?.let { links.folders[it] = 0 }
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
                links.heights += ph.toFloat()
            }
            page { BookPages.cover(it, pw.toFloat(), ph.toFloat(), book) }
            val chunks = plan.contentsChunks(linesPerPage)
            chunks.forEachIndexed { i, chunk -> page { BookPages.contents(it, pw.toFloat(), ph.toFloat(), book, chunk, first = i == 0, n) } }
            for ((part, entry) in book.parts.zip(plan.entries)) {
                // Links to a section or a note's chapter land on its title page.
                if (part is Part.Section) part.folderId?.let { links.folders[it] = n }
                val title = n
                page { BookPages.titlePage(it, pw.toFloat(), ph.toFloat(), book, part, entry.titlePage) }
                if (part is Part.Note) {
                    val src = sources[part.doc.id] ?: continue
                    n += if (src.doc.layout.isPaged) writePaged(pdf, src.doc, renderer(src), src.bitmaps, n, folio = true, links = links, titlePage = title)
                    else writeSinglePage(pdf, src.doc, renderer(src), src.bitmaps, n, folio = true, links = links, titlePage = title)
                }
            }
            links.write(pdf, out)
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

    private fun writePaged(
        pdf: PdfDocument, doc: NoteDocument, r: NoteRenderer, bitmaps: BitmapProvider, before: Int, folio: Boolean = false,
        links: LinkPlan? = null, titlePage: Int? = null,
    ): Int {
        val layout = doc.layout
        val count = r.contentPageCount(doc)
        val wPt = (layout.width * PageLayout.PT_PER_UNIT).roundToInt()
        val hPt = (layout.height * PageLayout.PT_PER_UNIT).roundToInt()
        val areas = if (links != null) linkAreas(doc, r) else emptyList()
        links?.notes?.put(doc.id, LinkPlan.NotePages(doc, r, before, titlePage, count, PageLayout.PT_PER_UNIT, 0f, 0f))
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
            if (links != null) {
                links.heights += hPt.toFloat()
                for ((a, uri) in areas) {
                    if (a.bottom <= top || a.top >= top + layout.height) continue
                    val k = PageLayout.PT_PER_UNIT
                    links.hot += LinkPlan.Hot(before + i, RectF(a.left * k, (a.top - top) * k, a.right * k, (a.bottom - top) * k), uri)
                }
            }
        }
        return count
    }

    private fun writeSinglePage(
        pdf: PdfDocument, doc: NoteDocument, r: NoteRenderer, bitmaps: BitmapProvider, before: Int, folio: Boolean = false,
        links: LinkPlan? = null, titlePage: Int? = null,
    ): Int {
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
        if (links != null) {
            links.heights += hPt.toFloat()
            links.notes[doc.id] = LinkPlan.NotePages(doc, r, before, titlePage, 1, s, area.left, area.top)
            for ((a, uri) in linkAreas(doc, r)) {
                links.hot += LinkPlan.Hot(before, RectF((a.left - area.left) * s, (a.top - area.top) * s, (a.right - area.left) * s, (a.bottom - area.top) * s), uri)
            }
        }
        return 1
    }

    // ------------------------------------------------------------------ links

    /**
     * Links found while writing: where they are ([hot], in points from the top left of their
     * page) and where each note's pages are, so links between notes in the same file (and to
     * places in them, or to the book's sections) become clickable. Links to anything outside
     * the file stay plain blue text.
     */
    private class LinkPlan {
        class Hot(val page: Int, val rect: RectF, val uri: String)
        class NotePages(
            val doc: NoteDocument, val r: NoteRenderer, val first: Int, val titlePage: Int?, val count: Int,
            val scale: Float, val left: Float, val top: Float,
        )
        val hot = ArrayList<Hot>()
        val notes = HashMap<String, NotePages>()
        val folders = HashMap<String, Int>()
        val heights = ArrayList<Float>()

        fun write(pdf: PdfDocument, out: OutputStream) {
            val links = resolve()
            if (links.isEmpty()) {
                pdf.writeTo(out)
                return
            }
            val bytes = java.io.ByteArrayOutputStream()
            pdf.writeTo(bytes)
            out.write(PdfLinkWriter.addLinks(bytes.toByteArray(), links))
        }

        private fun resolve(): List<PdfLinkWriter.Link> = hot.mapNotNull { h ->
            val link = NoteLink.parse(h.uri) ?: return@mapNotNull null
            val (page, fromTop) = destination(link) ?: return@mapNotNull null
            val hh = heights.getOrNull(h.page) ?: return@mapNotNull null
            val dh = heights.getOrNull(page) ?: return@mapNotNull null
            PdfLinkWriter.Link(h.page, h.rect.left, hh - h.rect.bottom, h.rect.right, hh - h.rect.top, page, dh - fromTop)
        }

        /** The page a link goes to and how far down it (points from the top). */
        private fun destination(link: NoteLink): Pair<Int, Float>? {
            if (link.isFolder) return folders[link.folderId]?.let { it to 0f }
            val np = notes[link.noteId] ?: return null
            val y = linkTop(np.doc, np.r, link) ?: return (np.titlePage ?: np.first) to 0f
            val margin = 12f
            return if (np.doc.layout.isPaged) {
                val sheet = np.doc.layout.pageIndexAt(y).coerceIn(0, np.count - 1)
                (np.first + sheet) to ((y - np.doc.layout.pageTop(sheet)) * np.scale - margin).coerceAtLeast(0f)
            } else {
                np.first to ((y - np.top) * np.scale - margin).coerceAtLeast(0f)
            }
        }
    }

    /** Where links are in a note: (area in page units, link uri). Rotated text boxes are left out. */
    private fun linkAreas(doc: NoteDocument, r: NoteRenderer): List<Pair<RectF, String>> {
        val out = ArrayList<Pair<RectF, String>>()
        for (t in doc.texts) {
            val spans = Links.inText(t)
            if (spans.isEmpty() || t.rotation != 0f) continue
            val layout = r.textLayout(t)
            val n = t.text.length
            for (sp in spans) {
                val a = sp.start.coerceIn(0, n)
                val b = sp.end.coerceIn(a, n)
                if (b <= a) continue
                val l0 = layout.getLineForOffset(a)
                val l1 = layout.getLineForOffset(b - 1)
                for (line in l0..l1) {
                    val x0 = if (line == l0) layout.getPrimaryHorizontal(a) else layout.getLineLeft(line)
                    var x1 = if (line == l1) layout.getPrimaryHorizontal(b) else layout.getLineRight(line)
                    if (x1 <= x0) x1 = layout.getLineRight(line)
                    out += RectF(t.x + x0, t.y + layout.getLineTop(line), t.x + x1, t.y + layout.getLineBottom(line)) to sp.value
                }
            }
        }
        for (l in doc.inkLinks) inkBounds(doc, l.strokes)?.let { out += it to l.link }
        return out
    }

    /** Page-space bounds of strokes [ids] (ink on a pinned picture included). */
    private fun inkBounds(doc: NoteDocument, ids: Collection<String>): RectF? {
        var r: RectF? = null
        for (s in doc.strokes) {
            if (s.id !in ids) continue
            val page = when (val a = s.anchorId) {
                null -> s
                else -> doc.image(a)?.takeIf { it.pinned }?.let { Geometry.anchoredToPage(s, it) }
            } ?: continue
            val b = page.bounds
            val half = page.width / 2f
            val sr = RectF(b[0] - half, b[1] - half, b[2] + half, b[3] + half)
            if (r == null) r = sr else r.union(sr)
        }
        return r
    }

    /** How far down the note (page units) a link's place starts; null for the note as a whole. */
    private fun linkTop(doc: NoteDocument, r: NoteRenderer, link: NoteLink): Float? =
        when (val spot = Links.resolve(doc, link)) {
            null -> null
            is LinkSpot.Text -> doc.text(spot.textId)?.let { t ->
                val layout = r.textLayout(t)
                t.y + layout.getLineTop(layout.getLineForOffset(spot.start.coerceIn(0, t.text.length)))
            }
            is LinkSpot.Ink -> inkBounds(doc, spot.strokes)?.top
            is LinkSpot.Area -> spot.top
            is LinkSpot.Page -> if (doc.layout.isPaged) doc.layout.pageTop(spot.index) else null
        }
}
