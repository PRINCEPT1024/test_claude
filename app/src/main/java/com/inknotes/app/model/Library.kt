package com.inknotes.app.model

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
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
    /** When it was moved to Recently deleted (0: it wasn't). */
    val trashedAt: Long = 0L,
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
    /** When it was moved to Recently deleted (0: it wasn't). */
    val trashedAt: Long = 0L,
)

/**
 * A password. It is never stored. PBKDF2-SHA256 (with a random salt) stretches it into a master
 * secret, from which two values are taken: [hash], kept to check a typed password, and a key
 * that is never stored and unseals [sealedKey], this lock's own random encryption key. That key
 * encrypts the notes the lock protects (see [com.inknotes.app.data.NoteCipher]), so changing
 * the password only re-seals one small key instead of every file.
 *
 * Formats ([version]):
 * - 3 (current): one 256-bit PBKDF2 block at [ITERATIONS] rounds; [hash] and the key are
 *   HMAC-SHA256 of it with two different labels.
 * - 2 (older): 512 bits of PBKDF2 at 60,000 rounds; the first 32 bytes are [hash] (the same as
 *   the very first locks, which had no [sealedKey]), the second 32 the key.
 * An older lock is upgraded to the current format the first time its password is typed
 * ([open] returns the upgraded lock, with the same [keyId] and key, so no note is re-encrypted).
 *
 * Copies of a lock (a deleted notebook passes its lock on to what was inside) share [keyId]
 * and the same key.
 */
data class Lock(
    val salt: String,
    val hash: String,
    val iterations: Int = LEGACY_ITERATIONS,
    val keyId: String = legacyId(salt),
    val sealedKey: String? = null,
    val version: Int = 2,
) {
    /** A lock opened with its password: its encryption key, and the lock to keep (upgraded if [upgraded]). */
    class Opened(val lock: Lock, val key: ByteArray, val upgraded: Boolean)

    /** Is [password] this lock's password? */
    fun matches(password: String): Boolean {
        val secrets = secrets(password) ?: return false
        secrets.second.fill(0)
        return true
    }

    /**
     * The checked password's key-encryption key, or null when [password] is wrong. An empty
     * password is never right (Android's PBKDF2 also throws on one), and a damaged lock (bad
     * salt, odd iteration count) counts as a wrong password, never a crash.
     */
    private fun secrets(password: String): Pair<Lock, ByteArray>? {
        if (password.isEmpty()) return null
        val expected = runCatching { Base64.getDecoder().decode(hash) }.getOrNull() ?: return null
        return if (version >= 3) {
            val master = runCatching { derive(password, salt, iterations, 256) }.getOrNull() ?: return null
            try {
                if (!MessageDigest.isEqual(expected, label(master, CHECK))) return null
                this to label(master, KEY)
            } finally {
                master.fill(0)
            }
        } else {
            val both = runCatching { derive(password, salt, iterations, 512) }.getOrNull() ?: return null
            try {
                if (!MessageDigest.isEqual(expected, both.copyOfRange(0, 32))) return null
                this to both.copyOfRange(32, 64)
            } finally {
                both.fill(0)
            }
        }
    }

    /** This lock's key if [password] is right, else null. */
    fun open(password: String): Opened? {
        val (_, kek) = secrets(password) ?: return null
        return try {
            val sealed = sealedKey
            val key = if (sealed != null) Crypto.open64(kek, sealed, aad()) else Crypto.newKey()
            if (sealed != null && version >= 3) {
                Opened(this, key, upgraded = false)
            } else {
                // Older format or no key yet: re-seal the same key the current way.
                Opened(seal(password, key, keyId, ITERATIONS), key, upgraded = true)
            }
        } catch (e: Crypto.BadData) {
            null
        } finally {
            kek.fill(0)
        }
    }

    /** The key is bound to its id, so a sealed key can't be passed off as another lock's. */
    private fun aad() = keyId.toByteArray(Charsets.UTF_8)

    fun toJson(): JSONObject = JSONObject().put("s", salt).put("h", hash).put("i", iterations).put("k", keyId)
        .apply { sealedKey?.let { put("w", it) } }
        .apply { if (version != 2) put("v", version) }

    companion object {
        /** PBKDF2 rounds for new locks (OWASP's guidance for PBKDF2-HMAC-SHA256). */
        const val ITERATIONS = 600_000
        /** Rounds of locks made before format 3. */
        const val LEGACY_ITERATIONS = 60_000
        /** Shortest password accepted. */
        const val MIN_LENGTH = 4

        private val CHECK = "InkNotes lock v3 check".toByteArray(Charsets.UTF_8)
        private val KEY = "InkNotes lock v3 key".toByteArray(Charsets.UTF_8)

        fun create(password: String, iterations: Int = ITERATIONS): Lock = createOpened(password, iterations).lock

        /** A new lock with a new random key, already open. */
        fun createOpened(password: String, iterations: Int = ITERATIONS): Opened {
            val key = Crypto.newKey()
            val id = Base64.getUrlEncoder().withoutPadding().encodeToString(Crypto.randomBytes(12))
            return Opened(seal(password, key, id, iterations), key, upgraded = false)
        }

        /** A current-format lock for [password] that seals [key] under [keyId]. */
        private fun seal(password: String, key: ByteArray, keyId: String, iterations: Int): Lock {
            val salt = Base64.getEncoder().encodeToString(Crypto.randomBytes(16))
            val master = derive(password, salt, iterations, 256)
            val kek = label(master, KEY)
            try {
                val hash = Base64.getEncoder().encodeToString(label(master, CHECK))
                return Lock(salt, hash, iterations, keyId, Crypto.seal64(kek, key, keyId.toByteArray(Charsets.UTF_8)), version = 3)
            } finally {
                kek.fill(0)
                master.fill(0)
            }
        }

        private fun label(master: ByteArray, what: ByteArray): ByteArray {
            val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            mac.init(javax.crypto.spec.SecretKeySpec(master, "HmacSHA256"))
            return mac.doFinal(what)
        }

        fun fromJson(o: JSONObject?): Lock? {
            o ?: return null
            val salt = o.optString("s").takeIf { it.isNotEmpty() } ?: return null
            val hash = o.optString("h").takeIf { it.isNotEmpty() } ?: return null
            return Lock(
                salt, hash, o.optInt("i", LEGACY_ITERATIONS),
                o.optString("k").ifEmpty { legacyId(salt) },
                o.optString("w").takeIf { it.isNotEmpty() },
                o.optInt("v", 2),
            )
        }

        /** A stable id for locks made before keys existed (from their salt). */
        fun legacyId(salt: String): String {
            val d = MessageDigest.getInstance("SHA-256").digest(salt.toByteArray(Charsets.UTF_8))
            return "s" + Base64.getUrlEncoder().withoutPadding().encodeToString(d.copyOfRange(0, 12))
        }

        /**
         * PBKDF2-SHA256. Its output is made of independent 32-byte blocks, so the first block of
         * a 512-bit result equals the 256-bit result the first locks stored as their hash.
         */
        private fun derive(password: String, salt: String, iterations: Int, bits: Int): ByteArray {
            val spec = PBEKeySpec(password.toCharArray(), Base64.getDecoder().decode(salt), iterations, bits)
            return try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }
    }
}

