package com.inknotes.app.model

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * What the study tools ask Claude for, and how the answers are read back. Each request asks for
 * JSON in a fixed shape (a JSON Schema the API enforces), so the app never has to scrape prose.
 */
object StudyAi {

    // ---------------------------------------------------------------- schemas

    private fun obj(vararg props: Pair<String, Map<String, Any>>): Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to linkedMapOf(*props),
        "required" to props.map { it.first },
        "additionalProperties" to false,
    )

    private fun arr(items: Map<String, Any>): Map<String, Any> = mapOf("type" to "array", "items" to items)
    private val str: Map<String, Any> = mapOf("type" to "string")
    private val int: Map<String, Any> = mapOf("type" to "integer")

    val cardsSchema: Map<String, Any> = obj("cards" to arr(obj("front" to str, "back" to str)))

    val quizSchema: Map<String, Any> = obj(
        "questions" to arr(obj("question" to str, "options" to arr(str), "answer" to int, "explanation" to str)),
    )

    val cornellSchema: Map<String, Any> = obj(
        "pages" to arr(obj("page" to int, "cues" to arr(obj("block" to int, "cue" to str)), "summary" to str)),
    )

    val askSchema: Map<String, Any> = obj("answer" to str, "sources" to arr(str))

    val lectureSchema: Map<String, Any> = obj("summary" to str, "keyPoints" to arr(str))

    // ---------------------------------------------------------------- prompts

    const val SYSTEM = "You are the study assistant inside a handwriting notes app. Students write by hand, " +
        "type, paste pictures and record lectures. You get their notes as page images (handwriting, " +
        "diagrams, maths), as text the app has already read, and sometimes as a PDF or a lecture " +
        "transcript. Read the handwriting carefully; when a word is unclear, use the context. Work only " +
        "from what the notes contain: if something is missing, do not invent it. Write in the same " +
        "language as the notes. Keep wording short and plain, the way a good student would write it."

    fun cardsPrompt(title: String, count: Int): String =
        "Make flashcards from the note \"$title\" above.\n" +
            "- About $count cards (fewer if the note is short; never pad).\n" +
            "- One fact, definition, formula, step or idea per card.\n" +
            "- front: a question or prompt that makes the student recall the answer (not yes/no).\n" +
            "- back: the answer in a few words or one short sentence.\n" +
            "- Cover the most important points first. Write maths in plain text (e.g. x^2 + 3x = 0)."

    fun quizPrompt(title: String, count: Int): String =
        "Write a multiple-choice quiz about the note \"$title\" above.\n" +
            "- $count questions that test understanding, not just recall of wording.\n" +
            "- options: exactly 4 short answers, one correct; the wrong ones should be believable.\n" +
            "- answer: the index (0-3) of the correct option. Vary where the correct option is.\n" +
            "- explanation: one sentence saying why the answer is right, based on the note."

    fun cornellPrompt(pages: List<CornellPage>): String = buildString {
        append("These are Cornell notes. Each page image has the main notes on the right; the cue column ")
        append("on the left and the summary box at the bottom still need filling in.\n")
        append("For every page listed below, write:\n")
        append("- cues: short questions or keywords (2-8 words) for the main ideas, each placed beside the ")
        append("block of notes it is about (use that block's number). One cue per idea; skip blocks that ")
        append("are only examples or detail.\n")
        append("- summary: 2-4 sentences in the student's voice summing up the page.\n")
        append("Blocks are numbered from the top of the page; 'at' is how far down the page they start ")
        append("(0% = top), and 'text' is what the app read there (may be empty or rough; trust the image).\n\n")
        for (p in pages) {
            append("Page ").append(p.page).append(" (image ").append(p.imageNumber).append("):\n")
            for (b in p.blocks) {
                append("  block ").append(b.number).append(", at ").append(b.atPercent).append("%")
                if (b.text.isNotBlank()) append(", text: ").append(b.text.replace('\n', ' ').take(400))
                append('\n')
            }
        }
    }

    fun askPrompt(question: String): String =
        "Answer the question using only the notes above. Each note is in a <note id=... title=...> tag.\n" +
            "- answer: a clear, direct answer in a few sentences or a short list. If the notes do not " +
            "contain the answer, say so plainly and say what they do cover that is closest.\n" +
            "- sources: the ids of the notes you used, most useful first (empty if none).\n\n" +
            "Question: $question"

    fun lecturePrompt(title: String, hasTranscript: Boolean): String =
        "Summarise the lecture recorded in the note \"$title\"" +
            (if (hasTranscript) ", using the transcript and the written notes above" else ", using the notes above") +
            ".\n- summary: one paragraph (3-6 sentences) on what the lecture covered and its main argument.\n" +
            "- keyPoints: 4-10 bullet points a student should remember (facts, definitions, steps, " +
            "deadlines or tasks mentioned). Transcripts come from speech recognition and may have wrong " +
            "words; fix obvious mistakes using the notes."

    // ---------------------------------------------------------------- parsing

    fun parseCards(json: String): List<Pair<String, String>> {
        val arr = JSONObject(json).optJSONArray("cards") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val f = o.optString("front").trim()
            val b = o.optString("back").trim()
            if (f.isEmpty() || b.isEmpty()) null else f to b
        }
    }

    data class Question(val question: String, val options: List<String>, val answer: Int, val explanation: String)

    fun parseQuiz(json: String): List<Question> {
        val arr = JSONObject(json).optJSONArray("questions") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val q = o.optString("question").trim()
            val opts = strings(o.optJSONArray("options")).filter { it.isNotBlank() }
            val a = o.optInt("answer", -1)
            if (q.isEmpty() || opts.size < 2 || a !in opts.indices) null
            else Question(q, opts, a, o.optString("explanation").trim())
        }
    }

    data class CornellFill(val page: Int, val cues: List<Pair<Int, String>>, val summary: String)

    fun parseCornell(json: String): List<CornellFill> {
        val arr = JSONObject(json).optJSONArray("pages") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val cues = o.optJSONArray("cues")?.let { c ->
                (0 until c.length()).mapNotNull { j ->
                    val q = c.optJSONObject(j) ?: return@mapNotNull null
                    val text = q.optString("cue").trim()
                    if (text.isEmpty()) null else q.optInt("block", 1) to text
                }
            } ?: emptyList()
            CornellFill(o.optInt("page", i + 1), cues, o.optString("summary").trim())
        }
    }

    data class Answer(val text: String, val sources: List<String>)

    fun parseAnswer(json: String): Answer {
        val o = JSONObject(json)
        return Answer(o.optString("answer").trim(), strings(o.optJSONArray("sources")).distinct())
    }

    data class Lecture(val summary: String, val keyPoints: List<String>) {
        fun asText(heading: String): String = buildString {
            append(heading).append('\n').append(summary.trim())
            if (keyPoints.isNotEmpty()) {
                append("\n")
                for (p in keyPoints) append("\n• ").append(p.trim().removePrefix("•").removePrefix("-").trim())
            }
        }
    }

    fun parseLecture(json: String): Lecture {
        val o = JSONObject(json)
        return Lecture(o.optString("summary").trim(), strings(o.optJSONArray("keyPoints")).filter { it.isNotBlank() })
    }

    private fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).map { a.optString(it).trim() }

    // ---------------------------------------------------------------- note text

    /** The words of a note the app already knows: typed text top to bottom, read handwriting, transcripts. */
    fun noteText(doc: NoteDocument, maxChars: Int = 60_000): String = buildString {
        val texts = doc.texts.filter { it.text.isNotBlank() }.sortedWith(compareBy<TextItem> { it.y }.thenBy { it.x })
        for (t in texts) append(t.text.trim()).append("\n\n")
        if (doc.inkText.isNotBlank()) append("Handwriting (read by the app, may contain mistakes):\n").append(doc.inkText.trim()).append("\n\n")
        for (r in doc.recordings) {
            if (r.transcript.isEmpty()) continue
            append("Lecture transcript (speech recognition):\n")
            append(Transcript.plain(r.transcript)).append("\n\n")
        }
    }.trim().let { if (it.length > maxChars) it.take(maxChars) + "…" else it }

    /** How many flashcards / questions suit a note of this size. */
    fun suggestedCount(textChars: Int, pages: Int): Int =
        (6 + textChars / 400 + pages * 3).coerceIn(6, 30)
}

