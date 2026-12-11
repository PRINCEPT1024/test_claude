package com.inknotes.app.model

import org.json.JSONObject
import java.util.Calendar
import kotlin.math.max

/**
 * A Pomodoro timer as plain data: focus for a while, take a short break, and after every few
 * focus sessions a longer one. Breaks start by themselves when a focus session ends; the next
 * focus session waits for the student. All times are wall-clock milliseconds.
 */
data class Pomodoro(
    val phase: Phase = Phase.IDLE,
    /** When the running phase ends (0 when idle or paused). */
    val endsAt: Long = 0L,
    /** Time left in a paused phase (0 when not paused). */
    val pausedLeft: Long = 0L,
    /** Focus sessions finished in the current cycle (a long break resets it). */
    val cycleCount: Int = 0,
    /** Focus sessions finished today, and which day that is ([dayKey]). */
    val todayCount: Int = 0,
    val todayKey: Int = 0,
    val plan: Plan = Plan.CLASSIC,
) {
    enum class Phase { IDLE, FOCUS, SHORT_BREAK, LONG_BREAK }

    /** Lengths in minutes; a long break comes after [longEvery] focus sessions. */
    enum class Plan(val focus: Int, val shortBreak: Int, val longBreak: Int, val longEvery: Int) {
        CLASSIC(25, 5, 15, 4),
        LONG(50, 10, 20, 3),
        SHORT(15, 3, 10, 4);

        fun minutes(p: Phase): Int = when (p) {
            Phase.FOCUS -> focus
            Phase.SHORT_BREAK -> shortBreak
            Phase.LONG_BREAK -> longBreak
            Phase.IDLE -> 0
        }
    }

    val isRunning: Boolean get() = phase != Phase.IDLE && pausedLeft == 0L
    val isPaused: Boolean get() = phase != Phase.IDLE && pausedLeft > 0L

    fun left(now: Long): Long = when {
        phase == Phase.IDLE -> 0L
        pausedLeft > 0L -> pausedLeft
        else -> max(0L, endsAt - now)
    }

    /** Focus sessions done today (0 if the count is from an earlier day). */
    fun doneToday(now: Long): Int = if (todayKey == dayKey(now)) todayCount else 0

    fun startFocus(now: Long): Pomodoro = copy(phase = Phase.FOCUS, endsAt = now + ms(plan.focus), pausedLeft = 0L)

    fun pause(now: Long): Pomodoro = if (!isRunning) this else copy(pausedLeft = max(1L, endsAt - now), endsAt = 0L)

    fun resume(now: Long): Pomodoro = if (!isPaused) this else copy(endsAt = now + pausedLeft, pausedLeft = 0L)

    fun stop(): Pomodoro = copy(phase = Phase.IDLE, endsAt = 0L, pausedLeft = 0L)

    /** End the current phase now (as if its time had run out). */
    fun skip(now: Long): Pomodoro = when (phase) {
        Phase.IDLE -> this
        else -> finishPhase(now, completed = false)
    }

    /**
     * Move on if the running phase's time is up: a finished focus session starts a break; a
     * finished break leaves the timer idle, ready for the next focus session.
     */
    fun advance(now: Long): Pomodoro = if (isRunning && now >= endsAt) finishPhase(endsAt, completed = true) else this

    private fun finishPhase(at: Long, completed: Boolean): Pomodoro = when (phase) {
        Phase.FOCUS -> {
            val day = dayKey(at)
            val today = (if (todayKey == day) todayCount else 0) + if (completed) 1 else 0
            val cycle = cycleCount + if (completed) 1 else 0
            val long = cycle >= plan.longEvery
            val next = if (long) Phase.LONG_BREAK else Phase.SHORT_BREAK
            copy(
                phase = next, endsAt = at + ms(plan.minutes(next)), pausedLeft = 0L,
                cycleCount = if (long) 0 else cycle, todayCount = today, todayKey = day,
            )
        }
        Phase.SHORT_BREAK, Phase.LONG_BREAK, Phase.IDLE -> stop()
    }

    fun toJson(): String = JSONObject()
        .put("phase", phase.name).put("endsAt", endsAt).put("pausedLeft", pausedLeft)
        .put("cycle", cycleCount).put("today", todayCount).put("todayKey", todayKey).put("plan", plan.name)
        .toString()

    companion object {
        fun ms(minutes: Int) = minutes * 60_000L

        /** A number for the local calendar day of [t] (yyyymmdd). */
        fun dayKey(t: Long): Int {
            val c = Calendar.getInstance()
            c.timeInMillis = t
            return c.get(Calendar.YEAR) * 10_000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH)
        }

        fun fromJson(json: String?): Pomodoro {
            if (json.isNullOrEmpty()) return Pomodoro()
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return Pomodoro()
            return Pomodoro(
                phase = runCatching { Phase.valueOf(o.optString("phase")) }.getOrDefault(Phase.IDLE),
                endsAt = o.optLong("endsAt"),
                pausedLeft = o.optLong("pausedLeft"),
                cycleCount = o.optInt("cycle"),
                todayCount = o.optInt("today"),
                todayKey = o.optInt("todayKey"),
                plan = runCatching { Plan.valueOf(o.optString("plan")) }.getOrDefault(Plan.CLASSIC),
            )
        }

        /** "24:59" / "1:02:03". */
        fun clock(ms: Long): String {
            val total = (ms + 999) / 1000
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) String.format(java.util.Locale.ROOT, "%d:%02d:%02d", h, m, s)
            else String.format(java.util.Locale.ROOT, "%d:%02d", m, s)
        }
    }
}

/**
 * The "review today" queue: notes worth re-reading today (spaced re-reading on the days after
 * they were written) that haven't been opened yet today.
 */
object ReviewQueue {
    /** Days after writing a note when it is worth looking at again. */
    val REVISIT_DAYS = intArrayOf(1, 3, 7, 14, 30, 60)

    data class Note(val id: String, val title: String, val createdAt: Long, val lastOpenedAt: Long)

    data class Revisit(val note: Note, val daysAgo: Int)

    fun revisits(notes: List<Note>, now: Long): List<Revisit> {
        val todayStart = startOfDay(now)
        return notes.mapNotNull { n ->
            val days = daysBetween(n.createdAt, now)
            if (days !in REVISIT_DAYS || n.lastOpenedAt >= todayStart) null else Revisit(n, days)
        }.sortedWith(compareBy<Revisit> { it.daysAgo }.thenBy { it.note.title.lowercase() })
    }

    /** Whole calendar days from [from] to [to] (local time; rounding absorbs daylight-saving hours). */
    fun daysBetween(from: Long, to: Long): Int =
        Math.round((startOfDay(to) - startOfDay(from)) / 86_400_000.0).toInt()

    fun startOfDay(t: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = t
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }
}
