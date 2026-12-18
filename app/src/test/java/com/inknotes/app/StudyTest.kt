package com.inknotes.app

import com.inknotes.app.model.CardDeck
import com.inknotes.app.model.Flashcard
import com.inknotes.app.model.Grade
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NoteSearch
import com.inknotes.app.model.NoteSerializer
import com.inknotes.app.model.Recording
import com.inknotes.app.model.Srs
import com.inknotes.app.model.Transcript
import com.inknotes.app.model.TranscriptPart
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyTest {
    private val day = 86_400_000L
    private val t0 = 1_700_000_000_000L

    @Test
    fun spacedRepetitionGrowsGapsAndResetsOnAgain() {
        var c = Flashcard("1", "n", "Q", "A", createdAt = t0)
        assertTrue(c.isNew)
        c = Srs.review(c, Grade.GOOD, t0)
        assertEquals(1.0, c.intervalDays, 1e-9)
        assertEquals(t0 + day, c.due)
        c = Srs.review(c, Grade.GOOD, c.due)
        assertEquals(3.0, c.intervalDays, 1e-9)
        c = Srs.review(c, Grade.GOOD, c.due)
        assertEquals(7.5, c.intervalDays, 1e-9) // 3 × 2.5
        val forgot = Srs.review(c, Grade.AGAIN, c.due)
        assertEquals(0.0, forgot.intervalDays, 1e-9)
        assertEquals(1, forgot.lapses)
        assertEquals(2.3, forgot.ease, 1e-9)
        assertEquals(Srs.RELEARN_MS, forgot.due - c.due)
        val easy = Srs.review(c, Grade.EASY, c.due)
        assertTrue(easy.intervalDays > c.intervalDays * 2.5)
        assertTrue(easy.ease > c.ease)
        val hard = Srs.review(c, Grade.HARD, c.due)
        assertTrue(hard.intervalDays < Srs.review(c, Grade.GOOD, c.due).intervalDays)
        // Ease never drops below the floor.
        var low = c
        repeat(20) { low = Srs.review(low, Grade.AGAIN, t0) }
        assertEquals(Srs.MIN_EASE, low.ease, 1e-9)
        assertEquals("10m", Srs.label(c.copy(reps = 0), Grade.AGAIN, t0))
        assertEquals("1d", Srs.label(Flashcard("2", "n", "Q", "A", t0), Grade.GOOD, t0))
    }

    @Test
    fun dueTodayPutsOverdueFirstAndSkipsFutureDays() {
        val now = t0
        val overdue = Flashcard("a", "n", "Q1", "A", t0 - 5 * day, due = now - day)
        val learning = Flashcard("b", "n", "Q2", "A", t0, due = now + 60_000)
        val later = Flashcard("c", "n", "Q3", "A", t0, due = now + 3 * day)
        val due = Srs.dueToday(listOf(learning, later, overdue), now)
        assertEquals(listOf("a", "b"), due.map { it.id })
    }

    @Test
    fun deckRoundTripsAndSkipsDuplicateQuestions() {
        val deck = CardDeck()
        assertEquals(2, deck.addNew("n1", listOf("What is ATP?" to "Energy carrier", "Define osmosis" to "Water across a membrane"), t0))
        assertEquals(1, deck.addNew("n1", listOf("what is ATP" to "dup", "Who wrote it?" to "Me", "" to "x"), t0))
        assertEquals(1, deck.addNew("n2", listOf("What is ATP?" to "Other note"), t0))
        val reviewed = Srs.review(deck.forNote("n1").first(), Grade.GOOD, t0)
        deck.put(reviewed)
        val back = CardDeck.fromJson(deck.toJson())
        assertEquals(4, back.size)
        assertEquals(reviewed, back.all.first { it.id == reviewed.id })
        assertTrue(back.removeNote("n2"))
        assertEquals(3, back.size)
        assertTrue(back.prune(setOf("zzz")))
        assertEquals(0, back.size)
        assertEquals(0, CardDeck.fromJson("not json").size)
    }

    @Test
    fun transcriptsAreSavedTimedAndSearchable() {
        val parts = listOf(TranscriptPart(0, "welcome to"), TranscriptPart(5_000, "thermodynamics"), TranscriptPart(70_000, "entropy rises"))
        assertEquals("[0:00] welcome to thermodynamics\n\n[1:10] entropy rises", Transcript.timed(parts))
        val doc = NoteDocument.create("Physics")
        doc.recordings += Recording("r", "r.m4a", 1L, 80_000L, parts)
        val back = NoteSerializer.fromJson(NoteSerializer.toJson(doc))
        assertEquals(parts, back.recordings.single().transcript)
        assertTrue(JSONObject(NoteSerializer.metaJson(doc)).getString("text").contains("entropy"))
        assertTrue(NoteSearch.matches(NoteSearch.parse("entropy"), "Physics", NoteSearch.indexText(doc), emptyList()))
    }
}
