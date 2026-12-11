package com.inknotes.app

import com.inknotes.app.model.BackupArchive
import com.inknotes.app.model.Folder
import com.inknotes.app.model.Library
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NotePlacement
import com.inknotes.app.model.NoteSearch
import com.inknotes.app.model.NoteSerializer
import com.inknotes.app.model.TextItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LibraryTest {

    private fun lib(): Library = Library().apply {
        addFolder(Folder("bio", "Biology", 1))
        addFolder(Folder("w3", "Week 3", 2, parentId = "bio"))
        addFolder(Folder("chem", "Chemistry", 3))
        moveNote("n1", "w3")
        moveNote("n2", "bio")
        setTags("n1", listOf("#Exam", "exam", " cells "))
        toggleFavorite("n2")
        markOpened("n3", 99L)
    }

    @Test
    fun foldersAndPaths() {
        val l = lib()
        assertEquals(listOf("Biology", "Chemistry"), l.children(null).map { it.name })
        assertEquals(listOf("w3"), l.children("bio").map { it.id })
        assertEquals(listOf("bio", "w3"), l.path("w3").map { it.id })
        assertEquals(setOf("bio", "w3"), l.descendants("bio"))
        assertEquals(2, l.countIn("bio", listOf("n1", "n2", "n3")))
        assertEquals(listOf("n3"), l.notesIn(null, listOf("n1", "n2", "n3")))
        // A section whose parent is unknown becomes a notebook.
        l.addFolder(Folder("x", "Orphan", 0, parentId = "missing"))
        assertNull(l.folder("x")!!.parentId)
    }

    @Test
    fun deletingAFolderKeepsItsNotes() {
        val l = lib()
        l.deleteFolder("bio")
        assertNull(l.folder("bio"))
        assertNull(l.folder("w3")!!.parentId) // section moved up
        assertEquals("w3", l.placement("n1").folderId)
        assertNull(l.placement("n2").folderId) // note moved up to "unfiled"
        assertTrue(l.placement("n2").favorite)
    }

    @Test
    fun tagsAndRoundTrip() {
        val l = lib()
        assertEquals(listOf("Exam", "cells"), l.placement("n1").tags)
        assertEquals(listOf("cells", "Exam"), l.allTags())
        assertEquals(listOf("biology", "exam", "week 3"), Library.parseTags("biology, #exam #week  3"))
        val back = Library.fromJson(l.toJson())
        assertEquals(l.folders, back.folders)
        assertEquals(l.notes, back.notes)
        l.prune(setOf("n1"))
        assertEquals(setOf("n1"), l.notes.keys)
        // Clearing everything removes the entry.
        val m = Library()
        m.toggleFavorite("a"); m.toggleFavorite("a")
        assertTrue(m.notes.isEmpty())
        assertTrue(Library.fromJson("not json").folders.isEmpty())
    }

    @Test
    fun mergeKeepsNewest() {
        val a = lib()
        val b = Library().apply {
            addFolder(Folder("new", "History", 5))
            notes["n3"] = NotePlacement(folderId = "new", lastOpenedAt = 200L)
            notes["n1"] = NotePlacement(lastOpenedAt = 0L)
        }
        a.mergeFrom(b)
        assertTrue(a.folder("new") != null)
        assertEquals("new", a.placement("n3").folderId)
        assertEquals("w3", a.placement("n1").folderId)
    }

    @Test
    fun search() {
        val q = NoteSearch.parse("café  #exa")
        assertEquals(listOf("cafe"), q.words)
        assertEquals(listOf("exa"), q.tags)
        assertTrue(NoteSearch.matches(q, "Trip", "We met at the Cafe", listOf("Exam")))
        assertFalse(NoteSearch.matches(q, "Trip", "We met at the Cafe", listOf("trip")))
        assertFalse(NoteSearch.matches(NoteSearch.parse("photosynthesis"), "Bio", "cells", emptyList()))
        assertTrue(NoteSearch.matches(NoteSearch.parse(""), "x", "", emptyList()))
        val text = "Plants use light. Photosynthesis happens in the chloroplast, which is green."
        val snip = NoteSearch.snippet(NoteSearch.parse("chloroplast"), text, radius = 10)
        assertTrue(snip, snip.contains("chloroplast") && snip.startsWith("…"))
        val doc = NoteDocument.create(id = "n")
        doc.texts += TextItem("t", 0f, 0f, 10f, "Mitosis", 0, 18f)
        assertEquals("Mitosis", NoteSearch.indexText(doc))
        assertTrue(NoteSerializer.metaJson(doc).contains("Mitosis"))
    }

    private fun writeNote(root: File, id: String, title: String, updatedAt: Long) {
        val doc = NoteDocument(id, title, 1L, updatedAt)
        val dir = File(root, id).apply { mkdirs() }
        File(dir, "note.json").writeText(NoteSerializer.toJson(doc))
        File(dir, "meta.json").writeText(NoteSerializer.metaJson(doc))
        File(dir, "images").mkdirs()
        File(dir, "images/a.jpg").writeBytes(byteArrayOf(1, 2, 3))
    }

    @Test
    fun backupRoundTrip() {
        val tmp = Files.createTempDirectory("inknotes").toFile()
        try {
            val src = File(tmp, "src")
            writeNote(src, "a", "Alpha", 10L)
            writeNote(src, "b", "Beta", 10L)
            val out = ByteArrayOutputStream()
            assertEquals(2, BackupArchive.write(src, lib().toJson(), out))

            val dest = File(tmp, "dest")
            writeNote(dest, "a", "Alpha newer on device", 50L)
            writeNote(dest, "b", "Beta older on device", 5L)
            val r = BackupArchive.restore(ByteArrayInputStream(out.toByteArray()), dest, File(tmp, "staging"))
            assertEquals(0, r.added)
            assertEquals(1, r.updated)
            assertEquals(1, r.skipped)
            assertTrue(r.libraryJson!!.contains("Biology"))
            assertEquals("Alpha newer on device", NoteSerializer.fromJson(File(dest, "a/note.json").readText()).title)
            assertEquals("Beta", NoteSerializer.fromJson(File(dest, "b/note.json").readText()).title)
            assertTrue(File(dest, "b/images/a.jpg").isFile)
            assertFalse(File(tmp, "staging").exists())

            val fresh = File(tmp, "fresh")
            val r2 = BackupArchive.restore(ByteArrayInputStream(out.toByteArray()), fresh, File(tmp, "staging"))
            assertEquals(2, r2.added)
            assertEquals(null, r2.studyJson)

            // Flashcards travel with the backup when there are any.
            val withCards = ByteArrayOutputStream()
            BackupArchive.write(src, lib().toJson(), withCards, studyJson = "{\"cards\":[]}")
            val r3 = BackupArchive.restore(ByteArrayInputStream(withCards.toByteArray()), File(tmp, "fresh2"), File(tmp, "staging"))
            assertEquals("{\"cards\":[]}", r3.studyJson)
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun backupRejectsBadArchives() {
        val tmp = Files.createTempDirectory("inknotes").toFile()
        try {
            // No marker: not ours.
            val plain = ByteArrayOutputStream()
            ZipOutputStream(plain).use { z -> z.putNextEntry(ZipEntry("hello.txt")); z.write(1); z.closeEntry() }
            var threw = false
            try {
                BackupArchive.restore(ByteArrayInputStream(plain.toByteArray()), File(tmp, "d"), File(tmp, "s"))
            } catch (e: BackupArchive.NotABackupException) {
                threw = true
            }
            assertTrue(threw)
            // Paths that climb out are ignored.
            val root = File(tmp, "root").apply { mkdirs() }
            assertNull(BackupArchive.safeTarget(root, "../evil.txt"))
            assertNull(BackupArchive.safeTarget(root, "/etc/passwd"))
            assertNull(BackupArchive.safeTarget(root, "a/../../x"))
            assertTrue(BackupArchive.safeTarget(root, "a/note.json") != null)
        } finally {
            tmp.deleteRecursively()
        }
    }
}
