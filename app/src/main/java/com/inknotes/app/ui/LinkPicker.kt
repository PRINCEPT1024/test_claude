package com.inknotes.app.ui

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.inknotes.app.R
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.model.Library
import com.inknotes.app.model.LinkLabel
import com.inknotes.app.model.LinkTarget
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NoteLink
import com.inknotes.app.model.NoteSearch
import com.inknotes.app.text.RichText
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Something a link can point at, as offered in the picker and after "[[". */
data class LinkChoice(
    val link: NoteLink,
    val title: String,
    /** "Notebook", "Section of Biology" or the notebook a note is in. */
    val where: String,
    val isFolder: Boolean,
    val locked: Boolean,
    val hidden: Boolean,
) {
    /** The title as the list shows it (a lock on protected and hidden ones). */
    val shown: String get() = if (locked || hidden) LinkLabel.LOCK + title else title
}

/**
 * Choosing what a link points to: a searchable list of notebooks, sections and notes, the most
 * recently used first. What is in Recently deleted is left out, and the hidden shelf's
 * notebooks and notes are offered only while it is open.
 */
object LinkPicker {

    /** Everything that can be linked to, most recently used first (call on the repository's thread). */
    fun choices(context: Context, repo: NoteRepository, exclude: String?): List<LinkChoice> {
        val lib = repo.library()
        val notes = repo.listNotes().filter { !lib.isNoteTrashed(it.id) && (Vault.hiddenShelf || !lib.isNoteHidden(it.id)) }
        val untitled = context.getString(R.string.untitled)
        // A notebook counts as used when any note in it was.
        val folderUse = HashMap<String, Long>()
        val noteUse = HashMap<String, Long>()
        for (n in notes) {
            val t = maxOf(n.updatedAt, lib.placement(n.id).lastOpenedAt)
            noteUse[n.id] = t
            for (f in lib.path(lib.placement(n.id).folderId)) folderUse[f.id] = maxOf(folderUse[f.id] ?: 0L, t)
        }
        val out = ArrayList<Pair<Long, LinkChoice>>()
        for (f in lib.liveFolders()) {
            if (!Vault.hiddenShelf && lib.isFolderHidden(f.id)) continue
            val parent = lib.folder(f.parentId)
            val where = if (parent == null) context.getString(R.string.link_kind_notebook)
            else context.getString(R.string.link_kind_section, lib.path(parent.id).joinToString(" › ") { it.name })
            out += (folderUse[f.id] ?: f.createdAt) to LinkChoice(
                NoteLink.toFolder(f.id), f.name, where, true, lib.folderLocks(f.id).isNotEmpty(), lib.isFolderHidden(f.id),
            )
        }
        for (n in notes) {
            if (n.id == exclude) continue
            val where = lib.path(lib.placement(n.id).folderId).joinToString(" › ") { it.name }
            out += (noteUse[n.id] ?: 0L) to LinkChoice(
                NoteLink.toNote(n.id), n.title.ifBlank { untitled }, where.ifEmpty { context.getString(R.string.link_kind_note) },
                false, lib.isNoteProtected(n.id), lib.isNoteHidden(n.id),
            )
        }
        return out.sortedByDescending { it.first }.map { it.second }
    }

    /** Those whose title (or notebook) has every word typed, accents and capitals ignored. */
    fun filter(all: List<LinkChoice>, query: String): List<LinkChoice> {
        val words = NoteSearch.fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return all
        return all.filter { c ->
            val hay = NoteSearch.fold(c.title + " " + c.where)
            words.all { it in hay }
        }
    }

