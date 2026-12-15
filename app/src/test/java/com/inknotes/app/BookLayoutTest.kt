package com.inknotes.app

import com.inknotes.app.model.BookLayout
import com.inknotes.app.model.BookLayout.Item
import org.junit.Assert.assertEquals
import org.junit.Test

class BookLayoutTest {

    @Test
    fun coverThenContentsThenChapters() {
        val plan = BookLayout.plan(
            listOf(
                Item("Introduction", section = false, level = 0, pages = 2),
                Item("Week 1", section = true, level = 0),
                Item("Cells", section = false, level = 1, pages = 3),
                Item("Tissues", section = false, level = 1, pages = 1),
            ),
            linesPerContentsPage = 30,
        )
        // 1 cover, 2 contents, 3 "Introduction" title, 4-5 its pages, 6 "Week 1",
        // 7 "Cells" title, 8-10 its pages, 11 "Tissues" title, 12 its page.
        assertEquals(1, plan.contentsPages)
        assertEquals(listOf(3, 6, 7, 11), plan.entries.map { it.titlePage })
        assertEquals(listOf(4, null, 8, 12), plan.entries.map { it.firstContentPage })
        assertEquals(12, plan.totalPages)
    }

    @Test
    fun longContentsTakeMorePages() {
        val items = (1..45).map { Item("Note $it", section = false, level = 0, pages = 1) }
        val plan = BookLayout.plan(items, linesPerContentsPage = 20)
        assertEquals(3, plan.contentsPages) // 20 + 20 + 5 lines
        assertEquals(5, plan.entries.first().titlePage) // after the cover and 3 contents pages
        assertEquals(1 + 3 + 45 * 2, plan.totalPages)
        assertEquals(listOf(20, 20, 5), plan.contentsChunks(20).map { it.size })
    }

    @Test
    fun emptyNotesStillGetTheirTitlePage() {
        val plan = BookLayout.plan(listOf(Item("Blank", section = false, level = 0, pages = 0)), 30)
        assertEquals(3, plan.entries[0].titlePage)
        assertEquals(null, plan.entries[0].firstContentPage)
        assertEquals(3, plan.totalPages)
        assertEquals(1, BookLayout.plan(emptyList(), 30).contentsChunks(30).size)
    }
}
