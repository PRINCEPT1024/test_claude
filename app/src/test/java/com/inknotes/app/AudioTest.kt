package com.inknotes.app

import com.inknotes.app.model.AudioMark
import com.inknotes.app.model.AudioSync
import com.inknotes.app.model.Geometry
import com.inknotes.app.model.ImageItem
import com.inknotes.app.model.InkEdit
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NoteSerializer
import com.inknotes.app.model.Recording
import com.inknotes.app.model.ShapeItem
import com.inknotes.app.model.ShapeKind
import com.inknotes.app.model.TextAudioMark
import com.inknotes.app.model.TextItem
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
    fun tapPicksTheNearestInkNotTheNewest() {
        val d = doc()
        // Line "b" (10 s) is 100 units below "a" (2 s); a later line "e" sits 12 units below "a".
        d.strokes += line("e", 0f, 12f, 40_000L)
        assertEquals(AudioMark("r1", 2_000L), AudioSync.markAt(d, 20f, 2f, 16f))
        assertEquals(AudioMark("r1", 40_000L), AudioSync.markAt(d, 20f, 11f, 16f))
    }

    /** Type [text] one character at a time, the clock advancing [stepMs] per key. */
    private fun type(
        marks: List<TextAudioMark>, before: String, at: Int, text: String, startMs: Long, stepMs: Long,
    ): Pair<String, List<TextAudioMark>> {
        var cur = before
        var m = marks
        var t = startMs
        for ((i, ch) in text.withIndex()) {
            val pos = at + i
            cur = cur.substring(0, pos) + ch + cur.substring(pos)
            m = AudioSync.afterTextEdit(m, cur, pos, 0, 1, AudioMark("r1", t))
            t += stepMs
        }
        return cur to m
    }

    @Test
    fun typedWordsRememberWhenTheyWereTyped() {
        // Slow typing (1 s per key): every word gets its own mark at its first letter.
        val (text, marks) = type(emptyList(), "", 0, "cells divide often", 10_000L, 1_000L)
        assertEquals(listOf(0 to 10_000L, 6 to 16_000L, 13 to 23_000L), marks.map { it.offset to it.atMs })
        // Fast typing: words within 2 s of the last mark share it.
        val fast = type(emptyList(), "", 0, "a b c", 0L, 300L).second
        assertEquals(listOf(0), fast.map { it.offset })

        val d = NoteDocument.create("n")
        d.recordings += Recording("r1", "r1.m4a", 1_000L, 60_000L)
        val box = TextItem("t", 0f, 0f, 200f, text, 0, 16f, audio = marks)
        assertEquals(AudioMark("r1", 16_000L), AudioSync.textMarkAt(d, box, 8)) // "divide"
        assertEquals(AudioMark("r1", 23_000L), AudioSync.textMarkAt(d, box, 17))
        assertEquals(AudioMark("r1", 10_000L), AudioSync.textMarkAt(d, box, 0))

        // Editing later (no recording): marks move with their words.
        val inserted = "very "
        val t2 = text.substring(0, 6) + inserted + text.substring(6)
        val m2 = AudioSync.afterTextEdit(marks, t2, 6, 0, inserted.length, null)
        assertEquals(listOf(0, 11, 18), m2.map { it.offset })
        // A keyboard replacing a whole word (autocorrect) keeps that word's time.
        val t3 = t2.replace("divide", "divides")
        val m3 = AudioSync.afterTextEdit(m2, t3, 11, 6, 7, null)
        assertEquals(listOf(0 to 10_000L, 11 to 16_000L, 19 to 23_000L), m3.map { it.offset to it.atMs })
        // Deleting a word drops its mark (merged into the next word, which keeps the earlier time).
        val t4 = t3.removeRange(11, 19)
        val m4 = AudioSync.afterTextEdit(m3, t4, 11, 8, 0, null)
        assertEquals(listOf(0 to 10_000L, 11 to 16_000L), m4.map { it.offset to it.atMs })
        assertEquals("cells very often", t4)
    }

    @Test
    fun convertedHandwritingKeepsItsTimes() {
        val marks = AudioSync.marksForLines("first line\nsecond", listOf(AudioMark("r1", 5_000L), AudioMark("r1", 9_000L)))
        assertEquals(listOf(0 to 5_000L, 11 to 9_000L), marks.map { it.offset to it.atMs })
        // Lines that don't match up: the whole text starts at the earliest ink.
        val one = AudioSync.marksForLines("all of it", listOf(AudioMark("r1", 9_000L), null, AudioMark("r1", 4_000L)))
        assertEquals(listOf(0 to 4_000L), one.map { it.offset to it.atMs })
    }

    @Test
    fun textAndShapeLinksAreSaved() {
        val d = NoteDocument.create("n")
        d.texts += TextItem("t", 0f, 0f, 200f, "hello world", 0, 16f, audio = listOf(TextAudioMark(0, "r1", 1_000L), TextAudioMark(6, "r1", 4_000L)))
        d.shapes += ShapeItem("s", ShapeKind.RECTANGLE, 0f, 0f, 10f, 10f, audio = AudioMark("r1", 7_000L))
        val back = NoteSerializer.fromJson(NoteSerializer.toJson(d))
        assertEquals(d.texts[0].audio, back.texts[0].audio)
        assertEquals(AudioMark("r1", 7_000L), back.shapes[0].audio)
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
