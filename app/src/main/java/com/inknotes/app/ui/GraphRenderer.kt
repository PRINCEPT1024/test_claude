package com.inknotes.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import com.inknotes.app.model.MathEngine
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Draws y = f(x) on squared paper, with axes, grid numbers and a caption. */
object GraphRenderer {

    fun render(f: MathEngine.Node, caption: String, degrees: Boolean, w: Int = 1200, h: Int = 900, x0: Double = -10.0, x1: Double = 10.0): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val segments = MathEngine.sample(f, x0, x1, 800, degrees)
        val (y0, y1) = MathEngine.yRange(segments)
        val pad = 48f
        val top = 70f
        val plotW = w - 2 * pad
        val plotH = h - top - pad
        fun sx(x: Double) = (pad + (x - x0) / (x1 - x0) * plotW).toFloat()
        fun sy(y: Double) = (top + (y1 - y) / (y1 - y0) * plotH).toFloat()

        val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xE3, 0xE8, 0xF0); strokeWidth = 2f }
        val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x45, 0x4B, 0x57); strokeWidth = 3f }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x5D, 0x62, 0x70); textSize = 24f }
        val curve = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0x1E, 0x63, 0xD6); strokeWidth = 5f; style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
        }
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0x1C, 0x1D, 0x21); textSize = 38f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        c.save()
        c.clipRect(pad, top, pad + plotW, top + plotH)
        val xs = MathEngine.niceStep(x1 - x0)
        var gx = ceil(x0 / xs) * xs
        while (gx <= x1) { c.drawLine(sx(gx), top, sx(gx), top + plotH, grid); gx += xs }
        val ys = MathEngine.niceStep(y1 - y0)
        var gy = ceil(y0 / ys) * ys
        while (gy <= y1) { c.drawLine(pad, sy(gy), pad + plotW, sy(gy), grid); gy += ys }
        val axisY = sy(0.0).coerceIn(top, top + plotH)
        val axisX = sx(0.0).coerceIn(pad, pad + plotW)
        c.drawLine(pad, axisY, pad + plotW, axisY, axis)
        c.drawLine(axisX, top, axisX, top + plotH, axis)
        for (seg in segments) {
            val path = Path()
            seg.forEachIndexed { i, (x, y) ->
                val px = sx(x)
                val py = sy(y).coerceIn(top - plotH, top + 2 * plotH)
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            c.drawPath(path, curve)
        }
        c.restore()

        // Grid numbers along the axes (skipping 0, where the axes cross).
        label.textAlign = Paint.Align.CENTER
        gx = ceil(x0 / xs) * xs
        while (gx <= x1) {
            if (abs(gx) > xs / 2) c.drawText(MathEngine.fmt(gx), sx(gx), (axisY + 28f).coerceAtMost(top + plotH + 30f), label)
            gx += xs
        }
        label.textAlign = Paint.Align.RIGHT
        gy = floor(y1 / ys) * ys
        while (gy >= y0) {
            if (abs(gy) > ys / 2) c.drawText(MathEngine.fmt(gy), (axisX - 8f).coerceAtLeast(pad + 40f), sy(gy) + 8f, label)
            gy -= ys
        }
        c.drawText(caption, pad, 48f, title)
        return bmp
    }
}
