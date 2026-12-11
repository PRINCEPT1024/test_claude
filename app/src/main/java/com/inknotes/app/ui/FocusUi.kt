package com.inknotes.app.ui

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.inknotes.app.R
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.focus.FocusTimer
import com.inknotes.app.focus.ReviewReminder
import com.inknotes.app.focus.Today
import com.inknotes.app.model.Pomodoro
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private fun AppCompatActivity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

private fun AppCompatActivity.outlined(text: Int, onClick: () -> Unit) =
    MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        setText(text)
        isAllCaps = false
        setOnClickListener { onClick() }
    }

/**
 * "Today": the focus timer, flashcards due, and notes worth re-reading, in one place.
 * [askNotifications] asks for the notification permission (Android 13+) when the timer starts.
 */
object TodayDialog {

    fun show(activity: AppCompatActivity, repo: NoteRepository, askNotifications: () -> Unit, openNote: (String) -> Unit) {
        val a = activity
        val body = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(a.dp(24), a.dp(8), a.dp(24), a.dp(8))
        }
        fun heading(text: Int) = TextView(a).apply {
            setText(text)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
            setPadding(0, a.dp(16), 0, a.dp(4))
        }
        fun small() = TextView(a).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        }

        // ---- focus timer
        body.addView(heading(R.string.focus_title))
        val phase = small()
        val clock = TextView(a).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_DisplaySmall)
        }
        val count = small()
        val main = a.outlined(R.string.focus_start) {}
        val skip = a.outlined(R.string.focus_skip) { FocusTimer.skip(a) }
        val stop = a.outlined(R.string.focus_stop) { FocusTimer.stop(a) }
        val buttons = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            for (b in listOf(main, skip, stop)) addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = a.dp(6) })
        }
        val planIds = mapOf(Pomodoro.Plan.CLASSIC to View.generateViewId(), Pomodoro.Plan.LONG to View.generateViewId(), Pomodoro.Plan.SHORT to View.generateViewId())
        val plans = MaterialButtonToggleGroup(a).apply {
            isSingleSelection = true
            isSelectionRequired = true
            for ((plan, id) in planIds) {
                addView(MaterialButton(a, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    this.id = id
                    text = a.getString(R.string.focus_plan, plan.focus, plan.shortBreak)
                    isAllCaps = false
                })
            }
        }
        body.addView(phase)
        body.addView(clock)
        body.addView(count)
        body.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(8) })
        body.addView(plans, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(4) })

        // ---- flashcards
        body.addView(heading(R.string.today_cards_title))
        val cardsText = small()
        var reviewAction: () -> Unit = {}
        val review = a.outlined(R.string.cards_review_now) { reviewAction() }
        body.addView(cardsText)
        body.addView(review, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ---- notes to look at again
        body.addView(heading(R.string.today_notes_title))
        val notesText = small()
        val notes = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        body.addView(notesText)
        body.addView(notes)

        val remind = MaterialSwitch(a).apply {
            setText(R.string.today_remind)
            isChecked = ReviewReminder.isOn(a)
            setOnCheckedChangeListener { _, on ->
                if (on) askNotifications()
                ReviewReminder.set(a, on)
            }
        }
        body.addView(remind, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(16) })

        var ticker: Job? = null
        val dialog = MaterialAlertDialogBuilder(a)
            .setTitle(R.string.today_title)
            .setView(ScrollView(a).apply { addView(body) })
            .setPositiveButton(R.string.cards_close, null)
            .setOnDismissListener { ticker?.cancel() }
            .create()

        fun showTimer(p: Pomodoro) {
            val now = System.currentTimeMillis()
            phase.text = FocusTimer.phaseName(a, p.phase)
            clock.text = Pomodoro.clock(if (p.phase == Pomodoro.Phase.IDLE) Pomodoro.ms(p.plan.focus) else p.left(now))
            count.text = a.getString(R.string.focus_today, p.doneToday(now))
            when {
                p.phase == Pomodoro.Phase.IDLE -> { main.setText(R.string.focus_start); main.setOnClickListener { askNotifications(); FocusTimer.start(a) } }
                p.isPaused -> { main.setText(R.string.focus_resume); main.setOnClickListener { FocusTimer.resume(a) } }
                else -> { main.setText(R.string.focus_pause); main.setOnClickListener { FocusTimer.pause(a) } }
            }
            skip.isEnabled = p.phase != Pomodoro.Phase.IDLE
            stop.isEnabled = p.phase != Pomodoro.Phase.IDLE
            if (plans.checkedButtonId != planIds[p.plan]) plans.check(planIds.getValue(p.plan))
        }
        plans.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val plan = planIds.entries.firstOrNull { it.value == id }?.key ?: return@addOnButtonCheckedListener
            if (FocusTimer.state.value.plan != plan) FocusTimer.setPlan(a, plan)
        }

        fun loadLists() {
            a.lifecycleScope.launch {
                val today = Today.load(repo)
                val due = today.dueCards
                cardsText.text = if (due.isEmpty()) a.getString(R.string.today_cards_none)
                else a.resources.getQuantityString(R.plurals.today_cards, due.size, due.size)
                review.isVisible = due.isNotEmpty()
                reviewAction = {
                    StudyDialogs.review(a, repo, due, a.getString(R.string.cards_due_title)) { if (dialog.isShowing) loadLists() }
                }
                notes.removeAllViews()
                notesText.text = if (today.revisits.isEmpty()) a.getString(R.string.today_notes_none) else a.getString(R.string.today_notes_info)
                for (r in today.revisits) {
                    notes.addView(MaterialButton(a, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                        text = a.resources.getQuantityString(
                            R.plurals.today_note_line, r.daysAgo, r.note.title.ifBlank { a.getString(R.string.untitled) }, r.daysAgo,
                        )
                        isAllCaps = false
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        setIconResource(R.drawable.ic_notebook)
                        setOnClickListener { dialog.dismiss(); openNote(r.note.id) }
                    })
                }
            }
        }

        dialog.setOnShowListener {
            FocusTimer.load(a)
            loadLists()
            ticker = a.lifecycleScope.launch {
                while (isActive) {
                    showTimer(FocusTimer.load(a))
                    delay(500)
                }
            }
        }
        dialog.show()
    }
}

