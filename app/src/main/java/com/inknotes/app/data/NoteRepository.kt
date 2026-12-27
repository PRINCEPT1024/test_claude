package com.inknotes.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.inknotes.app.model.BackupArchive
import com.inknotes.app.model.CardDeck
import com.inknotes.app.model.ImageItem
import com.inknotes.app.model.Library
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NoteSerializer
import com.inknotes.app.model.NotePlacement
import com.inknotes.app.model.NoteSummary
import com.inknotes.app.model.PageBackground
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.PdfBacking
import com.inknotes.app.model.PdfPageSize
import com.inknotes.app.model.newId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * File-based storage. Every note lives in its own folder:
 *
 *   files/notes/<id>/note.json    full document
 *   files/notes/<id>/meta.json    title + timestamps (cheap to list)
 *   files/notes/<id>/thumb.png    preview for the list screen
 *   files/notes/<id>/images/      pictures inserted into the note
 *   files/notes/<id>/key.json     only for encrypted notes: the sealed content key (see [NoteCipher])
 *   files/notes/<id>/cards.json   only for encrypted notes: their flashcards, sealed
 *   files/notes/<id>/pdf/         an imported PDF the note is written on
 *   files/notes/<id>/audio/       recordings made while writing
 *
 * All disk work goes through one single-threaded [dispatcher], so a save queued when the
 * editor closes always completes before the list screen reloads.
 */
class NoteRepository private constructor(context: Context) {

    private val filesDir: File = context.filesDir
    private val root = File(context.filesDir, "notes").apply { mkdirs() }
    private val libraryFile = File(context.filesDir, "library.json")
    private val deckFile = File(context.filesDir, "study.json")
    @Volatile private var deckCache: CardDeck? = null
    private var libraryCache: Library? = null
    /** Copied pictures are kept here, so they can be pasted even after the original is gone. */
    private val clipDir = File(context.filesDir, "clipboard")
    private val resolver = context.contentResolver

    /** Encryption of protected notes' folders. */
    val cipher = NoteCipher(root)
    /** Decrypted copies that a reader needs as a real file (a PDF, a recording); deleted after use. */
    private val plainDir = File(context.cacheDir, "plain").apply { deleteRecursively() }