/** Something in Recently deleted: a note or a notebook / section ([isFolder]). */
data class TrashEntry(val id: String, val isFolder: Boolean, val trashedAt: Long) {
    /** Days left (started days count) before it is deleted for good. */
    fun daysLeft(now: Long): Int = Trash.daysLeft(trashedAt, now)
}

/** How long Recently deleted keeps things. */
object Trash {
    const val KEEP_DAYS = 30
    const val KEEP_MS = KEEP_DAYS * 24L * 60 * 60 * 1000

    fun daysLeft(trashedAt: Long, now: Long): Int {
        val day = 24L * 60 * 60 * 1000
        val left = trashedAt + KEEP_MS - now
        return if (left <= 0) 0 else ((left + day - 1) / day).toInt().coerceAtMost(KEEP_DAYS)
    }

    fun expired(trashedAt: Long, now: Long): Boolean = trashedAt > 0 && now - trashedAt >= KEEP_MS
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

    /** Notebooks (parent null) or the sections of [parentId], by name; not those in Recently deleted. */
    fun children(parentId: String?): List<Folder> =
        folders.filter { it.parentId == parentId && it.trashedAt == 0L }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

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

    // ------------------------------------------------------------------ Recently deleted

    /** Is [id] in Recently deleted, itself or through the notebook it is a section of? */
    fun isFolderTrashed(id: String?): Boolean = path(id).any { it.trashedAt > 0 }

