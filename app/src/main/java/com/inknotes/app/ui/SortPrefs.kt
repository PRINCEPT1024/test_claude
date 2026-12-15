package com.inknotes.app.ui

import android.content.Context
import com.inknotes.app.model.Shelf
import com.inknotes.app.model.SortOrder

/** The orders the reader picked, kept between visits. */
object SortPrefs {
    private const val PREFS = "sorting"
    private const val KEY_SHELF = "shelf_"
    private const val KEY_LIST = "list"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Order of a bookshelf section; A–Z until changed. */
    fun shelf(c: Context, s: Shelf.Section): SortOrder =
        SortOrder.parse(prefs(c).getString(KEY_SHELF + s.name, null), SortOrder.NAME_AZ)

    fun setShelf(c: Context, s: Shelf.Section, o: SortOrder) =
        prefs(c).edit().putString(KEY_SHELF + s.name, o.name).apply()

    /**
     * Order inside notebooks and sections (and the other note lists). Newest change first
     * until changed, as the lists have always been.
     */
    fun list(c: Context): SortOrder = SortOrder.parse(prefs(c).getString(KEY_LIST, null), SortOrder.MODIFIED_NEWEST)

    fun setList(c: Context, o: SortOrder) = prefs(c).edit().putString(KEY_LIST, o.name).apply()
}
