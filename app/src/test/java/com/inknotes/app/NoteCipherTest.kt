package com.inknotes.app

import com.inknotes.app.data.Keys
import com.inknotes.app.data.NoteCipher
import com.inknotes.app.model.Crypto
import com.inknotes.app.model.Lock
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class NoteCipherTest {
    private lateinit var root: File
    private lateinit var cipher: NoteCipher
    private val pdf = ByteArray(200_000) { (it * 7).toByte() }

    @Before
    fun setUp() {
        Keys.clear()
        root = Files.createTempDirectory("notes").toFile()
        cipher = NoteCipher(root)
        val d = File(root, "n1").apply { mkdirs() }
        File(d, "note.json").writeText("""{"id":"n1","text":"secret words"}""")
        File(d, "meta.json").writeText("""{"id":"n1","title":"Diary","text":"secret words"}""")
        File(d, "thumb.png").writeBytes(byteArrayOf(1, 2, 3))
        File(d, "pdf").mkdirs(); File(d, "pdf/source.pdf").writeBytes(pdf)
        File(d, "images").mkdirs(); File(d, "images/a.png").writeBytes(byteArrayOf(9, 9))
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
        Keys.clear()
    }

    private fun allBytes(): String = root.walkTopDown().filter { it.isFile }.joinToString("|") { String(it.readBytes(), Charsets.ISO_8859_1) }

    @Test
    fun encryptReadWriteDecrypt() {
        val o = Lock.createOpened("pw", iterations = 1_000)
        cipher.encrypt("n1", o.lock, o.key)
        val d = File(root, "n1")
        assertTrue(cipher.isEncrypted("n1"))
        for (f in listOf("note.json", "thumb.png", "pdf/source.pdf", "images/a.png")) assertTrue(f, Crypto.isSealed(File(d, f)))
        // Nothing readable is left on disk except the title.
        assertFalse(allBytes().contains("secret words"))
        assertTrue(File(d, "meta.json").readText().contains("Diary"))

        // Readable while the key is unlocked.
        assertEquals("""{"id":"n1","text":"secret words"}""", cipher.readText("n1", File(d, "note.json")))
        cipher.writeText("n1", File(d, "note.json"), "changed")
        assertTrue(Crypto.isSealed(File(d, "note.json")))
        cipher.plain("n1", File(d, "pdf/source.pdf"), File(root, "tmp"))!!.use { assertArrayEquals(pdf, it.file.readBytes()) }
        assertEquals(0, File(root, "tmp").listFiles()!!.size)

        // Locked: no key, no reading, no writing.
        Keys.clear()
        assertFalse(cipher.canRead("n1"))
        try { cipher.readText("n1", File(d, "note.json")); fail() } catch (e: NoteCipher.LockedException) { }
        try { cipher.writeText("n1", File(d, "note.json"), "x"); fail() } catch (e: NoteCipher.LockedException) { }
        assertFalse(cipher.decrypt("n1"))

        // The password opens it again, and it can go back to plain files.
        Keys.putLock(o.lock.keyId, o.lock.open("pw")!!.key)
        assertEquals("changed", cipher.readText("n1", File(d, "note.json")))
        assertTrue(cipher.decrypt("n1"))
        assertFalse(cipher.isEncrypted("n1"))
        assertEquals("changed", File(d, "note.json").readText())
        assertArrayEquals(pdf, File(d, "pdf/source.pdf").readBytes())
    }

    @Test
    fun movingUnderAnotherPasswordOnlyRewrapsTheKey() {
        val a = Lock.createOpened("a", iterations = 1_000)
        val b = Lock.createOpened("b", iterations = 1_000)
        cipher.encrypt("n1", a.lock, a.key)
        val sealedPdf = File(root, "n1/pdf/source.pdf").readBytes()
        Keys.putLock(b.lock.keyId, b.key)
        assertTrue(cipher.rewrap("n1", b.lock, b.key))
        assertArrayEquals(sealedPdf, File(root, "n1/pdf/source.pdf").readBytes())
        assertEquals(b.lock.keyId, cipher.keyInfo("n1")!!.keyId)
        assertEquals(b.lock, cipher.keyInfo("n1")!!.lock)
        // Only b opens it now.
        Keys.clear()
        Keys.putLock(a.lock.keyId, a.key)
        assertNull(cipher.contentKey("n1"))
        Keys.putLock(b.lock.keyId, b.key)
        assertEquals("""{"id":"n1","text":"secret words"}""", cipher.readText("n1", File(root, "n1/note.json")))
    }

    @Test
    fun strayPlainFilesAreSealedAndHalfDoneFoldersStillRead() {
        val o = Lock.createOpened("pw", iterations = 1_000)
        cipher.encrypt("n1", o.lock, o.key)
        // A recording finished after encryption, still in the clear.
        File(root, "n1/audio").mkdirs()
        File(root, "n1/audio/r.m4a").writeBytes(byteArrayOf(5, 5, 5))
        // Mixed folder reads fine.
        assertArrayEquals(byteArrayOf(5, 5, 5), cipher.readBytes("n1", File(root, "n1/audio/r.m4a")))
        assertTrue(cipher.sealStray("n1"))
        assertTrue(Crypto.isSealed(File(root, "n1/audio/r.m4a")))
        assertArrayEquals(byteArrayOf(5, 5, 5), cipher.readBytes("n1", File(root, "n1/audio/r.m4a")))
        // The key file carries the lock, so the note opens with its password from the file alone.
        val info = cipher.keyInfo("n1")!!
        assertEquals(o.lock.keyId, JSONObject(File(root, "n1/key.json").readText()).getString("keyId"))
        assertTrue(info.lock!!.open("pw") != null)
    }

    @Test
    fun aKeyFileCantBeMovedToAnotherNote() {
        val o = Lock.createOpened("pw", iterations = 1_000)
        cipher.encrypt("n1", o.lock, o.key)
        File(root, "n2").mkdirs()
        File(root, "n1/key.json").copyTo(File(root, "n2/key.json"))
        Keys.clear()
        Keys.putLock(o.lock.keyId, o.key)
        assertNull(cipher.contentKey("n2"))
    }
}
