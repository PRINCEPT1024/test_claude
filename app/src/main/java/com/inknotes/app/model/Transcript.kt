package com.inknotes.app.model

import org.json.JSONArray
import org.json.JSONObject

/** Speech-to-text of a recording: what was said and roughly when. */
data class TranscriptPart(val atMs: Long, val text: String)

object Transcript {
    fun plain(parts: List<TranscriptPart>): String = parts.joinToString(" ") { it.text.trim() }.replace(Regex("\\s+"), " ").trim()

    /** Paragraphs with a time stamp about every [everyMs] (for reading). */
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
