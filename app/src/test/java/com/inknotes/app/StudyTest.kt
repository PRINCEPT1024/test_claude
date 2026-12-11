package com.inknotes.app

import com.inknotes.app.model.AskRank
import com.inknotes.app.model.CardDeck
import com.inknotes.app.model.CornellFill
import com.inknotes.app.model.CornellSheet
import com.inknotes.app.model.Flashcard
import com.inknotes.app.model.Grade
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NoteSearch
import com.inknotes.app.model.NoteSerializer
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.Recording
import com.inknotes.app.model.Srs
import com.inknotes.app.model.StudyAi
import com.inknotes.app.model.TextRegion
import com.inknotes.app.model.Transcript
import com.inknotes.app.model.TranscriptPart
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun aiAnswersAreReadDefensively() {
        val cards = StudyAi.parseCards("""{"cards":[{"front":" Q1 ","back":"A1"},{"front":"","back":"x"}]}""")
        assertEquals(listOf("Q1" to "A1"), cards)
        val quiz = StudyAi.parseQuiz(
            """{"questions":[{"question":"2+2?","options":["3","4","5","6"],"answer":1,"explanation":"Sum"},
               {"question":"bad","options":["a","b"],"answer":7,"explanation":""}]}""",
        )
        assertEquals(1, quiz.size)
        assertEquals("4", quiz[0].options[quiz[0].answer])
        val fill = StudyAi.parseCornell("""{"pages":[{"page":1,"cues":[{"block":2,"cue":"Why?"},{"block":1,"cue":" "}],"summary":"S"}]}""")
        assertEquals(listOf(2 to "Why?"), fill[0].cues)
        assertEquals("S", fill[0].summary)
        val ans = StudyAi.parseAnswer("""{"answer":"Yes","sources":["a","a","b"]}""")
        assertEquals(listOf("a", "b"), ans.sources)
        val lec = StudyAi.parseLecture("""{"summary":"Sum","keyPoints":["- one","two"]}""")
        assertEquals("Lecture\nSum\n\n• one\n• two", lec.asText("Lecture"))
        // Schemas are strict objects, as structured outputs require.
        assertEquals(false, StudyAi.cardsSchema["additionalProperties"])
        assertEquals(listOf("cards"), StudyAi.cardsSchema["required"])
    }

    @Test
    fun cornellBlocksAndCuesSitBesideTheNotes() {
        val sheet = CornellSheet.of(PageLayout.A4_PORTRAIT, 100f).single()
        assertTrue(sheet.cueRight > sheet.cueLeft && sheet.notesRight > sheet.notesLeft)
        val x = sheet.notesLeft + 20f
        val regions = listOf(
            TextRegion(x, 200f, x + 300f, 230f, "Photosynthesis"),
            TextRegion(x, 240f, x + 300f, 270f, "makes glucose"),
            TextRegion(x, 420f, x + 300f, 450f, "Respiration"),
            TextRegion(sheet.cueLeft + 5f, 210f, sheet.cueLeft + 80f, 240f, "cue"), // cue column, not notes
        )
        val blocks = CornellFill.blocks(sheet, regions)
        assertEquals(2, blocks.size)
        assertEquals("Photosynthesis makes glucose", blocks[0].text)
        assertEquals(200f, blocks[0].top)
        assertTrue(CornellFill.cuesUsed(sheet, regions))
        assertFalse(CornellFill.summaryUsed(sheet, regions))
        // Two cues for the same block are stacked, not drawn on top of each other.
        val placed = CornellFill.placeCues(sheet, blocks, listOf(2 to "What is respiration?", 1 to "What does it make?", 1 to "Where?"), { 40f })
        assertEquals(3, placed.size)
        assertEquals(200f, placed[0].first)
        assertEquals(248f, placed[1].first)
        assertEquals(420f, placed[2].first)
        // An infinite canvas repeats the template on A4 blocks.
        assertEquals(3, CornellSheet.of(PageLayout.INFINITE, PageLayout.A4_PORTRAIT.height * 2.5f).size)
    }

    @Test
    fun askRankPrefersNotesSharingRareWords() {
        val notes = listOf(
            AskRank.Note("1", "Biology", "Mitochondria are the powerhouse of the cell. The cell makes ATP.", 1),
            AskRank.Note("2", "History", "The French revolution began in 1789. The cell was a prison.", 2),
            AskRank.Note("3", "Shopping", "milk eggs bread", 3),
        )
        val picked = AskRank.pick("What do mitochondria make?", notes, budgetChars = 10_000)
        assertEquals("1", picked.first().id)
        assertFalse(picked.any { it.id == "3" })
        // No matching words: most recent notes instead.
        assertEquals("3", AskRank.pick("zzz qqq", notes, 10_000).first().id)
        // The budget limits how much is sent.
        assertEquals(1, AskRank.pick("cell", notes, budgetChars = 120).size)
        assertTrue(AskRank.context(picked, "Untitled").startsWith("<note id=\"1\" title=\"Biology\">"))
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
        assertTrue(StudyAi.noteText(doc).contains("thermodynamics"))
    }
}
