package com.inknotes.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.InputType
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.HtmlCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.inknotes.app.R
import com.inknotes.app.ai.StudyTools
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.model.Flashcard
import com.inknotes.app.model.Grade
import com.inknotes.app.model.Srs
import com.inknotes.app.model.StudyAi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Dialogs of the study tools: API key, progress, flashcard review, quiz and "Ask my notes". */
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

    // ---------------------------------------------------------------- API key

    /** Ask for (or change) the Claude API key; [onSaved] runs once a key is stored. */
    fun apiKey(context: Context, onSaved: () -> Unit = {}) {
        val body = column(context)
        val info = text(context, SMALL).apply {
            text = HtmlCompat.fromHtml(context.getString(R.string.ai_key_info), HtmlCompat.FROM_HTML_MODE_COMPACT)
            movementMethod = LinkMovementMethod.getInstance()
        }
        val layout = TextInputLayout(context).apply {
            hint = context.getString(R.string.ai_key_hint)
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val input = TextInputEditText(layout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
            setText(StudyTools.apiKey(context).orEmpty())
        }
        layout.addView(input)
        body.addView(info)
        body.addView(layout, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 12) })
        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.ai_key_title)
            .setView(ScrollView(context).apply { addView(body) })
            .setPositiveButton(R.string.save) { _, _ ->
                val key = input.text?.toString()?.trim().orEmpty()
                StudyTools.setApiKey(context, key)
                if (key.isNotEmpty()) onSaved()
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (StudyTools.apiKey(context) != null) builder.setNeutralButton(R.string.ai_key_remove) { _, _ -> StudyTools.setApiKey(context, null) }
        builder.show()
    }

    // ---------------------------------------------------------------- running a request

    /**
     * Run [work] with a "Thinking…" dialog (Cancel stops it), then hand the result to [onResult].
     * Asks for the API key first if there is none. Failures are explained in a dialog.
     */
    fun <T> runAi(activity: AppCompatActivity, message: Int, work: suspend () -> T, onResult: (T) -> Unit) {
        if (StudyTools.apiKey(activity) == null) {
            apiKey(activity) { runAi(activity, message, work, onResult) }
            return
        }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 24), dp(activity, 20), dp(activity, 24), dp(activity, 8))
            addView(ProgressBar(activity))
            addView(text(activity, BODY).apply {
                setText(message)
                setPadding(dp(activity, 16), 0, 0, 0)
            })
        }
        var dialog: AlertDialog? = null
        val job = activity.lifecycleScope.launch {
            try {
                val result = work()
                dialog?.dismiss()
                onResult(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                dialog?.dismiss()
                showError(activity, e)
            }
        }
        dialog = MaterialAlertDialogBuilder(activity)
            .setView(row)
            .setNegativeButton(android.R.string.cancel) { _, _ -> job.cancel() }
            .setCancelable(false)
            .show()
        if (job.isCompleted) dialog.dismiss()
    }

    fun showError(activity: AppCompatActivity, e: Throwable) {
        if (activity.isFinishing) return
        val b = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ai_err_title)
            .setMessage(StudyTools.message(activity, e))
            .setPositiveButton(android.R.string.ok, null)
        if ((e as? com.inknotes.app.ai.ClaudeClient.AiException)?.kind == com.inknotes.app.ai.ClaudeClient.AiException.Kind.BAD_KEY) {
            b.setNeutralButton(R.string.ai_key_title) { _, _ -> apiKey(activity) }
        }
        b.show()
    }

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

    // ---------------------------------------------------------------- quiz

    /** A multiple-choice quiz; at the end, questions answered wrongly can become flashcards. */
    fun quiz(activity: AppCompatActivity, questions: List<StudyAi.Question>, title: String, onAddMissed: (List<StudyAi.Question>) -> Unit) {
        val c = activity
        if (questions.isEmpty()) {
            MaterialAlertDialogBuilder(c).setTitle(title).setMessage(R.string.quiz_empty).setPositiveButton(android.R.string.ok, null).show()
            return
        }
        var index = 0
        var score = 0
        val missed = ArrayList<StudyAi.Question>()
        val good = Color.rgb(0x2E, 0x7D, 0x32)
        val bad = Color.rgb(0xC6, 0x28, 0x28)

        val counter = text(c, SMALL)
        val question = text(c, TITLE, selectable = true).apply { setPadding(0, dp(c, 8), 0, dp(c, 8)) }
        val options = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val explanation = text(c, SMALL, selectable = true).apply { setPadding(0, dp(c, 8), 0, 0) }
        val nextButton = MaterialButton(c).apply { setText(R.string.quiz_next) }
        val body = column(c).apply {
            addView(counter); addView(question); addView(options); addView(explanation)
            addView(nextButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(c, 8) })
        }
        val dialog = MaterialAlertDialogBuilder(c)
            .setTitle(title)
            .setView(ScrollView(c).apply { addView(body) })
            .setPositiveButton(R.string.cards_close, null)
            .create()

        fun finish() {
            counter.text = ""
            question.text = c.getString(R.string.quiz_score, score, questions.size)
            options.removeAllViews()
            explanation.isVisible = false
            if (missed.isEmpty()) {
                nextButton.isVisible = false
            } else {
                nextButton.isVisible = true
                nextButton.text = c.resources.getQuantityString(R.plurals.quiz_add_missed, missed.size, missed.size)
                nextButton.setOnClickListener {
                    onAddMissed(missed.toList())
                    nextButton.isVisible = false
                }
            }
        }

        fun show() {
            if (index >= questions.size) { finish(); return }
            val q = questions[index]
            counter.text = c.getString(R.string.quiz_counter, index + 1, questions.size)
            question.text = q.question
            explanation.isVisible = false
            nextButton.isVisible = false
            options.removeAllViews()
            val views = q.options.mapIndexed { i, opt ->
                MaterialButton(c, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = opt
                    isAllCaps = false
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    tag = i
                }
            }
            for (b in views) {
                options.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                b.setOnClickListener {
                    val chosen = b.tag as Int
                    if (chosen == q.answer) score++ else missed += q
                    for (v in views) {
                        v.isEnabled = false
                        val i = v.tag as Int
                        val color = when {
                            i == q.answer -> good
                            i == chosen -> bad
                            else -> null
                        }
                        if (color != null) {
                            v.strokeColor = ColorStateList.valueOf(color)
                            v.setTextColor(color)
                            v.strokeWidth = dp(c, 2)
                        }
                    }
                    explanation.text = (if (chosen == q.answer) c.getString(R.string.quiz_right) else c.getString(R.string.quiz_wrong)) +
                        if (q.explanation.isNotBlank()) " " + q.explanation else ""
                    explanation.isVisible = true
                    nextButton.setText(if (index + 1 < questions.size) R.string.quiz_next else R.string.quiz_finish)
                    nextButton.isVisible = true
                }
            }
            nextButton.setOnClickListener { index++; show() }
        }
        dialog.setOnShowListener { show() }
        dialog.show()
    }

    // ---------------------------------------------------------------- ask my notes

    /** "Ask my notes": a question box, the answer, and buttons to open the notes it came from. */
    fun ask(activity: AppCompatActivity, tools: StudyTools, openNote: (String) -> Unit) {
        val c = activity
        val layout = TextInputLayout(c).apply { hint = c.getString(R.string.ai_ask_hint) }
        val input = TextInputEditText(layout.context).apply {
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 4
        }
        layout.addView(input)
        val answer = text(c, BODY, selectable = true).apply { setPadding(0, dp(c, 12), 0, dp(c, 4)) }
        val sourcesLabel = text(c, LABEL).apply { setText(R.string.ai_ask_sources); isVisible = false }
        val sources = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val body = column(c).apply {
            addView(text(c, SMALL).apply { setText(R.string.ai_ask_info) })
            addView(layout)
            addView(answer)
            addView(sourcesLabel)
            addView(sources)
        }
        var lastAnswer = ""
        val dialog = MaterialAlertDialogBuilder(c)
            .setTitle(R.string.ai_ask_title)
            .setView(ScrollView(c).apply { addView(body) })
            .setPositiveButton(R.string.ai_ask_go, null)
            .setNeutralButton(R.string.copy, null)
            .setNegativeButton(R.string.cards_close, null)
            .create()

        fun go() {
            val q = input.text?.toString()?.trim().orEmpty()
            if (q.isEmpty()) return
            runAi(c, R.string.ai_thinking, { tools.ask(q) }) { (a, notes) ->
                lastAnswer = a.text
                answer.text = a.text
                sources.removeAllViews()
                val byId = notes.associateBy { it.id }
                val used = a.sources.mapNotNull { byId[it] }
                sourcesLabel.isVisible = used.isNotEmpty()
                for (n in used) {
                    sources.addView(MaterialButton(c, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                        text = n.title.ifBlank { c.getString(R.string.untitled) }
                        isAllCaps = false
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        setIconResource(R.drawable.ic_notebook)
                        setOnClickListener { dialog.dismiss(); openNote(n.id) }
                    })
                }
            }
        }
        input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { go(); true } else false }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { go() }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                if (lastAnswer.isEmpty()) return@setOnClickListener
                val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                runCatching { cm.setPrimaryClip(ClipData.newPlainText(c.getString(R.string.ai_ask_title), lastAnswer)) }
            }
            input.requestFocus()
        }
        dialog.show()
    }

    /** Show a lecture summary with "Insert into note" and "Copy". */
    fun lecture(activity: AppCompatActivity, lecture: StudyAi.Lecture, transcript: String, onInsert: (String) -> Unit) {
        val c = activity
        val heading = c.getString(R.string.lecture_heading)
        val textOut = lecture.asText(heading)
        val body = column(c).apply {
            addView(text(c, BODY, selectable = true).apply { text = textOut })
            if (transcript.isNotBlank()) {
                addView(text(c, LABEL).apply { setText(R.string.lecture_transcript); setPadding(0, dp(c, 16), 0, dp(c, 4)) })
                addView(text(c, SMALL, selectable = true).apply { text = transcript })
            }
        }
        MaterialAlertDialogBuilder(c)
            .setTitle(R.string.lecture_title)
            .setView(ScrollView(c).apply { addView(body) })
            .setPositiveButton(R.string.lecture_insert) { _, _ -> onInsert(textOut) }
            .setNeutralButton(R.string.copy) { _, _ ->
                val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                runCatching { cm.setPrimaryClip(ClipData.newPlainText(heading, textOut)) }
            }
            .setNegativeButton(R.string.cards_close, null)
            .show()
    }
}
