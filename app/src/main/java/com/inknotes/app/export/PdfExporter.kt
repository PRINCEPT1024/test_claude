package com.inknotes.app.export

import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import com.inknotes.app.canvas.BitmapProvider
import com.inknotes.app.canvas.NoteRenderer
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

    /** Returns the number of pages written. Call on a background thread with a snapshot copy. */
    fun export(doc: NoteDocument, bitmaps: BitmapProvider, out: OutputStream): Int {
        val renderer = NoteRenderer()
        val pdf = PdfDocument()
        try {
            val pages = if (doc.layout.isPaged) writePaged(pdf, doc, renderer, bitmaps)
            else writeSinglePage(pdf, doc, renderer, bitmaps)
            pdf.writeTo(out)
            return pages
        } finally {
            pdf.close()
        }
    }

    private fun writePaged(pdf: PdfDocument, doc: NoteDocument, r: NoteRenderer, bitmaps: BitmapProvider): Int {
        val layout = doc.layout
        val count = r.contentPageCount(doc)
        val wPt = (layout.width * PageLayout.PT_PER_UNIT).roundToInt()
        val hPt = (layout.height * PageLayout.PT_PER_UNIT).roundToInt()
        for (i in 0 until count) {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(wPt, hPt, i + 1).create())
            val c = page.canvas
            val top = layout.pageTop(i)
            val sheet = RectF(0f, top, layout.width, top + layout.height)
            c.scale(PageLayout.PT_PER_UNIT, PageLayout.PT_PER_UNIT)
            c.translate(0f, -top)
            c.clipRect(sheet)
            r.drawPaper(c, doc.background, sheet, doc.paperColor, sheet, doc, i)
            r.drawContent(c, doc, bitmaps)
            r.drawFloatingLayer(c, doc, bitmaps)
            pdf.finishPage(page)
        }
        return count
    }

    private fun writeSinglePage(pdf: PdfDocument, doc: NoteDocument, r: NoteRenderer, bitmaps: BitmapProvider): Int {
        val area = r.contentBounds(doc)
            ?: RectF(0f, 0f, PageLayout.A4_PORTRAIT.width, PageLayout.A4_PORTRAIT.height)
        area.inset(-INFINITE_MARGIN, -INFINITE_MARGIN)
        var s = PageLayout.PT_PER_UNIT
        val longest = max(area.width(), area.height()) * s
        if (longest > MAX_PT) s *= MAX_PT / longest
        val wPt = max(1, ceil(area.width() * s).toInt())
        val hPt = max(1, ceil(area.height() * s).toInt())
        val page = pdf.startPage(PdfDocument.PageInfo.Builder(wPt, hPt, 1).create())
        val c = page.canvas
        c.scale(s, s)
        c.translate(-area.left, -area.top)
        r.drawPaper(c, doc.background, area, doc.paperColor, doc = doc)
        r.drawContent(c, doc, bitmaps)
        r.drawFloatingLayer(c, doc, bitmaps)
        pdf.finishPage(page)
        return 1
    }
}
