package com.inknotes.app.text

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Spannable
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.text.style.ReplacementSpan
import android.text.style.StrikethroughSpan
import com.inknotes.app.model.TextLists
import kotlin.math.roundToInt

/** Display-only spans for lists; never saved (they aren't [InkSpan]s). */
interface ListDecorSpan

/** Draws a list checkbox in place of its marker character. */
class CheckboxSpan(val checked: Boolean) : ReplacementSpan(), ListDecorSpan {
    private val box = RectF()
    private val tick = Path()

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        return width(paint.textSize)
    }

    override fun draw(
        canvas: Canvas, text: CharSequence?, start: Int, end: Int,
        x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        val size = paint.textSize
        val side = size * 0.72f
        val left = x + (width(size) - side) / 2f
        // Sit on the baseline like a capital letter.
        val b = y.toFloat() + size * 0.02f
        box.set(left, b - side, left + side, b)
        val oldStyle = paint.style
        val oldWidth = paint.strokeWidth
        val oldCap = paint.strokeCap
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = size * 0.075f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        canvas.drawRoundRect(box, side * 0.18f, side * 0.18f, paint)
        if (checked) {
            tick.rewind()
            tick.moveTo(box.left + side * 0.2f, box.top + side * 0.52f)
            tick.lineTo(box.left + side * 0.42f, box.top + side * 0.74f)
            tick.lineTo(box.left + side * 0.82f, box.top + side * 0.26f)
            paint.strokeWidth = size * 0.1f
            canvas.drawPath(tick, paint)
        }
        paint.style = oldStyle
        paint.strokeWidth = oldWidth
        paint.strokeCap = oldCap
    }

    companion object {
        fun width(textSize: Float): Int = (textSize * 0.95f).roundToInt()
    }
}

private class DoneSpan : StrikethroughSpan(), ListDecorSpan

private class HangingIndent(rest: Int) : LeadingMarginSpan.Standard(0, rest), ListDecorSpan

object ListDecor {

    /**
     * (Re)apply list decorations: checkboxes drawn as boxes, ticked items struck through, and
     * wrapped lines of an item indented past its marker. [paint] has the box's base text
     * size and font.
     */
    fun decorate(text: Spannable, paint: TextPaint) {
        for (s in text.getSpans(0, text.length, ListDecorSpan::class.java)) text.removeSpan(s)
        if (!TextLists.hasAny(text)) return
        val measure = TextPaint(paint)
        var ls = 0
        while (ls <= text.length) {
            var le = ls
            while (le < text.length && text[le] != '\n') le++
            val kind = TextLists.kindAt(text, ls)
            if (kind != null) {
                val size = text.getSpans(ls, ls + 1, InkSizeSpan::class.java).lastOrNull()?.px?.toFloat()
                    ?: paint.textSize
                measure.textSize = size
                val indent = if (kind == TextLists.Kind.BULLET) {
                    measure.measureText(kind.prefix)
                } else {
                    text.setSpan(CheckboxSpan(kind == TextLists.Kind.CHECKED), ls, ls + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    CheckboxSpan.width(size) + measure.measureText(" ")
                }
                val paraEnd = if (le < text.length) le + 1 else le
                text.setSpan(HangingIndent(indent.roundToInt()), ls, paraEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (kind == TextLists.Kind.CHECKED && le > ls + kind.prefix.length) {
                    text.setSpan(DoneSpan(), ls + kind.prefix.length, le, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            if (le >= text.length) break
            ls = le + 1
        }
    }
}
