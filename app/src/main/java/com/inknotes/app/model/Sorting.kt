package com.inknotes.app.model

/** How notebooks and notes are put in order: by title, by last change or by when they were made. */
enum class SortOrder {
    NAME_AZ, NAME_ZA, MODIFIED_NEWEST, MODIFIED_OLDEST, CREATED_NEWEST, CREATED_OLDEST;

    /** The other direction of the same kind of order (A–Z ⇄ Z–A, newest ⇄ oldest). */
    val reversed: SortOrder
        get() = when (this) {
            NAME_AZ -> NAME_ZA
            NAME_ZA -> NAME_AZ
            MODIFIED_NEWEST -> MODIFIED_OLDEST
            MODIFIED_OLDEST -> MODIFIED_NEWEST
            CREATED_NEWEST -> CREATED_OLDEST
            CREATED_OLDEST -> CREATED_NEWEST
        }

    companion object {
        /** A stored name back to an order; anything unknown gives [default]. */
        fun parse(name: String?, default: SortOrder): SortOrder = entries.firstOrNull { it.name == name } ?: default
    }
}

/** When a notebook (or section) was made and last changed. */
data class FolderDates(val created: Long, val modified: Long)

object Sorting {

    /**
     * [items] in [order]. Dates break ties by title (A–Z), and titles compare the way a
     * librarian files them (see [Shelf.compareNames]).
     */
    fun <T> sort(
        items: List<T>,
        order: SortOrder,
        name: (T) -> String,
        created: (T) -> Long,
        modified: (T) -> Long,
    ): List<T> {
        val byName = Comparator<T> { a, b -> Shelf.compareNames(name(a), name(b)) }
        val c: Comparator<T> = when (order) {
            SortOrder.NAME_AZ -> byName
            SortOrder.NAME_ZA -> byName.reversed()
            SortOrder.MODIFIED_NEWEST -> compareByDescending(modified).then(byName)
            SortOrder.MODIFIED_OLDEST -> compareBy(modified).then(byName)
            SortOrder.CREATED_NEWEST -> compareByDescending(created).then(byName)
            SortOrder.CREATED_OLDEST -> compareBy(created).then(byName)
        }
        return items.sortedWith(c)
    }

    /** Notes in [order]; a blank title files as [untitled]. */
    fun notes(items: List<NoteSummary>, order: SortOrder, untitled: String): List<NoteSummary> =
        sort(items, order, { it.title.ifBlank { untitled } }, { it.createdAt }, { it.updatedAt })

    /**
     * Dates of every folder in [library]. A notebook changes whenever a note in it (or in one
     * of its sections) does, so "last modified" is its newest note; an empty one counts from
     * when it was made. Folders from before creation dates were kept take their oldest note's.
     */
    fun folderDates(library: Library, notes: List<NoteSummary>): Map<String, FolderDates> {
        val byFolder = notes.groupBy { library.placement(it.id).folderId }
        return library.folders.associate { f ->
            val inside = library.descendants(f.id).flatMap { byFolder[it].orEmpty() }
            val created = f.createdAt.takeIf { it > 0 } ?: inside.minOfOrNull { it.createdAt } ?: 0L
            val modified = max(created, inside.maxOfOrNull { it.updatedAt } ?: 0L)
            f.id to FolderDates(created, modified)
        }
    }

    /** Folders in [order], using [dates] from [folderDates]. */
    fun folders(items: List<Folder>, order: SortOrder, dates: Map<String, FolderDates>): List<Folder> =
        sort(items, order, { it.name }, { dates[it.id]?.created ?: it.createdAt }, { dates[it.id]?.modified ?: it.createdAt })

    private fun max(a: Long, b: Long) = if (a > b) a else b
}
