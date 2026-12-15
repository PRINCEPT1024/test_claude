package com.inknotes.app.export

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.ColorUtils
import com.inknotes.app.model.BookLayout
import kotlin.math.min
import kotlin.random.Random

/**
 * The pages a printed book adds around the notes: the cover, the table of contents and the
 * title pages of sections and chapters. Everything is in PDF points (1/72 inch).
 */
internal object BookPages {

    private const val MARGIN = 64f
    private const val CONTENTS_TOP = 150f
    private const val LINE = 22f

    private val INK = 0xFF262019.toInt()
    private val MUTED = 0xFF6F665A.toInt()
    private val GILT = 0xFFD9B44A.toInt()
    private val LABEL = 0xFFF3EAD3.toInt()

    /** Contents lines that fit on a page [h] pt tall. */
    fun contentsLinesPerPage(h: Float): Int = ((h - CONTENTS_TOP - MARGIN - 20f) / LINE).toInt().coerceAtLeast(5)

    private fun serif(size: Float, style: Int = Typeface.NORMAL, color: Int = INK, align: Paint.Align = Paint.Align.LEFT) =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SERIF, style)
            textSize = size
            this.color = color
            textAlign = align
        }

    /** [text] wrapped to [width], centred, shrunk from [size] until it fits in [maxLines]. */
    private fun block(text: String, width: Float, size: Float, minSize: Float, style: Int, color: Int, maxLines: Int): StaticLayout {
        var s = size
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        while (true) {
            val p = serif(s, style, color)
            val fits = words.all { p.measureText(it) <= width }
            val l = StaticLayout.Builder.obtain(text, 0, text.length, p, width.toInt().coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setHyphenationFrequency(if (s <= minSize) Layout.HYPHENATION_FREQUENCY_FULL else Layout.HYPHENATION_FREQUENCY_NONE)
                .build()
            val ok = fits && (0 until l.lineCount).none { l.getEllipsisCount(it) > 0 }
            if (ok || s <= minSize) return l
            s -= 1f
        }
    }

    private fun drawCentred(c: Canvas, l: StaticLayout, cx: Float, top: Float) {
        c.save()
        c.translate(cx - l.width / 2f, top)
        l.draw(c)
        c.restore()
    }

    /** A cloth-bound cover in the notebook's colour: gilt frames, a title label and the author. */
    fun cover(c: Canvas, w: Float, h: Float, book: PdfExporter.Book) {
        val base = book.color
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, w, h, ColorUtils.blendARGB(base, Color.WHITE, 0.10f), ColorUtils.blendARGB(base, Color.BLACK, 0.25f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null
        // Cloth grain: fine speckles, the same on every print.
        val rnd = Random(7)
        repeat(1400) {
            p.color = if (rnd.nextBoolean()) 0x14000000 else 0x0EFFFFFF
            c.drawCircle(rnd.nextFloat() * w, rnd.nextFloat() * h, 0.4f + rnd.nextFloat() * 0.6f, p)
        }
        // The spine's hinge on the left.
        p.color = ColorUtils.setAlphaComponent(Color.BLACK, 60)
        c.drawRect(0f, 0f, 22f, h, p)
        p.color = 0x22FFFFFF
        c.drawRect(22f, 0f, 24f, h, p)
        // Double gilt frame.
        p.style = Paint.Style.STROKE
        p.color = GILT
        p.strokeWidth = 2.2f
        c.drawRect(RectF(48f, 40f, w - 32f, h - 40f), p)
        p.strokeWidth = 0.8f
        c.drawRect(RectF(56f, 48f, w - 40f, h - 48f), p)
        p.style = Paint.Style.FILL
        // Title label.
        val labelW = (w - 48f - 32f) * 0.74f
        val cx = 48f + (w - 80f) / 2f
        val title = block(book.title, labelW - 40f, 34f, 18f, Typeface.BOLD, INK, 4)
        val authorText = if (book.author.isBlank()) null else book.labels.by.format(book.author.trim())
        val author = authorText?.let { block(it, labelW - 40f, 15f, 10f, Typeface.ITALIC, MUTED, 2) }
        val labelH = title.height + 56f + (author?.let { it.height + 14f } ?: 0f)
        val top = h * 0.30f
        val label = RectF(cx - labelW / 2f, top, cx + labelW / 2f, top + labelH)
        p.color = 0x55000000
        c.drawRoundRect(RectF(label).apply { offset(2f, 3f) }, 4f, 4f, p)
        p.color = LABEL
        c.drawRoundRect(label, 4f, 4f, p)
        p.style = Paint.Style.STROKE
        p.color = GILT
        p.strokeWidth = 1.2f
        c.drawRoundRect(RectF(label).apply { inset(6f, 6f) }, 2f, 2f, p)
        p.style = Paint.Style.FILL
        drawCentred(c, title, cx, label.top + 28f)
        author?.let { drawCentred(c, it, cx, label.top + 28f + title.height + 14f) }
        // A small gilt rule near the foot.
        p.color = GILT
        c.drawRect(cx - 40f, h - 110f, cx + 40f, h - 108.5f, p)
    }

    /** One page of the table of contents, with dotted leaders to the page numbers. */
    fun contents(c: Canvas, w: Float, h: Float, book: PdfExporter.Book, entries: List<BookLayout.Entry>, first: Boolean, folio: Int) {
        c.drawColor(Color.WHITE)
        if (first) {
            c.drawText(book.labels.contents, w / 2f, 100f, serif(26f, Typeface.BOLD, INK, Paint.Align.CENTER))
            val rule = Paint().apply { color = GILT }
            c.drawRect(w / 2f - 30f, 114f, w / 2f + 30f, 115.2f, rule)
        }
        var y = CONTENTS_TOP
        val numPaint = serif(11.5f, Typeface.NORMAL, INK, Paint.Align.RIGHT)
        val dots = serif(11.5f, Typeface.NORMAL, 0xFFB0A898.toInt())
        for (e in entries) {
            val indent = e.item.level * 18f
            val p = if (e.item.section) serif(12.5f, Typeface.BOLD) else serif(11.5f)
            val number = e.titlePage.toString()
            val numW = numPaint.measureText(number)
            val avail = w - 2 * MARGIN - indent - numW - 24f
            val text = TextUtils.ellipsize(e.item.title, p, avail, TextUtils.TruncateAt.END).toString()
            val x = MARGIN + indent
            c.drawText(text, x, y, p)
            // Leader dots from the end of the title to the number.
            val dotW = dots.measureText(". ")
            var dx = x + p.measureText(text) + 8f
            while (dx + dotW < w - MARGIN - numW - 6f) {
                c.drawText(".", dx, y, dots)
                dx += dotW
            }
            c.drawText(number, w - MARGIN, y, numPaint)
            y += LINE
        }
        c.drawText(folio.toString(), w / 2f, h - 16f, serif(9f, Typeface.NORMAL, MUTED, Paint.Align.CENTER))
    }

    /** The page before a section or a note: just its name, like a new chapter. */
    fun titlePage(c: Canvas, w: Float, h: Float, book: PdfExporter.Book, part: PdfExporter.Part, folio: Int) {
        c.drawColor(Color.WHITE)
        val cx = w / 2f
        val width = min(w - 2 * MARGIN, 420f)
        val gilt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GILT }
        if (part is PdfExporter.Part.Section) {
            c.drawText(book.labels.section.uppercase(), cx, h * 0.38f, serif(11f, Typeface.NORMAL, MUTED, Paint.Align.CENTER).apply { letterSpacing = 0.3f })
            val l = block(part.title, width, 30f, 16f, Typeface.BOLD, INK, 4)
            drawCentred(c, l, cx, h * 0.38f + 22f)
            c.drawRect(cx - 50f, h * 0.38f + 40f + l.height, cx + 50f, h * 0.38f + 41.5f + l.height, gilt)
        } else {
            val l = block(part.title, width, 26f, 14f, Typeface.NORMAL, INK, 5)
            val top = h * 0.40f - l.height / 2f
            // Small ornament above: a diamond between two rules.
            c.drawRect(cx - 44f, top - 26f, cx - 10f, top - 25f, gilt)
            c.drawRect(cx + 10f, top - 26f, cx + 44f, top - 25f, gilt)
            c.save(); c.rotate(45f, cx, top - 25.5f); c.drawRect(cx - 3.5f, top - 29f, cx + 3.5f, top - 22f, gilt); c.restore()
            drawCentred(c, l, cx, top)
        }
        c.drawText(folio.toString(), cx, h - 16f, serif(9f, Typeface.NORMAL, MUTED, Paint.Align.CENTER))
    }
}
