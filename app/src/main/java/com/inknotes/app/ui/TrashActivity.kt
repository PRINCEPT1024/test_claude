package com.inknotes.app.ui

import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.inknotes.app.R
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.model.Library
import com.inknotes.app.model.Lock
import com.inknotes.app.model.NoteSummary
import com.inknotes.app.model.Trash
import com.inknotes.app.model.TrashEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Recently deleted: notes and notebooks wait here for [Trash.KEEP_DAYS] days before they are
 * deleted for good. They keep their files, filing and password (protected ones stay
 * encrypted), so restoring puts them back exactly as they were. Things from the hidden shelf
 * are listed only while it is open; deleting a protected one for good asks its password.
 */
class TrashActivity : AppCompatActivity() {

    private lateinit var repo: NoteRepository
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private var library = Library()
    private var notes: Map<String, NoteSummary> = emptyMap()
    private var entries: List<TrashEntry> = emptyList()
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_trash)
        repo = NoteRepository.get(this)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        findViewById<TextView>(R.id.trash_note).text = resources.getQuantityString(R.plurals.trash_explain, Trash.KEEP_DAYS, Trash.KEEP_DAYS)
        empty = findViewById(R.id.empty)
        list = findViewById(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.trash, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_empty_trash)?.isVisible = entries.isNotEmpty()
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_empty_trash) {
            confirmForever(entries)
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun refresh() {
        lifecycleScope.launch {
            val (lib, all) = withContext(repo.dispatcher) {
                repo.purgeTrash()
                Library.fromJson(repo.library().toJson()) to repo.listNotes()
            }
            library = lib
            notes = all.associateBy { it.id }
            entries = lib.trash(notes.keys).filter { e ->
                // The hidden shelf's things only while it is open.
                Vault.hiddenShelf || !(if (e.isFolder) lib.isFolderHidden(e.id) else lib.isNoteHidden(e.id))
            }
            val private = entries.any { locksOf(it).isNotEmpty() || (if (it.isFolder) lib.isFolderHidden(it.id) else lib.isNoteHidden(it.id)) }
            if (private) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            @Suppress("NotifyDataSetChanged")
            adapter.notifyDataSetChanged()
            empty.isVisible = entries.isEmpty()
            invalidateOptionsMenu()
        }
    }

    private fun nameOf(id: String): String =
        library.folder(id)?.name ?: notes[id]?.title?.ifBlank { getString(R.string.untitled) } ?: getString(R.string.untitled)

    private fun locksOf(e: TrashEntry): List<Pair<String, Lock>> =
        if (e.isFolder) library.folderLocks(e.id) else library.noteLocks(e.id)

    private fun restore(e: TrashEntry) {
        lifecycleScope.launch {
            withContext(repo.dispatcher) {
                repo.updateLibrary { if (e.isFolder) it.restoreFolder(e.id) else it.restoreNote(e.id) }
            }
            Snackbar.make(list, getString(R.string.trash_restored, nameOf(e.id)), Snackbar.LENGTH_SHORT).show()
            refresh()
        }
    }

    /** Delete [targets] for good: protected ones ask their password first (once per password). */
    private fun confirmForever(targets: List<TrashEntry>) {
        if (targets.isEmpty()) return
        val locks = targets.flatMap { locksOf(it) }.distinctBy { it.second.keyId }
        val ask = {
            val one = targets.singleOrNull()
            MaterialAlertDialogBuilder(this)
                .setTitle(if (one != null) getString(R.string.trash_forever_q, nameOf(one.id)) else getString(R.string.trash_empty_q))
                .setMessage(R.string.trash_forever_msg)
                .setPositiveButton(R.string.trash_forever) { _, _ -> deleteForever(targets) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        if (locks.isEmpty()) ask()
        else PasswordDialogs.checkAll(this, getString(R.string.password_needed), locks, { getString(R.string.password_for, nameOf(it)) }, remember = false) { ask() }
    }

    private fun deleteForever(targets: List<TrashEntry>) {
        lifecycleScope.launch {
            withContext(repo.dispatcher) {
                for (e in targets) if (e.isFolder) repo.deleteFolderForever(e.id) else repo.delete(e.id)
            }
            refresh()
        }
    }

    private fun subtitle(e: TrashEntry): String {
        val left = e.daysLeft(System.currentTimeMillis())
        val days = if (left <= 1) getString(R.string.trash_last_day) else resources.getQuantityString(R.plurals.trash_days_left, left, left)
        return if (e.isFolder) {
            val f = library.folder(e.id)
            val count = library.notesUnder(e.id, notes.keys).size
            val kind = if (f?.parentId == null) getString(R.string.trash_kind_notebook)
            else getString(R.string.trash_kind_section, library.folder(f.parentId)?.name.orEmpty())
            "$kind · " + resources.getQuantityString(R.plurals.note_count, count, count) + " · $days"
        } else {
            val where = library.path(library.placement(e.id).folderId).joinToString(" › ") { it.name }
            val kind = if (where.isEmpty()) getString(R.string.trash_kind_note) else getString(R.string.trash_kind_note_in, where)
            "$kind · $days"
        }
    }

    private inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.icon)
        val title: TextView = v.findViewById(R.id.title)
        val sub: TextView = v.findViewById(R.id.sub)
        val restore: MaterialButton = v.findViewById(R.id.restore)
        val more: ImageButton = v.findViewById(R.id.more)
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = entries.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_trash, parent, false))

        override fun onBindViewHolder(h: Holder, position: Int) {
            val e = entries[position]
            val locked = locksOf(e).isNotEmpty()
            h.title.text = nameOf(e.id)
            h.sub.text = subtitle(e)
            h.icon.setImageDrawable(null)
            h.icon.background = null
            h.icon.imageTintList = null
            h.icon.scaleType = ImageView.ScaleType.CENTER
            val thumb = if (e.isFolder || locked) null else notes[e.id]?.thumbnailPath
            if (thumb != null) {
                h.icon.scaleType = ImageView.ScaleType.CENTER_CROP
                lifecycleScope.launch {
                    val bmp = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(thumb) }.getOrNull() }
                    if (h.bindingAdapterPosition == position) h.icon.setImageBitmap(bmp)
                }
            } else {
                val color = if (e.isFolder) library.folder(e.id)?.color ?: Library.COVER_COLORS[0]
                else ContextCompat.getColor(this@TrashActivity, android.R.color.darker_gray)
                h.icon.background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 10 * resources.displayMetrics.density
                    setColor(color)
                }
                h.icon.setImageResource(if (locked) R.drawable.ic_lock else if (e.isFolder) R.drawable.ic_notebook else R.drawable.ic_notes)
                h.icon.imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
            }
            h.restore.setOnClickListener { restore(e) }
            h.itemView.setOnClickListener { restore(e) }
            h.more.setOnClickListener { anchor ->
                PopupMenu(this@TrashActivity, anchor).apply {
                    menu.add(0, 1, 0, R.string.trash_restore)
                    menu.add(0, 2, 1, R.string.trash_forever)
                    setOnMenuItemClickListener {
                        if (it.itemId == 1) restore(e) else confirmForever(listOf(e))
                        true
                    }
                    show()
                }
            }
        }
    }
}