/** One Cornell page sent to Claude: which image it is and the blocks of notes on it. */
data class CornellPage(val page: Int, val imageNumber: Int, val blocks: List<CornellBlock>)

/** A block of notes beside which a cue may go: its number (from 1), where it starts, its text. */
data class CornellBlock(val number: Int, val top: Float, val bottom: Float, val atPercent: Int, val text: String)

/**
 * Where the parts of the Cornell template are on a sheet (the same numbers the renderer draws
 * with): the header band, the cue column on the left, notes on the right and the summary box.
 */
data class CornellSheet(val index: Int, val left: Float, val top: Float, val width: Float, val height: Float) {
    private val m get() = PageLayout.PAGE_MARGIN
    val bodyTop: Float get() = top + m + SPACING * 2f
    val summaryTop: Float get() = top + height - m - height * 0.2f
    val bottom: Float get() = top + height - m
    val cueLeft: Float get() = left + m
    val cueRight: Float get() = left + width * 0.3f
    val notesLeft: Float get() = cueRight
    val notesRight: Float get() = left + width - m

    fun inNotes(cx: Float, cy: Float) = cx > notesLeft && cx < left + width && cy > bodyTop && cy < summaryTop
    fun inCues(cx: Float, cy: Float) = cx >= left && cx <= cueRight && cy > bodyTop && cy < summaryTop
    fun inSummary(cx: Float, cy: Float) = cx >= left && cx <= left + width && cy >= summaryTop && cy <= top + height

