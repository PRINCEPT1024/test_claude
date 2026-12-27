package com.inknotes.app.ui

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.inknotes.app.R
import com.inknotes.app.model.Authors

/**
 * Naming a notebook, section or note when it is made (or edited): the name is required, the
 * author optional. An author too long for a book on the shelf also needs a short name, asked
 * for right there.
 */
object NameDialog {

    class Result(val name: String, val author: String, val authorShort: String)

    fun show(
        a: AppCompatActivity,
        title: CharSequence,
        nameHint: CharSequence,
        name: String = "",
        author: String = "",
        authorShort: String = "",
        withAuthor: Boolean = true,
        extra: View? = null,
        okText: CharSequence? = null,
        onCancel: () -> Unit = {},
        onOk: (Result) -> Unit,
    ) {
        var done = false
        val d = a.resources.displayMetrics.density
        fun field(hint: CharSequence, value: String, helper: CharSequence? = null): Pair<TextInputLayout, TextInputEditText> {
            val l = TextInputLayout(a).apply {
                this.hint = hint
                if (helper != null) helperText = helper
            }
            val e = TextInputEditText(l.context).apply {
                setText(value)
                isSingleLine = true
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            }
            l.addView(e)
            return l to e
        }
        val (nameL, nameE) = field(nameHint, name)
        val (authorL, authorE) = field(a.getString(R.string.author_optional), author)
        val (shortL, shortE) = field(
            a.getString(R.string.author_short), authorShort,
            a.getString(R.string.author_short_help, Authors.SHELF_MAX),
        )
        shortE.filters = arrayOf(android.text.InputFilter.LengthFilter(Authors.SHELF_MAX))
        val column = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            val p = (22 * d).toInt()
            setPadding(p, (8 * d).toInt(), p, 0)
            addView(nameL)
            if (withAuthor) {
                addView(authorL, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * d).toInt() })
                addView(shortL, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * d).toInt() })
            }
            if (extra != null) addView(extra)
        }
        val dialog = MaterialAlertDialogBuilder(a)
            .setTitle(title)
            .setView(column)
            .setPositiveButton(okText ?: a.getString(android.R.string.ok), null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnDismissListener { if (!done) onCancel() }

        fun needsShort() = withAuthor && Authors.needsShort(authorE.text.toString())
        fun refresh() {
            shortL.isVisible = needsShort()
            val ok = nameE.text.toString().isNotBlank() && (!needsShort() || shortE.text.toString().isNotBlank())
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = ok
        }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                nameL.error = null
                refresh()
            }
        }
        nameE.addTextChangedListener(watcher)
        authorE.addTextChangedListener(watcher)
        shortE.addTextChangedListener(watcher)
        dialog.setOnShowListener {
            refresh()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = nameE.text.toString().trim()
                if (n.isEmpty()) {
                    nameL.error = a.getString(R.string.name_required)
                    return@setOnClickListener
                }
                val au = if (withAuthor) authorE.text.toString().trim() else ""
                val sh = if (Authors.needsShort(au)) shortE.text.toString().trim() else ""
                done = true
                dialog.dismiss()
                onOk(Result(n, au, sh))
            }
            nameE.requestFocus()
            nameE.setSelection(nameE.text?.length ?: 0)
        }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
    }
}
