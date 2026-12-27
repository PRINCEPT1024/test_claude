package com.inknotes.app

import com.inknotes.app.model.Folder
import com.inknotes.app.model.Library
import com.inknotes.app.model.Lock
import com.inknotes.app.model.Trash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrashTest {

    private val day = 24L * 60 * 60 * 1000

    private fun lib(): Library = Library().apply {
        addFolder(Folder("bio", "Biology", 1))
        addFolder(Folder("w3", "Week 3", 2, parentId = "bio"))
        addFolder(Folder("chem", "Chemistry", 3))
        moveNote("n1", "w3")
        moveNote("n2", "bio")
        moveNote("n3", "chem")
        update("n4") { it.copy(favorite = true) }
    }

    @Test
    fun `a deleted note is in the bin and nowhere else`() {
        val l = lib()
        l.trashNote("n4", 1000)
        assertTrue(l.isNoteTrashed("n4"))
        assertFalse(l.isNoteTrashed("n3"))
        assertEquals(listOf("n4"), l.trash(listOf("n1", "n2", "n3", "n4")).map { it.id })
        // Its favourite mark and filing are kept for when it comes back.
        l.restoreNote("n4")
        assertFalse(l.isNoteTrashed("n4"))
        assertTrue(l.placement("n4").favorite)
        assertTrue(l.trash(listOf("n4")).isEmpty())
    }

    @Test
    fun `a deleted notebook takes its sections and notes with it`() {
        val l = lib()
        l.trashFolder("bio", 5000)
        assertTrue(l.isFolderTrashed("w3"))
        assertTrue(l.isNoteTrashed("n1"))
        assertTrue(l.isNoteTrashed("n2"))
        assertFalse(l.isNoteTrashed("n3"))
        assertEquals(listOf("chem"), l.children(null).map { it.id })
        assertEquals(setOf("chem"), l.liveFolders().map { it.id }.toSet())
        // Only the notebook is listed; what was in it comes back with it.
        val t = l.trash(listOf("n1", "n2", "n3"))
        assertEquals(1, t.size)
        assertTrue(t[0].isFolder)
        assertEquals(listOf("n1", "n2"), l.notesUnder("bio", listOf("n1", "n2", "n3")))
        l.restoreFolder("bio")
        assertFalse(l.isNoteTrashed("n1"))
        assertEquals(listOf("w3"), l.children("bio").map { it.id })
    }

    @Test
    fun `a note deleted before its notebook stays in the bin when the notebook comes back`() {
        val l = lib()
        l.trashNote("n2", 1000)
        l.trashFolder("bio", 2000)
        assertEquals(listOf("bio"), l.trash(listOf("n1", "n2")).map { it.id })
        l.restoreFolder("bio")
        assertEquals(listOf("n2"), l.trash(listOf("n1", "n2")).map { it.id })
    }

    @Test
    fun `a deleted protected note keeps its password and stays encrypted`() {
        val lock = Lock.create("secret", iterations = 1000)
        val l = lib()
        l.updateFolder("chem") { it.copy(lock = lock) }
        l.trashFolder("chem", 1000)
        assertEquals(lock, l.encryptionLock("n3"))
        assertEquals(listOf("chem"), l.folderLocks("chem").map { it.first })
    }

    @Test
    fun `deleting forever removes the folder, its sections and their notes' entries`() {
        val l = lib()
        l.trashFolder("bio", 1000)
        l.removeFolderForever("bio")
        assertNull(l.folder("bio"))
        assertNull(l.folder("w3"))
        assertFalse(l.notes.containsKey("n1"))
        assertFalse(l.notes.containsKey("n2"))
        assertTrue(l.notes.containsKey("n3"))
    }

    @Test
    fun `the bin is saved with the library`() {
        val l = lib()
        l.trashFolder("chem", 1234)
        l.trashNote("n4", 5678)
        val back = Library.fromJson(l.toJson())
        assertEquals(1234L, back.folder("chem")!!.trashedAt)
        assertEquals(5678L, back.placement("n4").trashedAt)
        assertEquals(0L, back.placement("n1").trashedAt)
    }

    @Test
    fun `things are kept for thirty days`() {
        assertEquals(30, Trash.daysLeft(0, 1))
        assertEquals(29, Trash.daysLeft(0, day + 1))
        assertEquals(1, Trash.daysLeft(0, 29 * day + 1))
        assertEquals(0, Trash.daysLeft(0, 30 * day))
        assertFalse(Trash.expired(0, 31 * day)) // never deleted
        assertFalse(Trash.expired(1, 30 * day))
        assertTrue(Trash.expired(1, 30 * day + 1))
    }
}