    companion object {
        const val SPACING = 32f

        /** Sheets of a note: its pages, or A4 blocks down an infinite canvas (as the template repeats). */
        fun of(layout: PageLayout, contentBottom: Float): List<CornellSheet> {
            if (layout.isPaged) {
                val count = max(1, layout.pageIndexAt(max(0f, contentBottom)) + 1)
                return (0 until count).map { CornellSheet(it, 0f, layout.pageTop(it), layout.width, layout.height) }
            }
            val w = PageLayout.A4_PORTRAIT.width
            val h = PageLayout.A4_PORTRAIT.height
            val count = max(1, (max(0f, contentBottom) / h).toInt() + 1)
            return (0 until count).map { CornellSheet(it, 0f, it * h, w, h) }
        }
    }
}

/** A box on the page with some text (a text box or a line of handwriting). */
data class TextRegion(val left: Float, val top: Float, val right: Float, val bottom: Float, val text: String) {
    val cx: Float get() = (left + right) / 2f
    val cy: Float get() = (top + bottom) / 2f
}

object CornellFill {

    /**
     * Group what is in the notes column of [sheet] into blocks for cues: regions closer than about
     * a line apart join the same block (a paragraph, a list, a few lines of handwriting).
     */
    fun blocks(sheet: CornellSheet, regions: List<TextRegion>): List<CornellBlock> {
        val inNotes = regions.filter { sheet.inNotes(it.cx, it.cy) }.sortedBy { it.top }
        val groups = ArrayList<MutableList<TextRegion>>()
        var bottom = Float.NEGATIVE_INFINITY
        for (r in inNotes) {
            if (groups.isEmpty() || r.top > bottom + CornellSheet.SPACING * 0.9f) groups += mutableListOf(r) else groups.last() += r
            bottom = max(bottom, r.bottom)
        }
        // Long stretches are split so each cue can sit beside its own idea.
        val split = ArrayList<List<TextRegion>>()
        for (g in groups) {
            var cur = ArrayList<TextRegion>()
            for (r in g) {
                if (cur.isNotEmpty() && r.top - cur.first().top > CornellSheet.SPACING * 6f) { split += cur; cur = ArrayList() }
                cur += r
            }
            if (cur.isNotEmpty()) split += cur
        }
        return split.mapIndexed { i, g ->
            val top = g.minOf { it.top }
            val text = g.sortedWith(compareBy<TextRegion> { it.top }.thenBy { it.left }).joinToString(" ") { it.text.trim() }.trim()
            CornellBlock(i + 1, top, g.maxOf { it.bottom }, (((top - sheet.top) / sheet.height) * 100f).toInt().coerceIn(0, 100), text)
        }
    }

    /** Is anything already written in the cue column / summary box? */
    fun cuesUsed(sheet: CornellSheet, regions: List<TextRegion>) = regions.any { sheet.inCues(it.cx, it.cy) }
    fun summaryUsed(sheet: CornellSheet, regions: List<TextRegion>) = regions.any { sheet.inSummary(it.cx, it.cy) }

    /**
     * Where each cue goes: level with its block, pushed down so cues never overlap, and kept above
     * the summary box. [heightOf] measures a cue's text box. Returns (top, text) pairs.
     */
    fun placeCues(sheet: CornellSheet, blocks: List<CornellBlock>, cues: List<Pair<Int, String>>, heightOf: (String) -> Float): List<Pair<Float, String>> {
        val byNumber = blocks.associateBy { it.number }
        val ordered = cues.mapNotNull { (n, text) -> byNumber[n]?.let { it.top to text } }.sortedBy { it.first }
        val out = ArrayList<Pair<Float, String>>()
        var next = sheet.bodyTop + 6f
        for ((top, text) in ordered) {
            val h = heightOf(text)
            val y = max(top, next)
            out += y to text
            next = y + h + 8f
        }
        // If the column overflowed, slide the cues up as far as the header allows.
        val overflow = next - 8f - (sheet.summaryTop - 6f)
        if (overflow > 0f && out.isNotEmpty()) {
            val room = out.first().first - (sheet.bodyTop + 6f)
            val shift = min(overflow, room)
            var floor = sheet.bodyTop + 6f
            return out.map { (y, t) ->
                val ny = max(floor, y - shift)
                floor = ny + heightOf(t) + 8f
                ny to t
            }
        }
        return out
    }
}

