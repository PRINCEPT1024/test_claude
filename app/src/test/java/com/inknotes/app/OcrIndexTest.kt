package com.inknotes.app

import com.inknotes.app.model.NoteSearch
import com.inknotes.app.model.OcrIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrIndexTest {

    @Test
    fun `what is left to read`() {
        val idx = OcrIndex()
        assertEquals(listOf("img:a.jpg", "img:b.png", "pdf:0", "pdf:1"), idx.pending(listOf("b.png", "a.jpg"), 2))
        idx.texts[OcrIndex.img("a.jpg")] = "Mitochondria"
        idx.texts[OcrIndex.pdf(0)] = "" // read, nothing found: not read again
        assertEquals(listOf("img:b.png", "pdf:1"), idx.pending(listOf("a.jpg", "b.png"), 2))
    }

    @Test
    fun `search words come from pictures still in the note and the PDF in page order`() {
        val idx = OcrIndex()
        idx.texts[OcrIndex.img("kept.jpg")] = "Krebs cycle"
        idx.texts[OcrIndex.img("deleted.jpg")] = "Old picture"
        idx.texts[OcrIndex.pdf(10)] = "Page eleven"
        idx.texts[OcrIndex.pdf(2)] = "Page three"
        val text = idx.searchText(listOf("kept.jpg"), withPdf = true)
        assertEquals("Krebs cycle\nPage three\nPage eleven", text)
        assertFalse(text.contains("Old picture"))
        assertEquals("Krebs cycle", idx.searchText(listOf("kept.jpg"), withPdf = false))
        // …and search finds the note by them.
        assertTrue(NoteSearch.matches(NoteSearch.parse("krebs"), "Biology", text, emptyList()))
    }

    @Test
    fun `long books are capped`() {
        val idx = OcrIndex()
        for (i in 0 until 50) idx.texts[OcrIndex.pdf(i)] = "x".repeat(1000)
        assertEquals(5000, idx.searchText(emptyList(), true, max = 5000).length)
    }

    @Test
    fun `saved and loaded`() {
        val idx = OcrIndex(pdfPages = 3)
        idx.texts[OcrIndex.pdf(1)] = "Hello"
        val back = OcrIndex.fromJson(idx.toJson())
        assertEquals(3, back.pdfPages)
        assertEquals("Hello", back.texts[OcrIndex.pdf(1)])
        assertEquals(-1, OcrIndex.fromJson("garbage").pdfPages)
    }

    @Test
    fun `recognised text is tidied`() {
        assertEquals("Cell  wall".replace("  ", " ") + "\nMembrane", OcrIndex.clean("  Cell   wall \n\n Membrane\n"))
    }
}
