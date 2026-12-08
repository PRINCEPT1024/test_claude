package com.inknotes.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.inknotes.app.R
import com.inknotes.app.canvas.NoteRenderer
import com.inknotes.app.model.DarkInk
import com.inknotes.app.model.PageBackground
import com.inknotes.app.model.PaperColors

/**
 * Lets the user pick the page colour. Each swatch is a little sheet of paper with the note's
 * current ruling, so the choice looks the way the page will.
 */
object PaperColorDialog {

    fun show(context: Context, current: Int, pattern: PageBackground, dark: Boolean, onPick: (Int) -> Unit) {
        val density = context.resources.displayMetrics.density
        val names = context.resources.getStringArray(R.array.paper_color_names)
        val columns = if (context.resources.configuration.screenWidthDp >= 600) 6 else 4
        val grid = GridLayout(context).apply {
            columnCount = columns
            val pad = (12 * density).toInt()
            setPadding(pad, pad, pad, 0)
        }
        var dialog: AlertDialog? = null
        PaperColors.ALL.forEachIndexed { i, color ->
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                val pad = (6 * density).toInt()
                setPadding(pad, pad, pad, pad)
                isClickable = true
                isFocusable = true
                val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = ta.getDrawable(0)
                ta.recycle()
                contentDescription = names.getOrNull(i)
                setOnClickListener {
                    onPick(color)
                    dialog?.dismiss()
                }
            }
            val size = (52 * density).toInt()
            cell.addView(PaperSwatch(context, color, pattern, color == current, dark), LinearLayout.LayoutParams(size, size))
            cell.addView(TextView(context).apply {
                text = names.getOrNull(i) ?: ""
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                maxLines = 1
            })
            cell.layoutParams = GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED),
                GridLayout.spec(GridLayout.UNDEFINED, 1f),
            ).apply { width = 0 }
            grid.addView(cell)
        }
        dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.page_color)
            .setView(grid)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** A small sheet of paper in [color], ruled like the note; ringed when [selected]. */
    private class PaperSwatch(
        context: Context, color: Int, private val pattern: PageBackground, private val selected: Boolean,
        dark: Boolean,
    ) : View(context) {
        /** Shown as it will look: dark pages show the dark version of the colour. */
        private val shown = if (dark) DarkInk.paper(color) else color
        private val d = context.resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = shown }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1f * d
            this.color = if (dark) Color.argb(90, 255, 255, 255) else Color.argb(70, 0, 0, 0)
        }
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1f * d; this.color = NoteRenderer.lineColorFor(shown)
        }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 1f * d; this.color = NoteRenderer.lineColorFor(shown)
        }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3f * d; this.color = Color.rgb(0x1E, 0x88, 0xE5)
        }
        private val check = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.5f * d; strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND; this.color = Color.rgb(0x1E, 0x88, 0xE5)
        }
        private val r = RectF()

        override fun onDraw(canvas: Canvas) {
            val inset = 5f * d
            r.set(inset, inset, width - inset, height - inset)
            val corner = 8f * d
            canvas.drawRoundRect(r, corner, corner, fill)
            canvas.save()
            canvas.clipRect(r)
            val step = r.height() / 4f
            when (pattern) {
                PageBackground.PLAIN -> Unit
                PageBackground.RULED -> for (i in 1..3) canvas.drawLine(r.left, r.top + i * step, r.right, r.top + i * step, line)
                PageBackground.GRID -> for (i in 1..3) {
                    canvas.drawLine(r.left, r.top + i * step, r.right, r.top + i * step, line)
                    canvas.drawLine(r.left + i * step, r.top, r.left + i * step, r.bottom, line)
                }
                PageBackground.DOTS -> for (i in 1..3) for (j in 1..3) {
                    canvas.drawCircle(r.left + i * step, r.top + j * step, 1.5f * d, line)
                }
                PageBackground.TODO -> for (i in 1..3) {
                    val y = r.top + i * step
                    canvas.drawLine(r.left, y, r.right, y, line)
                    val b = step * 0.45f
                    canvas.drawRect(r.left + 4f * d, y - step / 2f - b / 2f, r.left + 4f * d + b, y - step / 2f + b / 2f, outline)
                }
                PageBackground.CORNELL -> {
                    val head = r.top + step * 0.7f
                    val foot = r.bottom - step
                    canvas.drawLine(r.left, head, r.right, head, line)
                    canvas.drawLine(r.left, foot, r.right, foot, line)
                    canvas.drawLine(r.left + r.width() * 0.3f, head, r.left + r.width() * 0.3f, foot, line)
                }
                PageBackground.PLANNER -> {
                    canvas.drawLine(r.centerX(), r.top + step * 0.6f, r.centerX(), r.bottom, line)
                    for (i in 1..3) canvas.drawLine(r.left, r.top + i * step * 0.95f, r.right, r.top + i * step * 0.95f, line)
                }
                PageBackground.MUSIC -> for (k in 0..1) for (j in 0 until 5) {
                    val y = r.top + step * 0.6f + k * step * 1.7f + j * step * 0.22f
                    canvas.drawLine(r.left + 3f * d, y, r.right - 3f * d, y, line)
                }
            }
            canvas.restore()
            canvas.drawRoundRect(r, corner, corner, edge)
            if (selected) {
                r.inset(-3f * d, -3f * d)
                canvas.drawRoundRect(r, corner + 3f * d, corner + 3f * d, ring)
                val cx = width / 2f
                val cy = height / 2f
                val s = 7f * d
                canvas.drawLine(cx - s, cy, cx - s * 0.3f, cy + s * 0.7f, check)
                canvas.drawLine(cx - s * 0.3f, cy + s * 0.7f, cx + s, cy - s * 0.6f, check)
            }
        }
    }
}
