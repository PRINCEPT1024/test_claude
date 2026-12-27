package com.inknotes.app.model

import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.abs

/**
 * Where a link points: a notebook or section ([folderId]), a note ([noteId]), or a place in a
 * note (a [noteId] plus an anchor). Links name things by id, so renaming, moving, sorting or
 * restoring from a backup never breaks them.
 *
 * A place is found, in order of preference, by its [quote] (the linked words, searched for in
 * text box [textId] first and then anywhere in the note), by the characters [start]..[end] in
 * that box, by the ink [strokes], by the [region] they covered, or by the sheet [page].
 *
 * For a protected or hidden target [quote] is left empty, so none of its words are copied into
 * the note holding the link.
 *
 * [auto]: the link's words are a label the app writes (the target's title, or "Private link"),
 * kept up to date when the target is renamed, protected or hidden.
 */
data class NoteLink(
    val folderId: String? = null,
    val noteId: String? = null,
    val textId: String? = null,
    val start: Int = -1,
    val end: Int = -1,
    val quote: String = "",
    val strokes: List<String> = emptyList(),
    /** Page area [left, top, right, bottom] of the linked ink, when it was linked. */
    val region: List<Float> = emptyList(),
    /** 0-based sheet (or PDF page); -1 for none. */
    val page: Int = -1,
    val auto: Boolean = false,
) {
    val isFolder: Boolean get() = folderId != null && noteId == null
    val isPlace: Boolean get() = noteId != null && (textId != null || strokes.isNotEmpty() || region.size == 4 || page >= 0)

    /** The notebook, section or note it points at. */
    val targetId: String? get() = noteId ?: folderId

    fun toUri(): String {
        val q = ArrayList<String>()
        fun add(k: String, v: String) { q += k + "=" + URLEncoder.encode(v, "UTF-8") }
        folderId?.let { add("f", it) }
        noteId?.let { add("n", it) }
        textId?.let { add("t", it) }
        if (start >= 0) add("s", start.toString())
        if (end >= 0) add("e", end.toString())
        if (quote.isNotEmpty()) add("q", quote)
        if (strokes.isNotEmpty()) add("k", strokes.joinToString(","))
        if (region.size == 4) add("r", region.joinToString(",") { trim(it) })
        if (page >= 0) add("p", page.toString())
        if (auto) add("a", "1")
        return PREFIX + q.joinToString("&")
    }

    companion object {
        const val PREFIX = "inknotes://link?"

        /** Longest quote kept (enough to find the words again). */
        const val MAX_QUOTE = 120

        fun parse(uri: String?): NoteLink? {
            if (uri == null || !uri.startsWith(PREFIX)) return null
            val m = HashMap<String, String>()
            for (part in uri.substring(PREFIX.length).split('&')) {
                val i = part.indexOf('=')
                if (i <= 0) continue
                m[part.substring(0, i)] = runCatching { URLDecoder.decode(part.substring(i + 1), "UTF-8") }.getOrNull() ?: continue
            }
            val link = NoteLink(
                folderId = m["f"]?.takeIf { it.isNotBlank() },
                noteId = m["n"]?.takeIf { it.isNotBlank() },
                textId = m["t"]?.takeIf { it.isNotBlank() },
                start = m["s"]?.toIntOrNull() ?: -1,
                end = m["e"]?.toIntOrNull() ?: -1,
                quote = m["q"].orEmpty(),
                strokes = m["k"]?.split(',')?.filter { it.isNotBlank() }.orEmpty(),
                region = m["r"]?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 4 }.orEmpty(),
                page = m["p"]?.toIntOrNull() ?: -1,
                auto = m["a"] == "1",
            )
            return link.takeIf { it.targetId != null }
        }

        private fun trim(f: Float): String = if (f == f.toLong().toFloat()) f.toLong().toString() else "%.1f".format(java.util.Locale.ROOT, f)

        fun toNote(noteId: String, auto: Boolean = false) = NoteLink(noteId = noteId, auto = auto)
        fun toFolder(folderId: String, auto: Boolean = false) = NoteLink(folderId = folderId, auto = auto)

        /** A link to words [start, end) of text box [t] in note [noteId]; no quote when [private]. */
        fun toText(noteId: String, t: TextItem, start: Int, end: Int, private: Boolean): NoteLink {
            val a = start.coerceIn(0, t.text.length)
            val b = end.coerceIn(a, t.text.length)
            val quote = if (private) "" else t.text.substring(a, b).trim().take(MAX_QUOTE)
            return NoteLink(noteId = noteId, textId = t.id, start = a, end = b, quote = quote)
        }

        /** A link to handwriting: the strokes and the area they cover. */
        fun toInk(noteId: String, strokeIds: List<String>, bounds: FloatArray, page: Int) = NoteLink(
            noteId = noteId, strokes = strokeIds, region = bounds.take(4), page = page,
        )

        fun toPage(noteId: String, page: Int) = NoteLink(noteId = noteId, page = page)
    }
}

/** Handwriting made into a link: [strokes] (ids) open [link] (a [NoteLink] uri). */
data class InkLink(val id: String, val strokes: List<String>, val link: String)

