package com.inknotes.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.inknotes.app.R
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.model.NoteSummary
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Two notes side by side (a lecture PDF on one side, notes on the other): a note opens in its
 * own window next to the current one, using Android's split screen. Each window is a full
 * editor. A note is open in one window at a time, so two copies never overwrite each other.
 */
object SideBySide {
    /** Notes open in an editor right now, by the editor that has them. */
    private val open = ConcurrentHashMap<String, Int>()
    private val editors = ConcurrentHashMap<String, java.lang.ref.WeakReference<EditorActivity>>()

    /** An editor took [noteId]; false if another window already has it. */
    fun claim(noteId: String, owner: Any): Boolean {
        val mine = System.identityHashCode(owner)
        val ok = open.putIfAbsent(noteId, mine).let { it == null || it == mine }
        if (ok && owner is EditorActivity) editors[noteId] = java.lang.ref.WeakReference(owner)
        return ok
    }

    fun release(noteId: String, owner: Any) {
        open.remove(noteId, System.identityHashCode(owner))
        if (editors[noteId]?.get() === owner) editors.remove(noteId)
    }

    /** The editor that has [noteId] open, if any (for following a link back to it). */
    fun editorFor(noteId: String): EditorActivity? = editors[noteId]?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

    fun isOpen(noteId: String) = open.containsKey(noteId)

    /** Worth offering on the home screen: a big screen, or already split. */
    fun worthOffering(a: Activity): Boolean =
        a.resources.configuration.smallestScreenWidthDp >= 600 || a.isInMultiWindowMode

    /** Open [noteId] in a new window beside [from]. */
    fun open(from: Context, noteId: String) {
        if (isOpen(noteId)) {
            Toast.makeText(from, R.string.beside_already_open, Toast.LENGTH_LONG).show()
            return
        }
        from.startActivity(
            EditorActivity.intent(from, noteId).addFlags(
                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK,
            ),
        )
    }

    /** Choose a note to open beside the one in [a] ([current]); most recently used first. */
    fun pickAndOpen(a: AppCompatActivity, current: String?) {
        val repo = NoteRepository.get(a)
        a.lifecycleScope.launch {
            val (lib, notes) = withContext(repo.dispatcher) { repo.library() to repo.listNotes() }
            val choices: List<NoteSummary> = notes
                .filter { it.id != current && !lib.isNoteTrashed(it.id) && (Vault.hiddenShelf || !lib.isNoteHidden(it.id)) }
                .sortedByDescending { maxOf(it.updatedAt, lib.placement(it.id).lastOpenedAt) }
            if (choices.isEmpty()) {
                Toast.makeText(a, R.string.beside_none, Toast.LENGTH_LONG).show()
                return@launch
            }
            val labels = choices.map { n ->
                val title = n.title.ifBlank { a.getString(R.string.untitled) }
                val where = lib.path(lib.placement(n.id).folderId).joinToString(" › ") { it.name }
                if (where.isEmpty()) title else "$title  ·  $where"
            }.toTypedArray()
            MaterialAlertDialogBuilder(a)
                .setTitle(R.string.beside_pick)
                .setItems(labels) { _, which -> open(a, choices[which].id) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }
}
