package com.inknotes.app

import com.inknotes.app.model.Authors
import com.inknotes.app.model.Folder
import com.inknotes.app.model.Library
import com.inknotes.app.model.Lock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyTest {

    // Few iterations keep the tests quick; the app uses Lock.ITERATIONS.
    private fun lock(pw: String) = Lock.create(pw, iterations = 1_000)

    @Test
    fun locksCheckPasswordsWithoutKeepingThem() {
        val l = lock("open sesame")
        assertTrue(l.matches("open sesame"))
        assertFalse(l.matches("Open sesame"))
        assertFalse(l.matches(""))
        assertFalse(l.hash.contains("sesame") || l.salt.contains("sesame"))
        // The same password gets a new salt, so two locks never look alike.
        assertNotEquals(l.hash, lock("open sesame").hash)
    }

    @Test
    fun hiddenAndProtectedFollowTheNotebook() {
        val lib = Library()
        val nbLock = lock("book")
        val noteLock = lock("note")
        lib.addFolder(Folder("diary", "Diary", 0, hidden = true, lock = nbLock))
        lib.addFolder(Folder("y2025", "2025", 0, parentId = "diary"))
        lib.addFolder(Folder("open", "Open", 0))
        lib.moveNote("a", "y2025")
        lib.moveNote("b", "open")
        lib.update("c") { it.copy(hidden = true, lock = noteLock) }

        assertTrue(lib.isFolderHidden("y2025")) // a section of a hidden notebook
        assertTrue(lib.isNoteHidden("a"))
        assertFalse(lib.isNoteHidden("b"))
        assertTrue(lib.isNoteHidden("c"))
        assertEquals(listOf("diary"), lib.noteLocks("a").map { it.first })
        assertEquals(listOf("c"), lib.noteLocks("c").map { it.first })
        assertFalse(lib.isNoteProtected("b"))

        lib.toggleFolderFavorite("open")
        assertTrue(lib.folder("open")!!.favorite)
    }

    @Test
    fun everythingSurvivesSaving() {
        val lib = Library()
        lib.addFolder(Folder("f", "Poems", 1, author = "Emily Elizabeth Dickinson", authorShort = "E. Dickinson", favorite = true, hidden = true, lock = lock("x")))
        lib.update("n") { it.copy(author = "Me", hidden = true, lock = lock("y")) }
        lib.hiddenShelfLock = lock("shelf")
        val back = Library.fromJson(lib.toJson())
        val f = back.folder("f")!!
        assertEquals("Emily Elizabeth Dickinson", f.author)
        assertEquals("E. Dickinson", f.authorShort)
        assertTrue(f.favorite && f.hidden)
        assertTrue(f.lock!!.matches("x"))
        val n = back.placement("n")
        assertEquals("Me", n.author)
        assertTrue(n.hidden && n.lock!!.matches("y"))
        assertTrue(back.hiddenShelfLock!!.matches("shelf"))
        // Older files without these fields still load.
        val old = Library.fromJson("""{"folders":[{"id":"q","name":"Q","color":1}],"notes":{"z":{"fav":true}}}""")
        assertEquals("", old.folder("q")!!.author)
        assertFalse(old.folder("q")!!.favorite)
        assertEquals(null, old.hiddenShelfLock)
    }

    @Test
    fun longAuthorsUseTheirShortName() {
        assertFalse(Authors.needsShort("Jane Austen"))
        assertTrue(Authors.needsShort("Gabriel García Márquez"))
        assertEquals("Jane Austen", Authors.shelfName("Jane Austen", ""))
        assertEquals("G. G. Márquez", Authors.shelfName("Gabriel García Márquez", "G. G. Márquez"))
        // No short name given (books from before): initials and surname.
        assertEquals("G. G. Márquez", Authors.shelfName("Gabriel García Márquez", ""))
        assertEquals("", Authors.shelfName("  ", ""))
    }

    @Test
    fun deletingAProtectedHiddenNotebookKeepsItsNotesProtected() {
        val lock = Lock.create("secret", iterations = 1_000)
        val own = Lock.create("other", iterations = 1_000)
        val lib = Library()
        lib.addFolder(Folder("nb", "Diary", 0, null, 1L, hidden = true, lock = lock))
        lib.addFolder(Folder("sec", "May", 0, "nb", 2L))
        lib.moveNote("n1", "nb")
        lib.moveNote("n2", "nb")
        lib.update("n2") { it.copy(lock = own) }
        lib.moveNote("n3", "sec")
        lib.deleteFolder("nb")
        assertEquals(null, lib.placement("n1").folderId)
        assertTrue(lib.isNoteHidden("n1"))
        assertEquals(lock, lib.placement("n1").lock)
        assertEquals(own, lib.placement("n2").lock)
        assertEquals(null, lib.folder("sec")!!.parentId)
        assertTrue(lib.folder("sec")!!.hidden)
        assertEquals(listOf("sec" to lock), lib.noteLocks("n3"))
    }
}