/** Where in a note a link's place was found. */
sealed class LinkSpot {
    /** Characters [start, end) of text box [textId]. */
    data class Text(val textId: String, val start: Int, val end: Int) : LinkSpot()
    /** An area of the page (ink). */
    data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) : LinkSpot()
    /** These strokes (those still there). */
    data class Ink(val strokes: List<String>) : LinkSpot()
    data class Page(val index: Int) : LinkSpot()
}

object Links {

    /** The links in a text box's spans, in text order. */
    fun inText(t: TextItem): List<TextSpan> = t.spans.filter { it.kind == SpanKind.LINK }.sortedBy { it.start }

    /** The link at character [offset] of [t], if any. */
    fun at(t: TextItem, offset: Int): TextSpan? =
        t.spans.firstOrNull { it.kind == SpanKind.LINK && offset >= it.start && offset < it.end }

    /** Every link in a note (text and ink). */
    fun all(doc: NoteDocument): List<NoteLink> =
        doc.texts.flatMap { t -> inText(t).mapNotNull { NoteLink.parse(it.value) } } +
            doc.inkLinks.mapNotNull { NoteLink.parse(it.link) }

    /** Ids of everything a note links to (notes and folders), for "Linked from". */
    fun targets(doc: NoteDocument): Set<String> = all(doc).mapNotNullTo(LinkedHashSet()) { it.targetId }

    /** Drop ink links whose strokes are all gone, and dead strokes from the others. */
    fun pruneInk(doc: NoteDocument): Boolean {
        if (doc.inkLinks.isEmpty()) return false
        val live = doc.strokes.mapTo(HashSet()) { it.id }
        var changed = false
        val it = doc.inkLinks.listIterator()
        while (it.hasNext()) {
            val l = it.next()
            val keep = l.strokes.filter { s -> s in live }
            when {
                keep.isEmpty() -> { it.remove(); changed = true }
                keep.size != l.strokes.size -> { it.set(l.copy(strokes = keep)); changed = true }
            }
        }
        return changed
    }

    /** The ink link a stroke belongs to. */
    fun inkLinkOf(doc: NoteDocument, strokeId: String): InkLink? = doc.inkLinks.firstOrNull { strokeId in it.strokes }

    /**
     * Find a link's place in [doc]. Words are looked for where they were first (the same box,
     * nearest to where they were), then anywhere in the note; then the characters linked, the
     * ink, the area and the page. Null: the note itself (top of the page).
     */
    fun resolve(doc: NoteDocument, link: NoteLink): LinkSpot? {
        val box = doc.text(link.textId)
        if (link.quote.isNotEmpty()) {
            if (box != null) findQuote(box.text, link.quote, link.start)?.let { return LinkSpot.Text(box.id, it, it + link.quote.length) }
            for (t in doc.texts) {
                if (t === box) continue
                findQuote(t.text, link.quote, 0)?.let { return LinkSpot.Text(t.id, it, it + link.quote.length) }
            }
        }
        if (box != null) {
            val s = link.start.coerceIn(0, box.text.length)
            val e = link.end.coerceIn(s, box.text.length)
            return LinkSpot.Text(box.id, s, if (e > s) e else box.text.length)
        }
        if (link.strokes.isNotEmpty() && doc.strokes.any { it.id in link.strokes }) {
            // The canvas works out the strokes' area (ink on pictures moves with them).
            return LinkSpot.Ink(link.strokes)
        }
        if (link.region.size == 4) return LinkSpot.Area(link.region[0], link.region[1], link.region[2], link.region[3])
        if (link.page >= 0) return LinkSpot.Page(link.page)
        return null
    }

    /** Where [quote] occurs in [text], the occurrence nearest [near]; case and spacing ignored. */
    fun findQuote(text: String, quote: String, near: Int): Int? {
        if (quote.isEmpty() || text.isEmpty()) return null
        var best: Int? = null
        var i = text.indexOf(quote)
        while (i >= 0) {
            if (best == null || abs(i - near) < abs(best - near)) best = i
            i = text.indexOf(quote, i + 1)
        }
        if (best != null) return best
        i = text.indexOf(quote, ignoreCase = true)
        return if (i >= 0) i else null
    }

    /**
     * Rewrite the words of auto-labelled links ([NoteLink.auto]) with [labelFor] (null keeps
     * them), moving the other formatting and audio marks along. Null when nothing changed.
     */
    fun relabel(t: TextItem, labelFor: (NoteLink) -> String?): TextItem? {
        var text = t.text
        var spans = t.spans
        var audio = t.audio
        var changed = false
        // Back to front, so earlier offsets stay valid.
        for (link in inText(t).asReversed()) {
            val parsed = NoteLink.parse(link.value) ?: continue
            if (!parsed.auto) continue
            val label = labelFor(parsed)?.takeIf { it.isNotEmpty() } ?: continue
            val s = link.start.coerceIn(0, text.length)
            val e = link.end.coerceIn(s, text.length)
            if (text.substring(s, e) == label) continue
            text = text.substring(0, s) + label + text.substring(e)
            val delta = label.length - (e - s)
            fun map(p: Int, isEnd: Boolean): Int = when {
                p < s || (p == s && !isEnd) -> p
                p >= e && !(p == e && p == s) -> p + delta
                else -> if (isEnd) s + label.length else s
            }
            spans = spans.mapNotNull { sp ->
                if (sp === link) return@mapNotNull sp.copy(start = s, end = s + label.length)
                val ns = map(sp.start, false)
                val ne = map(sp.end, true)
                if (ne > ns) sp.copy(start = ns, end = ne) else null
            }
            audio = audio.mapNotNull { m ->
                when {
                    m.offset < s -> m
                    m.offset >= e -> m.copy(offset = m.offset + delta)
                    else -> null
                }
            }
            changed = true
        }
        return if (changed) t.copy(text = text, spans = spans, audio = audio) else null
    }

