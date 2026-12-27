package com.inknotes.app

import com.inknotes.app.model.BiometricStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BiometricStoreTest {

    @Test
    fun `sealed keys and refusals survive saving`() {
        val s = BiometricStore()
        s.sealed["k1"] = "AAAA"
        s.declined += "k2"
        val back = BiometricStore.fromJson(s.toJson())
        assertTrue(back.has("k1"))
        assertFalse(back.has("k2"))
        assertEquals(setOf("k2"), back.declined)
        assertFalse(back.off)
    }

    @Test
    fun `turned off is remembered`() {
        assertTrue(BiometricStore.fromJson(BiometricStore(off = true).toJson()).off)
    }

    @Test
    fun `changed or removed passwords are forgotten`() {
        val s = BiometricStore()
        s.sealed["old"] = "AAAA"
        s.sealed["kept"] = "BBBB"
        s.declined += "gone"
        assertTrue(s.prune(setOf("kept")))
        assertEquals(setOf("kept"), s.sealed.keys)
        assertTrue(s.declined.isEmpty())
        assertFalse(s.prune(setOf("kept")))
    }

    @Test
    fun `a missing or damaged file means nothing set up`() {
        assertTrue(BiometricStore.fromJson(null).sealed.isEmpty())
        assertTrue(BiometricStore.fromJson("not json").sealed.isEmpty())
    }
}
