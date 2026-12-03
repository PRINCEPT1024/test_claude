package com.inknotes.app.model

/** Plain-text range helpers for formatting (no Android dependencies, so they are unit-tested). */
object TextRanges {

    private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '_' || c == '\'' || c == '’'

    /**
     * The word around a cursor at [pos], as [start, end), when the cursor is strictly inside a
     * word (word characters on both sides). Like a word processor, formatting with just a
     * cursor in the middle of a word applies to that word; at a word's edge it doesn't.
     */
    fun wordAt(text: CharSequence, pos: Int): Pair<Int, Int>? {
        if (pos <= 0 || pos >= text.length) return null
        if (!isWordChar(text[pos - 1]) || !isWordChar(text[pos])) return null
        var s = pos
        var e = pos
        while (s > 0 && isWordChar(text[s - 1])) s--
        while (e < text.length && isWordChar(text[e])) e++
        return s to e
    }

    /** Does a box of [width] fit its text tightly (no wrapping, no spare room)? */
    fun fitsContent(width: Float, naturalWidth: Float): Boolean =
        kotlin.math.abs(width - naturalWidth) <= FIT_TOLERANCE

    private const val FIT_TOLERANCE = 3f
}
