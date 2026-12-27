package com.inknotes.app.ui

import android.content.Context
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.PopupMenu
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.inknotes.app.R
import com.inknotes.app.canvas.NoteCanvasView
import com.inknotes.app.canvas.NoteRenderer
import com.inknotes.app.model.AudioSync
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.SpanKind
import com.inknotes.app.model.TextAlign
import com.inknotes.app.model.TextLists
import com.inknotes.app.model.TextAudioMark
import com.inknotes.app.model.TextItem
import com.inknotes.app.model.TextRanges
import com.inknotes.app.text.RichEditText
import com.inknotes.app.text.RichText
import kotlin.math.max
import kotlin.math.min

/**
 * Opens a text box directly on the canvas where the user tapped, keeps it aligned with the
 * page while zooming/scrolling, and wires the formatting bar (style, font, size, B/I/U).
 *
 * The bar formats, in order of priority: the text being edited (selection, word at the
 * cursor, or the next characters typed); a whole text box selected on the canvas; or the
 * style of the next new text box.
 */
class TextEditingController(
    private val context: Context,
    private val canvas: NoteCanvasView,
    container: FrameLayout,
    formatBar: View,
    /** Called when editing starts/stops or the style at the cursor changes. */
    private val onStateChanged: () -> Unit,
) {
    val editor = RichEditText(context)

    var isEditing = false
        private set

    /** Style for the next new text box (follows the toolbar when nothing is being edited). */
    var defaultStyle = RichText.Style()
        private set

    private var existingId: String? = null
    /** When words in the box were typed during a recording (kept in step with every edit). */
    private var audioMarks: List<TextAudioMark> = emptyList()
    /** Off while the editor is being filled, so loading a box isn't taken for typing. */
    private var trackingMarks = false
    private var boxX = 0f
    private var boxY = 0f
    private var boxRotation = 0f
    /** Existing boxes keep their width (set with the resize handle); new ones grow as you type. */
    private var fixedWidth: Float? = null
    private var baseSize = RichText.DEFAULT_SIZE.toFloat()
    private var baseColor = defaultStyle.color

    /** Alignment of the box being edited, and of the next new box. */
    private var boxAlign = TextAlign.LEFT
    private var defaultAlign = TextAlign.LEFT

    private val styleButton: MaterialButton = formatBar.findViewById(R.id.text_style)
    private val fontButton: MaterialButton = formatBar.findViewById(R.id.text_font)
    private val sizeButton: MaterialButton = formatBar.findViewById(R.id.text_size)
    private val boldButton: MaterialButton = formatBar.findViewById(R.id.text_bold)
    private val italicButton: MaterialButton = formatBar.findViewById(R.id.text_italic)
    private val underlineButton: MaterialButton = formatBar.findViewById(R.id.text_underline)
    private val doneButton: MaterialButton = formatBar.findViewById(R.id.text_done)
    private val alignGroup: MaterialButtonToggleGroup = formatBar.findViewById(R.id.text_align)
    private val highlightButton: MaterialButton = formatBar.findViewById(R.id.text_highlight)
    private val bulletsButton: MaterialButton = formatBar.findViewById(R.id.text_bullets)
    private val checklistButton: MaterialButton = formatBar.findViewById(R.id.text_checklist)
    private val linkButton: MaterialButton = formatBar.findViewById(R.id.text_link)

    /** The Link button on the bar was tapped (while typing). */
    var onLinkButton: (() -> Unit)? = null

    /**
     * Typing "[[" and some words asks for a link: called with the words after "[[" and where
     * the "[[" starts, or with null when the cursor left it.
     */
    var onLinkQuery: ((query: String?, start: Int) -> Unit)? = null
    private val plainIconTint = highlightButton.iconTint

    /** A list the next new box starts with (chosen before tapping the page). */
    private var pendingList: TextLists.Kind? = null
    private val alignButtons = mapOf(
        TextAlign.LEFT to R.id.align_left,
        TextAlign.CENTER to R.id.align_center,
        TextAlign.RIGHT to R.id.align_right,
        TextAlign.JUSTIFY to R.id.align_justify,
    )

    private val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    init {
        editor.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!trackingMarks || s == null) return
                audioMarks = AudioSync.afterTextEdit(audioMarks, s, start, before, count, canvas.audioClock?.invoke())
            }
            override fun afterTextChanged(s: android.text.Editable?) {
                if (trackingMarks) checkLinkQuery()
            }
        })
        editor.visibility = View.GONE
        container.addView(
            editor,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        editor.onStyleStateChanged = {
            refreshFormatBar()
            onStateChanged()
            editor.post { ensureCaretVisible() }
        }
        editor.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (isEditing) {
                reposition()
                ensureCaretVisible()
            }
        }
        // The keyboard resizes the canvas; keep the cursor in view.
        canvas.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (isEditing) editor.post { ensureCaretVisible() }
        }

        boldButton.typeface = Typeface.DEFAULT_BOLD
        italicButton.typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        underlineButton.paintFlags = underlineButton.paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG

        boldButton.setOnClickListener { setBold(boldButton.isChecked) }
        italicButton.setOnClickListener { setItalic(italicButton.isChecked) }
        underlineButton.setOnClickListener { setUnderline(underlineButton.isChecked) }
        styleButton.setOnClickListener { showHeadingMenu() }
        fontButton.setOnClickListener { showFontMenu() }
        sizeButton.setOnClickListener { showSizeMenu() }
        doneButton.setOnClickListener { finish() }
        highlightButton.setOnClickListener { showHighlightMenu() }
        bulletsButton.setOnClickListener { setList(checklist = false) }
        checklistButton.setOnClickListener { setList(checklist = true) }
        linkButton.setOnClickListener { onLinkButton?.invoke() }
        // Click (not checked-change) listeners, so refreshing the bar doesn't re-apply.
        for ((align, id) in alignButtons) formatBar.findViewById<MaterialButton>(id).setOnClickListener { setAlign(align) }
        refreshFormatBar()
    }

    /** A text box selected on the canvas (not being edited): the bar then formats all of it. */
    private fun selectedBox(): TextItem? = if (isEditing) null else canvas.selectedTextBox()

    /** Is the bar acting on text right now (editing, or a text box is selected)? */
    val isActive: Boolean get() = isEditing || selectedBox() != null

    /** Alignment shown in the toolbar. */
    val currentAlign: TextAlign
        get() = if (isEditing) boxAlign else selectedBox()?.align ?: defaultAlign

    /** Align the box being edited, the selected box, or the next new box. */
    fun setAlign(align: TextAlign) {
        val box = selectedBox()
        when {
            isEditing -> {
                boxAlign = align
                applyEditorAlign()
                editor.requestFocus()
            }
            box != null -> canvas.realignText(box, align)
            else -> defaultAlign = align
        }
        refreshFormatBar()
        onStateChanged()
    }

    /** The editor lays text out exactly like the canvas will (same alignment rules). */
    private fun applyEditorAlign() {
        editor.gravity = Gravity.TOP or when (boxAlign) {
            TextAlign.CENTER -> Gravity.CENTER_HORIZONTAL
            TextAlign.RIGHT -> Gravity.END
            TextAlign.LEFT, TextAlign.JUSTIFY -> Gravity.START
        }
        editor.justificationMode = NoteRenderer.justificationMode(boxAlign)
    }

    /** Current style shown in the toolbar. */
    val currentStyle: RichText.Style
        get() {
            if (isEditing) return editor.typingStyle
            val box = selectedBox() ?: return defaultStyle
            return RichText.styleAt(boxText(box), 0, box.text.length, boxBase(box))
        }

    private fun boxText(t: TextItem) = SpannableStringBuilder(RichText.toSpannable(t.text, t.spans))
    private fun boxBase(t: TextItem) = RichText.Style(size = t.size.toInt(), color = t.color)

    /**
     * Route one formatting command: to the editor, to every character of the selected text
     * box, or to the style of the next new box.
     */
    private fun format(
        inEditor: () -> Unit,
        onBox: (Spannable, Int) -> Unit,
        asDefault: (RichText.Style) -> RichText.Style,
    ) {
        val box = selectedBox()
        when {
            isEditing -> { inEditor(); editor.requestFocus() }
            box != null -> {
                val text = boxText(box)
                onBox(text, text.length)
                canvas.restyleText(box, RichText.fromSpanned(text))
            }
            else -> defaultStyle = asDefault(defaultStyle)
        }
        refreshFormatBar()
        onStateChanged()
    }

    private fun toggle(kind: SpanKind, on: Boolean, inEditor: () -> Unit, asDefault: (RichText.Style) -> RichText.Style) =
        format(inEditor, { t, n -> RichText.apply(t, 0, n, kind, if (on) "" else null) }, asDefault)

    private fun setBold(on: Boolean) = toggle(SpanKind.BOLD, on, { editor.setBold(on) }) { it.copy(bold = on) }
    private fun setItalic(on: Boolean) = toggle(SpanKind.ITALIC, on, { editor.setItalic(on) }) { it.copy(italic = on) }
    private fun setUnderline(on: Boolean) =
        toggle(SpanKind.UNDERLINE, on, { editor.setUnderline(on) }) { it.copy(underline = on) }

    // Keyboard shortcuts act only on text being edited or a selected text box.

    /** Ctrl+B / Ctrl+I / Ctrl+U. False when there is no text to format. */
    fun toggleBold(): Boolean = isActive.also { if (it) setBold(!currentStyle.bold) }
    fun toggleItalic(): Boolean = isActive.also { if (it) setItalic(!currentStyle.italic) }
    fun toggleUnderline(): Boolean = isActive.also { if (it) setUnderline(!currentStyle.underline) }

    /** Ctrl+Shift+8 (bullets) / Ctrl+Shift+9 (checklist). */
    fun toggleList(checklist: Boolean): Boolean = isActive.also { if (it) setList(checklist) }

    /** Ctrl+Shift+L / E / R / J. */
    fun alignFromKeyboard(align: TextAlign): Boolean = isActive.also { if (it) setAlign(align) }

    /** Ctrl+Shift+. / Ctrl+Shift+, : next or previous text size. */
    fun stepSize(up: Boolean): Boolean {
        if (!isActive) return false
        val sizes = RichText.SIZES
        val cur = currentStyle.size
        val next = if (up) sizes.firstOrNull { it > cur } ?: sizes.last() else sizes.lastOrNull { it < cur } ?: sizes.first()
        if (next != cur) setSize(next)
        return true
    }

    fun setColor(color: Int) = format(
        { editor.setColor(color) },
        { t, n -> RichText.apply(t, 0, n, SpanKind.COLOR, color.toString()) },
    ) { it.copy(color = color) }

    private fun setHighlight(color: Int) = format(
        { editor.setHighlight(color) },
        { t, n ->
            RichText.apply(t, 0, n, SpanKind.HIGHLIGHT, if (color != RichText.NO_HIGHLIGHT) color.toString() else null)
        },
    ) { it.copy(highlight = color) }

    /** Bullets or checklist: on the edited paragraphs, a whole selected box, or the next new box. */
    private fun setList(checklist: Boolean) {
        val box = selectedBox()
        when {
            isEditing -> { editor.toggleList(checklist); editor.requestFocus() }
            box != null -> {
                val text = boxText(box)
                for (e in TextLists.toggle(text, 0, text.length, checklist)) text.replace(e.at, e.at + e.remove, e.insert)
                canvas.rewriteText(box, text.toString(), RichText.fromSpanned(text))
            }
            else -> {
                val want = if (checklist) TextLists.Kind.CHECKBOX else TextLists.Kind.BULLET
                pendingList = if (pendingList == want) null else want
            }
        }
        refreshFormatBar()
        onStateChanged()
    }

    private fun isList(checklist: Boolean): Boolean {
        if (isEditing) return editor.isList(checklist)
        val box = selectedBox() ?: return pendingList?.isChecklist == checklist
        return box.text.isNotEmpty() && TextLists.allAre(box.text, 0, box.text.length, checklist)
    }

    private fun showHighlightMenu() {
        val names = context.resources.getStringArray(R.array.highlight_names)
        val menu = PopupMenu(context, highlightButton)
        RichText.HIGHLIGHTS.forEachIndexed { i, c ->
            val title = SpannableString("  ${names.getOrElse(i) { "" }}  ")
            title.setSpan(BackgroundColorSpan(c), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            title.setSpan(ForegroundColorSpan(android.graphics.Color.rgb(0x21, 0x21, 0x21)), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            menu.menu.add(0, i, i, title)
        }
        menu.menu.add(0, RichText.HIGHLIGHTS.size, RichText.HIGHLIGHTS.size, R.string.no_highlight)
        menu.setOnMenuItemClickListener {
            setHighlight(RichText.HIGHLIGHTS.getOrElse(it.itemId) { RichText.NO_HIGHLIGHT })
            true
        }
        menu.show()
    }

    private fun setSize(size: Int) = format(
        { editor.setSize(size) },
        { t, n -> RichText.apply(t, 0, n, SpanKind.SIZE, size.toString()) },
    ) { it.copy(size = size) }

    private fun setFont(font: RichText.Font) = format(
        { editor.setFont(font) },
        { t, n -> RichText.apply(t, 0, n, SpanKind.FONT, font.family) },
    ) { it.copy(font = font) }

    private fun setHeading(h: RichText.Heading) = format(
        { editor.setHeading(h) },
        { t, n ->
            RichText.apply(t, 0, n, SpanKind.SIZE, h.size.toString())
            RichText.apply(t, 0, n, SpanKind.BOLD, if (h.bold) "" else null)
        },
    ) { it.copy(size = h.size, bold = h.bold) }

    // ------------------------------------------------------------------ start / finish

    /**
     * Open the editor: on [existing] (cursor placed near the tap at pageX/pageY), or as a new
     * box whose top-left is at the tap.
     */
    fun start(existing: TextItem?, pageX: Float, pageY: Float) {
        if (isEditing) finish()
        val doc = canvas.document ?: return
        val layout = doc.layout

        existingId = existing?.id
        if (existing != null) {
            boxX = existing.x
            boxY = existing.y
            boxRotation = existing.rotation
            // A box that fits its text exactly keeps growing as you type; one whose width
            // was set (it wraps, or has room to spare) keeps that width.
            val fits = TextRanges.fitsContent(existing.width, canvas.naturalTextWidth(existing))
            fixedWidth = if (fits) null else existing.width
            baseSize = existing.size
            baseColor = existing.color
            boxAlign = existing.align
        } else {
            boxRotation = 0f
            fixedWidth = null
            boxX = pageX
            // Centre the first line on the tap.
            boxY = pageY - defaultStyle.size * 0.6f
            baseSize = defaultStyle.size.toFloat()
            baseColor = defaultStyle.color
            boxAlign = defaultAlign
        }
        applyEditorAlign()

        // Keep the box on the sheet in page mode (and at a readable width).
        val minBox = 160f
        var maxWidth: Float = if (layout.isPaged) {
            val rightLimit = layout.width - PAGE_SIDE_MARGIN
            if (existing == null) boxX = boxX.coerceIn(PAGE_SIDE_MARGIN, max(PAGE_SIDE_MARGIN, rightLimit - minBox))
            max(rightLimit - boxX, minBox)
        } else {
            MAX_INFINITE_WIDTH
        }
        // Never squeeze a box that is already wider than the limit.
        if (existing != null) maxWidth = max(maxWidth, existing.width)
        editor.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseSize)
        editor.setTextColor(baseColor)
        val fixed = fixedWidth
        if (fixed != null) {
            editor.minWidth = fixed.toInt()
            editor.maxWidth = fixed.toInt()
        } else {
            editor.maxWidth = maxWidth.toInt()
            editor.minWidth = (baseSize * 2f).toInt()
        }
        editor.baseStyle = RichText.Style(size = baseSize.toInt(), color = baseColor)
        // A new box starts as a list when one was chosen first.
        val startList = if (existing == null) pendingList else null
        pendingList = null
        trackingMarks = false
        editor.load(existing?.let { RichText.toSpannable(it.text, it.spans) } ?: startList?.prefix ?: "")
        audioMarks = existing?.audio.orEmpty()
        trackingMarks = true
        editor.typingStyle = defaultStyle
        editor.hint = if (existing == null) context.getString(R.string.text_hint) else null

        isEditing = true
        canvas.textEditing = true
        canvas.hideTextWhileEditing(existing?.id)
        editor.visibility = View.VISIBLE
        reposition()
        editor.requestFocus()

        if (existing != null) {
            // Place the cursor where the user tapped once the layout exists.
            editor.post {
                val off = editor.getOffsetForPosition(pageX - existing.x, pageY - existing.y)
                    .coerceIn(0, editor.length())
                editor.setSelection(off)
            }
        } else {
            editor.setSelection(editor.length())
        }
        showKeyboard()
        refreshFormatBar()
        onStateChanged()
    }

    // ------------------------------------------------------------------ links

    /** "[[" then up to 40 characters (no line break, no "]]") just before the cursor. */
    private fun checkLinkQuery() {
        val cb = onLinkQuery ?: return
        val t = editor.text ?: return cb(null, -1)
        val cur = editor.selectionEnd
        if (cur < 2 || editor.selectionStart != cur) return cb(null, -1)
        val from = (cur - 42).coerceAtLeast(0)
        val before = t.subSequence(from, cur).toString()
        val i = before.lastIndexOf("[[")
        if (i < 0) return cb(null, -1)
        val q = before.substring(i + 2)
        if ('\n' in q || "]]" in q || "[[" in q) return cb(null, -1)
        cb(q, from + i)
    }

    /** The selected characters while typing (start < end), or null. */
    fun selectedRange(): Pair<Int, Int>? {
        if (!isEditing) return null
        val a = minOf(editor.selectionStart, editor.selectionEnd)
        val b = maxOf(editor.selectionStart, editor.selectionEnd)
        return if (a in 0 until b) a to b else null
    }

    /** The cursor (or selection start) while typing. */
    fun cursor(): Int = if (isEditing) minOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0) else -1

    /** The link at the cursor or selection, while typing: (start, end, uri). */
    fun linkAtCursor(): Triple<Int, Int, String>? {
        if (!isEditing) return null
        val t = editor.text ?: return null
        val a = minOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
        val b = maxOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
        for (sp in t.getSpans(maxOf(0, a - 1), minOf(t.length, b + 1), com.inknotes.app.text.InkLinkSpan::class.java)) {
            val s = t.getSpanStart(sp)
            val e = t.getSpanEnd(sp)
            if (s <= a && e >= b && (a < e || s < a)) return Triple(s, e, sp.uri)
        }
        return null
    }

    /** Link the selected words to [uri] (null: remove links there). */
    fun linkRange(start: Int, end: Int, uri: String?) {
        val t = editor.text ?: return
        if (start >= end) return
        RichText.apply(t, start, end, com.inknotes.app.model.SpanKind.LINK, uri)
        editor.invalidate()
    }

    /** Replace [start, end) (or insert at the cursor) with [label], linked to [uri]; the cursor goes after it. */
    fun insertLink(start: Int, end: Int, label: String, uri: String) {
        val t = editor.text ?: return
        val a = start.coerceIn(0, t.length)
        val b = end.coerceIn(a, t.length)
        t.replace(a, b, label)
        RichText.apply(t, a, a + label.length, com.inknotes.app.model.SpanKind.LINK, uri)
        // A space after, so what is typed next isn't run into the link.
        val after = a + label.length
        if (after >= t.length || t[after] != ' ') t.insert(after, " ")
        editor.setSelection((after + 1).coerceAtMost(t.length))
    }

    /** Commit the edit to the note and close the editor. Returns the box's id (null if it ended up empty). */
    fun finish(): String? {
        if (!isEditing) return null
        isEditing = false
        trackingMarks = false
        val content = editor.text ?: SpannableString("")
        // A box holding nothing but an unused list marker counts as empty.
        val text = content.toString().trimEnd().let { t ->
            if (TextLists.Kind.entries.any { t == it.prefix.trimEnd() }) "" else t
        }
        val spans = RichText.fromSpanned(content, text.length)
        // New boxes: +1 so the canvas never wraps a line the editor kept on one line.
        val width = fixedWidth ?: ((editor.layout?.width ?: editor.width).toFloat() + 1f).coerceAtLeast(1f)
        defaultStyle = editor.typingStyle
        defaultAlign = boxAlign

        hideKeyboard()
        editor.clearFocus()
        editor.visibility = View.GONE
        canvas.textEditing = false
        val marks = audioMarks.filter { it.offset < text.length }
        canvas.commitTextBox(existingId, boxX, boxY, width, text, spans, baseSize, baseColor, boxAlign, marks)
        val id = existingId?.takeIf { canvas.document?.text(it) != null } ?: canvas.selectedTextBox()?.id
        existingId = null
        onLinkQuery?.invoke(null, -1)
        refreshFormatBar()
        onStateChanged()
        return id
    }

    // ------------------------------------------------------------------ layout on the canvas

    /** Align the editor with the page (called whenever zoom/scroll changes). */
    fun reposition() {
        if (!isEditing) return
        val z = canvas.zoom
        // The view scales and rotates about its centre; shift it so its top-left (before
        // rotation) lands on the box's top-left on screen.
        val cx = editor.width / 2f
        val cy = editor.height / 2f
        editor.pivotX = cx
        editor.pivotY = cy
        editor.scaleX = z
        editor.scaleY = z
        editor.rotation = boxRotation
        editor.translationX = canvas.pageToScreenX(boxX) + z * cx - cx
        editor.translationY = canvas.pageToScreenY(boxY) + z * cy - cy
        canvas.editBoxRotation = boxRotation
        canvas.editBox = RectF(boxX, boxY, boxX + editor.width, boxY + max(editor.height, 1))
    }

    private fun ensureCaretVisible() {
        if (!isEditing) return
        val layout = editor.layout ?: return
        val sel = editor.selectionEnd.coerceIn(0, editor.length())
        val line = layout.getLineForOffset(sel)
        if (boxRotation != 0f) return // keep it simple for rotated boxes
        val x = boxX + layout.getPrimaryHorizontal(sel)
        canvas.ensureVisible(
            x - 8f, boxY + layout.getLineTop(line),
            x + 8f, boxY + layout.getLineBottom(line) + 8f,
        )
    }

    private fun showKeyboard() {
        editor.post {
            editor.requestFocus()
            imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideKeyboard() {
        imm.hideSoftInputFromWindow(editor.windowToken, 0)
    }

    // ------------------------------------------------------------------ format bar

    fun refreshFormatBar() {
        val st = currentStyle
        boldButton.isChecked = st.bold
        italicButton.isChecked = st.italic
        underlineButton.isChecked = st.underline
        fontButton.text = context.getString(R.string.dropdown, st.font.label)
        fontButton.typeface = Typeface.create(st.font.family, Typeface.NORMAL)
        sizeButton.text = context.getString(R.string.dropdown, st.size.toString())
        styleButton.text = context.getString(R.string.dropdown, st.heading.label)
        doneButton.visibility = if (isEditing) View.VISIBLE else View.GONE
        linkButton.visibility = if (isEditing) View.VISIBLE else View.GONE
        alignButtons[currentAlign]?.let { if (alignGroup.checkedButtonId != it) alignGroup.check(it) }
        bulletsButton.isChecked = isList(checklist = false)
        checklistButton.isChecked = isList(checklist = true)
        // The highlighter icon shows the current highlight colour.
        highlightButton.iconTint = if (st.highlight != RichText.NO_HIGHLIGHT) {
            android.content.res.ColorStateList.valueOf(darken(st.highlight))
        } else plainIconTint
    }

    private fun showHeadingMenu() {
        val menu = PopupMenu(context, styleButton)
        RichText.Heading.entries.forEachIndexed { i, h ->
            val title = SpannableString(h.label)
            title.setSpan(AbsoluteSizeSpan(min(h.size, 26), true), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (h.bold) title.setSpan(StyleSpan(Typeface.BOLD), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            menu.menu.add(0, i, i, title)
        }
        menu.setOnMenuItemClickListener { setHeading(RichText.Heading.entries[it.itemId]); true }
        menu.show()
    }

    private fun showFontMenu() {
        val menu = PopupMenu(context, fontButton)
        RichText.Font.entries.forEachIndexed { i, f ->
            val title = SpannableString(f.label)
            title.setSpan(TypefaceSpan(f.family), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            menu.menu.add(0, i, i, title)
        }
        menu.setOnMenuItemClickListener { setFont(RichText.Font.entries[it.itemId]); true }
        menu.show()
    }

    private fun showSizeMenu() {
        val menu = PopupMenu(context, sizeButton)
        RichText.SIZES.forEachIndexed { i, size -> menu.menu.add(0, i, i, size.toString()) }
        menu.setOnMenuItemClickListener { setSize(RichText.SIZES[it.itemId]); true }
        menu.show()
    }

    /** A highlight colour deep enough to read as an icon. */
    private fun darken(c: Int): Int = androidx.core.graphics.ColorUtils.blendARGB(c, android.graphics.Color.BLACK, 0.25f)

    companion object {
        private const val PAGE_SIDE_MARGIN = PageLayout.PAGE_MARGIN / 2f
        private const val MAX_INFINITE_WIDTH = NoteRenderer.MAX_TEXT_WIDTH
    }
}