    val dispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "note-io") }.asCoroutineDispatcher()

    /** Scope for work that must outlive a screen (e.g. saving when the editor closes). */
    val appScope = CoroutineScope(SupervisorJob() + dispatcher)

        fun noteDir(id: String) = File(root, id)
    fun imagesDir(id: String) = File(noteDir(id), "images")
    fun imageFile(noteId: String, fileName: String) = File(imagesDir(noteId), fileName)

    fun listNotes(): List<NoteSummary> {
        val dirs = root.listFiles { f -> f.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir ->
            val meta = File(dir, "meta.json")
            if (!meta.exists()) return@mapNotNull null
            runCatching {
                val o = JSONObject(meta.readText())
                val thumb = File(dir, "thumb.png")
                NoteSummary(
                    id = o.getString("id"),
                    title = o.optString("title", ""),
                    updatedAt = o.optLong("updatedAt"),
                    thumbnailPath = if (thumb.exists() && !cipher.isEncrypted(dir.name)) thumb.absolutePath else null,
                    createdAt = o.optLong("createdAt", o.optLong("updatedAt")),
                    text = o.optString("text", ""),
                )
            }.getOrNull()
        }.sortedByDescending { it.updatedAt }
    }

    // ------------------------------------------------------------------ links

    /**
     * Notes that link to any of [targets]: unencrypted ones from their meta file, encrypted ones
     * only when their key is unlocked right now (so a locked note never shows up). Call on
     * [dispatcher].
     */
    fun linkedFrom(targets: Set<String>): List<String> {
        if (targets.isEmpty()) return emptyList()
        val dirs = root.listFiles { f -> f.isDirectory } ?: return emptyList()
        val out = ArrayList<String>()
        for (dir in dirs) {
            val id = dir.name
            if (!File(dir, "note.json").isFile) continue
            val links: Set<String> = if (cipher.isEncrypted(id)) {
                if (!cipher.canRead(id)) continue
                load(id)?.let { com.inknotes.app.model.Links.targets(it) } ?: continue
            } else {
                metaLinks(dir)
            }
            if (links.any { it in targets }) out += id
        }
        return out
    }

    private fun metaLinks(dir: File): Set<String> = runCatching {
        val arr = JSONObject(File(dir, "meta.json").readText()).optJSONArray("links") ?: return emptySet()
        (0 until arr.length()).mapTo(HashSet()) { arr.getString(it) }
    }.getOrDefault(emptySet())

    /**
     * Rewrite auto-labelled links in every note that has links (titles changed, something was
     * hidden or protected), except notes [skip] says are open in an editor. Encrypted notes are
     * updated only when unlocked; the others the next time they are opened. Call on [dispatcher].
     */
    fun relabelLinks(skip: (String) -> Boolean, labelFor: (com.inknotes.app.model.NoteLink) -> String?): Int {
        val dirs = root.listFiles { f -> f.isDirectory } ?: return 0
        var n = 0
        for (dir in dirs) {
            val id = dir.name
            if (skip(id) || !File(dir, "note.json").isFile) continue
            if (cipher.isEncrypted(id)) { if (!cipher.canRead(id)) continue } else if (metaLinks(dir).isEmpty()) continue
            val doc = load(id) ?: continue
            if (com.inknotes.app.model.Links.relabelAll(doc, labelFor) && save(doc, null)) n++
        }
        return n
    }

    /** Just the title of [id], from its small meta file (call on [dispatcher]). */
    fun titleOf(id: String): String? = runCatching {
        JSONObject(File(noteDir(id), "meta.json").readText()).optString("title", "")
    }.getOrNull()

    /** The note, or null if it doesn't exist or is encrypted and its password hasn't been given. */
    fun load(id: String): NoteDocument? {
        val file = File(noteDir(id), "note.json")
        if (!file.exists()) return null
        return runCatching { NoteSerializer.fromJson(cipher.readText(id, file)!!) }.getOrNull()
    }

    fun noteExists(id: String): Boolean = File(noteDir(id), "note.json").isFile

    /** Can the note's contents be read now (unencrypted, or its key unlocked)? */
    fun canRead(id: String): Boolean = cipher.canRead(id)

    /**
     * Save the note. False if it couldn't be: it is encrypted and its key is no longer unlocked
     * (nothing is ever written to an encrypted note in the clear).
     */
    fun save(doc: NoteDocument, thumbnail: Bitmap?): Boolean {
        val dir = noteDir(doc.id).apply { mkdirs() }
        return try {
            // A note made inside a protected notebook is encrypted before anything is written.
            secure(doc.id)
            cipher.writeText(doc.id, File(dir, "note.json"), NoteSerializer.toJson(doc))
            writeMeta(doc)
            if (thumbnail != null) {
                cipher.write(doc.id, File(dir, "thumb.png")) { thumbnail.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            true
        } catch (e: NoteCipher.LockedException) {
            android.util.Log.w("NoteRepository", "not saved: ${doc.id} is locked")
            false
        }
    }

    /**
     * meta.json is never encrypted (the shelf lists titles), so an encrypted note's has no words.
     * Others get, besides their typed and handwritten words, the words read from their pictures
     * and PDF pages ([com.inknotes.app.model.OcrIndex]).
     */
    private fun writeMeta(doc: NoteDocument) {
        val json = if (cipher.isEncrypted(doc.id)) JSONObject(NoteSerializer.metaJson(doc)).put("text", "").toString()
        else {
            val o = JSONObject(NoteSerializer.metaJson(doc))
            val read = ocrIndex(doc.id).searchText(doc.images.map { it.fileName }, doc.pdf != null)
            if (read.isNotEmpty()) o.put("text", (o.optString("text") + "\n" + read).trim())
            // What it links to, for "Linked from" (an encrypted note keeps its links to itself).
            val links = com.inknotes.app.model.Links.targets(doc)
            if (links.isNotEmpty()) o.put("links", org.json.JSONArray(links.toList()))
            o.toString()
        }
        writeAtomically(File(noteDir(doc.id), NoteCipher.META_FILE), json)
    }

    // ------------------------------------------------------------------ words in pictures and PDFs

    /** Called when a note gets new pictures or a PDF (to read their words in the background). */
    @Volatile var onMediaAdded: (() -> Unit)? = null

    private fun ocrFile(id: String) = File(noteDir(id), com.inknotes.app.model.OcrIndex.FILE)

    /** Words read so far from note [id]'s pictures and PDF (empty for encrypted notes). */
    fun ocrIndex(id: String): com.inknotes.app.model.OcrIndex {
        if (cipher.isEncrypted(id)) return com.inknotes.app.model.OcrIndex()
        val f = ocrFile(id)
        return com.inknotes.app.model.OcrIndex.fromJson(if (f.isFile) runCatching { f.readText() }.getOrNull() else null)
    }

    /**
     * What of note [id] is still to be read: pictures and PDF pages. Encrypted notes are never
     * read (their words aren't searchable from the shelf anyway). Cheap: only the folder is
     * listed, the note itself isn't loaded (call on [dispatcher]).
     */
    fun ocrPending(id: String): List<String> {
        if (!noteDir(id).isDirectory || cipher.isEncrypted(id)) return emptyList()
        val idx = ocrIndex(id)
        val images = imagesDir(id).list()?.filter { !it.endsWith(".tmp") }.orEmpty()
        var pages = 0
        val pdf = File(noteDir(id), "pdf").listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".pdf") }
        if (pdf != null) {
            if (idx.pdfPages < 0) {
                idx.pdfPages = runCatching { PdfPageCache.pageSizes(pdf).size }.getOrDefault(0)
                writeAtomically(ocrFile(id), idx.toJson())
            }
            pages = idx.pdfPages
        }
        return idx.pending(images, pages)
    }

    /** The note's PDF file, if it has one (unencrypted notes only). */
    fun ocrPdf(id: String): File? =
        if (cipher.isEncrypted(id)) null else File(noteDir(id), "pdf").listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".pdf") }

    /** Keep words read from note [id] and refresh its search words (call on [dispatcher]). */
    fun saveOcr(id: String, read: Map<String, String>) {
        if (read.isEmpty() || !noteDir(id).isDirectory || cipher.isEncrypted(id)) return
        val idx = ocrIndex(id)
        idx.texts.putAll(read)
        writeAtomically(ocrFile(id), idx.toJson())
        load(id)?.let { writeMeta(it) }
    }

    fun rename(id: String, title: String) {
        val doc = load(id) ?: return
        doc.title = title
        doc.updatedAt = System.currentTimeMillis()
        save(doc, null)
    }

    /** Ids of every stored note, including those in Recently deleted (call on [dispatcher]). */
    fun allNoteIds(): Set<String> =
        root.listFiles { f -> f.isDirectory && File(f, NoteCipher.META_FILE).exists() }?.map { it.name }?.toSet().orEmpty()

    /** Move a note to Recently deleted (call on [dispatcher]). */
    fun trashNote(id: String) = updateLibrary { it.trashNote(id, System.currentTimeMillis()) }

    /** Move a notebook or section, with what is in it, to Recently deleted (call on [dispatcher]). */
    fun trashFolder(id: String) = updateLibrary { it.trashFolder(id, System.currentTimeMillis()) }

    /** Delete a notebook or section and every note in it for good (call on [dispatcher]). */
    fun deleteFolderForever(id: String) {
        for (note in library().notesUnder(id, allNoteIds())) delete(note)
        updateLibrary { it.removeFolderForever(id) }
    }

    /**
     * Delete for good what has been in Recently deleted for [com.inknotes.app.model.Trash.KEEP_DAYS]
     * days. Returns how many notes went (call on [dispatcher]).
     */
    fun purgeTrash(now: Long = System.currentTimeMillis()): Int {
        val lib = library()
        val ids = allNoteIds()
        var removed = 0
        for (f in lib.folders.toList()) {
            if (lib.folder(f.id) != null && com.inknotes.app.model.Trash.expired(f.trashedAt, now)) {
                removed += lib.notesUnder(f.id, ids).size
                deleteFolderForever(f.id)
            }
        }
        for (id in ids) {
            if (com.inknotes.app.model.Trash.expired(library().placement(id).trashedAt, now) && noteDir(id).isDirectory) {
                delete(id)
                removed++
            }
        }
        return removed
    }

    /** Delete a note and its files for good. */
    fun delete(id: String) {
        noteDir(id).deleteRecursively()
        Keys.forgetNote(id)
        updateLibrary { it.notes.remove(id) }
        if (deck().forNote(id).isNotEmpty()) updateDeck { it.removeNote(id) }
    }

    // ------------------------------------------------------------------ flashcards

    /** Cards of unencrypted notes, kept in study.json. */
    private fun publicDeck(): CardDeck = publicDeckCache ?: run {
        val d = if (deckFile.exists()) CardDeck.fromJson(deckFile.readText()) else CardDeck()
        publicDeckCache = d
        d
    }
    private var publicDeckCache: CardDeck? = null
    private var deckVersion = -1
    /** Encrypted notes whose cards are in [deckCache] (their cards.json is rewritten on change). */
    private var privateLoaded: Set<String> = emptySet()

    private fun cardsFile(noteId: String) = File(noteDir(noteId), CARDS_FILE)

    /**
     * Every flashcard that can be read now: those in study.json, plus those of encrypted notes
     * whose key is unlocked, which live sealed in their own folder (call on [dispatcher]).
     */
    fun deck(): CardDeck {
        deckCache?.let { if (deckVersion == Keys.version) return it }
        val cards = ArrayList(publicDeck().all)
        val loaded = HashSet<String>()
        root.listFiles { f -> f.isDirectory }?.forEach { dir ->
            val id = dir.name
            if (!cipher.isEncrypted(id) || !cipher.canRead(id)) return@forEach
            loaded += id
            val text = runCatching { cipher.readText(id, cardsFile(id)) }.getOrNull() ?: return@forEach
            cards += CardDeck.fromJson(text).all
        }
        val d = CardDeck(cards)
        deckCache = d
        deckVersion = Keys.version
        privateLoaded = loaded
        return d
    }

    /** Change the flashcards and save them, each where its note keeps them (call on [dispatcher]). */
    fun updateDeck(change: (CardDeck) -> Unit) {
        val d = deck()
        change(d)
        val byNote = d.all.groupBy { it.noteId }
        val private = byNote.keys.filter { cipher.isEncrypted(it) && cipher.canRead(it) }.toSet()
        for (id in privateLoaded + private) {
            val cards = byNote[id].orEmpty()
            if (cards.isEmpty()) cardsFile(id).delete()
            else runCatching { cipher.writeText(id, cardsFile(id), CardDeck(cards).toJson()) }
        }
        val pub = CardDeck(d.all.filter { it.noteId !in private })
        writeAtomically(deckFile, pub.toJson())
        publicDeckCache = pub
        privateLoaded = private
        deckVersion = Keys.version
    }

    // ------------------------------------------------------------------ library

    /** Notebooks, sections, tags and favourites (call on [dispatcher]). */
    fun library(): Library = libraryCache ?: run {
        val l = if (libraryFile.exists()) Library.fromJson(libraryFile.readText()) else Library()
        libraryCache = l
        l
    }

    /** Change the library and save it (call on [dispatcher]). */
    fun updateLibrary(change: (Library) -> Unit) {
        val l = library()
        change(l)
        writeAtomically(libraryFile, l.toJson())
    }

    fun markOpened(id: String) = updateLibrary { it.markOpened(id, System.currentTimeMillis()) }

    // ------------------------------------------------------------------ backup

    /** Write a backup of every note and the library to [out]; returns the number of notes. */
    fun writeBackup(out: OutputStream): Int =
        // Encrypted notes' cards travel sealed inside their folders, never in the clear.
        BackupArchive.write(root, library().toJson(), out, studyJson = if (publicDeck().size > 0) publicDeck().toJson() else null)

    /** Most recent change to any note or to the library (to skip backups with nothing new). */
    fun lastChangeTime(): Long {
        var t = if (libraryFile.exists()) libraryFile.lastModified() else 0L
        if (deckFile.exists()) t = max(t, deckFile.lastModified())
        root.listFiles { f -> f.isDirectory }?.forEach { d ->
            val m = File(d, "meta.json")
            if (m.exists()) t = max(t, m.lastModified())
        }
        return t
    }

    /** Restore a backup: adds missing notes, replaces older copies, merges the library. */
    fun restoreBackup(input: InputStream): BackupArchive.Result {
        val r = BackupArchive.restore(input, root, File(filesDir, "restore-tmp"))
        r.libraryJson?.let { json -> updateLibrary { it.mergeFrom(Library.fromJson(json)) } }
        r.studyJson?.let { json -> updateDeck { it.mergeFrom(CardDeck.fromJson(json)) } }
        secureAll()
        return r
    }

    fun pdfFile(noteId: String, fileName: String) = File(File(noteDir(noteId), "pdf"), fileName)
    fun audioFile(noteId: String, fileName: String) = File(File(noteDir(noteId), "audio"), fileName)

    /**
     * Store handwriting read as text, if the note's ink is still what was read ([key]).
     * Call on [dispatcher].
     */
    fun saveInkText(noteId: String, key: String, text: String) {
        val doc = load(noteId) ?: return
        if (com.inknotes.app.model.InkLines.key(doc) != key) return
        doc.inkText = text
        doc.inkTextKey = key
        cipher.writeText(noteId, File(noteDir(noteId), "note.json"), NoteSerializer.toJson(doc))
        writeMeta(doc)
    }

    /** Save a picture made in the app (a graph) into a note; returns its file name. */
    fun saveImage(noteId: String, bitmap: Bitmap): String {
        val name = "${newId()}.png"
        cipher.write(noteId, File(imagesDir(noteId), name)) { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return name
    }

    /** Delete a recording's file (call on [dispatcher]). */
    fun deleteAudio(noteId: String, fileName: String) { audioFile(noteId, fileName).delete() }

    /**
     * Make a new note from a PDF: the file is copied into the note's folder and each of its
     * pages becomes a sheet to write on. Returns the new note's id, or null if the file isn't
     * a readable PDF. [placement] puts it in a notebook / tag (call on [dispatcher]).
     */
    fun importPdf(uri: Uri, title: String, placement: NotePlacement?): String? {
        val id = newId()
        val dir = File(noteDir(id), "pdf").apply { mkdirs() }
        val file = File(dir, "source.pdf")
        return try {
            resolver.openInputStream(uri)?.use { input -> FileOutputStream(file).use { input.copyTo(it) } }
                ?: throw java.io.IOException("unreadable")
            val sizes = PdfPageCache.pageSizes(file)
            if (sizes.isEmpty()) throw java.io.IOException("no pages")
            val backing = PdfBacking(file.name, sizes.map { (w, h) -> PdfPageSize(w, h) })
            val doc = NoteDocument.create(id, title = title, layout = backing.suggestedLayout())
            doc.background = PageBackground.PLAIN
            doc.pdf = backing
            val thumb = PdfPageCache.thumbnail(file, 360)
            // Filed first, so a PDF imported into a protected notebook is encrypted as it is saved.
            if (placement != null) updateLibrary { lib -> lib.update(id) { placement } }
            save(doc, thumb?.let { framedThumbnail(it) })
            thumb?.recycle()
            onMediaAdded?.invoke()
            id
        } catch (e: Exception) {
            noteDir(id).deleteRecursively()
            null
        }
    }

    /**
     * Make a new note from pictures (photos of a whiteboard, scanned pages…): one picture per
     * sheet, pinned so it can be written on. Returns the new note's id, or null if none of
     * the pictures could be read (call on [dispatcher]).
     */
    fun importPictures(uris: List<Uri>, title: String, placement: NotePlacement?): String? {
        val id = newId()
        val imported = uris.mapNotNull { importImage(id, it) }
        if (imported.isEmpty()) {
            noteDir(id).deleteRecursively()
            return null
        }
        val first = imported[0].bitmap
        val layout = if (first.width > first.height) PageLayout.A4_LANDSCAPE else PageLayout.A4_PORTRAIT
        val doc = NoteDocument.create(id, title = title, layout = layout)
        doc.background = PageBackground.PLAIN
        val margin = 24f
        imported.forEachIndexed { i, img ->
            val availW = layout.width - 2 * margin
            val availH = layout.height - 2 * margin
            val s = minOf(availW / img.bitmap.width, availH / img.bitmap.height)
            val w = img.bitmap.width * s
            val h = img.bitmap.height * s
            val top = layout.pageTop(i)
            doc.images += ImageItem(
                newId(), img.fileName,
                x = (layout.width - w) / 2f, y = top + (layout.height - h) / 2f,
                width = w, height = h, pinned = true, z = i + 1,
            )
        }
        val byName = imported.associate { it.fileName to it.bitmap }
        val thumb = runCatching {
            com.inknotes.app.canvas.NoteRenderer().renderThumbnail(doc, { byName[it] }, 480, 360)
        }.getOrNull()
        if (placement != null) updateLibrary { lib -> lib.update(id) { placement } }
        save(doc, thumb)
        thumb?.recycle()
        imported.forEach { it.bitmap.recycle() }
        onMediaAdded?.invoke()
        return id
    }

    /**
     * Make a new note holding [text] (shared from another app) in one text box. Returns its id
     * (call on [dispatcher]).
     */
    fun importText(text: String, title: String, placement: NotePlacement?): String {
        val id = newId()
        val doc = NoteDocument.create(id, title = title)
        doc.texts += com.inknotes.app.model.TextItem(
            newId(), PageLayout.PAGE_MARGIN, PageLayout.PAGE_MARGIN, com.inknotes.app.canvas.NoteRenderer.MAX_TEXT_WIDTH,
            text.trim(), android.graphics.Color.BLACK, com.inknotes.app.text.RichText.DEFAULT_SIZE.toFloat(), pinned = false, z = 1,
        )
        if (placement != null) updateLibrary { lib -> lib.update(id) { placement } }
        val thumb = runCatching { com.inknotes.app.canvas.NoteRenderer().renderThumbnail(doc, { null }, 480, 360) }.getOrNull()
        save(doc, thumb)
        thumb?.recycle()
        return id
    }

    /** A first-page picture centred on the library card's grey desk, like other page notes. */
    private fun framedThumbnail(page: Bitmap): Bitmap {
        val w = 480; val h = 360
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        c.drawColor(android.graphics.Color.rgb(0xE4, 0xE6, 0xEA))
        val s = minOf(w.toFloat() / page.width, h.toFloat() / page.height) * 0.94f
        val dw = page.width * s; val dh = page.height * s
        val dst = android.graphics.RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
        c.drawBitmap(page, null, dst, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /** Remove picture files no longer referenced by the note (call when the editor closes). */
    fun deleteUnusedImages(doc: NoteDocument) {
        val used = doc.images.map { it.fileName }.toSet()
        imagesDir(doc.id).listFiles()?.forEach { if (it.name !in used) it.delete() }
        val recs = doc.recordings.map { it.fileName }.toSet()
        File(noteDir(doc.id), "audio").listFiles()?.forEach { if (it.name !in recs) it.delete() }
    }

    class ImportedImage(val fileName: String, val bitmap: Bitmap)

    /**
     * Copy a picked picture into the note's folder, downscaled to at most [maxDim] pixels on
     * the long side and rotated upright according to its EXIF data.
     */
    fun importImage(noteId: String, uri: Uri, maxDim: Int = 2048): ImportedImage? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null

        val orientation = runCatching {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
        }
        val longSide = max(decoded.width, decoded.height)
        if (longSide > maxDim) {
            val s = maxDim.toFloat() / longSide
            m.postScale(s, s)
        }
        val bitmap = if (m.isIdentity) decoded else
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)

        val ext = if (bitmap.hasAlpha()) "png" else "jpg"
        val fileName = "${newId()}.$ext"
        cipher.write(noteId, File(imagesDir(noteId), fileName)) { out ->
            if (ext == "png") bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            else bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        ImportedImage(fileName, bitmap)
    }.getOrNull()

    /** Keep a copy of a copied picture's file for pasting later (replaces the previous one). */
    fun stashClipImage(noteId: String, fileName: String): File? = runCatching {
        val src = imageFile(noteId, fileName)
        val bytes = cipher.readBytes(noteId, src) ?: return null
        clipDir.mkdirs()
        clipDir.listFiles()?.forEach { it.delete() }
        // A picture copied from a protected note is forgotten when the app locks (see [forgetPrivateClip]).
        if (cipher.isEncrypted(noteId)) File(clipDir, PRIVATE_MARK).createNewFile()
        File(clipDir, fileName).apply { writeBytes(bytes) }
    }.getOrNull()

    /** Drop a picture copied from a protected note (when the app locks again). */
    fun forgetPrivateClip() {
        if (File(clipDir, PRIVATE_MARK).exists()) clipDir.listFiles()?.forEach { it.delete() }
    }

    /** Copy a stashed picture into a note's folder; returns its new file name. */
    fun importClipImage(file: File, noteId: String): String? = runCatching {
        if (!file.exists()) return null
        val name = "${newId()}.${file.extension.ifEmpty { "jpg" }}"
        cipher.write(noteId, File(imagesDir(noteId), name), file.readBytes())
        name
    }.getOrNull()

    /** Decode a stored picture, downsampling if needed so it never exceeds [maxDim]. */
    fun decodeImage(noteId: String, fileName: String, maxDim: Int = 2048): Bitmap? {
        val bytes = runCatching { cipher.readBytes(noteId, imageFile(noteId, fileName)) }.getOrNull() ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxDim) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    // ------------------------------------------------------------------ encrypted files for other readers

    /** A note's file as a real plain file (decrypted copy if needed); close it when done. Null if missing or locked. */
    fun plainFile(noteId: String, file: File): NoteCipher.Plain? =
        runCatching { cipher.plain(noteId, file, plainDir) }.getOrNull()

    /**
     * The note's PDF, opened for drawing. An encrypted one is decrypted to a temporary file
     * that is deleted as soon as it is open, so no readable copy stays behind.
     */
    fun openPdf(noteId: String, fileName: String, onPageReady: () -> Unit = {}): PdfPageCache? {
        val plain = plainFile(noteId, pdfFile(noteId, fileName)) ?: return null
        return try {
            runCatching { PdfPageCache(plain.file, onPageReady) }.getOrNull()
        } finally {
            plain.close()
        }
    }

    /** A recording, opened for reading (MediaPlayer); same as [openPdf]. Close it after use. */
    fun openAudio(noteId: String, fileName: String): android.os.ParcelFileDescriptor? {
        val plain = plainFile(noteId, audioFile(noteId, fileName)) ?: return null
        return try {
            runCatching { android.os.ParcelFileDescriptor.open(plain.file, android.os.ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
        } finally {
            plain.close()
        }
    }

    // ------------------------------------------------------------------ keeping encryption in step

    /**
     * Bring note [id]'s files in line with the password protecting it ([Library.encryptionLock]):
     * encrypt, decrypt or move its key to another lock, as far as the unlocked keys allow.
     * Returns true when nothing is left to do (call on [dispatcher]).
     */
    fun secure(id: String, lib: Library = library()): Boolean {
        if (!noteDir(id).isDirectory) return true
        val target = lib.encryptionLock(id)
        val info = cipher.keyInfo(id)
        if (target == null) {
            if (!cipher.isEncrypted(id)) return true
            if (!cipher.decrypt(id)) return false
            absorbCards(id)
            load(id)?.let { writeMeta(it) }
            deckCache = null
            return true
        }
        val lockKey = Keys.lock(target.keyId)
        if (info == null || !cipher.isEncrypted(id)) {
            if (lockKey == null || target.sealedKey == null) return false
            val cards = takePublicCards(id)
            cipher.encrypt(id, target, lockKey)
            if (cards.isNotEmpty()) cipher.writeText(id, cardsFile(id), CardDeck(cards).toJson())
            deckCache = null
            return true
        }
        if (info.keyId != target.keyId || info.lock != target) {
            if (lockKey == null || target.sealedKey == null || !cipher.rewrap(id, target, lockKey)) return false
        }
        return cipher.sealStray(id)
    }

    /** [secure] every note; returns how many are still waiting for a password (call on [dispatcher]). */
    fun secureAll(): Int {
        val lib = library()
        var waiting = 0
        root.listFiles { f -> f.isDirectory }?.forEach { dir ->
            if (!runCatching { secure(dir.name, lib) }.getOrDefault(false)) waiting++
        }
        return waiting
    }

    /** Move a note's cards out of study.json (it is being encrypted). */
    private fun takePublicCards(id: String): List<com.inknotes.app.model.Flashcard> {
        val pub = publicDeck()
        val cards = pub.forNote(id)
        if (cards.isNotEmpty()) {
            pub.removeNote(id)
            writeAtomically(deckFile, pub.toJson())
        }
        return cards
    }

    /** Move a decrypted note's cards back into study.json. */
    private fun absorbCards(id: String) {
        val f = cardsFile(id)
        if (!f.isFile) return
        val cards = runCatching { CardDeck.fromJson(f.readText()).all }.getOrNull().orEmpty()
        val pub = publicDeck()
        cards.forEach { pub.put(it) }
        writeAtomically(deckFile, pub.toJson())
        f.delete()
    }

    private fun writeAtomically(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    companion object {
        const val CARDS_FILE = "cards.json"
        private const val PRIVATE_MARK = ".private"

        @Volatile
        private var instance: NoteRepository? = null

        fun get(context: Context): NoteRepository =
            instance ?: synchronized(this) {
                instance ?: NoteRepository(context.applicationContext).also { instance = it }
            }
    }
}
