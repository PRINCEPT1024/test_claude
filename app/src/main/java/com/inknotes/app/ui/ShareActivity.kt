package com.inknotes.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.TaskStackBuilder
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.inknotes.app.R
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.model.Folder
import com.inknotes.app.model.Library
import com.inknotes.app.model.NotePlacement
import com.inknotes.app.model.SharedContent
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "InkNotes" in another app's Share menu: a PDF, pictures or text become a new note. Asks for
 * the note's name and, if wanted, a notebook to put it in (a protected notebook asks its
 * password first, so the note is encrypted from the start), then saves it and opens it, or
 * goes back to the app it came from.
 */
class ShareActivity : AppCompatActivity() {

    private lateinit var repo: NoteRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = NoteRepository.get(this)
        val shared = read(intent)
        if (shared == null) {
            Toast.makeText(this, R.string.share_in_nothing, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        lifecycleScope.launch {
            val lib = withContext(repo.dispatcher) { Library.fromJson(repo.library().toJson()) }
            ask(shared, lib)
        }
    }

    private fun read(i: Intent): SharedContent? {
        val type = i.type.orEmpty()
        return when (i.action) {
            Intent.ACTION_SEND -> {
                val uri = IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
                val file = uri?.let { SharedContent.forFiles(contentResolver.getType(it) ?: type, listOf(it.toString()), displayName(it)) }
                file ?: SharedContent.forText(
                    i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
                    i.getStringExtra(Intent.EXTRA_SUBJECT),
                )
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                SharedContent.forFiles(type, uris.map { it.toString() }, uris.singleOrNull()?.let { displayName(it) })
            }
            else -> null
        }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun ask(shared: SharedContent, lib: Library) {
        val d = resources.displayMetrics.density
        // Notebooks and sections to put it in; the hidden shelf's only while it is open.
        val folders = lib.liveFolders()
            .filter { Vault.hiddenShelf || !lib.isFolderHidden(it.id) }
            .map { it to lib.path(it.id).joinToString(" › ") { f -> f.name } }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.second })
        var chosen: Folder? = null
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val notebook = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        fun label() {
            notebook.text = getString(R.string.share_in_notebook, chosen?.let { c -> folders.first { it.first.id == c.id }.second } ?: getString(R.string.share_in_no_notebook))
        }
        label()
        notebook.setOnClickListener {
            val names = arrayOf(getString(R.string.share_in_no_notebook)) + folders.map { it.second }
            val current = chosen?.let { c -> folders.indexOfFirst { it.first.id == c.id } + 1 } ?: 0
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.share_in_pick_notebook)
                .setSingleChoiceItems(names, current) { dlg, which ->
                    chosen = if (which == 0) null else folders[which - 1].first
                    label()
                    dlg.dismiss()
                }
                .show()
        }
        val open = MaterialCheckBox(this).apply {
            setText(R.string.share_in_open)
            isChecked = prefs.getBoolean(KEY_OPEN, true)
        }
        val extra = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (12 * d).toInt(), 0, 0)
            addView(android.widget.TextView(context).apply {
                text = when (shared.kind) {
                    SharedContent.Kind.PDF -> getString(R.string.share_in_kind_pdf)
                    SharedContent.Kind.PICTURES -> resources.getQuantityString(R.plurals.share_in_kind_pictures, shared.uris.size, shared.uris.size)
                    SharedContent.Kind.TEXT -> getString(R.string.share_in_kind_text)
                }
                setPadding(0, 0, 0, (8 * d).toInt())
            })
            addView(notebook, LinearLayout.LayoutParams(-1, -2))
            addView(open)
        }
        NameDialog.show(
            this, getString(R.string.share_in_title), getString(R.string.note_name), name = shared.suggestedName,
            extra = extra, okText = getString(R.string.share_in_save), onCancel = { finish() },
        ) { r ->
            prefs.edit().putBoolean(KEY_OPEN, open.isChecked).apply()
            val placement = NotePlacement(folderId = chosen?.id, author = r.author, authorShort = r.authorShort)
                .takeIf { it != NotePlacement() }
            val locks = lib.folderLocks(chosen?.id)
            val save = { save(shared, r.name, placement, open.isChecked) }
            if (locks.isEmpty()) save()
            else PasswordDialogs.checkAll(
                this, getString(R.string.password_needed), locks,
                { id -> getString(R.string.password_for, lib.folder(id)?.name.orEmpty()) },
                onCancel = { finish() },
            ) { save() }
        }
    }

    private fun save(shared: SharedContent, title: String, placement: NotePlacement?, openAfter: Boolean) {
        Toast.makeText(this, R.string.share_in_saving, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            // The other app's permission to read the files lasts while this screen is open.
            val id = withContext(repo.dispatcher) {
                when (shared.kind) {
                    SharedContent.Kind.PDF -> repo.importPdf(Uri.parse(shared.uris[0]), title, placement)
                    SharedContent.Kind.PICTURES -> repo.importPictures(shared.uris.map { Uri.parse(it) }, title, placement)
                    SharedContent.Kind.TEXT -> repo.importText(shared.text, title, placement)
                }
            }
            if (id == null) {
                Toast.makeText(this@ShareActivity, R.string.share_in_failed, Toast.LENGTH_LONG).show()
            } else if (openAfter) {
                // Opened in InkNotes' own window, with the bookshelf behind it.
                TaskStackBuilder.create(this@ShareActivity)
                    .addNextIntentWithParentStack(EditorActivity.intent(this@ShareActivity, id))
                    .startActivities()
            } else {
                Toast.makeText(this@ShareActivity, getString(R.string.share_in_saved, title), Toast.LENGTH_LONG).show()
            }
            finish()
        }
    }

    companion object {
        private const val KEY_OPEN = "share_open_after"
    }
}
