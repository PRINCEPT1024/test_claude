package com.inknotes.app.text

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.text.Editable
import android.text.Spanned
import android.text.style.SuggestionSpan
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import android.widget.EditText
import com.inknotes.app.model.AutoText
import kotlin.math.max
import kotlin.math.min

/**
 * Spell check and auto-correction for text typed on a hardware keyboard. On-screen keyboards
 * do this themselves, but once a physical keyboard is attached most of them stop, and they
 * also take the key presses and insert whole words, so this works from text changes, not keys:
 *
 *  - each finished word (space, punctuation or Enter after it) is checked;
 *  - a lone "i", very common typos ("teh") and a missing capital at the start of a sentence
 *    are fixed straight away, without needing any spell checker;
 *  - other words go to Android's spell checker: a small slip is corrected, anything else
 *    that looks wrong gets the red underline (tap it for suggestions);
 *  - Backspace straight after a correction puts back what was typed, and that word is left
 *    alone from then on.
 *
 * Names (capitalised mid-sentence) and acronyms are only underlined, never changed.
 */
class AutoCorrector(private val view: EditText) : SpellCheckerSession.SpellCheckerSessionListener {

    var enabled = true
        set(value) {
            field = value
            if (!value) {
                release()
                view.text?.let { clearMarks(it) }
            }
        }

    /** Called once when Android's spell checker is switched off or missing. */
    var onCheckerMissing: (() -> Unit)? = null

    private var hardwareKeyAt = 0L
    private var busy = false
    private var session: SpellCheckerSession? = null
    private var sessionTried = false
    private var missingReported = false

    private class Request(val start: Int, val word: String, val original: String, val sentenceStart: Boolean)
    private val pending = ArrayDeque<Request>()

    /** The last change made, so Backspace can undo it. */
    private class Correction(val start: Int, val now: String, val was: String)
    private var last: Correction? = null

    /** Words put back by the user: never corrected again in this text box. */
    private val keep = HashSet<String>()

    /** Underlines this class added (removed again when their word is edited). */
    private val marks = HashSet<SuggestionSpan>()

    /** New text loaded into the box. */
    fun reset() {
        last = null
        keep.clear()
        pending.clear()
        marks.clear()
    }

    /** A key reached the text box (with some keyboards hardware keys do; with others they don't). */
    fun noteKey(event: KeyEvent) {
        val device = event.device
        if (event.deviceId != KeyCharacterMap.VIRTUAL_KEYBOARD && device != null && !device.isVirtual) {
            hardwareKeyAt = SystemClock.uptimeMillis()
        }
    }

    /** Is the user typing on a physical keyboard? */
    private fun onHardwareKeyboard(): Boolean {
        val c = view.resources.configuration
        val attached = c.keyboard != Configuration.KEYBOARD_NOKEYS &&
            c.keyboard != Configuration.KEYBOARD_UNDEFINED &&
            c.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES
        return attached || SystemClock.uptimeMillis() - hardwareKeyAt < RECENT_KEY_MS
    }

    /** Called after every change: [removed] characters at [start] replaced by [inserted]. */
    fun afterChange(t: Editable, start: Int, removed: Int, inserted: Int) {
        if (busy || start < 0) return
        val prev = last
        last = null
        if (!enabled) return
        val end = min(start + inserted, t.length)
        removeMarks(t, start, end)

        // Backspace right after a correction (it deleted the space/punctuation after the
        // corrected word): put back what was typed, without that space.
        if (prev != null && inserted == 0 && removed == 1 && start == prev.start + prev.now.length) {
            view.post { revert(prev) }
            return
        }
        if (inserted <= 0 || !onHardwareKeyboard()) return
        val b = end - 1
        if (b < 0 || !AutoText.isBoundary(t[b])) return
        val ws = AutoText.wordStart(t, b)
        if (ws < 0) return
        val word = t.substring(ws, b)
        if (word.lowercase() in keep) return
        val sentence = AutoText.isSentenceStart(t, ws)
        // Fix what needs no spell checker now (after the keyboard's own edit has finished).
        val quick = AutoText.quickFix(word, sentence)
        if (quick != word) {
            view.post { apply(ws, word, quick, word) }
            if (quick.lowercase() != word.lowercase()) return // a known typo: done
        }
        if (word.length < MIN_CHECK_LENGTH) return
        val s = session() ?: return
        pending.addLast(Request(ws, quick, word, sentence))
        runCatching { s.getSentenceSuggestions(arrayOf(TextInfo(quick)), MAX_SUGGESTIONS) }
            .onFailure { pending.removeLastOrNull() }
    }

