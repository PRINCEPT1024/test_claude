package com.inknotes.app.text

/** How dictated words join the text already there: spacing and capitals, like typing them. */
object DictationText {
    /**
     * [phrase] as it should be inserted after [before]: a space in front unless at the start of
     * a line or after a space, and a capital first letter at the start of the text, a line or a
     * sentence.
     */
    fun join(before: CharSequence, phrase: String): String {
        val p = phrase.trim().replace(Regex("\\s+"), " ")
        if (p.isEmpty()) return ""
        val last = before.lastOrNull()
        val space = if (last == null || last == '\n' || last.isWhitespace() || p.first() in ",.;:!?)") "" else " "
        val sentenceStart = before.trimEnd().let { t -> t.isEmpty() || t.last() in ".!?\n" } ||
            before.lastOrNull() == '\n'
        val text = if (sentenceStart) p.replaceFirstChar { it.uppercaseChar() } else p
        return space + text
    }
}
