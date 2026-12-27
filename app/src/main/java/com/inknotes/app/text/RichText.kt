package com.inknotes.app.text

import android.graphics.Color
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import com.inknotes.app.model.SpanKind
import com.inknotes.app.model.TextSpan
import kotlin.math.max
import kotlin.math.min

/** Marker for formatting spans created by the app (so IME/clipboard spans are ignored). */
interface InkSpan {
    val kind: SpanKind
    val value: String
}

class InkBoldSpan : StyleSpan(Typeface.BOLD), InkSpan {
    override val kind get() = SpanKind.BOLD
    override val value get() = ""
}

class InkItalicSpan : StyleSpan(Typeface.ITALIC), InkSpan {
    override val kind get() = SpanKind.ITALIC
    override val value get() = ""
}

class InkUnderlineSpan : UnderlineSpan(), InkSpan {
    override val kind get() = SpanKind.UNDERLINE
    override val value get() = ""
}

class InkSizeSpan(val px: Int) : AbsoluteSizeSpan(px), InkSpan {
    override val kind get() = SpanKind.SIZE
    override val value get() = px.toString()
}

class InkFontSpan(private val fam: String) : TypefaceSpan(fam), InkSpan {
    override val kind get() = SpanKind.FONT
    override val value get() = fam
}

class InkColorSpan(private val argb: Int) : ForegroundColorSpan(argb), InkSpan {
    override val kind get() = SpanKind.COLOR
    override val value get() = argb.toString()
}

class InkHighlightSpan(private val argb: Int) : BackgroundColorSpan(argb), InkSpan {
    override val kind get() = SpanKind.HIGHLIGHT
    override val value get() = argb.toString()
}

/**
 * A link ([com.inknotes.app.model.NoteLink] uri in [value]): blue and underlined, or grey when
 * what it points to no longer exists ([RichText.missingTargets]).
 */
class InkLinkSpan(val uri: String) : android.text.style.CharacterStyle(), android.text.style.UpdateAppearance, InkSpan {
    override val kind get() = SpanKind.LINK
    override val value get() = uri

    override fun updateDrawState(tp: android.text.TextPaint) {
        val id = com.inknotes.app.model.NoteLink.parse(uri)?.targetId
        tp.color = if (id != null && id in RichText.missingTargets) RichText.MISSING_LINK_COLOR else RichText.LINK_COLOR
        tp.isUnderlineText = true
    }
}

object RichText {

    /** Link text colour: a blue that reads on white, cream and dark pages. */
    val LINK_COLOR = Color.rgb(0x2B, 0x6C, 0xD8)
    val MISSING_LINK_COLOR = Color.rgb(0x9A, 0x9A, 0x9A)

    /** Notes and folders that links point at but that no longer exist (shown grey). */
    @Volatile var missingTargets: Set<String> = emptySet()

    enum class Font(val family: String, val label: String) {
        SANS("sans-serif", "Sans"),
        SERIF("serif", "Serif"),
        MONO("monospace", "Mono"),
        CASUAL("casual", "Casual"),
        CURSIVE("cursive", "Cursive");

        companion object {
            fun of(family: String?) = entries.firstOrNull { it.family == family } ?: SANS
        }
    }

    /** Paragraph styles. Sizes are page units (96 per inch, like CSS pixels). */
    enum class Heading(val label: String, val size: Int, val bold: Boolean) {
        NORMAL("Normal text", 18, false),
        H1("Heading 1", 32, true),
        H2("Heading 2", 26, true),
        H3("Heading 3", 21, true),
    }

    val SIZES = intArrayOf(12, 14, 16, 18, 20, 24, 28, 32, 40, 48, 64)
    const val DEFAULT_SIZE = 18
    const val NO_HIGHLIGHT = 0

    /** Highlight colours offered for text (soft, so the text stays readable). */
    val HIGHLIGHTS = intArrayOf(
        Color.rgb(0xFF, 0xF1, 0x76), Color.rgb(0xC5, 0xF0, 0x9B), Color.rgb(0xB3, 0xE5, 0xFC),
        Color.rgb(0xF8, 0xBB, 0xD0), Color.rgb(0xFF, 0xCC, 0x80), Color.rgb(0xD1, 0xC4, 0xE9),
    )

    data class Style(
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val size: Int = DEFAULT_SIZE,
        val font: Font = Font.SANS,
        val color: Int = Color.rgb(0x21, 0x21, 0x21),
        /** Highlight (background) colour; [NO_HIGHLIGHT] for none. */
        val highlight: Int = NO_HIGHLIGHT,
    ) {
        val heading: Heading
            get() = Heading.entries.firstOrNull { it != Heading.NORMAL && it.size == size && it.bold == bold }
                ?: Heading.NORMAL
    }

    private const val FLAGS = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE

    fun create(kind: SpanKind, value: String): Any? = when (kind) {
        SpanKind.BOLD -> InkBoldSpan()
        SpanKind.ITALIC -> InkItalicSpan()
        SpanKind.UNDERLINE -> InkUnderlineSpan()
        SpanKind.SIZE -> value.toIntOrNull()?.let { InkSizeSpan(it) }
        SpanKind.FONT -> InkFontSpan(value)
        SpanKind.COLOR -> value.toIntOrNull()?.let { InkColorSpan(it) }
        SpanKind.HIGHLIGHT -> value.toIntOrNull()?.let { InkHighlightSpan(it) }
        SpanKind.LINK -> if (value.isNotEmpty()) InkLinkSpan(value) else null
    }

