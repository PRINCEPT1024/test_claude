package com.inknotes.app.ui

import android.app.DatePickerDialog
import android.content.Context
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.inknotes.app.R
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.PageHeader
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/**
 * Topic, date, header and footer of a note's pages. The Cornell template always shows the topic
 * and date; the header and footer switches add them to every other page style (A4 / Letter pages
 * and exported PDFs).
 */
object HeaderFooterDialog {

    fun show(context: Context, doc: NoteDocument, onChange: (PageHeader) -> Unit) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val h = doc.pageHeader
        val dateFormat = DateFormat.getDateInstance(DateFormat.MEDIUM)

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), 0)
        }
        fun label(res: Int) = TextView(context).apply {
            setText(res)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(10), 0, 0)
        }
        fun switch(res: Int, on: Boolean) = MaterialSwitch(context).apply {
            setText(res)
            isChecked = on
        }

        column.addView(label(R.string.header_topic))
        val topic = EditText(context).apply {
            setText(h.topic)
            hint = doc.title.ifBlank { context.getString(R.string.untitled) }
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        }
        column.addView(topic)

        column.addView(label(R.string.header_date))
        var dateMillis = h.dateMillis
        val dateRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val dateButton = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        val resetDate = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.header_date_reset)
        }
        fun refreshDate() {
            dateButton.text = dateFormat.format(Date(if (dateMillis > 0) dateMillis else doc.createdAt))
            resetDate.visibility = if (dateMillis > 0) View.VISIBLE else View.GONE
        }
        dateButton.setOnClickListener {
            val cal = Calendar.getInstance().apply { timeInMillis = if (dateMillis > 0) dateMillis else doc.createdAt }
            DatePickerDialog(context, { _, y, m, d ->
                dateMillis = Calendar.getInstance().apply { clear(); set(y, m, d, 12, 0) }.timeInMillis
                refreshDate()
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }
        resetDate.setOnClickListener { dateMillis = 0L; refreshDate() }
        refreshDate()
        dateRow.addView(dateButton)
        dateRow.addView(resetDate, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(8) })
        column.addView(dateRow)

        val showHeader = switch(R.string.header_show, h.showHeader)
        val showDate = switch(R.string.header_show_date, h.showDate)
        val showFooter = switch(R.string.footer_show, h.showFooter)
        val footerText = EditText(context).apply {
            setText(h.footerText)
            setHint(R.string.footer_text_hint)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        }
        val pageNumbers = switch(R.string.footer_page_numbers, h.pageNumbers)
        fun refreshEnabled() {
            showDate.isEnabled = showHeader.isChecked
            footerText.isEnabled = showFooter.isChecked
            pageNumbers.isEnabled = showFooter.isChecked
        }
        showHeader.setOnCheckedChangeListener { _, _ -> refreshEnabled() }
        showFooter.setOnCheckedChangeListener { _, _ -> refreshEnabled() }
        refreshEnabled()
        column.addView(View(context), LinearLayout.LayoutParams(1, dp(8)))
        column.addView(showHeader)
        column.addView(showDate)
        column.addView(showFooter)
        column.addView(footerText)
        column.addView(pageNumbers)
        column.addView(TextView(context).apply {
            setText(R.string.header_footer_note)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            alpha = 0.75f
            setPadding(0, dp(10), 0, dp(4))
        })

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.header_footer)
            .setView(ScrollView(context).apply { addView(column) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val next = PageHeader(
                    topic = topic.text.toString().trim(),
                    dateMillis = dateMillis,
                    showDate = showDate.isChecked,
                    showHeader = showHeader.isChecked,
                    showFooter = showFooter.isChecked,
                    footerText = footerText.text.toString().trim(),
                    pageNumbers = pageNumbers.isChecked,
                )
                if (next != h) onChange(next)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