    /** Two-line rows: the title, and what or where it is. */
    fun adapter(context: Context, items: MutableList<LinkChoice>) =
        object : ArrayAdapter<LinkChoice>(context, android.R.layout.simple_list_item_2, android.R.id.text1, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent)
                val c = getItem(position)!!
                v.findViewById<TextView>(android.R.id.text1).text = c.shown
                v.findViewById<TextView>(android.R.id.text2).text = c.where
                return v
            }
        }

    /** Show the picker; [onPick] gets the choice (its link has no anchor and isn't auto-labelled). */
    fun show(a: AppCompatActivity, repo: NoteRepository, exclude: String?, title: Int = R.string.link_pick_title, onPick: (LinkChoice) -> Unit) {
        a.lifecycleScope.launch {
            val all = withContext(repo.dispatcher) { choices(a, repo, exclude) }
            if (all.isEmpty()) {
                android.widget.Toast.makeText(a, R.string.link_nothing, android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            val d = a.resources.displayMetrics.density
            val field = TextInputEditText(a).apply { setSingleLine(); hint = a.getString(R.string.link_search_hint) }
            val box = TextInputLayout(a).apply { addView(field) }
            val shown = all.toMutableList()
            val adapter = adapter(a, shown)
            val list = ListView(a).apply {
                this.adapter = adapter
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (360 * d).toInt())
            }
            val pad = (20 * d).toInt()
            val root = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, 0)
                addView(box)
                addView(list)
            }
            val dialog = MaterialAlertDialogBuilder(a)
                .setTitle(title)
                .setView(root)
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            field.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    shown.clear()
                    shown.addAll(filter(all, s?.toString().orEmpty()))
                    adapter.notifyDataSetChanged()
                }
            })
            list.setOnItemClickListener { _, _, pos, _ ->
                dialog.dismiss()
                onPick(shown[pos])
            }
        }
    }
}

/** Writing link labels and spotting links to things that are gone. */
object LinkLabels {

    /** Words for auto-labelled links, from [lib] (call on the repository's thread). */
    fun labeler(context: Context, repo: NoteRepository, lib: Library): (NoteLink) -> String? {
        val untitled = context.getString(R.string.untitled)
        val private = context.getString(R.string.link_private)
        val page = context.getString(R.string.link_page_word)
        val ink = context.getString(R.string.link_ink_word)
        val titles = HashMap<String, String?>()
        val title = { id: String -> titles.getOrPut(id) { repo.titleOf(id) } }
        return { link -> LinkLabel.of(LinkTarget.of(lib, link, title), link, untitled, private, page, ink) }
    }

    /** Ids of what [doc]'s links point at that no longer exists (call on the repository's thread). */
    fun missing(repo: NoteRepository, lib: Library, doc: NoteDocument): Set<String> =
        com.inknotes.app.model.Links.all(doc).mapNotNullTo(HashSet()) { l ->
            val id = l.targetId ?: return@mapNotNullTo null
            val gone = if (l.isFolder) lib.folder(id) == null else !repo.noteExists(id)
            if (gone) id else null
        }

    /**
     * Bring every note's auto-labelled links up to date (after a rename, or something was hidden
     * or protected). Notes open in an editor update themselves.
     */
    fun refreshAll(context: Context) {
        val app = context.applicationContext
        val repo = NoteRepository.get(app)
        repo.appScope.launch {
            runCatching { repo.relabelLinks({ SideBySide.isOpen(it) }, labeler(app, repo, repo.library())) }
        }
    }

    /** The label a new auto-labelled link gets right away. */
    fun labelNow(context: Context, c: LinkChoice, link: NoteLink): String {
        val base = LinkLabel.forTarget(c.title, c.hidden, c.locked, context.getString(R.string.link_private))
        return if (link.isPlace) LinkLabel.forPlace(base, link, context.getString(R.string.link_page_word), context.getString(R.string.link_ink_word), c.hidden)
        else base
    }

    /** Colour used for link text (for anything outside the canvas). */
    val color: Int get() = RichText.LINK_COLOR
}

/** A link copied with "Copy link", waiting to be pasted (kept in memory only, never in the system clipboard). */
object LinkClipboard {
    @Volatile var link: NoteLink? = null
    /** Title of the note it was copied from, for its label. */
    @Volatile var title: String = ""
    @Volatile var locked: Boolean = false
    @Volatile var hidden: Boolean = false

    fun choice(): LinkChoice? = link?.let { LinkChoice(it, title, "", false, locked, hidden) }
}