    override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) = Unit

    override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
        val req = pending.removeFirstOrNull() ?: return
        if (!enabled || results == null) return
        var info: SuggestionsInfo? = null
        loop@ for (r in results) {
            if (r == null) continue
            for (i in 0 until r.suggestionsCount) {
                val si = r.getSuggestionsInfoAt(i) ?: continue
                val a = si.suggestionsAttributes
                if (a and SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY != 0) continue
                if (a and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO != 0) { info = si; break@loop }
            }
        }
        val typo = info ?: return
        val suggestions = (0 until max(0, typo.suggestionsCount))
            .mapNotNull { typo.getSuggestionAt(it) }
            .filter { it.isNotBlank() }
        val recommended = typo.suggestionsAttributes and SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS != 0
        val top = suggestions.firstOrNull()
        val protected = AutoText.isNameOrAcronym(req.word, req.sentenceStart)
        if (top != null && !protected && AutoText.isSafeFix(req.word, top, recommended)) {
            var fixed = AutoText.matchCase(req.word, top)
            if (req.sentenceStart) fixed = fixed.replaceFirstChar { it.uppercaseChar() }
            apply(req.start, req.word, fixed, req.original)
        } else {
            mark(req.start, req.word, suggestions)
        }
    }

    /** Replace [expected] at [start] with [now], if it is still there and finished. */
    private fun apply(start: Int, expected: String, now: String, original: String) {
        val t = view.text ?: return
        val end = start + expected.length
        if (end >= t.length || t.substring(start, end) != expected || !AutoText.isBoundary(t[end])) return
        busy = true
        try {
            removeMarks(t, start, end)
            t.replace(start, end, now)
        } finally {
            busy = false
        }
        last = Correction(start, now, original)
    }

    private fun revert(c: Correction) {
        val t = view.text ?: return
        val end = c.start + c.now.length
        if (end > t.length || t.substring(c.start, end) != c.now) return
        busy = true
        try {
            t.replace(c.start, end, c.was)
        } finally {
            busy = false
        }
        keep += c.was.lowercase()
    }

    /** Red underline on a misspelled word; tapping it shows [suggestions]. */
    private fun mark(start: Int, word: String, suggestions: List<String>) {
        val t = view.text ?: return
        val end = start + word.length
        if (end > t.length || t.substring(start, end) != word) return
        removeMarks(t, start, end)
        val span = runCatching {
            SuggestionSpan(view.context, suggestions.take(5).toTypedArray(), SuggestionSpan.FLAG_MISSPELLED)
        }.getOrNull() ?: return
        t.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        marks += span
    }

    private fun removeMarks(t: Editable, start: Int, end: Int) {
        if (marks.isEmpty()) return
        val from = max(0, start - 1)
        val to = min(t.length, max(start, end) + 1)
        for (s in t.getSpans(from, to, SuggestionSpan::class.java)) {
            if (s in marks) {
                t.removeSpan(s)
                marks -= s
            }
        }
    }

    private fun clearMarks(t: Editable) {
        for (s in marks) t.removeSpan(s)
        marks.clear()
    }

    private fun session(): SpellCheckerSession? {
        if (!sessionTried) {
            sessionTried = true
            session = if (isSpellCheckerAvailable(view.context)) {
                // Null locale + true: the language chosen in the system spell-checker settings.
                runCatching { tsm(view.context)?.newSpellCheckerSession(null, null, this, true) }.getOrNull()
            } else null
            if (session == null && !missingReported) {
                missingReported = true
                onCheckerMissing?.invoke()
            }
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
        private const val RECENT_KEY_MS = 3_000L
        private const val MAX_SUGGESTIONS = 5
        private const val MIN_CHECK_LENGTH = 2

        private fun tsm(context: Context): TextServicesManager? =
            context.getSystemService(TextServicesManager::class.java)

        /** Is Android's spell checker switched on (Settings › System › Languages › Spell checker)? */
        fun isSpellCheckerAvailable(context: Context): Boolean {
            val tsm = tsm(context) ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                return tsm.isSpellCheckerEnabled && tsm.currentSpellCheckerInfo != null
            }
            val probe = runCatching {
                tsm.newSpellCheckerSession(null, null, object : SpellCheckerSession.SpellCheckerSessionListener {
                    override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) = Unit
                    override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) = Unit
                }, true)
            }.getOrNull() ?: return false
            probe.close()
            return true
        }
    }
}
