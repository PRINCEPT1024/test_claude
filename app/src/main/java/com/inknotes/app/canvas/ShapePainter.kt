package com.inknotes.app.canvas

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.inknotes.app.model.DarkInk
import com.inknotes.app.model.LineStyle
import com.inknotes.app.model.ShapeGeometry
import com.inknotes.app.model.ShapeItem
import com.inknotes.app.model.ShapeKind
import com.inknotes.app.model.ShapeStyle
import kotlin.math.max

/** Draws shapes (vector, so they stay sharp at any zoom and in PDFs). Not thread-safe. */
class ShapePainter {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val head = Path()
    private val rect = RectF()

    /** [dark]: draw with brightness-inverted colours (dark pages). */
    fun draw(canvas: Canvas, s: ShapeItem, dark: Boolean = false) {
        canvas.save()
        if (s.rotation != 0f) canvas.rotate(s.rotation, s.x + s.width / 2f, s.y + s.height / 2f)
        canvas.translate(s.x, s.y)
        val st = s.style
        val style = if (!dark) st else st.copy(
            outlineColor = DarkInk.map(st.outlineColor),
            fillColor = if (st.hasFill) DarkInk.map(st.fillColor) else ShapeStyle.NO_FILL,
        )
        draw(canvas, s.kind, s.width, s.height, style)
        canvas.restore()
    }

    /** Draw [kind] filling the box (0, 0, w, h). */
    fun draw(canvas: Canvas, kind: ShapeKind, w: Float, h: Float, style: ShapeStyle) {
        val st = style.effectiveFor(kind)
        configureLine(st)
        if (kind.isLine) {
            drawLine(canvas, kind, w, h, st)
            return
        }
        buildOutline(kind, w, h, path)
        if (st.hasFill) {
            fillPaint.color = st.fillColor
            canvas.drawPath(path, fillPaint)
        }
        if (st.outline) canvas.drawPath(path, linePaint)
    }

    private fun configureLine(st: ShapeStyle) {
        val w = max(0.5f, st.outlineWidth)
        linePaint.color = st.outlineColor
        linePaint.strokeWidth = w
        linePaint.strokeMiter = 4f
        when (st.lineStyle) {
            LineStyle.SOLID -> {
                linePaint.pathEffect = null
                linePaint.strokeCap = Paint.Cap.ROUND
                linePaint.strokeJoin = Paint.Join.MITER
            }
            LineStyle.DASHED -> {
                linePaint.pathEffect = DashPathEffect(floatArrayOf(w * 3f + 4f, w * 2f + 4f), 0f)
                linePaint.strokeCap = Paint.Cap.BUTT
                linePaint.strokeJoin = Paint.Join.MITER
            }
            LineStyle.DOTTED -> {
                // Zero-length dashes with round caps draw as dots.
                linePaint.pathEffect = DashPathEffect(floatArrayOf(0f, w * 2f + 2f), 0f)
                linePaint.strokeCap = Paint.Cap.ROUND
                linePaint.strokeJoin = Paint.Join.ROUND
            }
        }
    }

    private fun drawLine(canvas: Canvas, kind: ShapeKind, w: Float, h: Float, st: ShapeStyle) {
        val y = h / 2f
        if (kind == ShapeKind.ARROW) {
            val len = ShapeGeometry.arrowHead(w, st.outlineWidth)
            val half = len * 0.5f
            canvas.drawLine(0f, y, w - len * 0.6f, y, linePaint)
            head.rewind()
            head.moveTo(w, y)
            head.lineTo(w - len, y - half)
            head.lineTo(w - len, y + half)
            head.close()
            headPaint.color = st.outlineColor
            canvas.drawPath(head, headPaint)
        } else {
            canvas.drawLine(0f, y, w, y, linePaint)
        }
    }

    /** Closed outline of a (non-line) shape in the box (0, 0, w, h). */
    fun buildOutline(kind: ShapeKind, w: Float, h: Float, out: Path) {
        out.rewind()
        when (kind) {
            ShapeKind.ELLIPSE -> {
                rect.set(0f, 0f, w, h)
                out.addOval(rect, Path.Direction.CW)
            }
            ShapeKind.ROUNDED_RECT -> {
                rect.set(0f, 0f, w, h)
                val r = ShapeGeometry.cornerRadius(w, h)
                out.addRoundRect(rect, r, r, Path.Direction.CW)
            }
            else -> {
                val pts = ShapeGeometry.polygon(kind) ?: return
                out.moveTo(pts[0] * w, pts[1] * h)
                for (i in 2 until pts.size step 2) out.lineTo(pts[i] * w, pts[i + 1] * h)
                out.close()
            }
        }
    }
}
