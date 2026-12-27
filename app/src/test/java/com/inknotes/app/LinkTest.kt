package com.inknotes.app

import com.inknotes.app.model.Folder
import com.inknotes.app.model.InkLink
import com.inknotes.app.model.Library
import com.inknotes.app.model.LinkLabel
import com.inknotes.app.model.LinkSpot
import com.inknotes.app.model.LinkTarget
import com.inknotes.app.model.Links
import com.inknotes.app.model.Lock
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NoteLink
import com.inknotes.app.model.NoteSerializer
import com.inknotes.app.model.SpanKind
import com.inknotes.app.model.Stroke
import com.inknotes.app.model.StrokeTool
import com.inknotes.app.model.TextAudioMark
import com.inknotes.app.model.TextItem
import com.inknotes.app.model.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkTest {

    private fun box(id: String, text: String, spans: List<TextSpan> = emptyList()) =
        TextItem(id, 0f, 0f, 300f, text, 0, 18f, spans)

    @Test
    fun `a link survives being written and read, odd characters included`() {
        val l = NoteLink(
            noteId = "n1", textId = "t1", start = 4, end = 9, quote = "cells & stuff=50% “ok”",
            strokes = listOf("a", "b"), region = listOf(1f, 2.5f, 30f, 40f), page = 2, auto = true,
        )
        assertEquals(l, NoteLink.parse(l.toUri()))
        assertEquals(NoteLink(folderId = "f1"), NoteLink.parse(NoteLink.toFolder("f1").toUri()))
        assertTrue(NoteLink.toFolder("f1").isFolder)
        assertTrue(l.isPlace)
        assertFalse(NoteLink.toNote("n1").isPlace)
        assertNull(NoteLink.parse("https://example.com"))
        assertNull(NoteLink.parse(NoteLink.PREFIX + "q=x"))
    }

    @Test
    fun `a place link to a protected note copies none of its words`() {
        val t = box("t1", "The mitochondria is the powerhouse")
        assertEquals("mitochondria", NoteLink.toText("n", t, 4, 16, private = false).quote)
        val p = NoteLink.toText("n", t, 4, 16, private = true)
        assertEquals("", p.quote)
        assertFalse(p.toUri().contains("mito"))
        assertEquals(4, p.start)
    }

    @Test
    fun `places are found by their words, then position, ink and page`() {
        val doc = NoteDocument.create("n")
        doc.texts += box("t1", "cell wall. Later: cell membrane and cell wall again")
        doc.texts += box("t2", "nothing here")
        // The occurrence nearest where it was linked.
        val near = NoteLink(noteId = "n", textId = "t1", start = 40, end = 49, quote = "cell wall")
        assertEquals(LinkSpot.Text("t1", 36, 45), Links.resolve(doc, near))
        // Moved to another box.
        val moved = NoteLink(noteId = "n", textId = "gone", quote = "nothing")
        assertEquals(LinkSpot.Text("t2", 0, 7), Links.resolve(doc, moved))
        // Words edited away: the characters linked (clipped).
        val edited = NoteLink(noteId = "n", textId = "t2", start = 3, end = 99, quote = "zebra")
        assertEquals(LinkSpot.Text("t2", 3, 12), Links.resolve(doc, edited))
        // Private links have no words: position only.
        assertEquals(LinkSpot.Text("t1", 5, 9), Links.resolve(doc, NoteLink(noteId = "n", textId = "t1", start = 5, end = 9)))
        doc.strokes += Stroke("s1", StrokeTool.PEN, 0, 2f, floatArrayOf(0f, 0f, 1f))
        assertEquals(LinkSpot.Ink(listOf("s1", "s2")), Links.resolve(doc, NoteLink(noteId = "n", strokes = listOf("s1", "s2"))))
        // Ink erased: the area it was in.
        assertEquals(
            LinkSpot.Area(1f, 2f, 3f, 4f),
            Links.resolve(doc, NoteLink(noteId = "n", strokes = listOf("x"), region = listOf(1f, 2f, 3f, 4f))),
        )
        assertEquals(LinkSpot.Page(3), Links.resolve(doc, NoteLink.toPage("n", 3)))
        assertNull(Links.resolve(doc, NoteLink.toNote("n")))
    }

    @Test
    fun `auto labels follow renames and keep formatting and audio in step`() {
        val uri = NoteLink.toNote("n2", auto = true).toUri()
        val fixed = NoteLink.toNote("n3").toUri()
        val t = box(
            "t", "See Old name and Other.",
            listOf(
                TextSpan(0, 23, SpanKind.BOLD),
                TextSpan(4, 12, SpanKind.LINK, uri),
                TextSpan(17, 22, SpanKind.LINK, fixed),
            ),
        ).copy(audio = listOf(TextAudioMark(0, "r", 1), TextAudioMark(5, "r", 2), TextAudioMark(17, "r", 3)))
        val out = Links.relabel(t) { if (it.noteId == "n2") "Lecture 3 — Cells" else "IGNORED" }!!
        assertEquals("See Lecture 3 — Cells and Other.", out.text)
        val link = out.spans.single { it.kind == SpanKind.LINK && it.value == uri }
        assertEquals("Lecture 3 — Cells", out.text.substring(link.start, link.end))
        // A link whose words were typed by the user is never rewritten.
        val other = out.spans.single { it.kind == SpanKind.LINK && it.value == fixed }
        assertEquals("Other", out.text.substring(other.start, other.end))
        assertEquals(TextSpan(0, out.text.length, SpanKind.BOLD), out.spans.single { it.kind == SpanKind.BOLD })
        assertEquals(listOf(0, 26), out.audio.map { it.offset })
        // Nothing to change: null.
        assertNull(Links.relabel(out) { if (it.noteId == "n2") "Lecture 3 — Cells" else null })
    }

    @Test
    fun `linking words replaces an older link there and unlinking removes it`() {
        val a = NoteLink.toNote("a").toUri()
        val b = NoteLink.toNote("b").toUri()
        val spans = listOf(TextSpan(0, 10, SpanKind.LINK, a), TextSpan(0, 20, SpanKind.ITALIC))
        val out = Links.setLink(spans, 4, 8, b)
        assertEquals(
            listOf(TextSpan(0, 4, SpanKind.LINK, a), TextSpan(4, 8, SpanKind.LINK, b), TextSpan(8, 10, SpanKind.LINK, a)),
            out.filter { it.kind == SpanKind.LINK },
        )
        assertTrue(out.any { it.kind == SpanKind.ITALIC })
        assertEquals(listOf(SpanKind.ITALIC), Links.setLink(spans, 0, 10, null).map { it.kind })
    }

    @Test
    fun `labels never show a hidden title and mark protected ones`() {
        val lib = Library().apply {
            addFolder(Folder("bio", "Biology", 1))
            addFolder(Folder("diary", "Diary", 2, hidden = true))
            addFolder(Folder("safe", "Safe", 3, lock = Lock.create("pass", iterations = 1000)))
            moveNote("n1", "bio")
            moveNote("n2", "diary")
            moveNote("n3", "safe")
        }
        val titles = mapOf("n1" to "Cells", "n2" to "Dear diary", "n3" to "Bank")
        fun label(l: NoteLink) = LinkLabel.of(
            LinkTarget.of(lib, l) { titles[it] }, l, "Untitled", "Private link", "page", "handwriting",
        )
        assertEquals("Cells", label(NoteLink.toNote("n1", true)))
        assertEquals("Biology", label(NoteLink.toFolder("bio", true)))
        assertEquals(LinkLabel.LOCK + "Private link", label(NoteLink.toNote("n2", true)))
        assertEquals(LinkLabel.LOCK + "Private link", label(NoteLink.toFolder("diary", true)))
        assertEquals(LinkLabel.LOCK + "Bank", label(NoteLink.toNote("n3", true)))
        assertEquals(LinkLabel.LOCK + "Safe", label(NoteLink.toFolder("safe", true)))
        assertNull(label(NoteLink.toNote("gone", true)))
        assertEquals("Cells › “the cell wall”", label(NoteLink(noteId = "n1", textId = "t", quote = "the cell wall")))
        assertEquals("Cells › page 4", label(NoteLink.toPage("n1", 3)))
        assertEquals(LinkLabel.LOCK + "Private link", label(NoteLink.toPage("n2", 3)))
        assertTrue(LinkLabel.isPrivate(LinkTarget.of(lib, NoteLink.toNote("n3")) { titles[it] }, encrypted = false))
        assertTrue(LinkLabel.isPrivate(LinkTarget.of(lib, NoteLink.toNote("n2")) { titles[it] }, encrypted = false))
        assertFalse(LinkLabel.isPrivate(LinkTarget.of(lib, NoteLink.toNote("n1")) { titles[it] }, encrypted = false))
        assertTrue(LinkLabel.isPrivate(LinkTarget.of(lib, NoteLink.toNote("n1")) { titles[it] }, encrypted = true))
        // Trashed targets are found, and said to be trashed.
        lib.trashNote("n1", 5)
        assertTrue(LinkTarget.of(lib, NoteLink.toNote("n1")) { titles[it] }!!.trashed)
    }

    @Test
    fun `links in text and ink are saved with the note and listed as targets`() {
        val doc = NoteDocument.create("n")
        doc.texts += box("t", "go there", listOf(TextSpan(0, 8, SpanKind.LINK, NoteLink.toNote("x").toUri())))
        doc.strokes += Stroke("s1", StrokeTool.PEN, 0, 2f, floatArrayOf(0f, 0f, 1f))
        doc.strokes += Stroke("s2", StrokeTool.PEN, 0, 2f, floatArrayOf(5f, 5f, 1f))
        doc.inkLinks += InkLink("l1", listOf("s1", "s2"), NoteLink.toFolder("f").toUri())
        val back = NoteSerializer.fromJson(NoteSerializer.toJson(doc))
        assertEquals(doc.inkLinks, back.inkLinks)
        assertEquals(doc.texts.single().spans, back.texts.single().spans)
        assertEquals(setOf("x", "f"), Links.targets(back))
        assertEquals("l1", Links.inkLinkOf(back, "s2")?.id)
        // Erasing some of the ink keeps the link on the rest; erasing all of it drops the link.
        back.strokes.removeAt(0)
        assertTrue(Links.pruneInk(back))
        assertEquals(listOf("s2"), back.inkLinks.single().strokes)
        back.strokes.clear()
        assertTrue(Links.pruneInk(back))
        assertTrue(back.inkLinks.isEmpty())
        assertEquals(setOf("x"), Links.targets(back))
    }
}
