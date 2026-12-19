package com.inknotes.app.text

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.Layout
import android.text.TextWatcher
import android.graphics.Rect
import android.view.ActionMode
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import androidx.appcompat.widget.AppCompatEditText
import com.inknotes.app.model.SpanKind
import com.inknotes.app.model.TextLists
import com.inknotes.app.model.TextRanges
import kotlin.math.max
import kotlin.math.min

/**
 * Multi-line EditText for the on-canvas text box, with Word-style formatting:
 *  - with a selection, formatting commands change the selected characters;
 *  - with the cursor inside a word, they change that word (and the typing style);
 *  - otherwise they set the "typing style" used for the next characters typed.
 *
 * It is laid out in page units and scaled by the canvas zoom, so it looks exactly like the
 * text rendered on the canvas.
 */
class RichEditText(context: Context) : AppCompatEditText(context) {

    /** Style applied to newly typed text. */
    var typingStyle = RichText.Style()

    /** Style of characters without explicit formatting (older notes). */
    var baseStyle = RichText.Style()

    /** Called when the style at the cursor/selection may have changed. */
    var onStyleStateChanged: (() -> Unit)? = null

    // Fields read from onSelectionChanged, which the superclass constructor already calls.
    private var ready = false
    private var loading = false
    private var inTextChange = false
    private var insertStart = -1
    private var insertEnd = -1
    private var removedCount = 0
    /** True while the app itself edits the text for lists (so list rules don't re-run). */
    private var applyingList = false
    /** Paragraph whose checkbox a touch went down on (-1: none). */
    private var checkboxDown = -1

    /**
     * The last selection, kept when the system collapses it rather than the user: tapping a
     * format button closes the Cut/Copy toolbar (or takes focus), which drops the selection
     * to a cursor at its end. Formatting then still applies to what the user selected.
     */
    private var keptStart = -1
    private var keptEnd = -1

    /** Hardware-keyboard auto-correction (see [AutoCorrector]). */
    private val autoCorrector = AutoCorrector(this)

    /** Called once when Android's spell checker is off, so spelling can only be partly checked. */
    var onSpellCheckerMissing: (() -> Unit)?
        get() = autoCorrector.onCheckerMissing
        set(value) { autoCorrector.onCheckerMissing = value }

    /**
     * Spelling suggestions and auto-correction: the on-screen keyboard's, the system spell
     * checker's underlines, and [AutoCorrector] for a hardware keyboard. Off: none of them.
     */
    var spellCheck = true
        set(value) {
            if (field == value) return
            field = value
            autoCorrector.enabled = value
            applyInputType()
            context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.restartInput(this)
        }