/** Speech-to-text of a recording: what was said and roughly when. */
data class TranscriptPart(val atMs: Long, val text: String)

object Transcript {
    fun plain(parts: List<TranscriptPart>): String = parts.joinToString(" ") { it.text.trim() }.replace(Regex("\\s+"), " ").trim()

    /** Paragraphs with a time stamp about every [everyMs] (for reading and for Claude). */
    fun timed(parts: List<TranscriptPart>, everyMs: Long = 60_000L): String = buildString {
        var nextStamp = 0L
        for (p in parts) {
            if (p.text.isBlank()) continue
            if (p.atMs >= nextStamp) {
                if (isNotEmpty()) append("\n\n")
                append('[').append(AudioSync.formatTime(p.atMs)).append("] ")
                nextStamp = p.atMs + everyMs
            } else append(' ')
            append(p.text.trim())
        }
    }

    fun toJson(parts: List<TranscriptPart>): JSONArray {
        val a = JSONArray()
        for (p in parts) a.put(JSONObject().put("at", p.atMs).put("t", p.text))
        return a
    }

    fun fromJson(a: JSONArray?): List<TranscriptPart> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val t = o.optString("t")
            if (t.isBlank()) null else TranscriptPart(o.optLong("at"), t)
        }
}

/**
 * Picks which notes to send with an "Ask my notes" question: notes sharing the question's words
 * (rarer words count more, titles count double), best first, until the text budget is used.
 */
object AskRank {
    data class Note(val id: String, val title: String, val text: String, val updatedAt: Long)

    private val STOP = setOf(
        "the", "a", "an", "and", "or", "of", "to", "in", "on", "for", "is", "are", "was", "were", "be", "what",
        "which", "who", "whom", "how", "why", "when", "where", "does", "do", "did", "my", "me", "i", "it", "its",
        "this", "that", "these", "those", "with", "about", "from", "by", "as", "at", "can", "could", "should",
        "would", "will", "notes", "note", "tell", "explain", "please", "give", "list", "there", "their", "they",
    )

    fun words(s: String): List<String> =
        NoteSearch.fold(s).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 && it !in STOP }

    fun pick(question: String, notes: List<Note>, budgetChars: Int, maxNotes: Int = 25): List<Note> {
        val usable = notes.filter { it.text.isNotBlank() || it.title.isNotBlank() }
        if (usable.isEmpty()) return emptyList()
        val terms = words(question).distinct()
        val docs = usable.map { n -> n to (words(n.title) to words(n.text)) }
        val df = HashMap<String, Int>()
        for ((_, w) in docs) for (t in (w.first + w.second).toSet()) df[t] = (df[t] ?: 0) + 1
        val n = usable.size.toDouble()
        fun idf(t: String) = ln(1.0 + n / (1.0 + (df[t] ?: 0)))
        val scored = docs.map { (note, w) ->
            var score = 0.0
            for (t in terms) {
                val inTitle = w.first.count { it == t || (t.length > 3 && it.startsWith(t)) }
                val inText = w.second.count { it == t || (t.length > 3 && it.startsWith(t)) }
                if (inTitle + inText > 0) score += idf(t) * (1.0 + ln(1.0 + inText) + 2.0 * min(1, inTitle))
            }
            note to score
        }
        val matched = scored.filter { it.second > 0.0 }.sortedByDescending { it.second }.map { it.first }
        // Nothing matched (or a vague question): fall back to the most recent notes.
        val ordered = matched.ifEmpty { usable.sortedByDescending { it.updatedAt } }
        val out = ArrayList<Note>()
        var used = 0
        for (note in ordered) {
            if (out.size >= maxNotes) break
            val size = note.text.length + note.title.length + 60
            if (used + size > budgetChars && out.isNotEmpty()) continue
            out += if (size > budgetChars) note.copy(text = note.text.take(budgetChars - note.title.length - 60)) else note
            used += min(size, budgetChars)
        }
        return out
    }

    /** The notes as tagged text for the prompt. */
    fun context(notes: List<Note>, untitled: String): String = buildString {
        for (n in notes) {
            append("<note id=\"").append(n.id).append("\" title=\"").append(n.title.ifBlank { untitled }.replace("\"", "'")).append("\">\n")
            append(n.text.trim()).append("\n</note>\n\n")
        }
    }.trim()
}
