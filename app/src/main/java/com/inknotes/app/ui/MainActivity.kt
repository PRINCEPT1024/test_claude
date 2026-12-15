package com.inknotes.app.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.snackbar.Snackbar
import com.inknotes.app.R
import com.inknotes.app.ai.StudyTools
import com.inknotes.app.model.Srs
import com.inknotes.app.data.AutoBackup
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.model.BackupArchive
import com.inknotes.app.model.Folder
import com.inknotes.app.model.Library
import com.inknotes.app.model.NotePlacement
import com.inknotes.app.model.NoteSearch
import com.inknotes.app.model.NoteSummary
import com.inknotes.app.model.Shelf
import com.inknotes.app.model.SortOrder
import com.inknotes.app.model.Sorting
import com.inknotes.app.model.newId
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * The library: notebooks (with sections) shown as covers, notes as page previews, plus
 * All notes / Recent / Favourites / tag views, search, and backup.
 */
class MainActivity : AppCompatActivity() {

    private enum class Mode { HOME, NOTEBOOKS, ALL, RECENT, FAVORITES, TAG }

    private lateinit var repo: NoteRepository
    private lateinit var adapter: LibraryAdapter
    private lateinit var emptyView: TextView
    private lateinit var toolbar: MaterialToolbar
    private lateinit var chips: ChipGroup
    private lateinit var fab: ExtendedFloatingActionButton
    private lateinit var list: RecyclerView
    private lateinit var shelf: RecyclerView
    private lateinit var shelfAdapter: ShelfAdapter
    private var shelfColumns = 3
    /** Shelf sections showing every shelf (long ones fold down to their first shelves). */
    private val openSections = HashSet<Shelf.Section>()
    /** The open notebook was taken from the bookshelf, so going back returns there. */
    private var fromHome = false
    /** The bar's own background and colour, put back when leaving a notebook. */
    private var toolbarBackground: android.graphics.drawable.Drawable? = null
    private var toolbarColor = 0

    private var mode = Mode.HOME
    /** Open notebook / section in [Mode.NOTEBOOKS] (null: the shelf of notebooks). */
    private var folderId: String? = null
    private var tag: String? = null
    private var query = ""

    private var notes: List<NoteSummary> = emptyList()
    /** A copy of the library for the UI thread (the repository's is changed on its thread). */
    private var library = Library()
    private var shownTags: List<String> = emptyList()

