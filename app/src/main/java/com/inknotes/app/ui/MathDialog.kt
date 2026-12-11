package com.inknotes.app.ui

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.inknotes.app.R
import com.inknotes.app.model.MathEngine
import com.inknotes.app.model.Units

/**
 * Solve handwritten maths: shows what was read (editable, to fix misread symbols), the answer
 * with its working, and offers to write the answer into the note or draw a graph.
 */
object MathDialog {

    fun show(
        context: Context,
        recognised: String,
        onInsertText: (String) -> Unit,
        onInsertGraph: (MathEngine.Node, String, Boolean) -> Unit,
    ) {
        val d = context.resources.displayMetrics.density
        val pad = (20 * d).toInt()
        var degrees = true
        var current: MathEngine.Result? = null
        var conversion: Units.Conversion? = null

        val inputLayout = TextInputLayout(context).apply { hint = context.getString(R.string.math_input_hint) }
        val input = TextInputEditText(inputLayout.context).apply {
            setText(recognised.replace('\n', ' '))
            typeface = Typeface.MONOSPACE
        }
        inputLayout.addView(input)
        val angle = MaterialButtonToggleGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
            val deg = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                id = R.id.math_deg; text = context.getString(R.string.math_degrees)
            }
            val rad = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                id = R.id.math_rad; text = context.getString(R.string.math_radians)
            }
            addView(deg); addView(rad)
            check(R.id.math_deg)
        }
        val answer = TextView(context).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
            setTextIsSelectable(true)
            setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
        }
        val steps = TextView(context).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            setTextIsSelectable(true)
            setLineSpacing(4 * d, 1f)
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * d).toInt(), pad, 0)
            addView(inputLayout)
            addView(angle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8 * d).toInt()
            })
            addView(answer)
            addView(steps)
        }
        val scroll = ScrollView(context).apply { addView(body) }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.math_title)
            .setView(scroll)
            .setPositiveButton(R.string.math_insert, null)
            .setNeutralButton(R.string.math_graph, null)
            .setNegativeButton(R.string.close, null)
            .create()

        fun update() {
            val text = input.text?.toString().orEmpty()
            conversion = Units.parse(text)
            current = null
            val conv = conversion
            if (conv != null) {
                answer.text = conv.answer
                steps.text = conv.steps.joinToString("\n")
            } else {
                try {
                    val r = MathEngine.solve(text, degrees)
                    current = r
                    answer.text = r.answer
                    steps.text = context.getString(R.string.math_working) + "\n" + r.steps.joinToString("\n")
                } catch (e: Exception) {
                    answer.text = context.getString(R.string.math_unreadable)
                    steps.text = (e as? MathEngine.ParseException)?.message ?: context.getString(R.string.math_help)
                }
            }
            angle.isVisible = conv == null && Regex("sin|cos|tan").containsMatchIn(text.lowercase())
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.isEnabled = conv != null || current != null
            dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL)?.isVisible = current?.graph != null
        }

        angle.addOnButtonCheckedListener { _, id, checked ->
            if (checked) { degrees = id == R.id.math_deg; update() }
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = update()
        })
        dialog.setOnShowListener {
            update()
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val conv = conversion
                val text = conv?.answer ?: current?.insertText ?: return@setOnClickListener
                onInsertText(text)
                dialog.dismiss()
            }
            dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                val r = current ?: return@setOnClickListener
                val g = r.graph ?: return@setOnClickListener
                onInsertGraph(g, r.answer.removePrefix("= "), degrees)
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
