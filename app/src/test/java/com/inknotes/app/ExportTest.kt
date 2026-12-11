package com.inknotes.app

import com.inknotes.app.model.ImageItem
import com.inknotes.app.model.MarkdownExport
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NoteSerializer
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.PdfBacking
import com.inknotes.app.model.PdfPageSize
import com.inknotes.app.model.SpanKind
import com.inknotes.app.model.TextItem
import com.inknotes.app.model.TextSpan
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class ExportTest {

    @Test
    fun pdfBackingFitsAndRoundTrips() {
        val pdf = PdfBacking("source.pdf", listOf(PdfPageSize(612f, 792f), PdfPageSize(842f, 595f)))
        // A portrait page on a portrait sheet fills its width.
        val r = pdf.fit(0, 0f, 100f, 612f, 900f)!!
        assertArrayEquals(floatArrayOf(0f, 154f, 612f, 946f), r, 0.01f)
        assertNull(pdf.fit(5, 0f, 0f, 10f, 10f))
        assertEquals(PageLayout.LETTER_PORTRAIT, pdf.suggestedLayout())
        assertEquals(PageLayout.A4_LANDSCAPE, PdfBacking("a", listOf(PdfPageSize(842f, 595f))).suggestedLayout())

        val doc = NoteDocument.create(id = "n").also { it.pdf = pdf }
        assertFalse(doc.isEmpty)
        val back = NoteSerializer.fromJson(NoteSerializer.toJson(doc))
        assertEquals(pdf, back.pdf)
        assertEquals(pdf, doc.snapshotCopy().pdf)
        assertNull(NoteSerializer.fromJson(NoteSerializer.toJson(NoteDocument.create(id = "m"))).pdf)
    }

    @Test
    fun markdownText() {
        val text = "Title\nSome bold and italic words\n• one\n☐ todo\n☑ done"
        val spans = listOf(
            TextSpan(0, 5, SpanKind.BOLD, ""), TextSpan(0, 5, SpanKind.SIZE, "32"),
            TextSpan(11, 16, SpanKind.BOLD, ""), // "bold " (trailing space stays outside)
            TextSpan(20, 26, SpanKind.ITALIC, ""),
        )
        assertEquals(
            "# Title\nSome **bold** and *italic* words\n- one\n- [ ] todo\n- [x] done",
            MarkdownExport.text(text, spans),
        )
        assertEquals("a \\*star\\* b", MarkdownExport.text("a *star* b", emptyList()))
    }

    @Test
    fun markdownNoteInReadingOrder() {
        val doc = NoteDocument.create(id = "n", title = "Biology")
        doc.texts += TextItem("b", 300f, 10f, 100f, "right", 0, 18f)
        doc.texts += TextItem("a", 10f, 12f, 100f, "left", 0, 18f)
        doc.texts += TextItem("c", 10f, 400f, 100f, "below", 0, 18f)
        doc.images += ImageItem("i", "x.jpg", 0f, 200f, 10f, 10f)
        assertEquals("# Biology\n\nleft\n\nright\n\n_(Picture)_\n\nbelow\n", MarkdownExport.note(doc))
    }

    @Test
    fun webPageIsSelfContainedAndEscaped() {
        val html = com.inknotes.app.model.WebExport.page(
            "Physics <1>",
            listOf(
                com.inknotes.app.model.WebExport.Note("Forces & motion", listOf("QUJD"), "F = m * a"),
                com.inknotes.app.model.WebExport.Note("Waves", listOf("REVG", "R0hJ"), ""),
            ),
        )
        assertTrue(html.startsWith("<!doctype html>"))
        assertTrue(html.contains("<title>Physics &lt;1&gt;</title>"))
        assertTrue(html.contains("Forces &amp; motion"))
        assertTrue(html.contains("data:image/jpeg;base64,QUJD"))
        assertEquals(3, Regex("class=\"page\"").findAll(html).count())
        assertTrue(html.contains("<nav>"))
        assertTrue(html.contains("F = m * a"))
        // No outside resources: the page works offline and in any browser.
        assertFalse(html.contains("http://") || html.contains("https://"))
        assertEquals("a_b_c.md", com.inknotes.app.model.WebExport.fileName("a/b:c", "Untitled", "md"))
        assertEquals("Untitled.pdf", com.inknotes.app.model.WebExport.fileName("  ", "Untitled", "pdf"))
    }
}