    private val upCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = goUp()
    }

    private val createBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) backUpTo(uri)
    }
    private val chooseAutoBackupFile =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri != null) {
                AutoBackup.enable(this, uri)
                snack(getString(R.string.auto_backup_on_msg, displayName(uri)))
            }
        }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** The focus timer and review reminder notify; Android 13+ asks first. */
    private fun askNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun showToday() =
        TodayDialog.show(this, repo, ::askNotifications) { id -> startActivity(EditorActivity.intent(this, id)) }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_TODAY, false)) showToday()
    }

    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) confirmRestore(uri)
    }
    private val openPdf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importPdf(uri)
    }
    private val openPictures = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importPictures(uris)
    }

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

        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        toolbar.setNavigationOnClickListener { goUp() }
        emptyView = findViewById(R.id.empty)
        chips = findViewById(R.id.view_chips)
        fab = findViewById(R.id.fab_new)

        savedInstanceState?.let {
            mode = runCatching { Mode.valueOf(it.getString(STATE_MODE, "")) }.getOrDefault(Mode.HOME)
            folderId = it.getString(STATE_FOLDER)
            tag = it.getString(STATE_TAG)
            fromHome = it.getBoolean(STATE_FROM_HOME, false)
            it.getStringArrayList(STATE_OPEN_SECTIONS)?.forEach { s ->
                runCatching { Shelf.Section.valueOf(s) }.getOrNull()?.let(openSections::add)
            }
        }

        toolbarBackground = toolbar.background
        toolbarColor = com.google.android.material.color.MaterialColors.getColor(toolbar, com.google.android.material.R.attr.colorSurface)
        setUpShelf()
        list = findViewById(R.id.list)
        val minCellPx = resources.getDimensionPixelSize(R.dimen.note_card_min_width)
        val span = max(2, resources.displayMetrics.widthPixels / minCellPx)
        val grid = GridLayoutManager(this, span)
        adapter = LibraryAdapter()
        grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                when (adapter.currentList.getOrNull(position)) { is Row.Header, is Row.SortBar -> span; else -> 1 }
        }
        list.layoutManager = grid
        list.adapter = adapter

        fab.setOnClickListener { newNote() }
        onBackPressedDispatcher.addCallback(this, upCallback)
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_OPEN_TODAY, false)) showToday()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_FROM_HOME, fromHome)
        outState.putStringArrayList(STATE_OPEN_SECTIONS, ArrayList(openSections.map { it.name }))
        outState.putString(STATE_MODE, mode.name)
        outState.putString(STATE_FOLDER, folderId)
        outState.putString(STATE_TAG, tag)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // ------------------------------------------------------------------ loading

    private fun refresh() {
        lifecycleScope.launch {
            val (n, lib) = withContext(repo.dispatcher) {
                val all = repo.listNotes()
                repo.updateLibrary { it.prune(all.map { s -> s.id }.toSet()) }
                all to Library.fromJson(repo.library().toJson())
            }
            notes = n
            library = lib
            if (folderId != null && library.folder(folderId) == null) folderId = null
            if (tag != null && tag !in library.allTags()) { tag = null; if (mode == Mode.TAG) mode = Mode.ALL }
            render()
        }
    }

    /** Change the library on the repository's thread, then reload. */
    private fun editLibrary(change: (Library) -> Unit) {
        lifecycleScope.launch {
            withContext(repo.dispatcher) { repo.updateLibrary(change) }
            refresh()
        }
    }

    // ------------------------------------------------------------------ rows

    private sealed class Row {
        abstract val key: String
        data class Header(val text: String) : Row() { override val key = "h:$text" }
        /** The list's order, at its top (tap to change). */
        data class SortBar(val label: String) : Row() { override val key = "sort" }
        data class FolderRow(val folder: Folder, val count: Int, val sections: Int) : Row() {
            override val key = "f:${folder.id}"
        }
        data class NoteRow(val note: NoteSummary, val placement: NotePlacement, val line: String) : Row() {
            override val key = "n:${note.id}"
        }
    }

    private fun render() {
        renderChips()
        renderToolbar()
        val rows = ArrayList<Row>()
        val ids = notes.map { it.id }
        fun noteRow(n: NoteSummary, line: String? = null) =
            Row.NoteRow(n, library.placement(n.id), line ?: DateUtils.getRelativeTimeSpanString(n.updatedAt).toString())
        fun folderRow(f: Folder) = Row.FolderRow(f, library.countIn(f.id, ids), library.children(f.id).size)

        val q = NoteSearch.parse(query)
        val order = SortPrefs.list(this)
        val untitled = getString(R.string.untitled)
        fun sortNotes(list: List<NoteSummary>) = Sorting.notes(list, order, untitled)
        val home = mode == Mode.HOME && q.isEmpty
        shelf.isVisible = home
        list.isVisible = !home
        if (home) {
            emptyView.isVisible = false
            renderShelf()
            return
        }
        if (!q.isEmpty) {
            val folders = if (q.words.isEmpty()) emptyList() else
                library.folders.filter { f -> q.words.all { it in NoteSearch.fold(f.name) } }
            val found = notes.filter { NoteSearch.matches(q, it.title, it.text, library.placement(it.id).tags) }
            if (folders.isNotEmpty()) {
                rows += Row.Header(getString(R.string.header_notebooks))
                folders.forEach { rows += folderRow(it) }
            }
            rows += Row.Header(resources.getQuantityString(R.plurals.search_results, found.size, found.size))
            found.forEach { n ->
                val snip = NoteSearch.snippet(q, n.text)
                rows += noteRow(n, snip.ifEmpty { null })
            }
            show(rows, getString(R.string.search_none))
            return
        }

        when (mode) {
            Mode.HOME -> Unit // drawn by renderShelf
            Mode.NOTEBOOKS -> {
                val folders = Sorting.folders(library.children(folderId), order, Sorting.folderDates(library, notes))
                val here = library.notesIn(folderId, ids).toSet()
                val inside = sortNotes(notes.filter { it.id in here })
                if (folders.isNotEmpty()) {
                    rows += Row.Header(getString(if (folderId == null) R.string.header_notebooks else R.string.header_sections))
                    folders.forEach { rows += folderRow(it) }
                }
                if (inside.isNotEmpty()) {
                    if (folders.isNotEmpty()) rows += Row.Header(getString(R.string.header_notes))
                    inside.forEach { rows += noteRow(it) }
                }
                show(rows, getString(if (folderId == null) R.string.empty_notes else R.string.empty_folder), sortable = true)
            }
            Mode.ALL -> {
                sortNotes(notes).forEach { rows += noteRow(it) }
                show(rows, getString(R.string.empty_notes), sortable = true)
            }
            Mode.RECENT -> {
                notes.filter { library.placement(it.id).lastOpenedAt > 0 }
                    .sortedByDescending { library.placement(it.id).lastOpenedAt }
                    .take(RECENT_LIMIT)
                    .forEach { rows += noteRow(it, getString(R.string.opened_at, relative(library.placement(it.id).lastOpenedAt))) }
                show(rows, getString(R.string.empty_recent))
            }
            Mode.FAVORITES -> {
                sortNotes(notes.filter { library.placement(it.id).favorite }).forEach { rows += noteRow(it) }
                show(rows, getString(R.string.empty_favorites), sortable = true)
            }
            Mode.TAG -> {
                val t = tag?.lowercase()
                sortNotes(notes.filter { n -> library.placement(n.id).tags.any { it.lowercase() == t } }).forEach { rows += noteRow(it) }
                show(rows, getString(R.string.empty_notes), sortable = true)
            }
        }
    }

    private fun show(rows: List<Row>, empty: String, sortable: Boolean = false) {
        val items = rows.count { it is Row.FolderRow || it is Row.NoteRow }
        // Only worth offering once there are two things to put in order.
        val shown = if (sortable && items >= 2) listOf(Row.SortBar(ShelfAdapter.sortLabel(this, SortPrefs.list(this)))) + rows else rows
        adapter.submitList(shown)
        emptyView.text = empty
        emptyView.isVisible = items == 0
    }

    private fun relative(t: Long) = DateUtils.getRelativeTimeSpanString(t).toString()

    private fun renderToolbar() {
        val inFolder = mode == Mode.NOTEBOOKS && folderId != null && query.isBlank()
        val path = library.path(folderId)
        if (inFolder) {
            val here = path.last()
            toolbar.title = here.name
            // Say plainly where we are: a notebook, or a section of one.
            toolbar.subtitle = if (path.size > 1) getString(R.string.in_section, path.dropLast(1).joinToString(" › ") { it.name })
            else getString(R.string.in_notebook)
            toolbar.setNavigationIcon(R.drawable.ic_arrow_back)
            toolbar.setNavigationContentDescription(R.string.back)
            // The bar takes on the notebook's cover colour, so it never looks like the home screen.
            val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            toolbar.setBackgroundColor(ColorUtils.blendARGB(path.first().color, toolbarColor, if (night) 0.55f else 0.62f))
        } else {
            toolbar.title = getString(R.string.app_name)
            toolbar.subtitle = if (mode == Mode.HOME && query.isBlank()) getString(R.string.home_subtitle) else null
            toolbar.navigationIcon = null
            toolbar.background = toolbarBackground
        }
        upCallback.isEnabled = inFolder || mode != Mode.HOME
        invalidateOptionsMenu()
    }

    // ------------------------------------------------------------------ home bookshelf

    private val shelfActions = object : ShelfActions {
        override fun openNotebook(f: Folder) = openFolder(f, fromShelf = true)
        override fun notebookMenu(f: Folder, anchor: View) = showFolderMenu(f, anchor)
        override fun openNote(n: NoteSummary) = startActivity(EditorActivity.intent(this@MainActivity, n.id))
        override fun noteMenu(n: NoteSummary, anchor: View) = showNoteMenu(n, anchor)
        override fun newNotebook() = showFolderDialog(null, null)
        override fun newNote() = this@MainActivity.newNote()
        override fun toggleSection(section: Shelf.Section) {
            if (!openSections.add(section)) openSections.remove(section)
            renderShelf()
        }
        override fun sortSection(section: Shelf.Section, order: SortOrder, anchor: View) {
            val notebooks = section == Shelf.Section.NOTEBOOKS
            ShelfSortPanel.show(
                anchor,
                getString(if (notebooks) R.string.sort_shelf_notebooks else R.string.sort_shelf_notes),
                order,
                if (notebooks) getString(R.string.sort_notebook_footnote) else null,
            ) { picked ->
                SortPrefs.setShelf(this@MainActivity, section, picked)
                renderShelf()
            }
        }
    }

    private fun setUpShelf() {
        shelf = findViewById(R.id.shelf)
        shelf.layoutManager = LinearLayoutManager(this)
        shelfAdapter = ShelfAdapter(shelfActions) { shelfColumns }
        shelf.adapter = shelfAdapter
        shelf.itemAnimator = null
        shelfColumns = Shelf.columns(resources.displayMetrics.widthPixels, resources.displayMetrics.density)
        // Fit the shelves to the real width once it is known (split screen, tablets, rotation).
        shelf.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val cols = Shelf.columns(v.width, resources.displayMetrics.density)
            if (v.width > 0 && cols != shelfColumns) {
                shelfColumns = cols
                v.post { renderShelf(force = true) }
            }
        }
    }

    /** Notebooks and loose notes, each in its chosen order, on their shelves. */
    private fun renderShelf(force: Boolean = false) {
        val ids = notes.map { it.id }
        val orders = Shelf.Section.entries.associateWith { SortPrefs.shelf(this, it) }
        val dates = Sorting.folderDates(library, notes)
        val notebooks = Sorting.folders(library.children(null), orders.getValue(Shelf.Section.NOTEBOOKS), dates).map { f ->
            ShelfNotebook(f, library.countIn(f.id, ids), library.children(f.id).size)
        }
        val untitled = getString(R.string.untitled)
        val loose = notes.filter { n ->
            val fid = library.placement(n.id).folderId
            fid == null || library.folder(fid) == null
        }
        val looseBooks = Sorting.notes(loose, orders.getValue(Shelf.Section.NOTES), untitled).map { n ->
            ShelfNote(n, library.placement(n.id).favorite)
        }
        val rows = Shelf.rows(notebooks, looseBooks, shelfColumns, openSections, orders)
        if (force) shelfAdapter.submitList(null)
        shelfAdapter.submitList(rows)
    }

    private fun goHome() {
        mode = Mode.HOME
        folderId = null
        fromHome = false
        if (query.isNotBlank()) {
            query = ""
            searchItem?.collapseActionView()
        }
        render()
        shelf.scrollToPosition(0)
    }

    private fun renderChips() {
        val tags = library.allTags()
        if (chips.childCount == 0 || tags != shownTags) {
            shownTags = tags
            chips.setOnCheckedStateChangeListener(null)
            chips.removeAllViews()
            addChip(R.id.chip_home, getString(R.string.view_home))
            addChip(R.id.chip_notebooks, getString(R.string.view_notebooks))
            addChip(R.id.chip_all, getString(R.string.view_all))
            addChip(R.id.chip_recent, getString(R.string.view_recent))
            addChip(R.id.chip_favorites, getString(R.string.view_favorites))
            tags.forEachIndexed { i, t -> addChip(TAG_CHIP_BASE + i, "#$t") }
        }
        val checked = when (mode) {
            Mode.HOME -> R.id.chip_home
            Mode.NOTEBOOKS -> R.id.chip_notebooks
            Mode.ALL -> R.id.chip_all
            Mode.RECENT -> R.id.chip_recent
            Mode.FAVORITES -> R.id.chip_favorites
            Mode.TAG -> TAG_CHIP_BASE + shownTags.indexOfFirst { it.equals(tag, ignoreCase = true) }.coerceAtLeast(0)
        }
        chips.setOnCheckedStateChangeListener(null)
        chips.check(checked)
        chips.setOnCheckedStateChangeListener { _, ids ->
            val id = ids.firstOrNull() ?: return@setOnCheckedStateChangeListener
            when (id) {
                R.id.chip_home -> { goHome(); return@setOnCheckedStateChangeListener }
                R.id.chip_notebooks -> { mode = Mode.NOTEBOOKS; fromHome = false }
                R.id.chip_all -> mode = Mode.ALL
                R.id.chip_recent -> mode = Mode.RECENT
                R.id.chip_favorites -> mode = Mode.FAVORITES
                else -> { mode = Mode.TAG; tag = shownTags.getOrNull(id - TAG_CHIP_BASE) }
            }
            render()
        }
    }

    private fun addChip(id: Int, text: String) {
        val chip = Chip(this).apply {
            setChipDrawable(ChipDrawable.createFromAttributes(context, null, 0, com.google.android.material.R.style.Widget_Material3_Chip_Filter))
            this.id = id
            this.text = text
            isCheckable = true
        }
        chips.addView(chip)
    }

    /** Back: out of a section, out of a notebook (to the shelf if it came from there), then home. */
    private fun goUp() {
        if (mode == Mode.NOTEBOOKS && folderId != null) {
            val parent = library.folder(folderId)?.parentId
            if (parent == null && fromHome) {
                goHome()
                return
            }
            folderId = parent
            render()
        } else if (mode != Mode.HOME) {
            goHome()
        }
    }

    private fun openFolder(f: Folder, fromShelf: Boolean = false) {
        if (fromShelf) fromHome = true
        else if (mode != Mode.NOTEBOOKS) fromHome = false
        mode = Mode.NOTEBOOKS
        folderId = f.id
        if (query.isNotBlank()) {
            query = ""
            searchItem?.collapseActionView()
        }
        render()
    }

    // ------------------------------------------------------------------ notes

    /** Where a note made now belongs: the open notebook, tag or favourites (null: nowhere). */
    private fun currentPlacement(): NotePlacement? {
        val folder = if (mode == Mode.NOTEBOOKS) folderId else null
        val t = if (mode == Mode.TAG) tag else null
        val fav = mode == Mode.FAVORITES
        return if (folder != null || t != null || fav) NotePlacement(folderId = folder, tags = listOfNotNull(t), favorite = fav)
        else null
    }

    private fun newNote() {
        val id = newId()
        val placement = currentPlacement()
        if (placement != null) {
            lifecycleScope.launch {
                withContext(repo.dispatcher) { repo.updateLibrary { lib -> lib.update(id) { placement } } }
                startActivity(EditorActivity.intent(this@MainActivity, id))
            }
        } else {
            startActivity(EditorActivity.intent(this, id))
        }
    }

    /** Make a note from a PDF (each page a sheet to write on) and open it. */
    private fun importPdf(uri: Uri) {
        val title = displayName(uri).substringBeforeLast('.').trim()
        val placement = currentPlacement()
        snack(getString(R.string.importing_pdf))
        lifecycleScope.launch {
            val id = withContext(repo.dispatcher) { repo.importPdf(uri, title, placement) }
            if (id == null) {
                snack(getString(R.string.import_pdf_failed))
                return@launch
            }
            refresh()
            startActivity(EditorActivity.intent(this@MainActivity, id))
        }
    }

    /** PDF, pictures, or (not readable here) Word / PowerPoint, which are saved as PDF first. */
    private fun showImportDialog() {
        val items = arrayOf(getString(R.string.import_kind_pdf), getString(R.string.import_kind_pictures), getString(R.string.import_kind_office))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.import_title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> openPdf.launch(arrayOf("application/pdf"))
                    1 -> openPictures.launch(arrayOf("image/*"))
                    else -> MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.import_kind_office)
                        .setMessage(R.string.import_office_help)
                        .setPositiveButton(R.string.import_kind_pdf) { _, _ -> openPdf.launch(arrayOf("application/pdf")) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun importPictures(uris: List<Uri>) {
        val title = if (uris.size == 1) displayName(uris[0]).substringBeforeLast('.').trim() else ""
        val placement = currentPlacement()
        snack(getString(R.string.importing_pictures))
        lifecycleScope.launch {
            val id = withContext(repo.dispatcher) { repo.importPictures(uris, title, placement) }
            if (id == null) {
                snack(getString(R.string.import_pictures_failed))
                return@launch
            }
            refresh()
            startActivity(EditorActivity.intent(this@MainActivity, id))
        }
    }

    private fun shareNote(note: NoteSummary) {
        ShareDialog.show(this, note.title, notebook = false) {
            listOfNotNull(repo.load(note.id))
        }
    }

    /** Every note of a notebook (its own first, then each section's), oldest first. */
    private fun shareNotebook(f: Folder) {
        val ids = notes.map { it.id }
        val created = notes.associate { it.id to it.createdAt }
        val ordered = library.descendants(f.id).flatMap { fid ->
            library.notesIn(fid, ids).sortedBy { created[it] ?: 0L }
        }
        if (ordered.isEmpty()) {
            snack(getString(R.string.notebook_empty))
            return
        }
        ShareDialog.show(this, f.name, notebook = true) { ordered.mapNotNull { repo.load(it) } }
    }

    private fun showNoteMenu(note: NoteSummary, anchor: View) {
        val fav = library.placement(note.id).favorite
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, R.string.rename)
            menu.add(0, 2, 1, R.string.move_to)
            menu.add(0, 3, 2, R.string.edit_tags)
            menu.add(0, 4, 3, if (fav) R.string.unfavorite else R.string.favorite)
            menu.add(0, 6, 4, R.string.share_as)
            menu.add(0, 5, 5, R.string.delete)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    6 -> shareNote(note)
                    1 -> rename(note)
                    2 -> showMoveDialog(note)
                    3 -> showTagsDialog(note)
                    4 -> editLibrary { lib -> lib.toggleFavorite(note.id) }
                    5 -> confirmDelete(note)
                }
                true
            }
            show()
        }
    }

    private fun padded(v: View): View {
        val pad = (20 * resources.displayMetrics.density).toInt()
        return FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(v) }
    }

    private fun rename(note: NoteSummary) {
        val input = EditText(this).apply {
            setText(note.title)
            setSelection(text.length)
            hint = getString(R.string.untitled)
            isSingleLine = true
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rename)
            .setView(padded(input))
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

    /** Folders as an indented list: "Biology", "   Week 3", … */
    private fun folderTree(): List<Pair<Folder, Int>> {
        val out = ArrayList<Pair<Folder, Int>>()
        fun walk(parent: String?, depth: Int) {
            for (f in library.children(parent)) {
                out += f to depth
                if (depth < 6) walk(f.id, depth + 1)
            }
        }
        walk(null, 0)
        return out
    }

    private fun showMoveDialog(note: NoteSummary) {
        val tree = folderTree()
        val labels = listOf(getString(R.string.no_notebook)) + tree.map { (f, d) -> "    ".repeat(d) + f.name }
        val current = library.placement(note.id).folderId
        val checked = if (current == null) 0 else tree.indexOfFirst { it.first.id == current } + 1
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.move_to)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, which ->
                val target = if (which == 0) null else tree[which - 1].first.id
                editLibrary { it.moveNote(note.id, target) }
                d.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showTagsDialog(note: NoteSummary) {
        val density = resources.displayMetrics.density
        val input = EditText(this).apply {
            setText(library.placement(note.id).tags.joinToString(", "))
            setSelection(text.length)
            setHint(R.string.tags_hint)
            isSingleLine = true
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input)
        }
        val existing = library.allTags()
        if (existing.isNotEmpty()) {
            val group = ChipGroup(this).apply { setPadding(0, (8 * density).toInt(), 0, 0) }
            for (t in existing) {
                group.addView(Chip(this).apply {
                    text = "#$t"
                    setOnClickListener {
                        val now = Library.parseTags(input.text.toString())
                        if (now.none { it.equals(t, ignoreCase = true) }) {
                            input.setText((now + t).joinToString(", "))
                            input.setSelection(input.text.length)
                        }
                    }
                })
            }
            column.addView(group)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.edit_tags)
            .setView(padded(column))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val tags = Library.parseTags(input.text.toString())
                editLibrary { it.setTags(note.id, tags) }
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

    // ------------------------------------------------------------------ notebooks

    private fun showFolderMenu(f: Folder, anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, R.string.edit_notebook)
            if (f.parentId == null) menu.add(0, 2, 1, R.string.new_section)
            menu.add(0, 4, 2, R.string.share_notebook)
            menu.add(0, 3, 3, R.string.delete)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    4 -> shareNotebook(f)
                    1 -> showFolderDialog(f, f.parentId)
                    2 -> showFolderDialog(null, f.id)
                    3 -> confirmDeleteFolder(f)
                }
                true
            }
            show()
        }
    }

    /** Create ([existing] null) or edit a notebook / section: name and cover colour. */
    private fun showFolderDialog(existing: Folder?, parentId: String?) {
        val density = resources.displayMetrics.density
        val input = EditText(this).apply {
            setText(existing?.name.orEmpty())
            setSelection(text.length)
            setHint(if (parentId == null) R.string.notebook_name else R.string.section_name)
            isSingleLine = true
        }
        val colors = Library.COVER_COLORS
        var color = existing?.color ?: colors[library.folders.size % colors.size]
        val swatches = ChipGroup(this).apply { setPadding(0, (12 * density).toInt(), 0, 0) }
        val size = (36 * density).toInt()
        val views = ArrayList<View>()
        fun refreshSwatches() {
            for (v in views) {
                val c = v.tag as Int
                v.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(c)
                    if (c == color) setStroke((3 * density).toInt(), ColorUtils.blendARGB(c, 0xFFFFFFFF.toInt(), 0.6f))
                }
                v.scaleX = if (c == color) 1.15f else 1f
                v.scaleY = v.scaleX
            }
        }
        for (c in colors) {
            val v = View(this).apply {
                tag = c
                layoutParams = ViewGroup.MarginLayoutParams(size, size)
                isClickable = true
                contentDescription = getString(R.string.cover_colour)
                setOnClickListener { color = c; refreshSwatches() }
            }
            views += v
            swatches.addView(v)
        }
        refreshSwatches()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input)
            addView(TextView(context).apply {
                setText(R.string.cover_colour)
                setPadding(0, (12 * density).toInt(), 0, 0)
            })
            addView(swatches)
        }
        val title = when {
            existing != null -> R.string.edit_notebook
            parentId == null -> R.string.new_notebook
            else -> R.string.new_section
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(padded(column))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = input.text.toString().trim().ifEmpty {
                    getString(if (parentId == null) R.string.untitled_notebook else R.string.untitled_section)
                }
                if (existing != null) {
                    editLibrary { it.updateFolder(existing.id) { f -> f.copy(name = name, color = color) } }
                } else {
                    val f = Folder(newId(), name, color, parentId, System.currentTimeMillis())
                    editLibrary { it.addFolder(f) }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteFolder(f: Folder) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.delete_folder_q, f.name))
            .setMessage(R.string.delete_folder_msg)
            .setPositiveButton(R.string.delete) { _, _ -> editLibrary { it.deleteFolder(f.id) } }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ backup

    private fun snack(text: String) {
        Snackbar.make(findViewById(R.id.root), text, Snackbar.LENGTH_LONG).setAnchorView(fab).show()
    }

    private fun backupFileName(): String =
        "InkNotes backup " + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) + ".zip"

    private fun backUpTo(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(repo.dispatcher) { runCatching { AutoBackup.writeTo(this@MainActivity, uri) } }
            result.fold(
                onSuccess = { snack(resources.getQuantityString(R.plurals.backup_done, it, it)) },
                onFailure = { snack(getString(R.string.backup_failed, it.message ?: "")) },
            )
        }
    }

    private fun displayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty()

    private fun showAutoBackupDialog() {
        val target = AutoBackup.target(this)
        val b = MaterialAlertDialogBuilder(this).setTitle(R.string.auto_backup)
        if (target == null) {
            b.setMessage(R.string.auto_backup_off_msg)
                .setPositiveButton(R.string.choose_backup_file) { _, _ -> chooseAutoBackupFile.launch("InkNotes auto-backup.zip") }
                .setNegativeButton(android.R.string.cancel, null)
        } else {
            val last = AutoBackup.lastBackupAt(this)
            val lastText = if (last > 0) relative(last) else getString(R.string.backup_pending)
            val error = AutoBackup.lastError(this)?.let { "\n\n" + getString(R.string.backup_last_error, it) }.orEmpty()
            b.setMessage(getString(R.string.auto_backup_status, displayName(target), lastText) + error)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.turn_off) { _, _ ->
                    AutoBackup.disable(this)
                    snack(getString(R.string.auto_backup_off))
                }
                .setNegativeButton(R.string.change_file) { _, _ -> chooseAutoBackupFile.launch("InkNotes auto-backup.zip") }
        }
        b.show()
    }

    private fun confirmRestore(uri: Uri) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.restore_backup)
            .setMessage(getString(R.string.restore_msg, displayName(uri)))
            .setPositiveButton(R.string.restore) { _, _ ->
                lifecycleScope.launch {
                    val result = withContext(repo.dispatcher) {
                        runCatching { contentResolver.openInputStream(uri)!!.use { repo.restoreBackup(it) } }
                    }
                    result.fold(
                        onSuccess = { snack(getString(R.string.restore_done, it.added, it.updated, it.skipped)) },
                        onFailure = {
                            snack(
                                if (it is BackupArchive.NotABackupException) getString(R.string.restore_not_backup)
                                else getString(R.string.restore_failed, it.message ?: ""),
                            )
                        },
                    )
                    refresh()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ menu

    private var searchItem: MenuItem? = null

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        val item = menu.findItem(R.id.action_search)
        searchItem = item
        val sv = item.actionView as SearchView
        sv.queryHint = getString(R.string.search_hint)
        sv.maxWidth = Int.MAX_VALUE
        if (query.isNotBlank()) {
            item.expandActionView()
            sv.setQuery(query, false)
        }
        sv.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(q: String?): Boolean { sv.clearFocus(); return true }
            override fun onQueryTextChange(q: String?): Boolean {
                if (query != q.orEmpty()) {
                    query = q.orEmpty()
                    render()
                }
                return true
            }
        })
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem) = true
            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                query = ""
                render()
                return true
            }
        })
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val inFolder = mode == Mode.NOTEBOOKS && folderId != null
        menu.findItem(R.id.action_new_folder)?.setTitle(if (inFolder) R.string.new_section else R.string.new_notebook)
        menu.findItem(R.id.action_home)?.isVisible = mode != Mode.HOME
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_home -> goHome()
            R.id.action_theme -> ThemeSettings.showDialog(this)
            R.id.action_new_folder -> {
                val parent = if (mode == Mode.NOTEBOOKS) folderId else null
                showFolderDialog(null, parent)
            }
            R.id.action_import_pdf -> showImportDialog()
            R.id.action_ask -> StudyDialogs.ask(this, StudyTools(this, repo)) { id -> startActivity(EditorActivity.intent(this, id)) }
            R.id.action_review -> reviewDueCards()
            R.id.action_today -> showToday()
            R.id.action_ai_key -> StudyDialogs.apiKey(this)
            R.id.action_backup -> createBackup.launch(backupFileName())
            R.id.action_auto_backup -> showAutoBackupDialog()
            R.id.action_restore -> openBackup.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    /** How notebooks, sections and notes are listed (inside notebooks and in the note lists). */
    private fun showSortDialog() {
        val orders = SortOrder.entries
        val current = SortPrefs.list(this)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sort_list_title)
            .setSingleChoiceItems(orders.map { ShelfAdapter.sortLabel(this, it) }.toTypedArray(), orders.indexOf(current)) { dialog, which ->
                SortPrefs.setList(this, orders[which])
                dialog.dismiss()
                render()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Every flashcard due today, from all notes. */
    private fun reviewDueCards() {
        lifecycleScope.launch {
            val due = withContext(repo.dispatcher) {
                val existing = repo.listNotes().map { it.id }.toSet()
                if (repo.deck().all.any { it.noteId !in existing }) repo.updateDeck { it.prune(existing) }
                Srs.dueToday(repo.deck().all, System.currentTimeMillis())
            }
            StudyDialogs.review(this@MainActivity, repo, due, getString(R.string.cards_due_title))
        }
    }

    // ------------------------------------------------------------------ adapter

    private inner class LibraryAdapter : ListAdapter<Row, RecyclerView.ViewHolder>(DIFF) {

        inner class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
            val text: TextView = view.findViewById(R.id.header)
        }

        inner class SortHolder(view: View) : RecyclerView.ViewHolder(view) {
            val button: com.google.android.material.button.MaterialButton = view.findViewById(R.id.sort)
        }

        inner class FolderHolder(view: View) : RecyclerView.ViewHolder(view) {
            val card: MaterialCardView = view.findViewById(R.id.cover)
            val name: TextView = view.findViewById(R.id.name)
            val count: TextView = view.findViewById(R.id.count)
        }

        inner class NoteHolder(view: View) : RecyclerView.ViewHolder(view) {
            val thumb: ImageView = view.findViewById(R.id.thumb)
            val title: TextView = view.findViewById(R.id.title)
            val date: TextView = view.findViewById(R.id.date)
            val tags: TextView = view.findViewById(R.id.tags)
            val favorite: ImageButton = view.findViewById(R.id.favorite)
        }

        override fun getItemViewType(position: Int) = when (getItem(position)) {
            is Row.Header -> 0
            is Row.FolderRow -> 1
            is Row.NoteRow -> 2
            is Row.SortBar -> 3
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            return when (viewType) {
                0 -> HeaderHolder(inf.inflate(R.layout.item_header, parent, false))
                1 -> FolderHolder(inf.inflate(R.layout.item_folder, parent, false))
                3 -> SortHolder(inf.inflate(R.layout.item_sort_bar, parent, false))
                else -> NoteHolder(inf.inflate(R.layout.item_note, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = getItem(position)) {
                is Row.Header -> (holder as HeaderHolder).text.text = row.text
                is Row.FolderRow -> bindFolder(holder as FolderHolder, row)
                is Row.NoteRow -> bindNote(holder as NoteHolder, row)
                is Row.SortBar -> (holder as SortHolder).button.apply {
                    text = row.label
                    contentDescription = getString(R.string.sort_bar_desc, row.label)
                    setOnClickListener { showSortDialog() }
                }
            }
        }

        private fun bindFolder(h: FolderHolder, row: Row.FolderRow) {
            val ctx: Context = h.itemView.context
            h.card.setCardBackgroundColor(row.folder.color)
            h.name.text = row.folder.name
            val notesText = ctx.resources.getQuantityString(R.plurals.note_count, row.count, row.count)
            h.count.text = if (row.sections > 0) {
                notesText + " · " + ctx.resources.getQuantityString(R.plurals.section_count, row.sections, row.sections)
            } else notesText
            h.card.setOnClickListener { openFolder(row.folder) }
            h.card.setOnLongClickListener { showFolderMenu(row.folder, it); true }
        }

        private fun bindNote(h: NoteHolder, row: Row.NoteRow) {
            val note = row.note
            val ctx = h.itemView.context
            h.title.text = note.title.ifBlank { ctx.getString(R.string.untitled) }
            h.date.text = row.line
            val tags = row.placement.tags
            h.tags.isVisible = tags.isNotEmpty()
            h.tags.text = tags.joinToString("  ") { "#$it" }
            val bmp = note.thumbnailPath?.let { BitmapFactory.decodeFile(it) }
            if (bmp != null) h.thumb.setImageBitmap(bmp) else h.thumb.setImageDrawable(null)
            h.favorite.setImageResource(if (row.placement.favorite) R.drawable.ic_star else R.drawable.ic_star_outline)
            h.favorite.contentDescription = ctx.getString(if (row.placement.favorite) R.string.unfavorite else R.string.favorite)
            h.favorite.setOnClickListener { editLibrary { it.toggleFavorite(note.id) } }
            h.itemView.setOnClickListener { startActivity(EditorActivity.intent(ctx, note.id)) }
            h.itemView.setOnLongClickListener { showNoteMenu(note, it); true }
        }
    }

    companion object {
        /** Open the "Today" panel (from the review reminder). */
        const val EXTRA_OPEN_TODAY = "open_today"
        private const val STATE_MODE = "mode"
        private const val STATE_FOLDER = "folder"
        private const val STATE_TAG = "tag"
        private const val STATE_FROM_HOME = "from_home"
        private const val STATE_OPEN_SECTIONS = "open_sections"
        private const val RECENT_LIMIT = 50
        /** Ids for tag chips (well above generated view ids in this screen). */
        private const val TAG_CHIP_BASE = 0x7E000000

        private val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(a: Row, b: Row) = a.key == b.key
            override fun areContentsTheSame(a: Row, b: Row) = a == b
        }
    }
}
