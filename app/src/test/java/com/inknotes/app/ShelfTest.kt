package com.inknotes.app

import com.inknotes.app.model.Shelf
import com.inknotes.app.model.Shelf.Row
import com.inknotes.app.model.Shelf.Section
import com.inknotes.app.model.SortOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfTest {

    @Test
    fun sortsLikeALibrarian() {
        val names = listOf("week 10", "Biology", "Week 2", "algebra", "Écologie", "zoology", "Chemistry", "week 1")
        assertEquals(
            listOf("algebra", "Biology", "Chemistry", "Écologie", "week 1", "Week 2", "week 10", "zoology"),
            Shelf.sortedByName(names) { it },
        )
        assertTrue(Shelf.compareNames("Chapter 02", "Chapter 3") < 0)
        assertTrue(Shelf.compareNames("a", "A") != 0) // ties broken, so the order is stable
    }

    @Test
    fun packsBooksOntoShelves() {
        val rows = Shelf.rows(notebooks = (1..7).toList(), notes = listOf("x"), columns = 3)
        val books = rows.filterIsInstance<Row.Books>()
        assertEquals(listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7), listOf("x")), books.map { it.items })
        assertEquals(listOf(false, false, true, true), books.map { it.last })
        assertTrue(rows.first() is Row.Header && (rows.first() as Row.Header).top)
        assertEquals(Row.Base, rows.last())
        assertEquals(listOf(7, 1), rows.filterIsInstance<Row.Header>().map { it.count })
    }

    @Test
    fun emptySectionsGetAnEmptyShelf() {
        val rows = Shelf.rows(emptyList(), emptyList(), 3)
        assertEquals(
            listOf(Row.Header(Section.NOTEBOOKS, 0, true), Row.Empty(Section.NOTEBOOKS), Row.Header(Section.NOTES, 0, false), Row.Empty(Section.NOTES), Row.Base),
            rows,
        )
    }

    @Test
    fun headersShowEachSectionsOrder() {
        val rows = Shelf.rows(listOf(1), listOf(2), 3, orders = mapOf(Section.NOTES to SortOrder.CREATED_OLDEST))
        val headers = rows.filterIsInstance<Row.Header>().associate { it.section to it.order }
        assertEquals(SortOrder.NAME_AZ, headers[Section.NOTEBOOKS]) // A–Z until changed
        assertEquals(SortOrder.CREATED_OLDEST, headers[Section.NOTES])
    }

    @Test
    fun longSectionsFoldSoTheNextIsNearby() {
        val many = (1..100).toList()
        val folded = Shelf.rows(many, (1..5).toList(), columns = 4)
        val nb = folded.filterIsInstance<Row.Books>().filter { it.section == Section.NOTEBOOKS }
        assertEquals(Shelf.COLLAPSED_SHELVES, nb.size)
        assertEquals(Row.More(Section.NOTEBOOKS, 100, expanded = false), folded.first { it is Row.More })
        // Notes still follow straight after the fold.
        assertTrue(folded.indexOfFirst { it is Row.Header && it.section == Section.NOTES } < 6)

        val open = Shelf.rows(many, emptyList(), columns = 4, expanded = setOf(Section.NOTEBOOKS))
        assertEquals(25, open.filterIsInstance<Row.Books>().size)
        assertEquals(Row.More(Section.NOTEBOOKS, 100, expanded = true), open.first { it is Row.More })
        // Three shelves or fewer never fold.
        assertTrue(Shelf.rows((1..12).toList(), emptyList(), 4).none { it is Row.More })
    }

    @Test
    fun columnsFitTheWidth() {
        assertEquals(3, Shelf.columns(1080, 3f)) // 360dp phone
        assertEquals(3, Shelf.columns(1233, 3f)) // 411dp phone
        assertEquals(5, Shelf.columns(1600, 2f)) // 800dp tablet: larger books
        assertEquals(4, Shelf.columns(1200, 2f)) // 600dp tablet
        assertEquals(9, Shelf.columns(2560, 2f)) // 1280dp tablet, landscape
        assertEquals(2, Shelf.columns(300, 3f)) // never fewer than two
    }
}
