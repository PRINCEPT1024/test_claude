package com.inknotes.app.ui

import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.snackbar.Snackbar
import com.inknotes.app.R
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.export.NoteShare
import com.inknotes.app.export.PdfExporter
import com.inknotes.app.model.NoteDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Share as…": pick a format, build the files in the background, open the share sheet. */
object ShareDialog {

    /**
     * [load] returns snapshot copies of the notes to share (called off the main thread).
     * [title] names the files; [notebook] words the dialog for a whole notebook.
     */
    fun show(activity: AppCompatActivity, title: String, notebook: Boolean, book: NoteShare.BookInfo? = null, load: () -> List<NoteDocument>) {
        val formats = NoteShare.Format.entries
        val labels = formats.map {
            activity.getString(
                when (it) {
                    NoteShare.Format.PDF -> R.string.share_pdf
                    NoteShare.Format.IMAGES -> R.string.share_images
                    NoteShare.Format.MARKDOWN -> R.string.share_markdown
                    NoteShare.Format.WEB -> R.string.share_web
                },
            )
        }.toTypedArray()
        MaterialAlertDialogBuilder(activity)
            .setTitle(if (notebook) R.string.share_notebook_as else R.string.share_note_as)
            .setItems(labels) { _, which ->
                val format = formats[which]
                if (format == NoteShare.Format.PDF && book != null) askBook(activity, notebook) { asBook -> run(activity, title, format, if (asBook) book else null, load) }
                else run(activity, title, format, null, load)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** "Print like a book" (cover, contents, a title page before each note) or a plain PDF. */
    private fun askBook(activity: AppCompatActivity, notebook: Boolean, then: (Boolean) -> Unit) {
        val items = arrayOf(
            activity.getString(if (notebook) R.string.pdf_book else R.string.pdf_book_note),
            activity.getString(R.string.pdf_plain),
        )
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.pdf_style_title)
            .setItems(items) { _, which -> then(which == 0) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun run(activity: AppCompatActivity, title: String, format: NoteShare.Format, book: NoteShare.BookInfo?, load: () -> List<NoteDocument>) {
        val repo = NoteRepository.get(activity)
        val share = NoteShare(activity, repo)
        val progress = progressDialog(activity)
        val untitled = activity.getString(R.string.untitled)
        activity.lifecycleScope.launch {
            val files = withContext(Dispatchers.IO) {
                runCatching {
                    val docs = withContext(repo.dispatcher) { load() }
                    if (docs.isEmpty()) emptyList()
                    else share.build(
                        docs, title.ifBlank { untitled }, format, untitled,
                        activity.getString(R.string.share_text_label), activity.getString(R.string.picture),
                        book,
                        PdfExporter.Labels(
                            activity.getString(R.string.book_contents),
                            activity.getString(R.string.book_section),
                            activity.getString(R.string.book_by),
                        ),
                    )
                }.getOrElse { emptyList() }
            }
            progress.dismiss()
            if (files.isEmpty()) {
                Snackbar.make(activity.findViewById(android.R.id.content), R.string.share_failed, Snackbar.LENGTH_LONG).show()
                return@launch
            }
            runCatching { activity.startActivity(share.intent(files, format, title.ifBlank { untitled })) }
        }
    }

    private fun progressDialog(activity: AppCompatActivity): androidx.appcompat.app.AlertDialog {
        val d = activity.resources.displayMetrics.density
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = (24 * d).toInt()
            setPadding(p, p, p, p)
            addView(CircularProgressIndicator(activity).apply { isIndeterminate = true })
            addView(TextView(activity).apply {
                setText(R.string.share_preparing)
                setPadding((20 * d).toInt(), 0, 0, 0)
            })
        }
        return MaterialAlertDialogBuilder(activity).setView(row).setCancelable(false).show()
    }
}
