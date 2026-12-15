package com.inknotes.app.model

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * A notebook (top level) or a section inside one. Sections can hold further sections, but the
 * app only offers one level ("Biology" › "Week 3").
 */
data class Folder(
    val id: String,
    val name: String,
    /** Cover colour (ARGB). */
    val color: Int,
    val parentId: String? = null,
    val createdAt: Long = 0L,
    /** Who wrote it, printed on the cover; [authorShort] stands in on the shelf when it is long. */
    val author: String = "",
    val authorShort: String = "",
    val favorite: Boolean = false,
    /** Kept on the hidden shelf instead of the bookshelf. */
    val hidden: Boolean = false,
    /** Its own password, needed to open or delete it. */
    val lock: Lock? = null,
)

/** Where a note is filed and how it is marked. Notes with no entry are unfiled, untagged. */
data class NotePlacement(
    val folderId: String? = null,
    val tags: List<String> = emptyList(),
    val favorite: Boolean = false,
    val lastOpenedAt: Long = 0L,
    val author: String = "",
    val authorShort: String = "",
    val hidden: Boolean = false,
    val lock: Lock? = null,
)

/**
 * A password, kept only as a salted PBKDF2 hash: the password itself is never stored, and
 * can't be read back from this.
 */
data class Lock(val salt: String, val hash: String, val iterations: Int = ITERATIONS) {

    fun matches(password: String): Boolean {
        val expected = runCatching { Base64.getDecoder().decode(hash) }.getOrNull() ?: return false
        val got = derive(password, salt, iterations)
        return MessageDigest.isEqual(expected, got)
    }

    fun toJson(): JSONObject = JSONObject().put("s", salt).put("h", hash).put("i", iterations)

    companion object {
        const val ITERATIONS = 60_000
        /** Shortest password accepted. */
        const val MIN_LENGTH = 4

        fun create(password: String, iterations: Int = ITERATIONS): Lock {
            val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val salt = Base64.getEncoder().encodeToString(bytes)
            return Lock(salt, Base64.getEncoder().encodeToString(derive(password, salt, iterations)), iterations)
        }

        fun fromJson(o: JSONObject?): Lock? {
            o ?: return null
            val salt = o.optString("s").takeIf { it.isNotEmpty() } ?: return null
            val hash = o.optString("h").takeIf { it.isNotEmpty() } ?: return null
            return Lock(salt, hash, o.optInt("i", ITERATIONS))
        }

        private fun derive(password: String, salt: String, iterations: Int): ByteArray {
            val spec = PBEKeySpec(password.toCharArray(), Base64.getDecoder().decode(salt), iterations, 256)
            return try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }
    }
}

/** Author names on covers and spines. */
object Authors {
    /** Longest name that fits on a book on the shelf; longer ones need a short name. */
    const val SHELF_MAX = 16

    fun needsShort(author: String): Boolean = author.trim().length > SHELF_MAX

    /** What the shelf shows: the name, or its short form when the name is too long. */
    fun shelfName(author: String, short: String): String {
        val a = author.trim()
        if (!needsShort(a)) return a
        val s = short.trim()
        if (s.isNotEmpty()) return s.take(SHELF_MAX)
        // No short name (older books): initials and surname, "J. R. R. Tolkien" style.
        val words = a.split(Regex("\\s+"))
        val initials = words.dropLast(1).joinToString(" ") { it.take(1) + "." }
        return "$initials ${words.last()}".trim().take(SHELF_MAX)
    }
}

/**
 * The library: notebooks / sections and, for each note, its folder, tags, favourite mark and
 * when it was last opened. Stored in one small file, so filing or tagging a note never
 * rewrites the note itself.
 */
