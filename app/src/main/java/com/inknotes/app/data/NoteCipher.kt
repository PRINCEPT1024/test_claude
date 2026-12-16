package com.inknotes.app.data

import com.inknotes.app.model.Crypto
import com.inknotes.app.model.Lock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * Encryption of a note's folder (notes/<id>/).
 *
 * An encrypted note has its own random content key. Every file in its folder (the note,
 * pictures, PDF, recordings, thumbnail, flashcards) is sealed with it, except:
 *  - meta.json: title and dates, which the shelf shows without a password (its search text
 *    is emptied), and
 *  - key.json: the content key, itself sealed with the key of the lock protecting the note
 *    (see [Lock]), plus a copy of that lock so the note can be opened with its password even
 *    if the library no longer has it (an old backup restored).
 *
 * Moving a note under a different password only re-seals the content key ([rewrap]); only
 * locking or unlocking a note for good rewrites its files. Each file is replaced atomically,
 * and sealed files are recognised by their header, so a folder caught half-way (the app was
 * closed) still reads correctly and is finished the next time its key is at hand.
 */
class NoteCipher(private val root: File) {

    /** The note is encrypted and its key isn't unlocked. */
    class LockedException(val noteId: String) : IOException("note $noteId is locked")

    class KeyInfo(val keyId: String, val lock: Lock?, val sealedKey: String)

    fun dir(id: String) = File(root, id)
    fun keyFile(id: String) = File(dir(id), KEY_FILE)

    fun isEncrypted(id: String): Boolean = keyFile(id).isFile

    fun keyInfo(id: String): KeyInfo? = runCatching {
        val o = JSONObject(keyFile(id).readText())
        KeyInfo(o.getString("keyId"), Lock.fromJson(o.optJSONObject("lock")), o.getString("ck"))
    }.getOrNull()

    private fun aad(id: String, keyId: String) = "note:$id:$keyId".toByteArray(Charsets.UTF_8)

    /** The note's content key, if its lock's key is unlocked (null for unencrypted notes too). */
    fun contentKey(id: String): ByteArray? {
        Keys.note(id)?.let { return it }
        val info = keyInfo(id) ?: return null
        val lockKey = Keys.lock(info.keyId) ?: return null
        val key = runCatching { Crypto.open64(lockKey, info.sealedKey, aad(id, info.keyId)) }.getOrNull() ?: return null
        Keys.putNote(id, key)
        return key
    }

    /** Can the note's contents be read right now? */
    fun canRead(id: String): Boolean = !isEncrypted(id) || contentKey(id) != null

    // ------------------------------------------------------------------ reading and writing

    /** [file] of note [id], decrypted if sealed; null if it doesn't exist. */
    fun readBytes(id: String, file: File): ByteArray? {
        if (!file.isFile) return null
        val bytes = file.readBytes()
        if (!Crypto.isSealed(bytes)) return bytes
        val key = contentKey(id) ?: throw LockedException(id)
        return Crypto.openBytes(key, bytes)
    }

    fun readText(id: String, file: File): String? = readBytes(id, file)?.toString(Charsets.UTF_8)

    /** Write [bytes] to [file] of note [id] atomically, sealed if the note is encrypted. */
    fun write(id: String, file: File, bytes: ByteArray) {
        val key = if (isEncrypted(id)) contentKey(id) ?: throw LockedException(id) else null
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().use { out ->
            if (key == null) out.write(bytes) else Crypto.sealStream(key, bytes.inputStream(), out)
        }
        replace(tmp, file)
    }

    fun writeText(id: String, file: File, text: String) = write(id, file, text.toByteArray(Charsets.UTF_8))

    /** Write what [produce] outputs (a compressed picture…) to [file] of note [id]. */
    fun write(id: String, file: File, produce: (OutputStream) -> Unit) {
        val buf = ByteArrayOutputStream()
        produce(buf)
        write(id, file, buf.toByteArray())
    }

    /** A plain copy of a note's file for code that needs a real file; [close] deletes it. */
    class Plain(val file: File, private val temporary: Boolean) : Closeable {
        override fun close() { if (temporary) file.delete() }
    }

