package com.inknotes.app.ui

import android.content.Context
import android.graphics.Canvas
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import com.inknotes.app.R
import com.inknotes.app.canvas.ShapePainter
import com.inknotes.app.model.ShapeKind
import com.inknotes.app.model.ShapeStyle

/** Bottom sheet with a grid of the basic shapes; tapping one calls [onPick]. */
class ShapePickerDialog(context: Context, private val onPick: (ShapeKind) -> Unit) : BottomSheetDialog(context) {

    private val density = context.resources.displayMetrics.density

    init {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * density).toInt()
            setPadding(pad, pad, pad, pad * 2)
        }
        root.addView(TextView(context).apply {
            setText(R.string.choose_shape)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(0, 0, 0, (12 * density).toInt())
        })
        val columns = if (context.resources.configuration.screenWidthDp >= 600) 6 else 4
        val grid = GridLayout(context).apply { columnCount = columns }
        for (kind in ShapeKind.entries) grid.addView(cell(kind))
        root.addView(grid)
        setContentView(root)
    }

    private fun cell(kind: ShapeKind): View {
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = (8 * density).toInt()
            setPadding(pad, pad, pad, pad)
            isClickable = true
            isFocusable = true
            val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            background = ta.getDrawable(0)
            ta.recycle()
            contentDescription = context.getString(labelOf(kind))
            setOnClickListener {
                onPick(kind)
                dismiss()
            }
        }
        val size = (52 * density).toInt()
        cell.addView(ShapePreviewView(context, kind), LinearLayout.LayoutParams(size, size))
        cell.addView(TextView(context).apply {
            setText(labelOf(kind))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            maxLines = 2
        })
        cell.layoutParams = GridLayout.LayoutParams(
            GridLayout.spec(GridLayout.UNDEFINED),
            GridLayout.spec(GridLayout.UNDEFINED, 1f),
        ).apply { width = 0 }
        return cell
    }

    /** Draws one shape as an icon. */
    private class ShapePreviewView(context: Context, private val kind: ShapeKind) : View(context) {
        private val painter = ShapePainter()
        private val density = context.resources.displayMetrics.density
        private val style: ShapeStyle by lazy {
            val line = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
            val accent = MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary)
            ShapeStyle(
                outlineColor = line,
                outlineWidth = 2f * density,
                fillColor = ColorUtils.setAlphaComponent(accent, 0x40),
            )
        }

        override fun onDraw(canvas: Canvas) {
            val inset = 4f * density
            val w = width - 2 * inset
            val h = height - 2 * inset
            canvas.save()
            canvas.translate(inset, inset)
            painter.draw(canvas, kind, w, h, style)
            canvas.restore()
        }
    }

    companion object {
        fun labelOf(kind: ShapeKind): Int = when (kind) {
            ShapeKind.RECTANGLE -> R.string.shape_rectangle
            ShapeKind.ROUNDED_RECT -> R.string.shape_rounded_rect
            ShapeKind.ELLIPSE -> R.string.shape_ellipse
            ShapeKind.TRIANGLE -> R.string.shape_triangle
            ShapeKind.RIGHT_TRIANGLE -> R.string.shape_right_triangle
            ShapeKind.DIAMOND -> R.string.shape_diamond
            ShapeKind.PARALLELOGRAM -> R.string.shape_parallelogram
            ShapeKind.PENTAGON -> R.string.shape_pentagon
            ShapeKind.HEXAGON -> R.string.shape_hexagon
            ShapeKind.STAR -> R.string.shape_star
            ShapeKind.LINE -> R.string.shape_line
            ShapeKind.ARROW -> R.string.shape_arrow
        }
    }
}