/**
 * Focus mode in the editor: the system bars and note details are hidden, and a small timer sits
 * in the corner of the page (start, pause, and leave focus mode).
 */
class FocusPill(private val activity: AppCompatActivity, container: FrameLayout, private val hideInFocus: List<View>, private val askNotifications: () -> Unit) {
    private val a = activity
    private val label = TextView(a).apply {
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
        setPadding(a.dp(12), 0, a.dp(4), 0)
    }
    private fun iconButton(icon: Int, description: Int, onClick: () -> Unit) =
        MaterialButton(a, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
            setIconResource(icon)
            contentDescription = a.getString(description)
            setOnClickListener { onClick() }
        }
    private val playPause = iconButton(R.drawable.ic_pause, R.string.focus_pause) {}
    private val close = iconButton(R.drawable.ic_close, R.string.focus_exit) { exit() }
    private val card = MaterialCardView(a).apply {
        radius = a.dp(24).toFloat()
        cardElevation = a.dp(3).toFloat()
        setCardBackgroundColor(MaterialColors.getColor(a, com.google.android.material.R.attr.colorSecondaryContainer, 0))
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label)
            addView(playPause)
            addView(close)
        })
        isVisible = false
    }
    private var ticker: Job? = null

    var isOn = false
        private set

    init {
        container.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = a.dp(12); marginEnd = a.dp(12)
        })
        val tint = ColorStateList.valueOf(MaterialColors.getColor(a, com.google.android.material.R.attr.colorOnSecondaryContainer, 0))
        label.setTextColor(tint)
        playPause.iconTint = tint
        close.iconTint = tint
    }

    fun toggle() = if (isOn) exit() else enter()

    fun enter() {
        if (isOn) return
        isOn = true
        val controller = WindowCompat.getInsetsController(a.window, a.window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        hideInFocus.forEach { it.isVisible = false }
        card.isVisible = true
        if (FocusTimer.load(a).phase == Pomodoro.Phase.IDLE) { askNotifications(); FocusTimer.start(a) }
        ticker = a.lifecycleScope.launch {
            while (isActive) {
                show(FocusTimer.load(a))
                delay(500)
            }
        }
    }

    fun exit() {
        if (!isOn) return
        isOn = false
        ticker?.cancel()
        WindowCompat.getInsetsController(a.window, a.window.decorView).show(WindowInsetsCompat.Type.systemBars())
        hideInFocus.forEach { it.isVisible = true }
        card.isVisible = false
    }

    private fun show(p: Pomodoro) {
        val now = System.currentTimeMillis()
        label.text = if (p.phase == Pomodoro.Phase.IDLE) a.getString(R.string.focus_phase_idle)
        else a.getString(R.string.focus_pill, FocusTimer.phaseName(a, p.phase), Pomodoro.clock(p.left(now)))
        when {
            p.phase == Pomodoro.Phase.IDLE -> {
                playPause.setIconResource(R.drawable.ic_play)
                playPause.contentDescription = a.getString(R.string.focus_start)
                playPause.setOnClickListener { askNotifications(); FocusTimer.start(a) }
            }
            p.isPaused -> {
                playPause.setIconResource(R.drawable.ic_play)
                playPause.contentDescription = a.getString(R.string.focus_resume)
                playPause.setOnClickListener { FocusTimer.resume(a) }
            }
            else -> {
                playPause.setIconResource(R.drawable.ic_pause)
                playPause.contentDescription = a.getString(R.string.focus_pause)
                playPause.setOnClickListener { FocusTimer.pause(a) }
            }
        }
    }
}