    /** [relabel] every text box of [doc]; true when any changed. */
    fun relabelAll(doc: NoteDocument, labelFor: (NoteLink) -> String?): Boolean {
        var changed = false
        for (i in doc.texts.indices) {
            relabel(doc.texts[i], labelFor)?.let { doc.texts[i] = it; changed = true }
        }
        return changed
    }

    /**
     * Put a link on [start, end) of a text box's spans (replacing any link that overlaps), or
     * remove links there when [uri] is null.
     */
    fun setLink(spans: List<TextSpan>, start: Int, end: Int, uri: String?): List<TextSpan> {
        val out = ArrayList<TextSpan>()
        for (sp in spans) {
            if (sp.kind != SpanKind.LINK || sp.end <= start || sp.start >= end) { out += sp; continue }
            // Keep the parts of an older link outside the new range.
            if (sp.start < start) out += sp.copy(end = start)
            if (sp.end > end) out += sp.copy(start = end)
        }
        if (uri != null && end > start) out += TextSpan(start, end, SpanKind.LINK, uri)
        return out.sortedWith(compareBy({ it.start }, { it.kind.ordinal }))
    }
}

/** What a link points at, as far as the shelf shows it. */
data class LinkTarget(
    val id: String,
    val isFolder: Boolean,
    val title: String,
    /** On the hidden shelf (its title is never written into other notes). */
    val hidden: Boolean,
    /** Has a password (its own or a notebook's). */
    val locked: Boolean,
    /** In Recently deleted. */
    val trashed: Boolean,
    /** Deleted for good (or never existed here). */
    val missing: Boolean,
) {
    companion object {
        /** [noteTitle]: a note's title, or null when there is no such note. */
        fun of(lib: Library, link: NoteLink, noteTitle: (String) -> String?): LinkTarget? {
            val id = link.targetId ?: return null
            return if (link.isFolder) {
                val f = lib.folder(id)
                LinkTarget(
                    id, true, f?.name.orEmpty(), lib.isFolderHidden(id), lib.folderLocks(id).isNotEmpty(),
                    lib.isFolderTrashed(id), f == null,
                )
            } else {
                val title = noteTitle(id)
                LinkTarget(
                    id, false, title.orEmpty(), lib.isNoteHidden(id), lib.isNoteProtected(id),
                    lib.isNoteTrashed(id), title == null,
                )
            }
        }
    }
}

/**
 * How a link's words read when the app writes them. [hidden]: the target is on the hidden
 * shelf; [locked]: it has a password; [missing]: it no longer exists.
 */
object LinkLabel {
    const val LOCK = "\uD83D\uDD12 " // 🔒 and a space

    /**
     * The words for an auto-labelled link to [t]; null (keep the words) when it is missing.
     * A hidden target always reads [privateText]; a protected one gets a lock. A place inside a
     * note adds where ([forPlace]).
     */
    fun of(t: LinkTarget?, link: NoteLink, untitled: String, privateText: String, pageWord: String, inkWord: String): String? {
        if (t == null || t.missing) return null
        val base = forTarget(t.title.ifBlank { untitled }, t.hidden, t.locked, privateText)
        return if (link.isPlace) forPlace(base, link, pageWord, inkWord, t.hidden) else base
    }

    /** Is a place in this target private: no words of it may be copied into a link? */
    fun isPrivate(t: LinkTarget?, encrypted: Boolean): Boolean = encrypted || t == null || t.hidden || t.locked

    fun forTarget(title: String, hidden: Boolean, locked: Boolean, privateText: String): String = when {
        hidden -> LOCK + privateText
        locked -> LOCK + title
        else -> title
    }

    /** "Title › “words”", "Title › page 3" or just the title, for a place in a note. */
    fun forPlace(base: String, link: NoteLink, pageWord: String, inkWord: String, hidden: Boolean): String {
        if (hidden) return base
        val q = link.quote.replace(Regex("\\s+"), " ").trim()
        val where = when {
            q.isNotEmpty() -> "“" + (if (q.length > 40) q.take(40).trimEnd() + "…" else q) + "”"
            link.strokes.isNotEmpty() -> inkWord
            link.page >= 0 -> "$pageWord ${link.page + 1}"
            else -> return base
        }
        return "$base › $where"
    }
}
