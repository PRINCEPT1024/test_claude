package com.inknotes.app.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * A question-and-answer card made from a note, scheduled with spaced repetition. [due] is when it
 * should next be shown; [intervalDays] is the gap that was set by the last review (0 while it is
 * still being learned, in which case it comes back within minutes).
 */
data class Flashcard(
    val id: String,
    val noteId: String,
    val front: String,
    val back: String,
    val createdAt: Long,
    val due: Long = createdAt,
    val intervalDays: Double = 0.0,
    val ease: Double = Srs.START_EASE,
    val reps: Int = 0,
    val lapses: Int = 0,
    val lastReviewed: Long = 0L,
) {
    val isNew: Boolean get() = lastReviewed == 0L
}

/** How well a card was remembered. */
enum class Grade { AGAIN, HARD, GOOD, EASY }

/**
 * SM-2 style scheduling (the method behind most flashcard apps): every successful review
 * multiplies the gap by the card's ease, which drifts down when a card is hard and up when easy.
 */
object Srs {
    const val START_EASE = 2.5
    const val MIN_EASE = 1.3
    const val MAX_EASE = 3.5
    private const val DAY_MS = 86_400_000L
    /** A forgotten card comes back after this long (same sitting). */
    const val RELEARN_MS = 10 * 60_000L

    fun review(card: Flashcard, grade: Grade, now: Long): Flashcard {
        val prev = card.intervalDays
        return when (grade) {
            Grade.AGAIN -> card.copy(
                intervalDays = 0.0,
                ease = (card.ease - 0.2).coerceAtLeast(MIN_EASE),
                reps = 0,
                lapses = card.lapses + if (card.isNew) 0 else 1,
                due = now + RELEARN_MS,
                lastReviewed = now,
            )
            Grade.HARD -> {
                val days = max(1.0, prev * 1.2)
                card.copy(
                    intervalDays = days,
                    ease = (card.ease - 0.15).coerceAtLeast(MIN_EASE),
                    reps = card.reps + 1,
                    due = now + (days * DAY_MS).roundToLong(),
                    lastReviewed = now,
                )
            }
            Grade.GOOD -> {
                val days = when (card.reps) {
                    0 -> 1.0
                    1 -> 3.0
                    else -> max(prev + 1.0, prev * card.ease)
                }
                card.copy(intervalDays = days, reps = card.reps + 1, due = now + (days * DAY_MS).roundToLong(), lastReviewed = now)
            }
            Grade.EASY -> {
                val days = when (card.reps) {
                    0 -> 4.0
                    else -> max(prev + 2.0, prev * card.ease * 1.3)
                }
                card.copy(
                    intervalDays = days,
                    ease = (card.ease + 0.15).coerceAtMost(MAX_EASE),
                    reps = card.reps + 1,
                    due = now + (days * DAY_MS).roundToLong(),
                    lastReviewed = now,
                )
            }
        }
    }

    /** How long until the card comes back after [grade], for the answer buttons ("10m", "3d"). */
    fun label(card: Flashcard, grade: Grade, now: Long): String = gap(review(card, grade, now).due - now)

    fun gap(ms: Long): String {
        val minutes = ms / 60_000L
        val days = ms.toDouble() / DAY_MS
        return when {
            minutes < 60 -> "${max(1L, minutes)}m"
            days < 1.0 -> "${(minutes / 60)}h"
            days < 30.0 -> "${days.roundToLong()}d"
            days < 365.0 -> "${(days / 30.0).roundToLong()}mo"
            else -> String.format(java.util.Locale.ROOT, "%.1fy", days / 365.0)
        }
    }

    /** Cards to study now: everything due by the end of today, overdue and learning cards first. */
    fun dueToday(cards: Collection<Flashcard>, now: Long): List<Flashcard> {
        val end = endOfDay(now)
        return cards.filter { it.due <= end }.sortedWith(compareBy<Flashcard> { it.due > now }.thenBy { it.due })
    }

    fun endOfDay(now: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = now
        c.set(Calendar.HOUR_OF_DAY, 23)
        c.set(Calendar.MINUTE, 59)
        c.set(Calendar.SECOND, 59)
        c.set(Calendar.MILLISECOND, 999)
        return c.timeInMillis
    }
}

/** Every flashcard in the app, kept in one file. */
class CardDeck(cards: Collection<Flashcard> = emptyList()) {
    private val byId = LinkedHashMap<String, Flashcard>().apply { cards.forEach { put(it.id, it) } }

    val all: List<Flashcard> get() = byId.values.toList()
    val size: Int get() = byId.size

    fun forNote(noteId: String): List<Flashcard> = byId.values.filter { it.noteId == noteId }

    fun put(card: Flashcard) { byId[card.id] = card }

    fun remove(id: String) { byId.remove(id) }

    fun removeNote(noteId: String): Boolean = byId.values.removeAll { it.noteId == noteId }

    /** Only cards whose notes still exist. */
    fun prune(existing: Set<String>): Boolean = byId.values.removeAll { it.noteId !in existing }

    /**
     * Add new cards for [noteId], skipping any whose question is already in the deck (so making
     * cards twice from the same note does not double them). Returns how many were added.
     */
    fun addNew(noteId: String, pairs: List<Pair<String, String>>, now: Long): Int {
        val seen = forNote(noteId).map { normalize(it.front) }.toMutableSet()
        var added = 0
        for ((front, back) in pairs) {
            val key = normalize(front)
            if (key.isEmpty() || back.isBlank() || !seen.add(key)) continue
            put(Flashcard(newId(), noteId, front.trim(), back.trim(), createdAt = now + added))
            added++
        }
        return added
    }

    fun toJson(): String {
        val arr = JSONArray()
        for (c in byId.values) {
            arr.put(
                JSONObject()
                    .put("id", c.id).put("note", c.noteId)
                    .put("front", c.front).put("back", c.back)
                    .put("created", c.createdAt).put("due", c.due)
                    .put("interval", c.intervalDays).put("ease", c.ease)
                    .put("reps", c.reps).put("lapses", c.lapses).put("last", c.lastReviewed),
            )
        }
        return JSONObject().put("version", 1).put("cards", arr).toString()
    }

    /** Merge cards from another deck (a restored backup): the more recently reviewed copy wins. */
    fun mergeFrom(other: CardDeck) {
        for (c in other.all) {
            val mine = byId[c.id]
            if (mine == null || c.lastReviewed > mine.lastReviewed) put(c)
        }
    }

    companion object {
        private fun normalize(s: String) = NoteSearch.fold(s).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        fun fromJson(json: String): CardDeck {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return CardDeck()
            val arr = root.optJSONArray("cards") ?: return CardDeck()
            val out = ArrayList<Flashcard>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val note = o.optString("note")
                val front = o.optString("front")
                if (id.isEmpty() || note.isEmpty() || front.isEmpty()) continue
                val created = o.optLong("created")
                out += Flashcard(
                    id = id, noteId = note, front = front, back = o.optString("back"),
                    createdAt = created, due = o.optLong("due", created),
                    intervalDays = o.optDouble("interval", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                    ease = o.optDouble("ease", Srs.START_EASE).takeIf { !it.isNaN() }?.coerceIn(Srs.MIN_EASE, Srs.MAX_EASE) ?: Srs.START_EASE,
                    reps = o.optInt("reps"), lapses = o.optInt("lapses"), lastReviewed = o.optLong("last"),
                )
            }
            return CardDeck(out)
        }
    }
}