class Library(
    val folders: MutableList<Folder> = mutableListOf(),
    val notes: MutableMap<String, NotePlacement> = mutableMapOf(),
    /** Password of the hidden shelf (null until it is first set up). */
    var hiddenShelfLock: Lock? = null,
) {
    fun folder(id: String?): Folder? = if (id == null) null else folders.firstOrNull { it.id == id }

    fun placement(noteId: String): NotePlacement = notes[noteId] ?: NotePlacement()

    /** Notebooks (parent null) or the sections of [parentId], by name. */
    fun children(parentId: String?): List<Folder> =
        folders.filter { it.parentId == parentId }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    /** [id] and everything inside it. */
    fun descendants(id: String): Set<String> {
        val out = linkedSetOf(id)
        var grew = true
        while (grew) {
            grew = false
            for (f in folders) if (f.parentId != null && f.parentId in out && out.add(f.id)) grew = true
        }
        return out
    }

    /** Notebook › section › … down to [id] (empty for null / unknown). */
    fun path(id: String?): List<Folder> {
        val out = ArrayList<Folder>()
        var f = folder(id)
        val seen = HashSet<String>()
        while (f != null && seen.add(f.id)) {
            out += f
            f = folder(f.parentId)
        }
        return out.asReversed()
    }

    fun addFolder(f: Folder) {
        // A parent that doesn't exist (or a loop) makes it a notebook.
        val parent = f.parentId?.takeIf { p -> folder(p) != null && p != f.id }
        folders += f.copy(parentId = parent)
    }

    fun updateFolder(id: String, change: (Folder) -> Folder) {
        val i = folders.indexOfFirst { it.id == id }
        if (i >= 0) folders[i] = change(folders[i]).copy(id = id, parentId = folders[i].parentId)
    }

    /**
     * Remove a notebook or section. What was inside (notes and sections) moves up to its
     * parent, so deleting a folder never deletes notes.
     */
    /**
     * Remove a notebook or section; what was in it moves up a level. Whatever moves keeps the
     * protection it had: the deleted folder's password (unless it has its own) and, for a
     * hidden notebook, its place on the hidden shelf.
     */
    fun deleteFolder(id: String) {
        val f = folder(id) ?: return
        val hide = f.hidden && f.parentId == null
        folders.removeAll { it.id == id }
        for (i in folders.indices) if (folders[i].parentId == id) {
            val c = folders[i]
            folders[i] = c.copy(parentId = f.parentId, hidden = c.hidden || hide, lock = c.lock ?: f.lock)
        }
        for ((k, p) in notes.toList()) if (p.folderId == id) {
            notes[k] = p.copy(folderId = f.parentId, hidden = p.hidden || hide, lock = p.lock ?: f.lock)
        }
    }

    fun update(noteId: String, change: (NotePlacement) -> NotePlacement) {
        val next = change(placement(noteId))
        if (next == NotePlacement()) notes.remove(noteId) else notes[noteId] = next
    }

    fun moveNote(noteId: String, folderId: String?) =
        update(noteId) { it.copy(folderId = folderId?.takeIf { f -> folder(f) != null }) }

    fun setTags(noteId: String, tags: Collection<String>) = update(noteId) { it.copy(tags = normalizeTags(tags)) }

    fun toggleFavorite(noteId: String) = update(noteId) { it.copy(favorite = !it.favorite) }

    fun markOpened(noteId: String, at: Long) = update(noteId) { it.copy(lastOpenedAt = at) }

    fun toggleFolderFavorite(id: String) = updateFolder(id) { it.copy(favorite = !it.favorite) }

    /** Is [id] (or a notebook it is a section of) on the hidden shelf? */
    fun isFolderHidden(id: String?): Boolean = path(id).any { it.hidden }

    /** Is the note on the hidden shelf, itself or through its notebook? */
    fun isNoteHidden(noteId: String): Boolean {
        val p = placement(noteId)
        return p.hidden || isFolderHidden(p.folderId)
    }

    /** Passwords guarding [id]: its own and those of the notebook it is a section of, outermost first. */
    fun folderLocks(id: String?): List<Pair<String, Lock>> = path(id).mapNotNull { f -> f.lock?.let { f.id to it } }

    /** Passwords guarding a note: its notebook's (and section's), then its own. */
    fun noteLocks(noteId: String): List<Pair<String, Lock>> {
        val p = placement(noteId)
        return folderLocks(p.folderId) + listOfNotNull(p.lock?.let { noteId to it })
    }

    fun isNoteProtected(noteId: String): Boolean = noteLocks(noteId).isNotEmpty()

    /** Every tag in use, alphabetical. */
    fun allTags(): List<String> = notes.values.flatMap { it.tags }.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)

    /** Drop entries of notes that no longer exist. */
    fun prune(existing: Set<String>) {
        notes.keys.retainAll(existing)
    }

    /** Notes filed in [folderId] (not in its sections). Null: unfiled notes. */
    fun notesIn(folderId: String?, all: Collection<String>): List<String> =
        all.filter { placement(it).folderId == folderId }

    /** Number of notes in [folderId] and its sections. */
    fun countIn(folderId: String, all: Collection<String>): Int {
        val ids = descendants(folderId)
        return all.count { placement(it).folderId in ids }
    }

    /**
     * Add what [other] has (a restored backup): unknown folders and notes are added; for a
     * note both know, the more recently opened entry wins.
     */
    fun mergeFrom(other: Library) {
        if (hiddenShelfLock == null) hiddenShelfLock = other.hiddenShelfLock
        for (f in other.folders) if (folder(f.id) == null) folders += f
        for ((id, p) in other.notes) {
            val mine = notes[id]
            if (mine == null || p.lastOpenedAt > mine.lastOpenedAt) notes[id] = p
        }
    }

    fun toJson(): String {
        val fs = JSONArray()
        for (f in folders) {
            val o = JSONObject().put("id", f.id).put("name", f.name).put("color", f.color).put("createdAt", f.createdAt)
            if (f.parentId != null) o.put("parent", f.parentId)
            if (f.author.isNotEmpty()) o.put("author", f.author)
            if (f.authorShort.isNotEmpty()) o.put("authorShort", f.authorShort)
            if (f.favorite) o.put("fav", true)
            if (f.hidden) o.put("hidden", true)
            f.lock?.let { o.put("lock", it.toJson()) }
            fs.put(o)
        }
        val ns = JSONObject()
        for ((id, p) in notes) {
            val o = JSONObject()
            if (p.folderId != null) o.put("folder", p.folderId)
            if (p.tags.isNotEmpty()) o.put("tags", JSONArray(p.tags))
            if (p.favorite) o.put("fav", true)
            if (p.lastOpenedAt > 0) o.put("opened", p.lastOpenedAt)
            if (p.author.isNotEmpty()) o.put("author", p.author)
            if (p.authorShort.isNotEmpty()) o.put("authorShort", p.authorShort)
            if (p.hidden) o.put("hidden", true)
            p.lock?.let { o.put("lock", it.toJson()) }
            ns.put(id, o)
        }
        val root = JSONObject().put("version", 1).put("folders", fs).put("notes", ns)
        hiddenShelfLock?.let { root.put("hiddenShelf", it.toJson()) }
        return root.toString()
    }

    companion object {
        fun fromJson(json: String): Library {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return Library()
            val lib = Library()
            root.optJSONArray("folders")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").takeIf { it.isNotEmpty() } ?: continue
                    lib.folders += Folder(
                        id = id,
                        name = o.optString("name", ""),
                        color = o.optInt("color", COVER_COLORS[0]),
                        parentId = o.optString("parent", "").takeIf { it.isNotEmpty() },
                        createdAt = o.optLong("createdAt", 0L),
                        author = o.optString("author", ""),
                        authorShort = o.optString("authorShort", ""),
                        favorite = o.optBoolean("fav", false),
                        hidden = o.optBoolean("hidden", false),
                        lock = Lock.fromJson(o.optJSONObject("lock")),
                    )
                }
            }
            // Parents that are missing make their sections notebooks.
            val ids = lib.folders.map { it.id }.toSet()
            for (i in lib.folders.indices) {
                val p = lib.folders[i].parentId
                if (p != null && (p !in ids || p == lib.folders[i].id)) lib.folders[i] = lib.folders[i].copy(parentId = null)
            }
            root.optJSONObject("notes")?.let { ns ->
                for (id in ns.keys()) {
                    val o = ns.optJSONObject(id) ?: continue
                    val tags = o.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                    lib.notes[id] = NotePlacement(
                        folderId = o.optString("folder", "").takeIf { it.isNotEmpty() && it in ids },
                        tags = normalizeTags(tags),
                        favorite = o.optBoolean("fav", false),
                        lastOpenedAt = o.optLong("opened", 0L),
                        author = o.optString("author", ""),
                        authorShort = o.optString("authorShort", ""),
                        hidden = o.optBoolean("hidden", false),
                        lock = Lock.fromJson(o.optJSONObject("lock")),
                    )
                }
            }
            lib.hiddenShelfLock = Lock.fromJson(root.optJSONObject("hiddenShelf"))
            return lib
        }

        /** Trimmed, without a leading '#', no blanks or duplicates (case-insensitive). */
        fun normalizeTags(tags: Collection<String>): List<String> {
            val seen = HashSet<String>()
            val out = ArrayList<String>()
            for (t in tags) {
                val clean = t.trim().trimStart('#').trim().replace(Regex("\\s+"), " ")
                if (clean.isNotEmpty() && seen.add(clean.lowercase())) out += clean
            }
            return out
        }

        /** Tags typed as "biology, exam #week3". */
        fun parseTags(text: String): List<String> = normalizeTags(text.split(',', '#', ';', '\n'))

        /** Notebook cover colours. */
        val COVER_COLORS = intArrayOf(
            0xFF3949AB.toInt(), 0xFF1E88E5.toInt(), 0xFF00897B.toInt(), 0xFF43A047.toInt(),
            0xFFF9A825.toInt(), 0xFFFB8C00.toInt(), 0xFFE53935.toInt(), 0xFFD81B60.toInt(),
            0xFF8E24AA.toInt(), 0xFF6D4C41.toInt(), 0xFF546E7A.toInt(), 0xFF212121.toInt(),
        )
    }
}

