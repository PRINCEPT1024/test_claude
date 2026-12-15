package com.inknotes.app.model

/**
 * Links between ink and recordings: tap writing to hear what was being said, and replay a
 * recording with the writing appearing as it was written.
 */
object AudioSync {

    /** Playback starts this long before a tapped stroke was written (to catch the sentence). */
    const val LEAD_MS = 3_000L

    /**
     * The linked stroke nearest to (x, y), within [radius] page units, as its mark; null if
     * there's no linked ink there (or its recording is gone). The nearest one wins, not the
     * newest, so a tap on one line never jumps to a line written later just below it.
     */
    fun markAt(doc: NoteDocument, x: Float, y: Float, radius: Float): AudioMark? {
        var best: AudioMark? = null
        var bestDist = Float.MAX_VALUE
        for (s in doc.strokes) {
            val mark = s.audio ?: continue
            if (doc.recording(mark.recordingId) == null) continue
            val page = if (s.anchorId != null) {
                val img = doc.image(s.anchorId) ?: continue
                Geometry.anchoredToPage(s, img)
            } else s
            val dist = Geometry.strokeDistance(page, x, y)
            if (dist <= radius && dist < bestDist) {
                best = mark
                bestDist = dist
            }
        }
        return best
    }

    /**
     * The mark for the word at [offset] in text box [t]: the last word typed during a
     * recording that starts at or before it (or the first one, for text before any).
     */
    fun textMarkAt(doc: NoteDocument, t: TextItem, offset: Int): AudioMark? {
        val marks = t.audio.filter { doc.recording(it.recordingId) != null }
        val m = marks.lastOrNull { it.offset <= offset } ?: marks.firstOrNull() ?: return null
        return AudioMark(m.recordingId, m.atMs)
    }

    /** Typing within this long of the previous linked word adds no new mark (it lands in the lead-in). */
    const val TEXT_MARK_GAP_MS = 2_000L

    /**
     * Keep a text box's marks in step with an edit: [removed] characters at [start] were replaced
     * by [added] characters, giving [text]. Marks after the edit move with their words, and marks
     * inside replaced text stay with it (keyboards replace the whole word as you type or correct
     * it). When [now] is the recording clock, the word being typed gets a mark, unless it already
     * has one or the previous mark is only moments old.
     */
    fun afterTextEdit(
        marks: List<TextAudioMark>, text: CharSequence, start: Int, removed: Int, added: Int, now: AudioMark?,
    ): List<TextAudioMark> {
        val delta = added - removed
        val moved = marks.map { m ->
            when {
                m.offset < start -> m
                m.offset < start + removed -> m.copy(offset = start)
                else -> m.copy(offset = m.offset + delta)
            }
        }
        // Each mark sits at the start of a word; one mark per word (the earliest).
        val byWord = LinkedHashMap<Int, TextAudioMark>()
        for (m in moved) {
            val w = wordStartAt(text, m.offset) ?: continue
            val cur = byWord[w]
            if (cur == null || m.atMs < cur.atMs) byWord[w] = m.copy(offset = w)
        }
        if (now != null && added > 0) {
            val end = (start + added).coerceAtMost(text.length)
            var ws = start
            while (ws < end && text[ws].isWhitespace()) ws++
            if (ws < end) {
                val w = wordStartAt(text, ws)
                val prev = byWord.values.filter { it.offset < (w ?: 0) && it.recordingId == now.recordingId }
                    .maxByOrNull { it.offset }
                val recent = prev != null && now.atMs - prev.atMs in 0 until TEXT_MARK_GAP_MS
                if (w != null && w !in byWord && !recent) byWord[w] = TextAudioMark(w, now.recordingId, now.atMs)
            }
        }
        return byWord.values.sortedBy { it.offset }
    }

    /** Start of the word at [offset], or of the next word when [offset] is on a space; null if none. */
    private fun wordStartAt(text: CharSequence, offset: Int): Int? {
        var i = offset.coerceIn(0, text.length)
        while (i < text.length && text[i].isWhitespace()) i++
        if (i >= text.length) {
            // Past the end: the last word, if the mark was on it.
            i = offset.coerceAtMost(text.length)
            if (i == 0 || text[i - 1].isWhitespace()) return null
        }
        while (i > 0 && !text[i - 1].isWhitespace()) i--
        return i
    }

    /** Marks for text converted from handwriting: each line starts where its ink was written. */
    fun marksForLines(text: String, lineMarks: List<AudioMark?>): List<TextAudioMark> {
        val lines = text.split('\n')
        val out = ArrayList<TextAudioMark>()
        var offset = 0
        if (lines.size == lineMarks.size) {
            for ((i, line) in lines.withIndex()) {
                lineMarks[i]?.let { out += TextAudioMark(offset, it.recordingId, it.atMs) }
                offset += line.length + 1
            }
        } else {
            lineMarks.filterNotNull().minByOrNull { it.atMs }?.let { out += TextAudioMark(0, it.recordingId, it.atMs) }
        }
        return out.filter { it.offset < text.length }
    }

    /** Where to start playing for a tapped [mark]. */
    fun seekFor(mark: AudioMark): Long = (mark.atMs - LEAD_MS).coerceAtLeast(0L)

    /** Strokes of [recordingId] written after [timeMs] (shown faded while replaying). */
    fun writtenAfter(doc: NoteDocument, recordingId: String, timeMs: Long): Set<String> {
        val out = HashSet<String>()
        for (s in doc.strokes) {
            val m = s.audio ?: continue
            if (m.recordingId == recordingId && m.atMs > timeMs) out += s.id
        }
        return out
    }

    /** Times (ms, sorted, de-duplicated to [gapMs]) when writing happened, for timeline ticks. */
    fun writingTimes(doc: NoteDocument, recordingId: String, gapMs: Long = 1_000L): List<Long> {
        val times = doc.strokes.mapNotNull { s -> s.audio?.takeIf { it.recordingId == recordingId }?.atMs }.sorted()
        val out = ArrayList<Long>()
        for (t in times) if (out.isEmpty() || t - out.last() >= gapMs) out += t
        return out
    }

    /** Recordings that no stroke links to and that are shorter than [minMs] (accidental taps). */
    fun isTrivial(r: Recording, minMs: Long = 1_000L): Boolean = r.durationMs in 0 until minMs

    /** "0:07", "12:34", "1:02:03". */
    fun formatTime(ms: Long): String {
        val total = (ms.coerceAtLeast(0L) / 1000L)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
