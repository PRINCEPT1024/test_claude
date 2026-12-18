package com.inknotes.app.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.inknotes.app.R
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.model.Flashcard
import com.inknotes.app.model.Grade
import com.inknotes.app.model.Srs
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Flashcard review: question, answer, and a rating that schedules the next review (spaced repetition). */
object StudyDialogs {

    private fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    private fun column(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(c, 24), dp(c, 12), dp(c, 24), dp(c, 4))
    }

    private fun text(c: Context, style: Int, selectable: Boolean = false): TextView = TextView(c).apply {
        setTextAppearance(style)
        setTextIsSelectable(selectable)
        setLineSpacing(dp(c, 3).toFloat(), 1f)
    }

    private val TITLE = com.google.android.material.R.style.TextAppearance_Material3_TitleLarge
    private val BODY = com.google.android.material.R.style.TextAppearance_Material3_BodyLarge
    private val SMALL = com.google.android.material.R.style.TextAppearance_Material3_BodyMedium
    private val LABEL = com.google.android.material.R.style.TextAppearance_Material3_LabelLarge

    // ---------------------------------------------------------------- flashcard review

    /**
     * Go through [cards] one at a time: show the question, reveal the answer, rate it. Each rating
     * is saved straight away; cards rated "Again" come back at the end of the session.
     */
    fun review(activity: AppCompatActivity, repo: NoteRepository, cards: List<Flashcard>, title: String, onClosed: () -> Unit = {}) {
        if (cards.isEmpty()) {
            MaterialAlertDialogBuilder(activity).setTitle(title).setMessage(R.string.cards_none_due)
                .setPositiveButton(android.R.string.ok, null).setOnDismissListener { onClosed() }.show()
            return
        }
        val c = activity
        val queue = ArrayDeque(cards)
        var reviewed = 0
        var current: Flashcard? = null

        val counter = text(c, SMALL)
        val front = text(c, TITLE, selectable = true).apply { setPadding(0, dp(c, 12), 0, dp(c, 12)) }
        val divider = View(c).apply { setBackgroundColor(0x33808080) }
        val back = text(c, BODY, selectable = true).apply { setPadding(0, dp(c, 12), 0, dp(c, 8)) }
        val show = MaterialButton(c).apply { setText(R.string.cards_show) }
        val grades = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        val names = mapOf(Grade.AGAIN to R.string.cards_again, Grade.HARD to R.string.cards_hard, Grade.GOOD to R.string.cards_good, Grade.EASY to R.string.cards_easy)
        val buttons = Grade.entries.associateWith { g ->
            MaterialButton(c, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                isAllCaps = false
                maxLines = 2
                setPadding(dp(c, 2), paddingTop, dp(c, 2), paddingBottom)
                grades.addView(this, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(c, 2); marginEnd = dp(c, 2)
                })
            }
        }
        val body = column(c).apply {
            addView(counter)
            addView(front)
            addView(divider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 1)))
            addView(back)
            addView(show, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(grades, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(c)
            .setTitle(title)
            .setView(ScrollView(c).apply { addView(body) })
            .setPositiveButton(R.string.cards_close, null)
            .setNeutralButton(R.string.cards_delete, null)
            .setOnDismissListener { onClosed() }
            .create()

        fun next() {
            current = queue.removeFirstOrNull()
            val card = current
            if (card == null) {
                counter.text = ""
                front.text = c.getString(R.string.cards_done, reviewed)
                back.isVisible = false; divider.isVisible = false; show.isVisible = false; grades.isVisible = false
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.isVisible = false
                return
            }
            counter.text = c.resources.getQuantityString(R.plurals.cards_left, queue.size + 1, queue.size + 1)
            front.text = card.front
            back.text = card.back
            back.isVisible = false; divider.isVisible = false; grades.isVisible = false
            show.isVisible = true
            val now = System.currentTimeMillis()
            for ((g, b) in buttons) b.text = c.getString(R.string.cards_grade_label, c.getString(names.getValue(g)), Srs.label(card, g, now))
        }
        show.setOnClickListener {
            back.isVisible = true; divider.isVisible = true; grades.isVisible = true; show.isVisible = false
        }
        for ((g, b) in buttons) b.setOnClickListener {
            val card = current ?: return@setOnClickListener
            val updated = Srs.review(card, g, System.currentTimeMillis())
            reviewed++
            if (g == Grade.AGAIN) queue.addLast(updated)
            c.lifecycleScope.launch { withContext(repo.dispatcher) { repo.updateDeck { it.put(updated) } } }
            next()
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val card = current ?: return@setOnClickListener
                MaterialAlertDialogBuilder(c).setMessage(R.string.cards_delete_confirm)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        c.lifecycleScope.launch { withContext(repo.dispatcher) { repo.updateDeck { it.remove(card.id) } } }
                        queue.removeAll { it.id == card.id }
                        next()
                    }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
            next()
        }
        dialog.show()
    }
}
