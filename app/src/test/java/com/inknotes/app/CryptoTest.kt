package com.inknotes.app

import com.inknotes.app.model.Crypto
import com.inknotes.app.model.Folder
import com.inknotes.app.model.Library
import com.inknotes.app.model.Lock
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.random.Random

class CryptoTest {
    private fun roundTrip(size: Int) {
        val key = Crypto.newKey()
        val data = Random(size).nextBytes(size)
        val sealed = Crypto.sealBytes(key, data)
        assertTrue(Crypto.isSealed(sealed))
        assertArrayEquals(data, Crypto.openBytes(key, sealed))
    }

    @Test
    fun filesOfEverySizeRoundTrip() {
        for (n in listOf(0, 1, 1000, Crypto.CHUNK - 1, Crypto.CHUNK, Crypto.CHUNK + 1, 3 * Crypto.CHUNK, 3 * Crypto.CHUNK + 17)) roundTrip(n)
    }

    @Test
    fun wrongKeyTamperingAndTruncationAreCaught() {
        val key = Crypto.newKey()
        val data = Random(1).nextBytes(3 * Crypto.CHUNK + 5)
        val sealed = Crypto.sealBytes(key, data)
        fun fails(bytes: ByteArray, k: ByteArray = key) {
            try {
                Crypto.openBytes(k, bytes); fail("should not open")
            } catch (e: Crypto.BadData) { /* expected */ }
        }
        fails(sealed, Crypto.newKey())
        fails(sealed.copyOf().also { it[40] = (it[40] + 1).toByte() })
        // Dropping the last chunk exactly at a chunk boundary must not pass as a shorter file.
        fails(sealed.copyOfRange(0, 20 + 2 * (Crypto.CHUNK + 16)))
        fails(sealed.copyOfRange(0, sealed.size - 1))
        // Plain data is not mistaken for sealed data.
        assertFalse(Crypto.isSealed("""{"id":1}""".toByteArray()))
    }

    @Test
    fun sealedFileOnDisk() {
        val f = File.createTempFile("seal", ".bin")
        try {
            val key = Crypto.newKey()
            f.outputStream().use { Crypto.sealStream(key, "hello".toByteArray().inputStream(), it) }
            assertTrue(Crypto.isSealed(f))
            val out = ByteArrayOutputStream()
            f.inputStream().use { Crypto.openStream(key, it, out) }
            assertEquals("hello", out.toString())
            f.writeText("hello")
            assertFalse(Crypto.isSealed(f))
        } finally {
            f.delete()
        }
    }

    @Test
    fun lockKeysOpenOnlyWithTheirPassword() {
        val opened = Lock.createOpened("secret", iterations = 1_000)
        val lock = Lock.fromJson(JSONObject(opened.lock.toJson().toString()))!!
        assertEquals(opened.lock, lock)
        val again = lock.open("secret")
        assertNotNull(again)
        assertFalse(again!!.upgraded)
        assertArrayEquals(opened.key, again.key)
        assertNull(lock.open("Secret"))
        assertTrue(lock.matches("secret"))
        // A sealed key can't be moved to another lock id.
        assertNull(lock.copy(keyId = "other").open("secret"))
        // A new lock for the same password has a different key.
        assertNotEquals(lock.keyId, Lock.create("secret", iterations = 1_000).keyId)
    }

    @Test
    fun locksFromBeforeEncryptionStillWorkAndUpgrade() {
        // The old format: a 256-bit PBKDF2 hash only.
        val salt = Base64.getEncoder().encodeToString(ByteArray(16) { it.toByte() })
        val spec = PBEKeySpec("1234".toCharArray(), Base64.getDecoder().decode(salt), 1_000, 256)
        val hash = Base64.getEncoder().encodeToString(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded)
        val old = Lock.fromJson(JSONObject().put("s", salt).put("h", hash).put("i", 1_000))!!
        assertNull(old.sealedKey)
        assertTrue(old.matches("1234"))
        assertNull(old.open("4321"))
        val up = old.open("1234")!!
        assertTrue(up.upgraded)
        assertEquals(old.keyId, up.lock.keyId)
        val reopened = up.lock.open("1234")!!
        assertFalse(reopened.upgraded)
        assertArrayEquals(up.key, reopened.key)

        val lib = Library()
        lib.addFolder(Folder("a", "A", 0, lock = old))
        lib.addFolder(Folder("b", "B", 0, lock = old))
        lib.hiddenShelfLock = old
        lib.replaceLock(up.lock)
        assertEquals(up.lock, lib.folder("a")!!.lock)
        assertEquals(up.lock, lib.folder("b")!!.lock)
        assertEquals(up.lock, lib.hiddenShelfLock)
    }

