package com.inknotes.app

import com.inknotes.app.model.AudioMark
import com.inknotes.app.model.AudioSync
import com.inknotes.app.model.Geometry
import com.inknotes.app.model.ImageItem
import com.inknotes.app.model.InkEdit
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NoteSerializer
import com.inknotes.app.model.Recording
import com.inknotes.app.model.Stroke
import com.inknotes.app.model.StrokeTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTest {

    private fun line(id: String, x: Float, y: Float, at: Long?, rec: String = "r1") =
        Stroke(id, StrokeTool.PEN, 0, 3f, floatArrayOf(x, y, 0.5f, x + 40f, y, 0.5f), audio = at?.let { AudioMark(rec, it) })

    private fun doc(): NoteDocument {
        val d = NoteDocument.create("n")
        d.recordings += Recording("r1", "r1.m4a", 1_000L, 60_000L)
        d.strokes += line("a", 0f, 0f, 2_000L)
        d.strokes += line("b", 0f, 100f, 10_000L)
        d.strokes += line("c", 0f, 200f, null)
        d.strokes += line("d", 0f, 300f, 5_000L, rec = "gone")
        return d
    }

    @Test
    fun tapFindsLinkedInk() {
        val d = doc()
        assertEquals(AudioMark("r1", 10_000L), AudioSync.markAt(d, 20f, 101f, 5f))
        assertNull(AudioSync.markAt(d, 20f, 200f, 5f)) // written without recording
        assertNull(AudioSync.markAt(d, 20f, 300f, 5f)) // its recording was deleted
        assertNull(AudioSync.markAt(d, 500f, 500f, 5f))
        assertEquals(7_000L, AudioSync.seekFor(AudioMark("r1", 10_000L)))
        assertEquals(0L, AudioSync.seekFor(AudioMark("r1", 1_000L)))
    }

    @Test
    fun tapFindsInkOnPictures() {
        val d = doc()
        val img = ImageItem("img", "p.jpg", 100f, 100f, 200f, 100f, pinned = true)
        d.images += img
        val anchored = Geometry.anchorTo(line("e", 150f, 150f, 30_000L), img)
        assertEquals(AudioMark("r1", 30_000L), anchored.audio)
        d.strokes += anchored
        assertEquals(AudioMark("r1", 30_000L), AudioSync.markAt(d, 160f, 150f, 5f))
    }

    @Test
    fun replayFadesLaterWriting() {
        val d = doc()
        assertEquals(setOf("a", "b"), AudioSync.writtenAfter(d, "r1", 0L))
        assertEquals(setOf("b"), AudioSync.writtenAfter(d, "r1", 2_000L))
        assertTrue(AudioSync.writtenAfter(d, "r1", 60_000L).isEmpty())
        assertEquals(listOf(2_000L, 10_000L), AudioSync.writingTimes(d, "r1"))
    }

    @Test
    fun marksSurviveEditsAndSaving() {
        val d = doc()
        val moved = InkEdit.transform(d.strokes[0], 1f, 0f, 0f, 1f, 10f, 10f)
        assertEquals(AudioMark("r1", 2_000L), moved.audio)
        assertEquals(AudioMark("r1", 2_000L), InkEdit.recolored(d.strokes[0], 0xFF0000).audio)

        val back = NoteSerializer.fromJson(NoteSerializer.toJson(d))
        assertEquals(d.recordings, back.recordings)
        assertEquals(AudioMark("r1", 10_000L), back.strokes.first { it.id == "b" }.audio)
        assertNull(back.strokes.first { it.id == "c" }.audio)
        assertEquals(1, d.snapshotCopy().recordings.size)

        val onlyAudio = NoteDocument.create("x")
        onlyAudio.recordings += Recording("r", "r.m4a", 0L, 5_000L)
        assertFalse(onlyAudio.isEmpty)
    }

    @Test
    fun formatsTimes() {
        assertEquals("0:07", AudioSync.formatTime(7_400L))
        assertEquals("12:34", AudioSync.formatTime((12 * 60 + 34) * 1000L))
        assertEquals("1:02:03", AudioSync.formatTime((3600 + 2 * 60 + 3) * 1000L))
        assertTrue(AudioSync.isTrivial(Recording("r", "r", 0L, 400L)))
        assertFalse(AudioSync.isTrivial(Recording("r", "r", 0L, 4_000L)))
    }
}
