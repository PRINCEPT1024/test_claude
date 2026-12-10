package com.inknotes.app.text

import android.os.SystemClock
import android.text.Editable
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import android.widget.EditText
import com.inknotes.app.model.AutoText

/**
 * Auto-correction for a hardware keyboard. On-screen keyboards correct words themselves, but
 * with a physical keyboard most of them step aside, so this does it instead:
 *  - when a word is finished (space, punctuation, Enter), the system spell checker is asked
 *    about it, and a typo with a confident suggestion is replaced;
 *  - the first letter of a sentence and a lone "i" are capitalised;
 *  - Backspace straight after a change puts back what was typed (and that word is left alone
 *    from then on).
 *
 * Misspelled words are underlined by the system spell checker as usual.
 */
class AutoCorrector(private val view: EditText) : SpellCheckerSession.SpellCheckerSessionListener {

    var enabled = true
        set(value) {
            field = value
            if (!value) release()
        }

    private var hardwareKeyAt = 0L
    private var busy = false
    private var session: SpellCheckerSession? = null
    private var sessionTried = false

    private class Request(val start: Int, val word: String, val boundaryEnd: Int)
    private val pending = ArrayDeque<Request>()

    /** The last change made, so Backspace can undo it. */
    private class Correction(val start: Int, val now: String, val was: String, val cursor: Int)
    private var last: Correction? = null

    /** Words put back by the user: never corrected again in this text box. */
    private val keep = HashSet<String>()

    /** A new text was loaded into the box. */
    fun reset() {
        last = null
        keep.clear()
        pending.clear()
    }

    /** Called before the view handles a key. True when the key was used (Backspace undo). */
    fun onKeyDown(event: KeyEvent): Boolean {
        val device = event.device
        val hardware = event.deviceId != KeyCharacterMap.VIRTUAL_KEYBOARD && device != null && !device.isVirtual
        if (!hardware) return false
        hardwareKeyAt = SystemClock.uptimeMillis()
        if (event.keyCode != KeyEvent.KEYCODE_DEL || event.isCtrlPressed || event.isAltPressed) return false
        val c = last ?: return false
        last = null
        val t = view.text ?: return false
        if (c.cursor < 0 || view.selectionStart != c.cursor || view.selectionEnd != c.cursor) return false
        val end = c.start + c.now.length
        if (end > t.length || t.substring(c.start, end) != c.now) return false
        edit { t.replace(c.start, end, c.was) }
        keep += c.was.lowercase()
        return true
    }

    /** Called after text [start, end) was typed. */
    fun afterInsert(t: Editable, start: Int, end: Int) {
        if (busy) return
        last = null
        if (!enabled || end - start != 1 || start < 0 || end > t.length) return
        // Only for keys from a physical keyboard, just pressed.
        if (SystemClock.uptimeMillis() - hardwareKeyAt > HARDWARE_WINDOW_MS) return
        val c = t[start]
        if (c.isLetter()) {
            if (c.isLowerCase() && AutoText.isSentenceStart(t, start)) {
                val up = c.uppercase()
                if (up.length == 1) change(t, start, c.toString(), up, start + 1)
            }
            return
        }
        if (!AutoText.isBoundary(c)) return
        val ws = AutoText.wordStart(t, start)
        if (ws < 0) return
        val word = t.substring(ws, start)
        if (word == "i") {
            change(t, ws, word, "I", end)
            return
        }
        if (word.length < 2 || word.lowercase() in keep) return
        val s = session() ?: return
        pending.addLast(Request(ws, word, end))
        runCatching { s.getSentenceSuggestions(arrayOf(TextInfo(word)), MAX_SUGGESTIONS) }
            .onFailure { pending.removeLastOrNull() }
    }

    override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) = Unit

    override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
        val req = pending.removeFirstOrNull() ?: return
        if (!enabled || results == null) return
        var best: SuggestionsInfo? = null
        for (r in results) {
            if (r == null) continue
            for (i in 0 until r.suggestionsCount) {
                val info = r.getSuggestionsInfoAt(i) ?: continue
                val a = info.suggestionsAttributes
                val confident = a and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO != 0 &&
                    a and SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS != 0 &&
                    a and SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY == 0
                if (confident && info.suggestionsCount > 0) { best = info; break }
            }
            if (best != null) break
        }
        val suggestion = best?.getSuggestionAt(0)?.takeIf { it.isNotBlank() && !it.contains(' ') } ?: return
        if (suggestion.equals(req.word, ignoreCase = true)) return
        val t = view.text ?: return
        // Only if the word is still there, unchanged, followed by what ended it.
        val wordEnd = req.start + req.word.length
        if (wordEnd >= t.length || wordEnd != req.boundaryEnd - 1) return
        if (t.substring(req.start, wordEnd) != req.word) return
        val fixed = AutoText.matchCase(req.word, suggestion)
        val cursorAtWord = view.selectionStart == req.boundaryEnd && view.selectionEnd == req.boundaryEnd
        change(t, req.start, req.word, fixed, if (cursorAtWord) req.boundaryEnd + fixed.length - req.word.length else -1)
    }

    private fun change(t: Editable, start: Int, was: String, now: String, cursorAfter: Int) {
        edit { t.replace(start, start + was.length, now) }
        last = Correction(start, now, was, cursorAfter)
    }

    private inline fun edit(block: () -> Unit) {
        busy = true
        try { block() } finally { busy = false }
    }

    private fun session(): SpellCheckerSession? {
        if (!sessionTried) {
            sessionTried = true
            val tsm = view.context.getSystemService(TextServicesManager::class.java)
            // Null locale + true: use the language chosen in the system spell-checker settings.
            session = runCatching { tsm?.newSpellCheckerSession(null, null, this, true) }.getOrNull()
        }
        return session
    }

    fun release() {
        runCatching { session?.close() }
        session = null
        sessionTried = false
        pending.clear()
        last = null
    }

    companion object {
        private const val HARDWARE_WINDOW_MS = 300L
        private const val MAX_SUGGESTIONS = 3
    }
}
