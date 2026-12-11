package com.inknotes.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.inknotes.app.model.BackupArchive
import com.inknotes.app.model.Library
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NoteSerializer
import com.inknotes.app.model.NoteSummary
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
 *
 * All disk work goes through one single-threaded [dispatcher], so a save queued when the
 * editor closes always completes before the list screen reloads.
 */
class NoteRepository private constructor(context: Context) {

    private val filesDir: File = context.filesDir
    private val root = File(context.filesDir, "notes").apply { mkdirs() }
    private val libraryFile = File(context.filesDir, "library.json")
    private var libraryCache: Library? = null
    /** Copied pictures are kept here, so they can be pasted even after the original is gone. */
    private val clipDir = File(context.filesDir, "clipboard")
    private val resolver = context.contentResolver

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
                    thumbnailPath = if (thumb.exists()) thumb.absolutePath else null,
                    createdAt = o.optLong("createdAt", o.optLong("updatedAt")),
                    text = o.optString("text", ""),
                )
            }.getOrNull()
        }.sortedByDescending { it.updatedAt }
    }

    fun load(id: String): NoteDocument? {
        val file = File(noteDir(id), "note.json")
        if (!file.exists()) return null
        return runCatching { NoteSerializer.fromJson(file.readText()) }.getOrNull()
    }

    fun save(doc: NoteDocument, thumbnail: Bitmap?) {
        val dir = noteDir(doc.id).apply { mkdirs() }
        writeAtomically(File(dir, "note.json"), NoteSerializer.toJson(doc))
        writeAtomically(File(dir, "meta.json"), NoteSerializer.metaJson(doc))
        if (thumbnail != null) {
            val tmp = File(dir, "thumb.png.tmp")
            FileOutputStream(tmp).use { thumbnail.compress(Bitmap.CompressFormat.PNG, 100, it) }
            tmp.renameTo(File(dir, "thumb.png"))
        }
    }

    fun rename(id: String, title: String) {
        val doc = load(id) ?: return
        doc.title = title
        doc.updatedAt = System.currentTimeMillis()
        save(doc, null)
    }

    fun delete(id: String) {
        noteDir(id).deleteRecursively()
        updateLibrary { it.notes.remove(id) }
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
    fun writeBackup(out: OutputStream): Int = BackupArchive.write(root, library().toJson(), out)

    /** Most recent change to any note or to the library (to skip backups with nothing new). */
    fun lastChangeTime(): Long {
        var t = if (libraryFile.exists()) libraryFile.lastModified() else 0L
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
        return r
    }

    /** Remove picture files no longer referenced by the note (call when the editor closes). */
    fun deleteUnusedImages(doc: NoteDocument) {
        val used = doc.images.map { it.fileName }.toSet()
        imagesDir(doc.id).listFiles()?.forEach { if (it.name !in used) it.delete() }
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
        val dir = imagesDir(noteId).apply { mkdirs() }
        FileOutputStream(File(dir, fileName)).use { out ->
            if (ext == "png") bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            else bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        ImportedImage(fileName, bitmap)
    }.getOrNull()

    /** Keep a copy of a copied picture's file for pasting later (replaces the previous one). */
    fun stashClipImage(noteId: String, fileName: String): File? = runCatching {
        val src = imageFile(noteId, fileName)
        if (!src.exists()) return null
        clipDir.mkdirs()
        clipDir.listFiles()?.forEach { it.delete() }
        src.copyTo(File(clipDir, fileName), overwrite = true)
    }.getOrNull()

    /** Copy a stashed picture into a note's folder; returns its new file name. */
    fun importClipImage(file: File, noteId: String): String? = runCatching {
        if (!file.exists()) return null
        val name = "${newId()}.${file.extension.ifEmpty { "jpg" }}"
        file.copyTo(File(imagesDir(noteId).apply { mkdirs() }, name))
        name
    }.getOrNull()

    /** Decode a stored picture, downsampling if needed so it never exceeds [maxDim]. */
    fun decodeImage(noteId: String, fileName: String, maxDim: Int = 2048): Bitmap? {
        val file = imageFile(noteId, fileName)
        if (!file.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxDim) sample *= 2
        return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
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
        @Volatile
        private var instance: NoteRepository? = null

        fun get(context: Context): NoteRepository =
            instance ?: synchronized(this) {
                instance ?: NoteRepository(context.applicationContext).also { instance = it }
            }
    }
}
