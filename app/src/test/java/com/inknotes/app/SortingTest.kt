package com.inknotes.app

import com.inknotes.app.model.Folder
import com.inknotes.app.model.Library
import com.inknotes.app.model.NoteSummary
import com.inknotes.app.model.SortOrder
import com.inknotes.app.model.Sorting
import org.junit.Assert.assertEquals
import org.junit.Test

class SortingTest {

    private fun note(id: String, title: String, created: Long, updated: Long) =
        NoteSummary(id, title, updatedAt = updated, thumbnailPath = null, createdAt = created)

    private val notes = listOf(
        note("a", "Week 10", created = 100, updated = 900),
        note("b", "week 2", created = 300, updated = 400),
        note("c", "", created = 200, updated = 700),
        note("d", "Apples", created = 50, updated = 400),
    )

    private fun titles(order: SortOrder) = Sorting.notes(notes, order, "Untitled note").map { it.id }

    @Test
    fun sortsNotesSixWays() {
        assertEquals(listOf("d", "c", "b", "a"), titles(SortOrder.NAME_AZ)) // Apples, Untitled, week 2, Week 10
        assertEquals(listOf("a", "b", "c", "d"), titles(SortOrder.NAME_ZA))
        // Same change time (b, d): A–Z by title.
        assertEquals(listOf("a", "c", "d", "b"), titles(SortOrder.MODIFIED_NEWEST))
        assertEquals(listOf("d", "b", "c", "a"), titles(SortOrder.MODIFIED_OLDEST))
        assertEquals(listOf("b", "c", "a", "d"), titles(SortOrder.CREATED_NEWEST))
        assertEquals(listOf("d", "a", "c", "b"), titles(SortOrder.CREATED_OLDEST))
    }

    @Test
    fun reversedFlipsDirectionOnly() {
        for (o in SortOrder.entries) {
            assertEquals(o, o.reversed.reversed)
            assertEquals(o.name.substringBefore('_'), o.reversed.name.substringBefore('_'))
        }
    }

    @Test
    fun parsesStoredOrders() {
        assertEquals(SortOrder.CREATED_OLDEST, SortOrder.parse("CREATED_OLDEST", SortOrder.NAME_AZ))
        assertEquals(SortOrder.NAME_AZ, SortOrder.parse("bogus", SortOrder.NAME_AZ))
        assertEquals(SortOrder.MODIFIED_NEWEST, SortOrder.parse(null, SortOrder.MODIFIED_NEWEST))
    }

    @Test
    fun notebooksDateFromTheirNotes() {
        val lib = Library()
        lib.addFolder(Folder("bio", "Biology", 0, createdAt = 1_000))
        lib.addFolder(Folder("cells", "Cells", 0, parentId = "bio", createdAt = 1_500))
        lib.addFolder(Folder("art", "Art", 0, createdAt = 2_000))
        lib.addFolder(Folder("old", "Old", 0, createdAt = 0)) // made before dates were kept
        val all = listOf(
            note("n1", "x", created = 1_100, updated = 1_200),
            note("n2", "y", created = 1_600, updated = 5_000), // in a section of Biology
            note("n3", "z", created = 300, updated = 400),
        )
        lib.moveNote("n1", "bio")
        lib.moveNote("n2", "cells")
        lib.moveNote("n3", "old")
        val dates = Sorting.folderDates(lib, all)
        assertEquals(5_000L, dates["bio"]!!.modified) // its section's note counts
        assertEquals(1_000L, dates["bio"]!!.created)
        assertEquals(2_000L, dates["art"]!!.modified) // empty: when it was made
        assertEquals(300L, dates["old"]!!.created) // oldest note stands in for a missing date

        val top = lib.children(null)
        fun ids(o: SortOrder) = Sorting.folders(top, o, dates).map { it.id }
        assertEquals(listOf("art", "bio", "old"), ids(SortOrder.NAME_AZ))
        assertEquals(listOf("old", "bio", "art"), ids(SortOrder.NAME_ZA))
        assertEquals(listOf("bio", "art", "old"), ids(SortOrder.MODIFIED_NEWEST))
        assertEquals(listOf("old", "bio", "art"), ids(SortOrder.CREATED_OLDEST))
    }
}
