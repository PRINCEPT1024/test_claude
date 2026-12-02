package com.inknotes.app.text

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.Layout
import android.text.TextWatcher
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import androidx.appcompat.widget.AppCompatEditText
import com.inknotes.app.model.SpanKind

/**
 * Multi-line EditText for the on-canvas text box, with Word-style formatting:
 *  - with a selection, formatting commands change the selected characters;
 *  - with just a cursor, they set the "typing style" used for the next characters typed.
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

    init {
        background = null
        setPadding(0, 0, 0, 0)
        includeFontPadding = false
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setHorizontallyScrolling(false)
        maxLines = Int.MAX_VALUE
        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN

        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                inTextChange = true
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                insertStart = start
                insertEnd = start + count
            }

            override fun afterTextChanged(s: Editable) {
                if (!loading && insertEnd > insertStart) {
                    RichText.applyStyle(s, insertStart, insertEnd.coerceAtMost(s.length), typingStyle)
                }
                insertStart = -1
                insertEnd = -1
                inTextChange = false
                if (!loading) onStyleStateChanged?.invoke()
            }
        })
        ready = true
    }

    /** Replace the content without applying the typing style to it. */
    fun load(content: CharSequence) {
        loading = true
        setText(content)
        loading = false
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        // While text is being inserted the cursor moves too; keep the typing style then.
        if (!ready || loading || inTextChange) return
        val t = text ?: return
        if (t.isNotEmpty()) typingStyle = RichText.styleAt(t, selStart, selEnd, baseStyle)
        onStyleStateChanged?.invoke()
    }

    /** Paste plain text so it takes the current typing style. */
    override fun onTextContextMenuItem(id: Int): Boolean =
        super.onTextContextMenuItem(if (id == android.R.id.paste) android.R.id.pasteAsPlainText else id)

    private fun hasSelection(): Boolean = selectionStart in 0 until selectionEnd

    private fun applyToSelection(kind: SpanKind, value: String?) {
        val t = text ?: return
        if (hasSelection()) RichText.apply(t, selectionStart, selectionEnd, kind, value)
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

    /** Headings apply to whole paragraphs: size + bold. */
    fun setHeading(h: RichText.Heading) {
        val t = text
        if (t != null && t.isNotEmpty()) {
            val (ps, pe) = RichText.paragraphRange(t, selectionStart.coerceAtLeast(0), selectionEnd.coerceAtLeast(0))
            if (pe > ps) {
                RichText.apply(t, ps, pe, SpanKind.SIZE, h.size.toString())
                RichText.apply(t, ps, pe, SpanKind.BOLD, if (h.bold) "" else null)
            }
        }
        typingStyle = typingStyle.copy(size = h.size, bold = h.bold)
        onStyleStateChanged?.invoke()
    }
}
