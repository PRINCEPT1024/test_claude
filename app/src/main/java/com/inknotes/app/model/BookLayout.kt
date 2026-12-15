package com.inknotes.app.model

/**
 * Page plan of a notebook printed as a book: the cover (page 1), the table of contents, then
 * for each section a title page, and for each note a chapter title page followed by its pages.
 * Page numbers are those of the PDF, so the contents agree with any PDF viewer.
 */
object BookLayout {

    /** A section (its title page only) or a note ([pages] of content after its title page). */
    data class Item(val title: String, val section: Boolean, val level: Int, val pages: Int = 0)

    /** Where an [item] lands: its title page and its first page of content (notes only). */
    data class Entry(val item: Item, val titlePage: Int, val firstContentPage: Int?)

    data class Plan(val contentsPages: Int, val entries: List<Entry>, val totalPages: Int) {
        /** Contents lines, [perPage] at a time. */
        fun contentsChunks(perPage: Int): List<List<Entry>> =
            if (entries.isEmpty()) listOf(emptyList()) else entries.chunked(perPage.coerceAtLeast(1))
    }

    /** Lay out [items] (in reading order), fitting [linesPerContentsPage] contents lines a page. */
    fun plan(items: List<Item>, linesPerContentsPage: Int): Plan {
        val perPage = linesPerContentsPage.coerceAtLeast(1)
        val contents = maxOf(1, (items.size + perPage - 1) / perPage)
        var page = 1 + contents // the cover, then the contents
        val entries = items.map { item ->
            val title = ++page
            val first = if (item.section) null else (page + 1).takeIf { item.pages > 0 }
            if (!item.section) page += item.pages.coerceAtLeast(0)
            Entry(item, title, first)
        }
        return Plan(contents, entries, page)
    }
}
