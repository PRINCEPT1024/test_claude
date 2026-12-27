package com.inknotes.app.model

/**
 * What another app shared with InkNotes, read from its Share intent: a PDF, pictures, or text.
 * [uris] are content addresses (as strings, so this stays plain Kotlin and testable).
 */
class SharedContent private constructor(
    val kind: Kind,
    val uris: List<String>,
    val text: String,
    /** A name to start the note with (the file's name, the subject, or the first words). */
    val suggestedName: String,
) {
    enum class Kind { PDF, PICTURES, TEXT }

    companion object {
        /** Longest name taken from shared text. */
        const val NAME_MAX = 60

        /** Shared files of MIME [type] (a PDF, or pictures); null if not something InkNotes opens. */
        fun forFiles(type: String, uris: List<String>, fileName: String?): SharedContent? {
            if (uris.isEmpty()) return null
            val t = type.lowercase()
            val name = fileName?.substringBeforeLast('.')?.trim().orEmpty()
            return when {
                t == "application/pdf" || (fileName?.endsWith(".pdf", ignoreCase = true) == true) ->
                    SharedContent(Kind.PDF, uris.take(1), "", name)
                t.startsWith("image/") -> SharedContent(Kind.PICTURES, uris, "", if (uris.size == 1) name else "")
                else -> null
            }
        }

        /** Shared text (a web page's link and title, a passage…); null if there is none. */
        fun forText(text: String?, subject: String?): SharedContent? {
            val body = text?.trim().orEmpty()
            if (body.isEmpty()) return null
            return SharedContent(Kind.TEXT, emptyList(), body, nameFor(body, subject))
        }

        fun nameFor(text: String, subject: String?): String {
            val s = subject?.trim().orEmpty()
            if (s.isNotEmpty()) return s.take(NAME_MAX).trim()
            val first = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            if (first.length <= NAME_MAX) return first
            // Cut at a word, not in the middle of one.
            val cut = first.take(NAME_MAX)
            val space = cut.lastIndexOf(' ')
            return (if (space > NAME_MAX / 2) cut.substring(0, space) else cut).trim() + "…"
        }
    }
}
