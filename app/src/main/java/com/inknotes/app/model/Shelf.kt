package com.inknotes.app.model

/**
 * The home bookshelf: notebooks and loose notes (not in any notebook), each in its chosen
 * order (A–Z to start with) and packed into shelves of a fixed number of books. Long sections show their first shelves with a
 * "show all" row, so the section below is never far away.
 */
object Shelf {

    enum class Section { NOTEBOOKS, NOTES }

    sealed class Row {
        abstract val key: String

        /** The brass plate naming a section, with how many books it holds and their [order]. */
        data class Header(
            val section: Section,
            val count: Int,
            val top: Boolean,
            val order: SortOrder = SortOrder.NAME_AZ,
        ) : Row() {
            override val key = "h:$section"
        }

        /** One shelf of books; [last] is the section's final shelf (it gets a bookend). */
        data class Books(val section: Section, val index: Int, val items: List<Any>, val last: Boolean) : Row() {
            override val key = "b:$section:$index"
        }

        /** An empty shelf, inviting the first book. */
        data class Empty(val section: Section) : Row() {
            override val key = "e:$section"
        }

        /** "Show all 57" / "Show fewer" under a long section. */
        data class More(val section: Section, val total: Int, val expanded: Boolean) : Row() {
            override val key = "m:$section"
        }

        /** The plinth at the bottom of the bookcase. */
        data object Base : Row() {
            override val key = "base"
        }
    }

    /** Shelves a long section shows before "show all". */
    const val COLLAPSED_SHELVES = 2

    /** Sections with more shelves than this fold down to [COLLAPSED_SHELVES]. */
    const val FOLD_AFTER = 3

    /**
     * Rows for the bookcase. [notebooks] and [notes] must already be in shelf order (see
     * [Sorting]), which [orders] names; [expanded] lists the sections showing every shelf.
     */
    fun rows(
        notebooks: List<Any>,
        notes: List<Any>,
        columns: Int,
        expanded: Set<Section> = emptySet(),
        orders: Map<Section, SortOrder> = emptyMap(),
    ): List<Row> {
        val cols = columns.coerceAtLeast(1)
        val out = ArrayList<Row>()
        fun section(s: Section, items: List<Any>, top: Boolean) {
            out += Row.Header(s, items.size, top, orders[s] ?: SortOrder.NAME_AZ)
            if (items.isEmpty()) {
                out += Row.Empty(s)
                return
            }
            val shelves = items.chunked(cols)
            val folds = shelves.size > FOLD_AFTER
            val open = !folds || s in expanded
            val shown = if (open) shelves else shelves.take(COLLAPSED_SHELVES)
            shown.forEachIndexed { i, books ->
                out += Row.Books(s, i, books, last = i == shelves.lastIndex)
            }
            if (folds) out += Row.More(s, items.size, open)
        }
        section(Section.NOTEBOOKS, notebooks, top = true)
        section(Section.NOTES, notes, top = false)
        out += Row.Base
        return out
    }

    /** Books that fit across a shelf [widthPx] wide (at least 2). */
    fun columns(widthPx: Int, density: Float): Int {
        val inner = widthPx - 2 * (POST_DP + SIDE_DP) * density
        // On a tablet, fewer but larger books read better than a long row of small ones.
        val minBook = if (widthPx / density >= TABLET_DP) MIN_TABLET_BOOK_DP else MIN_BOOK_DP
        val per = (minBook + GAP_DP) * density
        return ((inner + GAP_DP * density) / per).toInt().coerceAtLeast(2)
    }

    /** Width of the cabinet's side posts, the margin inside them, the gap between books. */
    const val POST_DP = 10f
    const val SIDE_DP = 14f
    const val GAP_DP = 14f
    const val MIN_BOOK_DP = 84f
    const val MIN_TABLET_BOOK_DP = 120f
    const val TABLET_DP = 600f

    /** [items] in shelf order by [name]: A–Z ignoring case and accents, numbers in order. */
    fun <T> sortedByName(items: List<T>, name: (T) -> String): List<T> =
        items.sortedWith { a, b -> compareNames(name(a), name(b)) }

    /** "Week 2" before "Week 10"; "écologie" with the e's; ties broken by the exact text. */
    fun compareNames(a: String, b: String): Int {
        val x = NoteSearch.fold(a.trim())
        val y = NoteSearch.fold(b.trim())
        var i = 0
        var j = 0
        while (i < x.length && j < y.length) {
            val cx = x[i]
            val cy = y[j]
            if (cx.isDigit() && cy.isDigit()) {
                val si = i
                val sj = j
                while (i < x.length && x[i].isDigit()) i++
                while (j < y.length && y[j].isDigit()) j++
                val nx = x.substring(si, i).trimStart('0')
                val ny = y.substring(sj, j).trimStart('0')
                if (nx.length != ny.length) return nx.length - ny.length
                val c = nx.compareTo(ny)
                if (c != 0) return c
            } else {
                if (cx != cy) return cx - cy
                i++
                j++
            }
        }
        val rest = (x.length - i) - (y.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }
}
