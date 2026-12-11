package com.inknotes.app.model

/**
 * Links between ink and recordings: tap writing to hear what was being said, and replay a
 * recording with the writing appearing as it was written.
 */
object AudioSync {

    /** Playback starts this long before a tapped stroke was written (to catch the sentence). */
    const val LEAD_MS = 3_000L

    /**
     * The newest linked stroke under (x, y) within [radius] page units, as its mark; null if
     * there's no linked ink there (or its recording is gone).
     */
    fun markAt(doc: NoteDocument, x: Float, y: Float, radius: Float): AudioMark? {
        for (i in doc.strokes.indices.reversed()) {
            val s = doc.strokes[i]
            val mark = s.audio ?: continue
            if (doc.recording(mark.recordingId) == null) continue
            val page = if (s.anchorId != null) {
                val img = doc.image(s.anchorId) ?: continue
                Geometry.anchoredToPage(s, img)
            } else s
            if (Geometry.strokeHit(page, x, y, radius)) return mark
        }
        return null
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