    private fun applyInputType() {
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            (if (spellCheck) InputType.TYPE_TEXT_FLAG_AUTO_CORRECT else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        setHorizontallyScrolling(false)
        maxLines = Int.MAX_VALUE
    }

    init {
        background = null
        setPadding(0, 0, 0, 0)
        includeFontPadding = false
        gravity = Gravity.TOP or Gravity.START
        applyInputType()
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN

        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                inTextChange = true
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                insertStart = start
                insertEnd = start + count
                removedCount = before
            }

            override fun afterTextChanged(s: Editable) {
                val start = insertStart
                val end = insertEnd.coerceAtMost(s.length)
                if (!loading && end > start) RichText.applyStyle(s, start, end, typingStyle)
                insertStart = -1
                insertEnd = -1
                keptStart = -1; keptEnd = -1
                // Enter in a list starts the next item (or ends the list on an empty item).
                var listEdited = false
                if (!loading && !applyingList && end > start && start >= 0 && s[end - 1] == '\n') {
                    TextLists.afterNewline(s, end - 1)?.let { e -> editForList(s, listOf(e)); listEdited = true }
                }
                if (!loading && !applyingList && !listEdited) autoCorrector.afterChange(s, start, removedCount, end - start)
                ListDecor.decorate(s, paint)
                inTextChange = false
                if (!loading) onStyleStateChanged?.invoke()
            }
        })
        customSelectionActionModeCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu) = true
            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
            override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = false
            // Runs just before the editor collapses the selection.
            override fun onDestroyActionMode(mode: ActionMode) = keepSelection()
        }
        ready = true
    }

    private fun keepSelection() {
        if (hasRange()) {
            keptStart = selectionStart; keptEnd = selectionEnd
        }
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        if (!focused) keepSelection()
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
    }

    /** Replace the content without applying the typing style to it. */
    fun load(content: CharSequence) {
        loading = true
        keptStart = -1; keptEnd = -1
        autoCorrector.reset()
        setText(content)
        loading = false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        autoCorrector.noteKey(event)
        return super.onKeyDown(keyCode, event)
    }

    override fun onDetachedFromWindow() {
        autoCorrector.release()
        super.onDetachedFromWindow()
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        // While text is being inserted the cursor moves too; keep the typing style then.
        if (!ready || loading || inTextChange) return
        // A new selection replaces the kept one; a cursor anywhere but where the system
        // dropped it means the user moved on.
        if (selStart != selEnd || selEnd != keptEnd) { keptStart = -1; keptEnd = -1 }
        val t = text ?: return
        if (t.isNotEmpty()) typingStyle = RichText.styleAt(t, selStart, selEnd, baseStyle)
        onStyleStateChanged?.invoke()
    }

    private fun editForList(t: Editable, edits: List<TextLists.Edit>) {
        applyingList = true
        try {
            for (e in edits) t.replace(e.at, e.at + e.remove, e.insert)
        } finally {
            applyingList = false
        }
    }

    /** Bullets or checklist on the selected paragraphs (or the cursor's), or off again. */
    fun toggleList(checklist: Boolean) {
        val t = text ?: return
        val r = selectedRange() ?: (selectionStart.coerceAtLeast(0) to selectionEnd.coerceAtLeast(0))
        editForList(t, TextLists.toggle(t, r.first, r.second, checklist))
        onStyleStateChanged?.invoke()
    }

    /** Are the selected paragraphs (or the cursor's) all bullets / all checklist items? */
    fun isList(checklist: Boolean): Boolean {
        val t = text ?: return false
        val r = selectedRange() ?: (selectionStart.coerceAtLeast(0) to selectionEnd.coerceAtLeast(0))
        return TextLists.allAre(t, r.first, r.second, checklist)
    }

    /** A tap on a checklist box ticks it (instead of moving the cursor). */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                checkboxDown = checkboxAt(event.x, event.y)
                if (checkboxDown >= 0) return true
            }
            MotionEvent.ACTION_MOVE -> if (checkboxDown >= 0) return true
            MotionEvent.ACTION_UP -> if (checkboxDown >= 0) {
                val ls = checkboxDown
                checkboxDown = -1
                val t = text
                if (t != null && checkboxAt(event.x, event.y) == ls) {
                    TextLists.toggleCheck(t, ls)?.let { editForList(t, listOf(it)) }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> if (checkboxDown >= 0) {
                checkboxDown = -1
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun checkboxAt(x: Float, y: Float): Int {
        val l = layout ?: return -1
        val t = text ?: return -1
        val lx = x - totalPaddingLeft + scrollX
        val ly = y - totalPaddingTop + scrollY
        if (ly < 0 || ly > l.height) return -1
        val ls = l.getLineStart(l.getLineForVertical(ly.toInt()))
        if (ls != TextLists.lineStart(t, ls)) return -1
        val k = TextLists.kindAt(t, ls) ?: return -1
        if (!k.isChecklist) return -1
        val x0 = l.getPrimaryHorizontal(ls)
        val x1 = l.getPrimaryHorizontal(ls + 1)
        val slop = textSize * 0.25f
        return if (lx >= min(x0, x1) - slop && lx <= max(x0, x1) + slop) ls else -1
    }

    /**
     * Called instead of pasting when the clipboard holds a picture, or a shape / handwriting
     * copied in InkNotes: they can't go inside a text box, so the page pastes them.
     */
    var onPasteObject: (() -> Unit)? = null

    override fun onTextContextMenuItem(id: Int): Boolean {
        if ((id == android.R.id.paste || id == android.R.id.pasteAsPlainText) && clipIsNotText()) {
            onPasteObject?.let { it(); return true }
        }
        return super.onTextContextMenuItem(if (id == android.R.id.paste) android.R.id.pasteAsPlainText else id)
    }

    private fun clipIsNotText(): Boolean {
        val cm = context.getSystemService(android.content.ClipboardManager::class.java) ?: return false
        val desc = runCatching { cm.primaryClipDescription }.getOrNull() ?: return false
        if (desc.hasMimeType("image/*")) return true
        // An InkNotes copy of a shape or handwriting is an empty text clip.
        if (desc.label?.toString() == com.inknotes.app.canvas.ObjectClip.CLIP_LABEL) {
            val clip = runCatching { cm.primaryClip }.getOrNull() ?: return false
            return clip.itemCount == 0 || clip.getItemAt(0).uri != null || clip.getItemAt(0).text.isNullOrEmpty()
        }
        return false
    }

    private fun hasRange(): Boolean = selectionStart in 0 until selectionEnd

    /** The selected (or kept) range, if any. */
    private fun selectedRange(): Pair<Int, Int>? {
        val len = text?.length ?: return null
        val s = min(selectionStart, selectionEnd)
        val e = max(selectionStart, selectionEnd)
        if (s in 0 until e) return s to e
        if (keptStart in 0 until keptEnd && keptEnd <= len) return keptStart to keptEnd
        return null
    }

    /** Bring back a selection the system collapsed, so the user sees what was formatted. */
    private fun restoreSelection(r: Pair<Int, Int>) {
        if (selectionStart != r.first || selectionEnd != r.second) setSelection(r.first, r.second)
    }

    private fun applyToSelection(kind: SpanKind, value: String?) {
        val t = text ?: return
        val r = selectedRange() ?: TextRanges.wordAt(t, selectionEnd) ?: return
        RichText.apply(t, r.first, r.second, kind, value)
        if (selectedRange() == r) restoreSelection(r)
    }

    fun setBold(on: Boolean) {
        applyToSelection(SpanKind.BOLD, if (on) "" else null)
        typingStyle = typingStyle.copy(bold = on); onStyleStateChanged?.invoke()
    }

    fun setItalic(on: Boolean) {
        applyToSelection(SpanKind.ITALIC, if (on) "" else null)
        typingStyle = typingStyle.copy(italic = on); onStyleStateChanged?.invoke()
    }

    fun setUnderline(on: Boolean) {
        applyToSelection(SpanKind.UNDERLINE, if (on) "" else null)
        typingStyle = typingStyle.copy(underline = on); onStyleStateChanged?.invoke()
    }

    fun setSize(size: Int) {
        applyToSelection(SpanKind.SIZE, size.toString())
        typingStyle = typingStyle.copy(size = size); onStyleStateChanged?.invoke()
    }

    fun setFont(font: RichText.Font) {
        applyToSelection(SpanKind.FONT, font.family)
        typingStyle = typingStyle.copy(font = font); onStyleStateChanged?.invoke()
    }

    fun setColor(color: Int) {
        applyToSelection(SpanKind.COLOR, color.toString())
        typingStyle = typingStyle.copy(color = color); onStyleStateChanged?.invoke()
    }

    /** Highlight colour behind the text; [RichText.NO_HIGHLIGHT] removes it. */
    fun setHighlight(color: Int) {
        applyToSelection(SpanKind.HIGHLIGHT, if (color != RichText.NO_HIGHLIGHT) color.toString() else null)
        typingStyle = typingStyle.copy(highlight = color); onStyleStateChanged?.invoke()
    }

    /** Headings apply to whole paragraphs: size + bold. */
    fun setHeading(h: RichText.Heading) {
        val t = text
        if (t != null && t.isNotEmpty()) {
            val r = selectedRange() ?: (selectionStart.coerceAtLeast(0) to selectionEnd.coerceAtLeast(0))
            val (ps, pe) = RichText.paragraphRange(t, r.first, r.second)
            if (pe > ps) {
                RichText.apply(t, ps, pe, SpanKind.SIZE, h.size.toString())
                RichText.apply(t, ps, pe, SpanKind.BOLD, if (h.bold) "" else null)
            }
            if (r.first != r.second) restoreSelection(r)
        }
        typingStyle = typingStyle.copy(size = h.size, bold = h.bold)
        onStyleStateChanged?.invoke()
    }
}
