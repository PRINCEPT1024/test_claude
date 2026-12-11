package com.inknotes.app

import com.inknotes.app.model.Pomodoro
import com.inknotes.app.model.ReviewQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class FocusTest {
    private val min = 60_000L

    private fun at(day: Int, hour: Int): Long = Calendar.getInstance().apply {
        clear(); set(2026, Calendar.MARCH, day, hour, 0, 0)
    }.timeInMillis

    @Test
    fun pomodoroCyclesThroughFocusAndBreaks() {
        val t0 = at(10, 9)
        var p = Pomodoro().startFocus(t0)
        assertEquals(Pomodoro.Phase.FOCUS, p.phase)
        assertEquals(25 * min, p.left(t0))
        assertEquals(p, p.advance(t0 + 10 * min)) // not yet
        p = p.advance(t0 + 25 * min)
        assertEquals(Pomodoro.Phase.SHORT_BREAK, p.phase)
        assertEquals(1, p.doneToday(t0))
        assertEquals(t0 + 30 * min, p.endsAt)
        p = p.advance(t0 + 31 * min)
        assertEquals(Pomodoro.Phase.IDLE, p.phase)
        // Four focus sessions earn a long break.
        var t = t0 + 40 * min
        repeat(3) {
            p = p.startFocus(t).advance(t + 25 * min)
            t += 60 * min
        }
        assertEquals(Pomodoro.Phase.LONG_BREAK, p.phase)
        assertEquals(0, p.cycleCount)
        assertEquals(4, p.doneToday(t))
        // Counts start again the next day.
        assertEquals(0, p.doneToday(at(11, 9)))
    }

    @Test
    fun pauseResumeSkipAndSave() {
        val t0 = at(10, 9)
        var p = Pomodoro(plan = Pomodoro.Plan.SHORT).startFocus(t0)
        p = p.pause(t0 + 5 * min)
        assertTrue(p.isPaused)
        assertEquals(10 * min, p.left(t0 + 60 * min))
        assertEquals(p, p.advance(t0 + 60 * min)) // paused time doesn't run out
        p = p.resume(t0 + 60 * min)
        assertEquals(t0 + 70 * min, p.endsAt)
        val skipped = p.skip(t0 + 61 * min)
        assertEquals(Pomodoro.Phase.SHORT_BREAK, skipped.phase)
        assertEquals(0, skipped.doneToday(t0)) // a skipped session doesn't count
        assertEquals(skipped, Pomodoro.fromJson(skipped.toJson()))
        assertEquals(Pomodoro(), Pomodoro.fromJson("junk"))
        assertFalse(skipped.stop().isRunning)
        assertEquals("24:59", Pomodoro.clock(25 * min - 1500))
        assertEquals("1:00:00", Pomodoro.clock(60 * min))
    }

    @Test
    fun revisitQueueUsesSpacedDaysAndSkipsNotesOpenedToday() {
        val now = at(20, 10)
        val notes = listOf(
            ReviewQueue.Note("a", "Yesterday", at(19, 15), 0L),
            ReviewQueue.Note("b", "Three days", at(17, 8), at(19, 10)),
            ReviewQueue.Note("c", "Two days", at(18, 8), 0L),
            ReviewQueue.Note("d", "Week, opened today", at(13, 8), at(20, 8)),
            ReviewQueue.Note("e", "Today", at(20, 8), 0L),
        )
        val q = ReviewQueue.revisits(notes, now)
        assertEquals(listOf("a" to 1, "b" to 3), q.map { it.note.id to it.daysAgo })
        assertEquals(31, ReviewQueue.daysBetween(at(1, 23), Calendar.getInstance().apply { clear(); set(2026, Calendar.APRIL, 1, 1, 0, 0) }.timeInMillis))
    }
}