    /** Is the note in Recently deleted, itself or through its notebook / section? */
    fun isNoteTrashed(noteId: String): Boolean {
        val p = placement(noteId)
        return p.trashedAt > 0 || isFolderTrashed(p.folderId)
    }

    /** Notebooks and sections that aren't in Recently deleted. */
    fun liveFolders(): List<Folder> = folders.filter { !isFolderTrashed(it.id) }

    /** Move a note to Recently deleted; its files, filing and password stay as they are. */
    fun trashNote(noteId: String, at: Long) = update(noteId) { it.copy(trashedAt = at) }

    /** Move a notebook or section, with everything in it, to Recently deleted. */
    fun trashFolder(id: String, at: Long) = updateFolder(id) { it.copy(trashedAt = at) }

    fun restoreNote(noteId: String) = update(noteId) { it.copy(trashedAt = 0L) }

    fun restoreFolder(id: String) = updateFolder(id) { it.copy(trashedAt = 0L) }

    /**
     * What Recently deleted lists: notes and folders deleted on their own, not those inside a
     * deleted folder (they come back with it). Newest first.
     */
    fun trash(noteIds: Collection<String>): List<TrashEntry> {
        val out = ArrayList<TrashEntry>()
        for (f in folders) if (f.trashedAt > 0 && !isFolderTrashed(f.parentId)) out += TrashEntry(f.id, true, f.trashedAt)
        for (id in noteIds) {
            val p = notes[id] ?: continue
            if (p.trashedAt > 0 && !isFolderTrashed(p.folderId)) out += TrashEntry(id, false, p.trashedAt)
        }
        return out.sortedByDescending { it.trashedAt }
    }

    /** The notes inside folder [id] and its sections (to delete them with it). */
    fun notesUnder(id: String, all: Collection<String>): List<String> {
        val ids = descendants(id)
        return all.filter { placement(it).folderId in ids }
    }

    /** Remove folder [id] and its sections for good (their notes are deleted by the caller). */
    fun removeFolderForever(id: String) {
        val ids = descendants(id)
        folders.removeAll { it.id in ids }
        notes.keys.removeAll { notes[it]?.folderId in ids }
    }

    /** Passwords guarding [id]: its own and those of the notebook it is a section of, outermost first. */
    fun folderLocks(id: String?): List<Pair<String, Lock>> = path(id).mapNotNull { f -> f.lock?.let { f.id to it } }

    /** Passwords guarding a note: its notebook's (and section's), then its own. */
    fun noteLocks(noteId: String): List<Pair<String, Lock>> {
        val p = placement(noteId)
        return folderLocks(p.folderId) + listOfNotNull(p.lock?.let { noteId to it })
    }

    fun isNoteProtected(noteId: String): Boolean = noteLocks(noteId).isNotEmpty()

    /**
     * The lock whose key encrypts the note's files: its own password, else that of the nearest
     * protected section or notebook it is in, else (on the hidden shelf) the hidden shelf's.
     * Null: the note is stored unencrypted.
     */
    fun encryptionLock(noteId: String): Lock? {
        val p = placement(noteId)
        p.lock?.let { return it }
        path(p.folderId).asReversed().firstNotNullOfOrNull { it.lock }?.let { return it }
        return if (isNoteHidden(noteId)) hiddenShelfLock else null
    }

    /** Every lock in the library, by key id (copies share one). */
    fun locksByKey(): Map<String, Lock> {
        val out = LinkedHashMap<String, Lock>()
        hiddenShelfLock?.let { out[it.keyId] = it }
        folders.forEach { f -> f.lock?.let { out[it.keyId] = it } }
        notes.values.forEach { p -> p.lock?.let { out[it.keyId] = it } }
        return out
    }

    /** Put [new] in place of every copy of the lock with the same key id (e.g. once upgraded). */
    fun replaceLock(new: Lock) {
        for (i in folders.indices) if (folders[i].lock?.keyId == new.keyId) folders[i] = folders[i].copy(lock = new)
        for ((k, p) in notes.toList()) if (p.lock?.keyId == new.keyId) notes[k] = p.copy(lock = new)
        if (hiddenShelfLock?.keyId == new.keyId) hiddenShelfLock = new
    }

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
            if (f.trashedAt > 0) o.put("trashed", f.trashedAt)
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
            if (p.trashedAt > 0) o.put("trashed", p.trashedAt)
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
                        trashedAt = o.optLong("trashed", 0L),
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
                        trashedAt = o.optLong("trashed", 0L),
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
