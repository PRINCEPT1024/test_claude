package com.inknotes.app.ui

import android.text.InputType
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.inknotes.app.R
import com.inknotes.app.model.Lock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Asking for passwords: choosing a new one, and checking one. */
object PasswordDialogs {

    private fun field(a: AppCompatActivity, hint: Int): Pair<TextInputLayout, TextInputEditText> {
        val layout = TextInputLayout(a).apply {
            this.hint = a.getString(hint)
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val edit = TextInputEditText(layout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            // Password fields switch to monospace by default; keep the app's font.
            typeface = android.graphics.Typeface.DEFAULT
            isSingleLine = true
        }
        layout.addView(edit)
        return layout to edit
    }

    private fun column(a: AppCompatActivity, message: CharSequence?, vararg fields: TextInputLayout): LinearLayout {
        val d = a.resources.displayMetrics.density
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            val p = (22 * d).toInt()
            setPadding(p, (8 * d).toInt(), p, 0)
            if (message != null) addView(TextView(a).apply {
                text = message
                setPadding(0, 0, 0, (12 * d).toInt())
            })
            for (f in fields) addView(f)
        }
    }

    /**
     * Choose a password (typed twice). [warning] explains what it protects; it can't be
     * recovered if forgotten. [onLock] gets the new lock (made off the main thread).
     */
    fun create(a: AppCompatActivity, title: CharSequence, warning: CharSequence, onLock: (Lock) -> Unit) {
        val (l1, e1) = field(a, R.string.password)
        val (l2, e2) = field(a, R.string.password_again)
        val dialog = MaterialAlertDialogBuilder(a)
            .setTitle(title)
            .setView(column(a, warning, l1, l2))
            .setPositiveButton(R.string.password_set, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val p1 = e1.text?.toString().orEmpty()
                val p2 = e2.text?.toString().orEmpty()
                l1.error = null
                l2.error = null
                when {
                    p1.length < Lock.MIN_LENGTH -> l1.error = a.getString(R.string.password_too_short, Lock.MIN_LENGTH)
                    p1 != p2 -> l2.error = a.getString(R.string.password_mismatch)
                    else -> {
                        it.isEnabled = false
                        a.lifecycleScope.launch {
                            val lock = withContext(Dispatchers.Default) { Lock.create(p1) }
                            dialog.dismiss()
                            onLock(lock)
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    /**
     * Ask for the password of [lock] ([what] names the notebook, note or shelf). The dialog
     * stays open on a wrong password; [onOk] runs once it is right.
     */
    fun check(a: AppCompatActivity, title: CharSequence, what: CharSequence?, lock: Lock, onCancel: () -> Unit = {}, onOk: () -> Unit) {
        val (l, e) = field(a, R.string.password)
        var ok = false
        val dialog = MaterialAlertDialogBuilder(a)
            .setTitle(title)
            .setView(column(a, what, l))
            .setPositiveButton(R.string.unlock, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnDismissListener { if (!ok) onCancel() }
        dialog.setOnShowListener {
            val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            button.setOnClickListener {
                val typed = e.text?.toString().orEmpty()
                button.isEnabled = false
                a.lifecycleScope.launch {
                    val right = withContext(Dispatchers.Default) { lock.matches(typed) }
                    button.isEnabled = true
                    if (right) {
                        ok = true
                        dialog.dismiss()
                        onOk()
                    } else {
                        l.error = a.getString(R.string.password_wrong)
                        e.selectAll()
                    }
                }
            }
        }
        dialog.show()
        e.requestFocus()
    }

    /**
     * Check each of [locks] in turn (a notebook's, then a note's). With [remember], those
     * already unlocked in this visit are skipped and each one that passes is remembered in
     * [Vault]; without it (deleting), every password is asked for.
     */
    fun checkAll(
        a: AppCompatActivity,
        title: CharSequence,
        locks: List<Pair<String, Lock>>,
        names: (String) -> CharSequence?,
        remember: Boolean = true,
        onCancel: () -> Unit = {},
        onOk: () -> Unit,
    ) {
        // Remembered unlocks count only when [remember] is set; deleting asks every time.
        val pending = if (remember) locks.filter { !Vault.isUnlocked(it.first) } else locks
        fun next(i: Int) {
            if (i >= pending.size) {
                onOk()
                return
            }
            val (id, lock) = pending[i]
            check(a, title, names(id), lock, onCancel) {
                if (remember) Vault.unlock(id)
                next(i + 1)
            }
        }
        next(0)
    }
}