    /**
     * Model -> styled text for rendering or editing. [mapColor] changes text colours for
     * display only (dark pages).
     */
    fun toSpannable(text: String, spans: List<TextSpan>, mapColor: ((Int) -> Int)? = null): CharSequence {
        if (spans.isEmpty()) return text
        val out = SpannableString(text)
        for (s in spans) {
            val start = s.start.coerceIn(0, text.length)
            val end = s.end.coerceIn(start, text.length)
            if (end == start) continue
            val value = if (mapColor != null && (s.kind == SpanKind.COLOR || s.kind == SpanKind.HIGHLIGHT)) {
                s.value.toIntOrNull()?.let { mapColor(it).toString() } ?: s.value
            } else s.value
            out.setSpan(create(s.kind, value) ?: continue, start, end, FLAGS)
        }
        return out
    }

    /** Styled text -> model spans, clipped to [length] (e.g. after trimming). */
    fun fromSpanned(text: Spanned, length: Int = text.length): List<TextSpan> =
        text.getSpans(0, text.length, InkSpan::class.java).mapNotNull { span ->
            val s = text.getSpanStart(span)
            val e = min(text.getSpanEnd(span), length)
            if (s < 0 || e <= s) null else TextSpan(s, e, span.kind, span.value)
        }.sortedWith(compareBy({ it.start }, { it.kind.ordinal }))

    /**
     * Set ([value] non-null) or clear ([value] null) one attribute over [start, end),
     * splitting existing spans of that kind and merging with equal neighbours.
     */
    fun apply(text: Spannable, start: Int, end: Int, kind: SpanKind, value: String?) {
        if (start >= end) return
        for (span in text.getSpans(start, end, InkSpan::class.java)) {
            if (span.kind != kind) continue
            val s = text.getSpanStart(span)
            val e = text.getSpanEnd(span)
            if (e <= start || s >= end) continue
            text.removeSpan(span)
            if (s < start) create(kind, span.value)?.let { text.setSpan(it, s, start, FLAGS) }
            if (e > end) create(kind, span.value)?.let { text.setSpan(it, end, e, FLAGS) }
        }
        if (value == null) return
        var s = start
        var e = end
        for (span in text.getSpans(max(0, start - 1), min(text.length, end + 1), InkSpan::class.java)) {
            if (span.kind != kind || span.value != value) continue
            val ss = text.getSpanStart(span)
            val se = text.getSpanEnd(span)
            if (se == start || ss == end) {
                s = min(s, ss); e = max(e, se)
                text.removeSpan(span)
            }
        }
        create(kind, value)?.let { text.setSpan(it, s, e, FLAGS) }
    }

    /** Give [start, end) exactly the given style. */
    fun applyStyle(text: Spannable, start: Int, end: Int, style: Style) {
        apply(text, start, end, SpanKind.BOLD, if (style.bold) "" else null)
        apply(text, start, end, SpanKind.ITALIC, if (style.italic) "" else null)
        apply(text, start, end, SpanKind.UNDERLINE, if (style.underline) "" else null)
        apply(text, start, end, SpanKind.SIZE, style.size.toString())
        apply(text, start, end, SpanKind.FONT, style.font.family)
        apply(text, start, end, SpanKind.COLOR, style.color.toString())
        apply(text, start, end, SpanKind.HIGHLIGHT, if (style.highlight != NO_HIGHLIGHT) style.highlight.toString() else null)
    }

    private fun valueAt(text: Spanned, index: Int, kind: SpanKind): String? {
        for (span in text.getSpans(index, index + 1, InkSpan::class.java)) {
            if (span.kind == kind && text.getSpanStart(span) <= index && text.getSpanEnd(span) > index) return span.value
        }
        return null
    }

    /**
     * The style shown in the toolbar for a cursor/selection. For a cursor it is the style of
     * the character before it; for a selection, bold/italic/underline are on only when the
     * whole selection has them. Unformatted characters fall back to [base].
     */
    fun styleAt(text: Spanned, selStart: Int, selEnd: Int, base: Style): Style {
        if (text.isEmpty()) return base
        val a = min(selStart, selEnd).coerceIn(0, text.length)
        val b = max(selStart, selEnd).coerceIn(0, text.length)
        val probe = if (a == b) (if (a > 0) a - 1 else 0) else a
        val range = if (a == b) probe until probe + 1 else a until b
        fun all(kind: SpanKind) = range.all { valueAt(text, it, kind) != null }
        return Style(
            bold = all(SpanKind.BOLD),
            italic = all(SpanKind.ITALIC),
            underline = all(SpanKind.UNDERLINE),
            size = valueAt(text, probe, SpanKind.SIZE)?.toIntOrNull() ?: base.size,
            font = valueAt(text, probe, SpanKind.FONT)?.let { Font.of(it) } ?: base.font,
            color = valueAt(text, probe, SpanKind.COLOR)?.toIntOrNull() ?: base.color,
            highlight = valueAt(text, probe, SpanKind.HIGHLIGHT)?.toIntOrNull() ?: NO_HIGHLIGHT,
        )
    }

    /** Range of the whole paragraph(s) touched by [start, end). */
    fun paragraphRange(text: CharSequence, start: Int, end: Int): Pair<Int, Int> {
        var s = min(start, end).coerceIn(0, text.length)
        var e = max(start, end).coerceIn(0, text.length)
        while (s > 0 && text[s - 1] != '\n') s--
        while (e < text.length && text[e] != '\n') e++
        return s to e
    }
}
