package com.inknotes.app.model

/**
 * Text rules for typing on a hardware keyboard (the on-screen keyboard does these itself):
 * where words end, capitalising sentences, and keeping the case of a corrected word.
 */
object AutoText {

    /** Characters that end a word, which is when it gets spell-checked. */
    fun isBoundary(c: Char): Boolean = c == ' ' || c == '\n' || c in ".,;:!?)\""

    private fun isWordChar(c: Char) = c.isLetter() || c == '\''

    /**
     * Start of the word that ends at [end] (exclusive), or -1 when there's no plain word there
     * (nothing, or letters glued to digits / symbols like "abc123" or "x@y").
     */
    fun wordStart(t: CharSequence, end: Int): Int {
        if (end <= 0 || end > t.length) return -1
        var i = end
        while (i > 0 && isWordChar(t[i - 1])) i--
        // No leading apostrophes ('quoted).
        while (i < end && t[i] == '\'') i++
        if (i >= end) return -1
        if (i > 0 && (t[i - 1].isLetterOrDigit() || t[i - 1] in "@#_/\\-")) return -1
        return i
    }

    /** [suggestion] written the way [typed] was: "Teh" -> "The", "TEH" -> "THE". */
    fun matchCase(typed: String, suggestion: String): String {
        if (typed.isEmpty() || suggestion.isEmpty()) return suggestion
        val letters = typed.filter { it.isLetter() }
        if (letters.length > 1 && letters.all { it.isUpperCase() }) return suggestion.uppercase()
        if (typed[0].isUpperCase()) return suggestion.replaceFirstChar { it.uppercaseChar() }
        return suggestion
    }

    /**
     * Does a letter typed at [pos] start a sentence? True at the start of a paragraph (after a
     * list marker, if any) and after ". ", "! " or "? ".
     */
    fun isSentenceStart(t: CharSequence, pos: Int): Boolean {
        if (pos < 0 || pos > t.length) return false
        val ls = TextLists.lineStart(t, pos)
        val contentStart = ls + (TextLists.kindAt(t, ls)?.prefix?.length ?: 0)
        if (pos == contentStart) return true
        if (pos < contentStart) return false
        var i = pos
        while (i > contentStart && t[i - 1] == ' ') i--
        if (i == pos) return false // in the middle of a word
        if (i == contentStart) return true
        return t[i - 1] in ".!?"
    }
}
