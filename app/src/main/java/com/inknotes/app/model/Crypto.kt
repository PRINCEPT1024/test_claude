package com.inknotes.app.model

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encryption for protected notes: AES-256-GCM throughout.
 *
 * Small secrets (keys) are sealed as one GCM message. Files are sealed in chunks, so large
 * PDFs and recordings never have to fit in memory at once:
 *
 *     "INKSEAL1" | nonce (8 bytes) | chunk size (4 bytes) | chunk 0 | chunk 1 | …
 *
 * Each chunk is up to [CHUNK] bytes of the file, encrypted with its own nonce (the file's
 * nonce + the chunk's number) and followed by its 16-byte tag. The header and a "last chunk"
 * flag are authenticated with every chunk, so chunks can't be reordered, swapped between
 * files or cut off the end without the file failing to open.
 */
object Crypto {
    const val KEY_BYTES = 32
    const val CHUNK = 64 * 1024
    private const val TAG_BITS = 128
    private const val TAG_BYTES = TAG_BITS / 8
    private const val IV_BYTES = 12
    private val MAGIC = "INKSEAL1".toByteArray(Charsets.US_ASCII)
    private const val HEADER = 8 + 8 + 4

    /** Thrown when data can't be decrypted: wrong key, or it was changed or damaged. */
    class BadData(msg: String, cause: Throwable? = null) : Exception(msg, cause)

    private val random = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    fun newKey(): ByteArray = randomBytes(KEY_BYTES)

    private fun cipher(mode: Int, key: ByteArray, iv: ByteArray, aad: ByteArray?): Cipher {
        require(key.size == KEY_BYTES) { "AES-256 key needed" }
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
            if (aad != null) updateAAD(aad)
        }
    }

    // ------------------------------------------------------------------ small messages

    /** [plain] encrypted under [key]: a random nonce followed by the ciphertext and tag. */
    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray? = null): ByteArray {
        val iv = randomBytes(IV_BYTES)
        val ct = cipher(Cipher.ENCRYPT_MODE, key, iv, aad).doFinal(plain)
        return iv + ct
    }

    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray? = null): ByteArray {
        if (sealed.size < IV_BYTES + TAG_BYTES) throw BadData("too short")
        return try {
            cipher(Cipher.DECRYPT_MODE, key, sealed.copyOfRange(0, IV_BYTES), aad)
                .doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        } catch (e: GeneralSecurityException) {
            throw BadData("can't decrypt", e)
        }
    }

    fun seal64(key: ByteArray, plain: ByteArray, aad: ByteArray? = null): String =
        Base64.getEncoder().encodeToString(seal(key, plain, aad))

    fun open64(key: ByteArray, sealed: String, aad: ByteArray? = null): ByteArray {
        val bytes = runCatching { Base64.getDecoder().decode(sealed) }.getOrNull() ?: throw BadData("not base64")
        return open(key, bytes, aad)
    }

    // ------------------------------------------------------------------ files

    /** Does [file] start like a sealed file? */
    fun isSealed(file: File): Boolean {
        if (!file.isFile || file.length() < HEADER + TAG_BYTES) return false
        val head = ByteArray(MAGIC.size)
        file.inputStream().use { if (it.readNBytesCompat(head) < head.size) return false }
        return head.contentEquals(MAGIC)
    }

    fun isSealed(bytes: ByteArray): Boolean =
        bytes.size >= HEADER + TAG_BYTES && bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)

    private fun chunkIv(nonce: ByteArray, index: Int): ByteArray =
        ByteBuffer.allocate(IV_BYTES).put(nonce).putInt(index).array()

    private fun chunkAad(header: ByteArray, last: Boolean): ByteArray = header + byteArrayOf(if (last) 1 else 0)

    /** Encrypt everything from [input] to [out]. */
    fun sealStream(key: ByteArray, input: InputStream, out: OutputStream) {
        val nonce = randomBytes(8)
        val header = ByteBuffer.allocate(HEADER).put(MAGIC).put(nonce).putInt(CHUNK).array()
        out.write(header)
        var cur = ByteArray(CHUNK)
        var curLen = input.readNBytesCompat(cur)
        var next = ByteArray(CHUNK)
        var index = 0
        while (true) {
            val nextLen = if (curLen == CHUNK) input.readNBytesCompat(next) else 0
            val last = nextLen == 0
            val c = cipher(Cipher.ENCRYPT_MODE, key, chunkIv(nonce, index), chunkAad(header, last))
            out.write(c.doFinal(cur, 0, curLen))
            if (last) break
            val t = cur; cur = next; next = t
            curLen = nextLen
            index++
        }
        out.flush()
    }

    /** Decrypt a sealed stream from [input] to [out]; throws [BadData] if anything is wrong. */
    fun openStream(key: ByteArray, input: InputStream, out: OutputStream) {
        val header = ByteArray(HEADER)
        if (input.readNBytesCompat(header) < HEADER || !header.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            throw BadData("not a sealed file")
        }
        val buf = ByteBuffer.wrap(header)
        buf.position(MAGIC.size)
        val nonce = ByteArray(8).also { buf.get(it) }
        val chunk = buf.int
        if (chunk <= 0 || chunk > 16 * 1024 * 1024) throw BadData("bad chunk size")
        val size = chunk + TAG_BYTES
        var cur = ByteArray(size)
        var curLen = input.readNBytesCompat(cur)
        var next = ByteArray(size)
        var index = 0
        while (true) {
            if (curLen < TAG_BYTES) throw BadData("cut short")
            val nextLen = if (curLen == size) input.readNBytesCompat(next) else 0
            val last = nextLen == 0
            val plain = try {
                cipher(Cipher.DECRYPT_MODE, key, chunkIv(nonce, index), chunkAad(header, last)).doFinal(cur, 0, curLen)
            } catch (e: GeneralSecurityException) {
                throw BadData("can't decrypt", e)
            }
            out.write(plain)
            if (last) break
            val t = cur; cur = next; next = t
            curLen = nextLen
            index++
        }
        out.flush()
    }

    fun sealBytes(key: ByteArray, plain: ByteArray): ByteArray =
        ByteArrayOutputStream(plain.size + HEADER + 64).also { sealStream(key, plain.inputStream(), it) }.toByteArray()

    fun openBytes(key: ByteArray, sealed: ByteArray): ByteArray =
        ByteArrayOutputStream(sealed.size).also { openStream(key, sealed.inputStream(), it) }.toByteArray()

    /** Read until [b] is full or the stream ends; returns how many bytes were read. */
    private fun InputStream.readNBytesCompat(b: ByteArray): Int {
        var n = 0
        while (n < b.size) {
            val r = try { read(b, n, b.size - n) } catch (e: EOFException) { -1 }
            if (r < 0) break
            n += r
        }
        return n
    }
}
