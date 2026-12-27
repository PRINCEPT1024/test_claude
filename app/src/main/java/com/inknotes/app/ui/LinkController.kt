package com.inknotes.app.ui

import android.app.Activity
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ListPopupWindow
import android.widget.PopupMenu
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.inknotes.app.R
import com.inknotes.app.canvas.NoteCanvasView
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.model.LinkSpot
import com.inknotes.app.model.LinkTarget
import com.inknotes.app.model.LinkLabel
import com.inknotes.app.model.Links
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NoteLink
import com.inknotes.app.text.RichText
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * Links in the note editor: following them (to a notebook, a section, a note or a place in a
 * note), making them (from the text bar, by typing "[[", or on lassoed handwriting), copying
 * and pasting links to places, and "Linked from".
 *
 * Opening never skips a lock: a protected or hidden note asks for its password in its own
 * editor, and a notebook asks on the shelf, exactly as when opened there.
 */
class LinkController(
    private val a: EditorActivity,
    private val repo: NoteRepository,
    private val canvas: NoteCanvasView,
    private val text: TextEditingController,
    private val container: FrameLayout,
    private val docOf: () -> NoteDocument?,
    private val onChanged: () -> Unit,
) {
    private val anchor = View(a).also { container.addView(it, FrameLayout.LayoutParams(1, 1)) }

    init {
        text.onLinkButton = { showTextLinkMenu() }
        text.onLinkQuery = { q, start -> onLinkQuery(q, start) }
    }

    // ------------------------------------------------------------------ when a note opens

    /**
     * Bring auto-labelled links up to date and note which targets are gone (call on the
     * repository's thread, before the note is shown). True when a label changed.
     */
    fun prepare(d: NoteDocument): Boolean {
        val lib = repo.library()
        val changed = Links.relabelAll(d, LinkLabels.labeler(a, repo, lib))
        RichText.missingTargets = RichText.missingTargets + LinkLabels.missing(repo, lib, d)
        Links.pruneInk(d)
        return changed
    }

    /** Back in this note after following a link: titles may have changed since. */
    fun refresh() {
        val d = docOf() ?: return
        a.lifecycleScope.launch {
            val copy = d.snapshotCopy()
            val changed = withContext(repo.dispatcher) { prepare(copy) }
            if (changed && docOf() === d) {
                for (i in d.texts.indices) {
                    val now = copy.text(d.texts[i].id) ?: continue
                    if (now.text != d.texts[i].text || now.spans != d.texts[i].spans) d.texts[i] = now
                }
                onChanged()
            }
            canvas.invalidateBase()
        }
    }

    /** Scroll to a link's place in this note and light it up. */
    fun goTo(link: NoteLink) {
        val d = docOf() ?: return
        val spot = Links.resolve(d, link) ?: return
        canvas.reveal(spot)
    }

    /** Show where this note links to [targetId] (opened from "Linked from"). */
    fun showLinkTo(targetId: String) {
        val d = docOf() ?: return
        for (t in d.texts) for (sp in Links.inText(t)) {
            if (NoteLink.parse(sp.value)?.targetId == targetId) return canvas.reveal(LinkSpot.Text(t.id, sp.start, sp.end))
        }
        for (l in d.inkLinks) if (NoteLink.parse(l.link)?.targetId == targetId) return canvas.reveal(LinkSpot.Ink(l.strokes))
    }

    // ------------------------------------------------------------------ following

    fun onTap(hit: NoteCanvasView.LinkHit, long: Boolean) {
        val link = NoteLink.parse(hit.uri) ?: return
        if (long) showLinkMenu(hit, link) else follow(link)
    }

    /** Open what [link] points to. */
    fun follow(link: NoteLink, beside: Boolean = false) {
        val d = docOf() ?: return
        text.finish()
        if (link.noteId != null && link.noteId == d.id) {
            if (Links.resolve(d, link) == null) Toast.makeText(a, R.string.link_same_note, Toast.LENGTH_SHORT).show()
            goTo(link)
            return
        }
        a.lifecycleScope.launch {
            val target = withContext(repo.dispatcher) { LinkTarget.of(repo.library(), link) { repo.titleOf(it) } } ?: return@launch
            when {
                target.missing -> missing(link)
                target.trashed -> askRestore(target, link, beside)
                else -> open(target, link, beside)
            }
        }
    }

    private fun missing(link: NoteLink) {
        RichText.missingTargets = RichText.missingTargets + listOfNotNull(link.targetId)
        canvas.invalidateBase()
        Snackbar.make(canvas, R.string.link_missing, Snackbar.LENGTH_LONG).show()
    }

    private fun askRestore(t: LinkTarget, link: NoteLink, beside: Boolean) {
        val name = if (t.hidden) a.getString(R.string.link_private) else t.title.ifBlank { a.getString(R.string.untitled) }
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.link_trashed_title)
            .setMessage(a.getString(R.string.link_trashed_msg, name))
            .setPositiveButton(R.string.link_restore_open) { _, _ ->
                a.lifecycleScope.launch {
                    withContext(repo.dispatcher) {
                        repo.updateLibrary { lib ->
                            if (t.isFolder) lib.path(t.id).filter { it.trashedAt > 0 }.forEach { lib.restoreFolder(it.id) }
                            else {
                                lib.restoreNote(t.id)
                                lib.path(lib.placement(t.id).folderId).filter { it.trashedAt > 0 }.forEach { lib.restoreFolder(it.id) }
                            }
                        }
                    }
                    open(t.copy(trashed = false), link, beside)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun open(t: LinkTarget, link: NoteLink, beside: Boolean) {
        if (t.isFolder) {
            a.startActivity(Intent(a, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_FOLDER, t.id))
            return
        }
        // Already open in an editor: go back to it (or, in the window beside, show the place there).
        val holder = SideBySide.editorFor(t.id)
        if (holder != null && holder !== a) {
            if (holder.taskId == a.taskId) {
                LinkNav.finishAbove(holder)
            } else {
                Toast.makeText(a, R.string.beside_already_open, Toast.LENGTH_SHORT).show()
            }
            holder.revealLink(link)
            return
        }
        val i = EditorActivity.intent(a, t.id).putExtra(EditorActivity.EXTRA_LINK, link.toUri())
        if (beside) {
            i.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        a.startActivity(i)
    }

    // ------------------------------------------------------------------ a link's menu

    private fun popupAt(x: Float, y: Float): PopupMenu {
        anchor.translationX = x
        anchor.translationY = y
        return PopupMenu(a, anchor, Gravity.NO_GRAVITY)
    }

    private fun showLinkMenu(hit: NoteCanvasView.LinkHit, link: NoteLink) {
        popupAt(hit.screenX, hit.screenY).apply {
            menu.add(0, 1, 0, R.string.link_open)
            if (!link.isFolder) menu.add(0, 2, 1, R.string.link_open_beside)
            menu.add(0, 3, 2, R.string.link_edit)
            menu.add(0, 4, 3, R.string.link_remove)
            menu.add(0, 5, 4, R.string.link_copy)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> follow(link)
                    2 -> follow(link, beside = true)
                    3 -> pick { c -> relink(hit, link, c) }
                    4 -> if (hit.inkLinkId != null) canvas.setInkLink(hit.inkLinkId, null)
                    else if (hit.textId != null) canvas.setTextLink(hit.textId, hit.start, hit.end, null)
                    5 -> copied(link, null)
                }
                true
            }
            show()
        }
    }

    /** Point a link somewhere else; an auto-labelled one gets the new target's name. */
    private fun relink(hit: NoteCanvasView.LinkHit, old: NoteLink, c: LinkChoice) {
        val new = c.link.copy(auto = old.auto)
        if (hit.inkLinkId != null) { canvas.setInkLink(hit.inkLinkId, new.toUri()); return }
        val t = docOf()?.text(hit.textId) ?: return
        val spans = Links.setLink(t.spans, hit.start, hit.end, new.toUri())
        val label = LinkLabels.labelNow(a, c, new)
        val out = Links.relabel(t.copy(spans = spans)) { if (it == new) label else null } ?: t.copy(spans = spans)
        canvas.rewriteText(t, out.text, out.spans)
        if (!new.auto && c.hidden) warnHidden()
    }

    private fun pick(onPick: (LinkChoice) -> Unit) = LinkPicker.show(a, repo, docOf()?.id, onPick = onPick)

    private fun warnHidden() = Snackbar.make(canvas, R.string.link_hidden_warning, Snackbar.LENGTH_LONG).show()

    // ------------------------------------------------------------------ making links in text

    private fun showTextLinkMenu() {
        val sel = text.selectedRange()
        val existing = text.linkAtCursor()
        PopupMenu(a, a.findViewById(R.id.text_link)).apply {
            menu.add(0, 1, 0, R.string.link_to)
            if (sel != null) menu.add(0, 2, 1, R.string.link_copy_words)
            if (LinkClipboard.link != null) menu.add(0, 3, 2, R.string.link_paste)
            if (existing != null) {
                menu.add(0, 4, 3, R.string.link_edit)
                menu.add(0, 5, 4, R.string.link_remove)
            }
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> pick { c -> linkTyped(c, sel) }
                    2 -> copyWords(sel ?: return@setOnMenuItemClickListener true)
                    3 -> LinkClipboard.choice()?.let { c -> linkTyped(c, sel) }
                    4 -> pick { c ->
                        val old = NoteLink.parse(existing!!.third)
                        val new = c.link.copy(auto = old?.auto == true)
                        if (new.auto) text.insertLink(existing.first, existing.second, LinkLabels.labelNow(a, c, new), new.toUri())
                        else text.linkRange(existing.first, existing.second, new.toUri())
                    }
                    5 -> text.linkRange(existing!!.first, existing.second, null)
                }
                true
            }
            show()
        }
    }

    /** Link the selected words to [c]; with nothing selected, insert its name as the link. */
    private fun linkTyped(c: LinkChoice, sel: Pair<Int, Int>?) {
        if (sel != null) {
            text.linkRange(sel.first, sel.second, c.link.copy(auto = false).toUri())
            if (c.hidden) warnHidden()
        } else {
            val link = c.link.copy(auto = true)
            val at = text.cursor().coerceAtLeast(0)
            text.insertLink(at, at, LinkLabels.labelNow(a, c, link), link.toUri())
        }
    }

    /** Copy a link to the selected words (the text box is saved first, so the link has a box to point at). */
    private fun copyWords(sel: Pair<Int, Int>) {
        val d = docOf() ?: return
        val id = text.finish() ?: return
        val t = d.text(id) ?: return
        a.lifecycleScope.launch {
            val (target, encrypted) = withContext(repo.dispatcher) {
                LinkTarget.of(repo.library(), NoteLink.toNote(d.id)) { repo.titleOf(it) } to repo.cipher.isEncrypted(d.id)
            }
            val private = LinkLabel.isPrivate(target, encrypted)
            copied(NoteLink.toText(d.id, t, sel.first, sel.second, private), target)
        }
    }

    // ------------------------------------------------------------------ "[["

    private var popup: ListPopupWindow? = null
    private var choices: List<LinkChoice>? = null
    private var loading = false

    private fun onLinkQuery(q: String?, start: Int) {
        if (q == null) {
            popup?.dismiss()
            popup = null
            if (!text.isEditing) choices = null
            return
        }
        val all = choices
        if (all == null) {
            if (loading) return
            loading = true
            a.lifecycleScope.launch {
                choices = withContext(repo.dispatcher) { LinkPicker.choices(a, repo, docOf()?.id) }
                loading = false
                // Ask again for the words typed meanwhile.
                if (text.isEditing) text.editor.text?.let { t -> text.editor.setSelection(text.editor.selectionEnd.coerceAtMost(t.length)) }
                showSuggestions(q, start)
            }
            return
        }
        showSuggestions(q, start)
    }

    private fun showSuggestions(q: String, start: Int) {
        val matches = LinkPicker.filter(choices.orEmpty(), q).take(8)
        if (matches.isEmpty() || !text.isEditing) {
            popup?.dismiss(); popup = null
            return
        }
        val items = matches.toMutableList()
        val p = popup ?: ListPopupWindow(a).also { popup = it }
        p.anchorView = text.editor
        p.isModal = false
        p.inputMethodMode = ListPopupWindow.INPUT_METHOD_NEEDED
        p.width = (300 * a.resources.displayMetrics.density).toInt()
        p.setAdapter(LinkPicker.adapter(a, items))
        p.setOnItemClickListener { _, _, pos, _ ->
            val c = items[pos]
            val link = c.link.copy(auto = true)
            p.dismiss(); popup = null
            text.insertLink(start, text.cursor(), LinkLabels.labelNow(a, c, link), link.toUri())
        }
        p.show()
    }

    // ------------------------------------------------------------------ handwriting

    /** Lasso → Smart: the link items. */
    fun addInkItems(menu: android.view.Menu, base: Int) {
        menu.add(0, base, 10, R.string.link_ink)
        menu.add(0, base + 1, 11, R.string.link_copy_ink)
        if (canvas.lassoInkLink() != null) menu.add(0, base + 2, 12, R.string.link_remove)
    }

    fun onInkItem(id: Int, base: Int): Boolean {
        when (id) {
            base -> pick { c -> canvas.linkLassoInk(c.link.copy(auto = false).toUri()) }
            base + 1 -> copyInk()
            base + 2 -> canvas.linkLassoInk(null)
            else -> return false
        }
        return true
    }

    private fun copyInk() {
        val d = docOf() ?: return
        val ids = canvas.lassoStrokeIds()
        if (ids.isEmpty()) return
        val b = canvas.lassoLinkBounds()
        a.lifecycleScope.launch {
            val target = withContext(repo.dispatcher) { LinkTarget.of(repo.library(), NoteLink.toNote(d.id)) { repo.titleOf(it) } }
            copied(NoteLink.toInk(d.id, ids, b, d.layout.pageIndexAt(b[1])), target)
        }
    }

    // ------------------------------------------------------------------ ⋮ menu

    /** ⋮ → Copy link to this page (paged notes) or this spot (the infinite canvas). */
    fun copyPageLink() {
        val d = docOf() ?: return
        text.finish()
        val link = if (d.layout.isPaged) NoteLink.toPage(d.id, canvas.currentPageIndex())
        else NoteLink(noteId = d.id, region = canvas.visiblePageArea().toList())
        a.lifecycleScope.launch {
            val target = withContext(repo.dispatcher) { LinkTarget.of(repo.library(), NoteLink.toNote(d.id)) { repo.titleOf(it) } }
            copied(link, target)
        }
    }

    private fun copied(link: NoteLink, target: LinkTarget?) {
        val d = docOf()
        LinkClipboard.link = link.copy(auto = false)
        if (target != null) {
            LinkClipboard.title = target.title.ifBlank { d?.title.orEmpty() }.ifBlank { a.getString(R.string.untitled) }
            LinkClipboard.locked = target.locked
            LinkClipboard.hidden = target.hidden
        } else {
            LinkClipboard.title = d?.title?.ifBlank { null } ?: a.getString(R.string.untitled)
            LinkClipboard.locked = false
            LinkClipboard.hidden = false
        }
        a.invalidateOptionsMenu()
        Toast.makeText(a, R.string.link_copied, Toast.LENGTH_LONG).show()
    }

    /** ⋮ → Paste link here: a new text box whose words are the link. */
    fun pasteLinkBox() {
        val c = LinkClipboard.choice() ?: return
        text.finish()
        val link = c.link.copy(auto = true)
        val label = LinkLabels.labelNow(a, c, link)
        canvas.addTextBox(label, RichText.DEFAULT_SIZE.toFloat(), text.defaultStyle.color)
        val t = canvas.selectedTextBox() ?: return
        canvas.setTextLink(t.id, 0, t.text.length, link.toUri())
    }

    /** ⋮ → Linked from…: notes that link here (never ones locked right now, or hidden ones unless the hidden shelf is open). */
    fun showLinkedFrom() {
        val d = docOf() ?: return
        text.finish()
        a.lifecycleScope.launch {
            val rows = withContext(repo.dispatcher) {
                val lib = repo.library()
                val untitled = a.getString(R.string.untitled)
                repo.linkedFrom(setOf(d.id)).filter { id ->
                    id != d.id && !lib.isNoteTrashed(id) &&
                        (Vault.hiddenShelf || !lib.isNoteHidden(id)) &&
                        lib.noteLocks(id).all { Vault.isUnlocked(it.first) }
                }.map { id ->
                    val title = repo.titleOf(id).orEmpty().ifBlank { untitled }
                    val where = lib.path(lib.placement(id).folderId).joinToString(" › ") { it.name }
                    LinkChoice(NoteLink.toNote(id), title, where.ifEmpty { a.getString(R.string.link_kind_note) }, false, lib.isNoteProtected(id), lib.isNoteHidden(id))
                }.sortedBy { it.title.lowercase() }
            }
            if (rows.isEmpty()) {
                MaterialAlertDialogBuilder(a).setTitle(R.string.link_linked_from).setMessage(R.string.link_linked_from_none)
                    .setPositiveButton(android.R.string.ok, null).show()
                return@launch
            }
            MaterialAlertDialogBuilder(a)
                .setTitle(R.string.link_linked_from)
                .setAdapter(LinkPicker.adapter(a, rows.toMutableList())) { _, which ->
                    val id = rows[which].link.noteId!!
                    val holder = SideBySide.editorFor(id)
                    if (holder != null) {
                        follow(rows[which].link)
                        holder.showLinkTo(d.id)
                    } else {
                        a.startActivity(EditorActivity.intent(a, id).putExtra(EditorActivity.EXTRA_SHOW_LINK_TO, d.id))
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    fun release() {
        popup?.dismiss()
        popup = null
    }
}

/**
 * The app's screens in the order they were opened, so following a link back to a note that is
 * already open can close the screens on top of it (like pressing back until it shows).
 */
object LinkNav {
    private val screens = ArrayList<WeakReference<Activity>>()

    fun register(app: android.app.Application) {
        app.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) {
                synchronized(screens) { screens += WeakReference(activity) }
            }
            override fun onActivityDestroyed(activity: Activity) {
                synchronized(screens) { screens.removeAll { it.get() == null || it.get() === activity } }
            }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) {}
        })
    }

    /** Close every screen opened after [target] in its task. */
    fun finishAbove(target: Activity) {
        val above = synchronized(screens) {
            val i = screens.indexOfFirst { it.get() === target }
            if (i < 0) return
            screens.drop(i + 1).mapNotNull { it.get() }.filter { it.taskId == target.taskId }
        }
        above.forEach { it.finish() }
    }
}
