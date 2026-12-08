package com.inknotes.app.model

/**
 * Bullet lists and checklists in text boxes. A list item is a paragraph that starts with a
 * marker: "• " (bullet), "☐ " (open checkbox) or "☑ " (ticked). The markers are ordinary
 * characters in the note, so lists survive copy, export and older app versions; the renderer
 * draws the checkboxes itself.
 */
object TextLists {

    enum class Kind(val prefix: String) {
        BULLET("• "), CHECKBOX("☐ "), CHECKED("☑ ");

        val isChecklist: Boolean get() = this != BULLET
    }

    /** One text change: remove [remove] characters at [at], then insert [insert] there. */
    data class Edit(val at: Int, val remove: Int, val insert: String)

    fun hasAny(text: CharSequence): Boolean =
        Kind.entries.any { k -> text.startsWith(k.prefix) || text.contains("\n" + k.prefix) }

    /** The list marker at the start of the paragraph beginning at [lineStart], if any. */
    fun kindAt(text: CharSequence, lineStart: Int): Kind? =
        Kind.entries.firstOrNull { k ->
            lineStart >= 0 && lineStart + k.prefix.length <= text.length &&
                text.regionMatches(lineStart, k.prefix, 0, k.prefix.length)
        }

    /** Start of the paragraph containing [pos]. */
    fun lineStart(text: CharSequence, pos: Int): Int {
        var s = pos.coerceIn(0, text.length)
        while (s > 0 && text[s - 1] != '\n') s--
        return s
    }

    /** Starts of every paragraph touched by [start, end]. */
    fun lineStarts(text: CharSequence, start: Int, end: Int): List<Int> {
        val a = minOf(start, end).coerceIn(0, text.length)
        val b = maxOf(start, end).coerceIn(0, text.length)
        val out = arrayListOf(lineStart(text, a))
        for (i in a until b) if (text[i] == '\n' && i + 1 < b) out += i + 1
        return out
    }

    /** Are all paragraphs in [start, end] list items of this family (bullets / checklist)? */
    fun allAre(text: CharSequence, start: Int, end: Int, checklist: Boolean): Boolean =
        lineStarts(text, start, end).all { kindAt(text, it)?.isChecklist == checklist }

    /**
     * Turn the paragraphs in [start, end] into bullets or checklist items, or back into plain
     * paragraphs when they all already are. Edits are listed last-first, so applying them in
     * order keeps the positions valid.
     */
    fun toggle(text: CharSequence, start: Int, end: Int, checklist: Boolean): List<Edit> {
        val starts = lineStarts(text, start, end)
        val remove = starts.all { kindAt(text, it)?.isChecklist == checklist }
        val target = if (checklist) Kind.CHECKBOX else Kind.BULLET
        val out = ArrayList<Edit>()
        for (ls in starts.asReversed()) {
            val k = kindAt(text, ls)
            when {
                remove -> if (k != null) out += Edit(ls, k.prefix.length, "")
                k == null -> out += Edit(ls, 0, target.prefix)
                k.isChecklist != checklist -> out += Edit(ls, k.prefix.length, target.prefix)
            }
        }
        return out
    }

    /**
     * The user just typed a line break at [pos] (text[pos] == '\n'). In a list this starts
     * the next item; on an empty item it ends the list instead (the marker and the new line
     * break are removed). Null when the line isn't a list item.
     */
    fun afterNewline(text: CharSequence, pos: Int): Edit? {
        if (pos !in text.indices || text[pos] != '\n') return null
        val ls = lineStart(text, pos)
        val k = kindAt(text, ls) ?: return null
        if (pos - ls <= k.prefix.length) return Edit(ls, pos + 1 - ls, "")
        val next = if (k.isChecklist) Kind.CHECKBOX else Kind.BULLET
        return Edit(pos + 1, 0, next.prefix)
    }

    /** Tick or untick the checkbox of the paragraph starting at [lineStart]. */
    fun toggleCheck(text: CharSequence, lineStart: Int): Edit? = when (kindAt(text, lineStart)) {
        Kind.CHECKBOX -> Edit(lineStart, 1, Kind.CHECKED.prefix.substring(0, 1))
        Kind.CHECKED -> Edit(lineStart, 1, Kind.CHECKBOX.prefix.substring(0, 1))
        else -> null
    }

    /** Apply edits to a plain string (the app applies them to styled text the same way). */
    fun applyTo(text: String, edits: List<Edit>): String {
        val sb = StringBuilder(text)
        for (e in edits) sb.replace(e.at, e.at + e.remove, e.insert)
        return sb.toString()
    }
}