    /**
     * [file] as a readable plain file: itself if it isn't sealed, else a decrypted copy in
     * [tempDir] that is deleted when closed. Null if the file doesn't exist.
     */
    fun plain(id: String, file: File, tempDir: File): Plain? {
        if (!file.isFile) return null
        if (!Crypto.isSealed(file)) return Plain(file, false)
        val key = contentKey(id) ?: throw LockedException(id)
        tempDir.mkdirs()
        val out = File.createTempFile("plain", "." + file.extension.ifEmpty { "bin" }, tempDir)
        try {
            file.inputStream().use { input -> out.outputStream().use { Crypto.openStream(key, input, it) } }
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        return Plain(out, true)
    }

    // ------------------------------------------------------------------ changing protection

    /** Files that are sealed when the note is encrypted. */
    private fun contentFiles(id: String): List<File> =
        dir(id).walkTopDown().filter { it.isFile && it.name != KEY_FILE && it.name != META_FILE && !it.name.endsWith(".tmp") }.toList()

    private fun writeKeyFile(id: String, lock: Lock, lockKey: ByteArray, contentKey: ByteArray) {
        val o = JSONObject()
            .put("v", 1)
            .put("keyId", lock.keyId)
            .put("lock", lock.toJson())
            .put("ck", Crypto.seal64(lockKey, contentKey, aad(id, lock.keyId)))
        val f = keyFile(id)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(o.toString())
        replace(tmp, f)
    }

    /** Encrypt note [id] under [lock] (whose key is [lockKey]). Does nothing if already encrypted. */
    fun encrypt(id: String, lock: Lock, lockKey: ByteArray) {
        if (isEncrypted(id)) return
        val key = Crypto.newKey()
        // The key file first: from then on every file, sealed or not yet, can be read.
        writeKeyFile(id, lock, lockKey, key)
        Keys.putNote(id, key)
        stripSearchText(id)
        sealStray(id)
    }

    /** Seal any file of an encrypted note still in the clear (new recordings, an interrupted encryption). */
    fun sealStray(id: String): Boolean {
        if (!isEncrypted(id)) return true
        val key = contentKey(id) ?: return false
        for (f in contentFiles(id)) {
            if (Crypto.isSealed(f)) continue
            val tmp = File(f.parentFile, f.name + ".tmp")
            f.inputStream().use { input -> tmp.outputStream().use { Crypto.sealStream(key, input, it) } }
            replace(tmp, f)
        }
        return true
    }

    /** Store note [id] unencrypted again; false if its key isn't unlocked. */
    fun decrypt(id: String): Boolean {
        if (!isEncrypted(id)) return true
        val key = contentKey(id) ?: return false
        for (f in contentFiles(id)) {
            if (!Crypto.isSealed(f)) continue
            val tmp = File(f.parentFile, f.name + ".tmp")
            f.inputStream().use { input -> tmp.outputStream().use { Crypto.openStream(key, input, it) } }
            replace(tmp, f)
        }
        keyFile(id).delete()
        Keys.forgetNote(id)
        return true
    }

    /** Put note [id]'s content key under [lock] instead; false if its current key isn't unlocked. */
    fun rewrap(id: String, lock: Lock, lockKey: ByteArray): Boolean {
        val key = contentKey(id) ?: return false
        writeKeyFile(id, lock, lockKey, key)
        return true
    }

    /** The shelf may show a protected note's title, never its words. */
    private fun stripSearchText(id: String) {
        val meta = File(dir(id), META_FILE)
        if (!meta.isFile) return
        runCatching {
            val o = JSONObject(meta.readText())
            if (o.optString("text").isEmpty()) return
            o.put("text", "")
            val tmp = File(meta.parentFile, meta.name + ".tmp")
            tmp.writeText(o.toString())
            replace(tmp, meta)
        }
    }

    private fun replace(tmp: File, target: File) {
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("can't replace ${target.name}")
        }
    }

    companion object {
        const val KEY_FILE = "key.json"
        const val META_FILE = "meta.json"
    }
}