/** Finding notes by their words. */
object NoteSearch {

    /** Lower case without accents, so "café" finds "Cafe". */
    fun fold(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

    /** Words of a query; "#tag" words are tag filters. */
    class Query(val words: List<String>, val tags: List<String>) {
        val isEmpty: Boolean get() = words.isEmpty() && tags.isEmpty()
    }

    fun parse(query: String): Query {
        val words = ArrayList<String>()
        val tags = ArrayList<String>()
        for (w in query.trim().split(Regex("\\s+"))) {
            if (w.isEmpty()) continue
            if (w.startsWith("#") && w.length > 1) tags += fold(w.substring(1)) else words += fold(w)
        }
        return Query(words, tags)
    }

    /** Every word appears in the title, text or tags, and every #tag is one of [tags]. */
    fun matches(q: Query, title: String, text: String, tags: List<String>): Boolean {
        if (q.isEmpty) return true
        val folded = fold(title + "\n" + text + "\n" + tags.joinToString(" "))
        val tagSet = tags.map { fold(it) }.toSet()
        return q.words.all { it in folded } && q.tags.all { t -> tagSet.any { it == t || it.startsWith(t) } }
    }

    /** A short bit of [text] around the first word of [q] that it contains ("" if none). */
    fun snippet(q: Query, text: String, radius: Int = 40): String {
        if (q.words.isEmpty() || text.isEmpty()) return ""
        val folded = fold(text)
        // Folding can change lengths (rare); fall back to the start of the text then.
        val sameLength = folded.length == text.length
        for (w in q.words) {
            val at = folded.indexOf(w)
            if (at < 0) continue
            if (!sameLength) return text.take(radius * 2).replace('\n', ' ').trim()
            val start = (at - radius).coerceAtLeast(0)
            val end = (at + w.length + radius).coerceAtMost(text.length)
            val body = text.substring(start, end).replace('\n', ' ').trim()
            return (if (start > 0) "…" else "") + body + (if (end < text.length) "…" else "")
        }
        return ""
    }

    /** Words of a note that search looks at: typed text, [extra] (read handwriting) and lecture transcripts. */
    fun indexText(doc: NoteDocument, extra: String = ""): String = buildString {
        for (t in doc.texts) if (t.text.isNotBlank()) appendLine(t.text)
        if (extra.isNotBlank()) appendLine(extra)
        for (r in doc.recordings) if (r.transcript.isNotEmpty()) appendLine(Transcript.plain(r.transcript))
    }.trim()
}