    @Test
    fun encryptionLockIsTheInnermost() {
        val shelf = Lock.create("shelf", iterations = 1_000)
        val nb = Lock.create("nb", iterations = 1_000)
        val own = Lock.create("own", iterations = 1_000)
        val lib = Library(hiddenShelfLock = shelf)
        lib.addFolder(Folder("nb", "Notebook", 0, lock = nb))
        lib.addFolder(Folder("sec", "Section", 0, "nb"))
        lib.addFolder(Folder("h", "Hidden", 0, hidden = true))
        lib.moveNote("n1", "sec")
        lib.moveNote("n2", "sec")
        lib.update("n2") { it.copy(lock = own) }
        lib.moveNote("n3", "h")
        lib.moveNote("n4", null)
        assertEquals(nb, lib.encryptionLock("n1"))
        assertEquals(own, lib.encryptionLock("n2"))
        assertEquals(shelf, lib.encryptionLock("n3"))
        assertNull(lib.encryptionLock("n4"))
    }

    @Test
    fun emptyPasswordOrDamagedLockIsWrongNotACrash() {
        val lock = Lock.create("secret", iterations = 1_000)
        // Android's PBKDF2 throws on an empty password; the lock must answer "wrong" first.
        assertNull(lock.open(""))
        assertFalse(lock.matches(""))
        // A lock whose stored settings make key derivation throw (here an iteration count of 0).
        val broken = lock.copy(iterations = 0)
        assertNull(broken.open("secret"))
        assertFalse(broken.matches("secret"))
        val badSalt = lock.copy(salt = "not base64 !!")
        assertNull(badSalt.open("secret"))
        // The real password still works.
        assertNotNull(lock.open("secret"))
    }

    @Test
    fun formatTwoLocksUpgradeToFormatThreeKeepingTheirKey() {
        // A lock as the previous version made it: 512 bits of PBKDF2, hash then key-encryption key.
        val salt = Base64.getEncoder().encodeToString(ByteArray(16) { (it * 3).toByte() })
        val spec = PBEKeySpec("hunter2".toCharArray(), Base64.getDecoder().decode(salt), 1_000, 512)
        val both = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val key = Crypto.newKey()
        val v2 = Lock.fromJson(
            JSONObject().put("s", salt).put("i", 1_000).put("k", "kid")
                .put("h", Base64.getEncoder().encodeToString(both.copyOfRange(0, 32)))
                .put("w", Crypto.seal64(both.copyOfRange(32, 64), key, "kid".toByteArray())),
        )!!
        assertEquals(2, v2.version)
        assertTrue(v2.matches("hunter2"))

        val up = v2.open("hunter2")!!
        assertTrue(up.upgraded)
        assertArrayEquals(key, up.key)
        assertEquals("kid", up.lock.keyId)
        assertEquals(3, up.lock.version)
        assertEquals(Lock.ITERATIONS, up.lock.iterations)
        assertNotEquals(v2.salt, up.lock.salt)

        // Saved and read back, the new lock opens with the same key and needs no further upgrade.
        val back = Lock.fromJson(up.lock.toJson())!!
        assertEquals(up.lock, back)
        val again = back.open("hunter2")!!
        assertFalse(again.upgraded)
        assertArrayEquals(key, again.key)
        assertNull(back.open("hunter3"))
        assertFalse(back.matches(""))
    }
}
