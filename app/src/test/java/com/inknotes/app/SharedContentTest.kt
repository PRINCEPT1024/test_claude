package com.inknotes.app

import com.inknotes.app.model.SharedContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedContentTest {

    @Test
    fun `a shared PDF keeps its file name`() {
        val s = SharedContent.forFiles("application/pdf", listOf("content://a/1"), "Lecture 4.pdf")!!
        assertEquals(SharedContent.Kind.PDF, s.kind)
        assertEquals("Lecture 4", s.suggestedName)
        // Some apps send PDFs as a generic type; the name gives them away.
        assertEquals(SharedContent.Kind.PDF, SharedContent.forFiles("application/octet-stream", listOf("x"), "a.PDF")!!.kind)
    }

    @Test
    fun `pictures become one note`() {
        val one = SharedContent.forFiles("image/jpeg", listOf("x"), "Whiteboard.jpg")!!
        assertEquals(SharedContent.Kind.PICTURES, one.kind)
        assertEquals("Whiteboard", one.suggestedName)
        val many = SharedContent.forFiles("image/*", listOf("a", "b", "c"), null)!!
        assertEquals(3, many.uris.size)
        assertEquals("", many.suggestedName)
    }

    @Test
    fun `other files and empty shares are refused`() {
        assertNull(SharedContent.forFiles("application/zip", listOf("x"), "a.zip"))
        assertNull(SharedContent.forFiles("image/png", emptyList(), null))
        assertNull(SharedContent.forText("   ", "Subject"))
        assertNull(SharedContent.forText(null, null))
    }

    @Test
    fun `text is named by its subject or its first line`() {
        assertEquals("Cell biology", SharedContent.forText("https://example.org", "Cell biology")!!.suggestedName)
        assertEquals("First line", SharedContent.forText("\n  First line\nsecond", null)!!.suggestedName)
        val long = "word ".repeat(30)
        val name = SharedContent.nameFor(long, null)
        assertTrue(name.endsWith("…"))
        assertTrue(name.length <= SharedContent.NAME_MAX + 1)
        assertTrue(!name.contains("wor…"))
    }
}
