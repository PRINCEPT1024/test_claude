package com.inknotes.app.model

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * A whole-library backup as one zip file:
 *
 *   inknotes-backup.json   marker + version
 *   library.json           notebooks, tags, favourites
 *   study.json             flashcards and their review schedule (optional)
 *   notes/<id>/...         each note's folder as stored on the device
 *
 * Restoring adds notes that aren't on the device and replaces ones the backup has a newer
 * version of; nothing on the device is ever deleted.
 */
object BackupArchive {
    const val MARKER = "inknotes-backup.json"
    const val LIBRARY = "library.json"
    const val STUDY = "study.json"
    private const val NOTES = "notes/"
    private const val VERSION = 1

    /** Write every note under [notesRoot] plus [libraryJson]. Returns the number of notes. */
    fun write(notesRoot: File, libraryJson: String, out: OutputStream, now: Long = System.currentTimeMillis(), studyJson: String? = null): Int {
        var count = 0
        ZipOutputStream(out.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(MARKER))
            zip.write(JSONObject().put("version", VERSION).put("createdAt", now).toString().toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(LIBRARY))
            zip.write(libraryJson.toByteArray())
            zip.closeEntry()
            if (studyJson != null) {
                zip.putNextEntry(ZipEntry(STUDY))
                zip.write(studyJson.toByteArray())
                zip.closeEntry()
            }
            val dirs = notesRoot.listFiles { f -> f.isDirectory }?.sortedBy { it.name }.orEmpty()
            for (dir in dirs) {
                if (!File(dir, "note.json").isFile) continue
                count++
                dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach { f ->
                    val rel = f.relativeTo(notesRoot).invariantSeparatorsPath
                    zip.putNextEntry(ZipEntry(NOTES + rel))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        return count
    }

    class Result(val added: Int, val updated: Int, val skipped: Int, val libraryJson: String?, val studyJson: String? = null)

    class NotABackupException : Exception("Not an InkNotes backup")

    /**
     * Unpack [input] into [staging] (emptied first), then move its notes into [notesRoot]:
     * new notes are added, older copies on the device are replaced, newer ones kept.
     */
    fun restore(input: InputStream, notesRoot: File, staging: File): Result {
        staging.deleteRecursively()
        staging.mkdirs()
        val stagingPath = staging.canonicalFile
        var marker = false
        var library: String? = null
        var study: String? = null
        try {
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val name = e.name.replace('\\', '/')
                    when {
                        name == MARKER -> { marker = true; zip.readBytes() }
                        name == LIBRARY -> library = zip.readBytes().toString(Charsets.UTF_8)
                        name == STUDY -> study = zip.readBytes().toString(Charsets.UTF_8)
                        name.startsWith(NOTES) && !e.isDirectory -> {
                            val target = safeTarget(stagingPath, name.removePrefix(NOTES)) ?: continue
                            target.parentFile?.mkdirs()
                            target.outputStream().use { zip.copyTo(it) }
                        }
                    }
                    zip.closeEntry()
                }
            }
            if (!marker) throw NotABackupException()
            var added = 0
            var updated = 0
            var skipped = 0
            notesRoot.mkdirs()
            for (dir in staging.listFiles { f -> f.isDirectory }.orEmpty()) {
                val note = File(dir, "note.json")
                val backupTime = updatedAt(dir)
                if (!note.isFile || backupTime == null || !isValidNote(note, dir.name)) { skipped++; continue }
                val existing = File(notesRoot, dir.name)
                val deviceTime = if (existing.exists()) updatedAt(existing) else null
                when {
                    !existing.exists() -> { moveDir(dir, existing); added++ }
                    deviceTime == null || backupTime > deviceTime -> {
                        existing.deleteRecursively()
                        moveDir(dir, existing)
                        updated++
                    }
                    else -> skipped++
                }
            }
            return Result(added, updated, skipped, library, study)
        } finally {
            staging.deleteRecursively()
        }
    }

    /** [rel] under [root], or null if it would escape it ("../", absolute paths). */
    fun safeTarget(root: File, rel: String): File? {
        if (rel.isEmpty() || rel.startsWith("/") || rel.split('/').any { it == ".." }) return null
        val f = File(root, rel).canonicalFile
        val r = root.canonicalFile
        return if (f.path.startsWith(r.path + File.separator)) f else null
    }

    private fun updatedAt(dir: File): Long? = runCatching {
        JSONObject(File(dir, "meta.json").readText()).getLong("updatedAt")
    }.getOrNull()

    /** A readable note, or an encrypted one (it can't be read without its password, but has its key file). */
    private fun isValidNote(note: File, id: String): Boolean {
        if (Crypto.isSealed(note)) return File(note.parentFile, "key.json").isFile
        return runCatching { NoteSerializer.fromJson(note.readText()).id == id }.getOrDefault(false)
    }

    private fun moveDir(from: File, to: File) {
        if (!from.renameTo(to)) {
            from.copyRecursively(to, overwrite = true)
            from.deleteRecursively()
        }
    }
}
