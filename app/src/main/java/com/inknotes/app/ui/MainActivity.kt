package com.inknotes.app.ui

import android.graphics.BitmapFactory
import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.inknotes.app.R
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.model.NoteSummary
import com.inknotes.app.model.newId
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var repo: NoteRepository
    private lateinit var adapter: NotesAdapter
    private lateinit var emptyView: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        repo = NoteRepository.get(this)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        emptyView = findViewById(R.id.empty)

        val list = findViewById<RecyclerView>(R.id.list)
        val minCellPx = resources.getDimensionPixelSize(R.dimen.note_card_min_width)
        val span = max(2, resources.displayMetrics.widthPixels / minCellPx)
        list.layoutManager = GridLayoutManager(this, span)
        adapter = NotesAdapter(
            onOpen = { startActivity(EditorActivity.intent(this, it.id)) },
            onMenu = { note, anchor -> showNoteMenu(note, anchor) },
        )
        list.adapter = adapter

        findViewById<ExtendedFloatingActionButton>(R.id.fab_new).setOnClickListener {
            startActivity(EditorActivity.intent(this, newId()))
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        lifecycleScope.launch {
            val notes = withContext(repo.dispatcher) { repo.listNotes() }
            adapter.submitList(notes)
            emptyView.isVisible = notes.isEmpty()
        }
    }

    private fun showNoteMenu(note: NoteSummary, anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, R.string.rename)
            menu.add(0, 2, 1, R.string.delete)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> rename(note)
                    2 -> confirmDelete(note)
                }
                true
            }
            show()
        }
    }

    private fun rename(note: NoteSummary) {
        val input = EditText(this).apply {
            setText(note.title)
            setSelection(text.length)
            hint = getString(R.string.untitled)
            isSingleLine = true
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rename)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val title = input.text.toString().trim()
                lifecycleScope.launch {
                    withContext(repo.dispatcher) { repo.rename(note.id, title) }
                    refresh()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(note: NoteSummary) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_note_q)
            .setMessage(R.string.delete_note_msg)
            .setPositiveButton(R.string.delete) { _, _ ->
                lifecycleScope.launch {
                    withContext(repo.dispatcher) { repo.delete(note.id) }
                    refresh()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_theme) {
            ThemeSettings.showDialog(this)
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private class NotesAdapter(
        val onOpen: (NoteSummary) -> Unit,
        val onMenu: (NoteSummary, View) -> Unit,
    ) : ListAdapter<NoteSummary, NotesAdapter.Holder>(DIFF) {

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val thumb: ImageView = view.findViewById(R.id.thumb)
            val title: TextView = view.findViewById(R.id.title)
            val date: TextView = view.findViewById(R.id.date)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_note, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val note = getItem(position)
            val ctx = holder.itemView.context
            holder.title.text = note.title.ifBlank { ctx.getString(R.string.untitled) }
            holder.date.text = DateUtils.getRelativeTimeSpanString(note.updatedAt)
            val bmp = note.thumbnailPath?.let { BitmapFactory.decodeFile(it) }
            if (bmp != null) holder.thumb.setImageBitmap(bmp) else holder.thumb.setImageDrawable(null)
            holder.itemView.setOnClickListener { onOpen(note) }
            holder.itemView.setOnLongClickListener { onMenu(note, it); true }
        }

        companion object {
            val DIFF = object : DiffUtil.ItemCallback<NoteSummary>() {
                override fun areItemsTheSame(a: NoteSummary, b: NoteSummary) = a.id == b.id
                override fun areContentsTheSame(a: NoteSummary, b: NoteSummary) = a == b
            }
        }
    }
}
