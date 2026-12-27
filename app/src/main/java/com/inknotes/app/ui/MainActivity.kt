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
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import com.inknotes.app.R
import com.inknotes.app.model.Srs
import com.inknotes.app.data.AutoBackup
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.model.BackupArchive
import com.inknotes.app.model.Folder
import com.inknotes.app.model.Library
import com.inknotes.app.model.NotePlacement
import com.inknotes.app.model.NoteSearch
import com.inknotes.app.model.NoteSummary
import com.inknotes.app.export.NoteShare
import com.inknotes.app.model.Shelf
import com.inknotes.app.model.SortOrder
import com.inknotes.app.model.Sorting
import com.inknotes.app.model.Trash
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
    private lateinit var fab: FloatingActionButton
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var quickActions: View
    private lateinit var tagScroll: View
    private lateinit var dialItems: LinearLayout
    private lateinit var dialScrim: View
    /** Where back goes from a notebook opened from a list (the bookshelf when opened there). */
    private var folderReturn = Mode.HOME
    private lateinit var list: RecyclerView
    private lateinit var shelf: RecyclerView
    private lateinit var shelfAdapter: ShelfAdapter
    private var shelfColumns = 3
    /** Shelf sections showing every shelf (long ones fold down to their first shelves). */
    private val openSections = HashSet<Shelf.Section>()
    /** The open notebook was taken from the bookshelf, so going back returns there. */
    private var fromHome = false
    /** Opened by a link to this notebook or section: back from it returns to the note. */
    private var linkFolder: String? = null
    private var linkPending = false
    /** The bar's own background and colour, put back when leaving a notebook. */
    private var toolbarBackground: android.graphics.drawable.Drawable? = null
    private var toolbarColor = 0

    private var mode = Mode.HOME
    /** The shelf shows the hidden shelf (once its password was given in this visit). */
    private var hiddenView = false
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
                renderDashboard()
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
        bottomNav = findViewById(R.id.bottom_nav)
        quickActions = findViewById(R.id.quick_actions)
        tagScroll = findViewById(R.id.tag_scroll)
        dialItems = findViewById(R.id.dial_items)
        dialScrim = findViewById(R.id.dial_scrim)

        savedInstanceState?.let {
            mode = runCatching { Mode.valueOf(it.getString(STATE_MODE, "")) }.getOrDefault(Mode.HOME)
            folderId = it.getString(STATE_FOLDER)
            tag = it.getString(STATE_TAG)
            fromHome = it.getBoolean(STATE_FROM_HOME, false)
            folderReturn = runCatching { Mode.valueOf(it.getString(STATE_RETURN, "")) }.getOrDefault(Mode.HOME)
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

        fab.setOnClickListener { if (dialOpen) closeDial() else openDial() }
        dialScrim.setOnClickListener { closeDial() }
        findViewById<View>(R.id.tile_today).setOnClickListener { showToday() }
        findViewById<View>(R.id.tile_backup).setOnClickListener { showBackupSheet() }
        bottomNav.setOnItemSelectedListener { item -> goTo(item.itemId); true }
        bottomNav.setOnItemReselectedListener { item -> goTo(item.itemId) }
        // The + menu sits just above the bottom bar.
        bottomNav.addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
            val dial = findViewById<View>(R.id.dial)
            val lp = dial.layoutParams as FrameLayout.LayoutParams
            val want = (bottom - top) + (16 * resources.displayMetrics.density).toInt()
            if (v.isShown && lp.bottomMargin != want) { lp.bottomMargin = want; dial.layoutParams = lp }
        }
        onBackPressedDispatcher.addCallback(this, upCallback)
        onBackPressedDispatcher.addCallback(this, dialCallback)
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_OPEN_TODAY, false)) showToday()
        linkFolder = savedInstanceState?.getString(STATE_LINK_FOLDER) ?: intent.getStringExtra(EXTRA_OPEN_FOLDER)
        linkPending = savedInstanceState == null && linkFolder != null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_FROM_HOME, fromHome)
        outState.putString(STATE_RETURN, folderReturn.name)
        outState.putStringArrayList(STATE_OPEN_SECTIONS, ArrayList(openSections.map { it.name }))
        outState.putString(STATE_MODE, mode.name)
        outState.putString(STATE_FOLDER, folderId)
        outState.putString(STATE_TAG, tag)
        outState.putString(STATE_LINK_FOLDER, linkFolder)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // ------------------------------------------------------------------ loading

    /** Flashcards made with earlier versions: "Review flashcards" shows only while there are some. */
    private var hasCards = false

    private fun refresh() {
        lifecycleScope.launch {
            val (n, lib, cards) = withContext(repo.dispatcher) {
                repo.purgeTrash()
                val all = repo.listNotes()
                repo.updateLibrary { it.prune(all.map { s -> s.id }.toSet()) }
                val lib = Library.fromJson(repo.library().toJson())
                // Fingerprint unlock forgets passwords that were changed or removed.
                BiometricUnlock.prune(this@MainActivity, lib.locksByKey().keys)
                // What is in Recently deleted is shown only there.
                Triple(all.filter { !lib.isNoteTrashed(it.id) }, lib, repo.deck().all.isNotEmpty())
            }
            notes = n
            library = lib
            if (cards != hasCards) { hasCards = cards; invalidateOptionsMenu() }
            if (folderId != null && (library.folder(folderId) == null || library.isFolderTrashed(folderId))) folderId = null
            // Back from the background: the hidden shelf and protected notebooks are locked again.
            if (hiddenView && !Vault.hiddenShelf) hiddenView = false
            val fid = folderId
            if (fid != null && ((library.isFolderHidden(fid) && !Vault.hiddenShelf) || library.folderLocks(fid).any { !Vault.isUnlocked(it.first) })) {
                folderId = null
                mode = Mode.HOME
            }
            if (tag != null && tag !in visibleTags()) { tag = null; if (mode == Mode.TAG) mode = Mode.ALL }
            render()
            if (linkPending) {
                linkPending = false
                linkFolder?.let(::openLinkedFolder)
            }
            // Links elsewhere follow renames, passwords and the hidden shelf.
            LinkLabels.refreshAll(this@MainActivity)
        }
    }

    /**
     * Open the notebook or section a link points to, asking the hidden shelf's and its
     * passwords as usual. Cancelling returns to the note the link was in.
     */
    private fun openLinkedFolder(id: String) {
        val f = library.folder(id)
        if (f == null || library.isFolderTrashed(id)) { finish(); return }
        val open = {
            PasswordDialogs.checkAll(
                this, getString(R.string.password_needed), library.folderLocks(id), { getString(R.string.password_for, nameOf(it)) },
                onCancel = { finish() },
            ) { showFolder(f, fromShelf = false) }
        }
        val shelf = library.hiddenShelfLock
        if (library.isFolderHidden(id) && shelf != null && !Vault.hiddenShelf) {
            PasswordDialogs.check(this, getString(R.string.hidden_shelf), getString(R.string.hidden_enter), shelf, onCancel = { finish() }) {
                Vault.hiddenShelf = true
                hiddenView = true
                open()
            }
        } else {
            if (library.isFolderHidden(id)) hiddenView = true
            open()
        }
    }

    /**
     * The hidden shelf and protected or hidden notebooks stay out of the recent-apps preview and
     * screenshots, as protected notes do in the editor.
     */
    private fun keepPrivateScreenSecure() {
        val fid = folderId
        val private = hiddenView || (fid != null && (library.isFolderHidden(fid) || library.folderLocks(fid).isNotEmpty()))
        if (private) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** Notes outside the hidden shelf (all lists, search and tags show only these). */
    private fun visibleNotes(): List<NoteSummary> = notes.filter { !library.isNoteHidden(it.id) }

    private fun visibleTags(): List<String> =
        visibleNotes().flatMap { library.placement(it.id).tags }.distinctBy { it.lowercase() }.sortedWith(String.CASE_INSENSITIVE_ORDER)

    /** What a password prompt calls [id]: a notebook's name or a note's title. */
    private fun nameOf(id: String): String =
        library.folder(id)?.name ?: notes.firstOrNull { it.id == id }?.title?.ifBlank { getString(R.string.untitled) } ?: ""

    /** Ask the passwords guarding something (skipping those given in this visit), then [then]. */
    private fun unlockThen(locks: List<Pair<String, com.inknotes.app.model.Lock>>, then: () -> Unit) =
        PasswordDialogs.checkAll(this, getString(R.string.password_needed), locks, { getString(R.string.password_for, nameOf(it)) }, onOk = then)

    /**
     * Change the library on the repository's thread, then reload. Notes whose protection
     * changed are encrypted, decrypted or re-keyed to match straight away.
     */
    private fun editLibrary(change: (Library) -> Unit) {
        lifecycleScope.launch {
            withContext(repo.dispatcher) {
                repo.updateLibrary(change)
                runCatching { repo.secureAll() }
            }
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
        // The list of every notebook is the bookshelf itself.
        if (mode == Mode.NOTEBOOKS && folderId == null) { mode = Mode.HOME; fromHome = false }
        renderTags()
        renderNav()
        renderDashboard()
        renderToolbar()
        keepPrivateScreenSecure()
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
                library.liveFolders().filter { f -> !library.isFolderHidden(f.id) && q.words.all { it in NoteSearch.fold(f.name) } }
            // Protected notes are found by their title only; hidden ones not at all.
            val found = visibleNotes().filter {
                val text = if (library.isNoteProtected(it.id)) "" else it.text
                NoteSearch.matches(q, it.title, text, library.placement(it.id).tags)
            }
            if (folders.isNotEmpty()) {
                rows += Row.Header(getString(R.string.header_notebooks))
                folders.forEach { rows += folderRow(it) }
            }
            rows += Row.Header(resources.getQuantityString(R.plurals.search_results, found.size, found.size))
            found.forEach { n ->
                val snip = if (library.isNoteProtected(n.id)) "" else NoteSearch.snippet(q, n.text)
                rows += noteRow(n, snip.ifEmpty { null })
            }
            show(rows, getString(R.string.search_none))
            return
        }

        when (mode) {
            Mode.HOME -> Unit // drawn by renderShelf
            Mode.NOTEBOOKS -> {
                // The list of notebooks leaves out hidden ones; inside a notebook, hidden notes are
                // on the hidden shelf instead (unless the whole notebook is hidden).
                val inHidden = folderId != null && library.isFolderHidden(folderId)
                val folders = Sorting.folders(
                    library.children(folderId).filter { inHidden || !it.hidden }, order, Sorting.folderDates(library, notes),
                )
                val here = library.notesIn(folderId, ids).toSet()
                val inside = sortNotes(notes.filter { it.id in here && (inHidden || !library.placement(it.id).hidden) })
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
                sortNotes(visibleNotes()).forEach { rows += noteRow(it) }
                show(rows, getString(R.string.empty_notes), sortable = true)
            }
            Mode.RECENT -> {
                visibleNotes().filter { library.placement(it.id).lastOpenedAt > 0 }
                    .sortedByDescending { library.placement(it.id).lastOpenedAt }
                    .take(RECENT_LIMIT)
                    .forEach { rows += noteRow(it, getString(R.string.opened_at, relative(library.placement(it.id).lastOpenedAt))) }
                show(rows, getString(R.string.empty_recent))
            }
            Mode.FAVORITES -> {
                // Favourite notebooks first, then favourite notes.
                val favFolders = Sorting.folders(
                    library.liveFolders().filter { it.favorite && !library.isFolderHidden(it.id) }, order, Sorting.folderDates(library, notes),
                )
                if (favFolders.isNotEmpty()) {
                    rows += Row.Header(getString(R.string.header_notebooks))
                    favFolders.forEach { rows += folderRow(it) }
                }
                val favNotes = sortNotes(visibleNotes().filter { library.placement(it.id).favorite })
                if (favFolders.isNotEmpty() && favNotes.isNotEmpty()) rows += Row.Header(getString(R.string.header_notes))
                favNotes.forEach { rows += noteRow(it) }
                show(rows, getString(R.string.empty_favorites), sortable = true)
            }
            Mode.TAG -> {
                val t = tag?.lowercase()
                sortNotes(visibleNotes().filter { n -> library.placement(n.id).tags.any { it.lowercase() == t } }).forEach { rows += noteRow(it) }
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
        } else if (hiddenView && mode == Mode.HOME && query.isBlank()) {
            toolbar.title = getString(R.string.hidden_shelf)
            toolbar.subtitle = getString(R.string.hidden_shelf_subtitle)
            toolbar.setNavigationIcon(R.drawable.ic_arrow_back)
            toolbar.setNavigationContentDescription(R.string.back)
            toolbar.background = toolbarBackground
        } else {
            toolbar.title = getString(R.string.app_name)
            toolbar.subtitle = null
            toolbar.navigationIcon = null
            toolbar.background = toolbarBackground
        }
        upCallback.isEnabled = inFolder || mode != Mode.HOME || hiddenView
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
        // The bookshelf, or the hidden shelf: hidden notebooks, and hidden notes from anywhere
        // (a hidden note leaves its notebook for the hidden shelf).
        val hidden = hiddenView
        val notebooks = Sorting.folders(library.children(null).filter { it.hidden == hidden }, orders.getValue(Shelf.Section.NOTEBOOKS), dates).map { f ->
            ShelfNotebook(f, library.countIn(f.id, ids), library.children(f.id).size)
        }
        val untitled = getString(R.string.untitled)
        val loose = notes.filter { n ->
            val p = library.placement(n.id)
            val fid = p.folderId
            if (hidden) p.hidden && !library.isFolderHidden(fid)
            else !p.hidden && (fid == null || library.folder(fid) == null)
        }
        val looseBooks = Sorting.notes(loose, orders.getValue(Shelf.Section.NOTES), untitled).map { n ->
            val p = library.placement(n.id)
            ShelfNote(n, p.favorite, com.inknotes.app.model.Authors.shelfName(p.author, p.authorShort), library.isNoteProtected(n.id))
        }
        shelfAdapter.hiddenShelf = hidden
        val rows = Shelf.rows(notebooks, looseBooks, shelfColumns, openSections, orders)
        if (force) shelfAdapter.submitList(null)
        shelfAdapter.submitList(rows)
    }

    /** The house button: the bookshelf (leaving the hidden shelf). */
    private fun goHome() {
        hiddenView = false
        backToShelf()
    }

    /** Back to the shelf the reader came from (the bookshelf or the hidden shelf). */
    private fun backToShelf() {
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

    /** All notes: a row of tag filters ("All", then each tag), shown only when there are tags. */
    private fun renderTags() {
        val tags = visibleTags()
        tagScroll.isVisible = (mode == Mode.ALL || mode == Mode.TAG) && query.isBlank() && tags.isNotEmpty()
        if (chips.childCount == 0 || tags != shownTags) {
            shownTags = tags
            chips.setOnCheckedStateChangeListener(null)
            chips.removeAllViews()
            addChip(R.id.chip_all, getString(R.string.tags_all))
            tags.forEachIndexed { i, t -> addChip(TAG_CHIP_BASE + i, "#$t") }
        }
        val checked = if (mode == Mode.TAG) TAG_CHIP_BASE + shownTags.indexOfFirst { it.equals(tag, ignoreCase = true) }.coerceAtLeast(0)
        else R.id.chip_all
        chips.setOnCheckedStateChangeListener(null)
        chips.check(checked)
        chips.setOnCheckedStateChangeListener { _, ids ->
            val id = ids.firstOrNull() ?: return@setOnCheckedStateChangeListener
            if (id == R.id.chip_all) { mode = Mode.ALL; tag = null }
            else { mode = Mode.TAG; tag = shownTags.getOrNull(id - TAG_CHIP_BASE) }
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

    /** The bottom bar shows which place this is (a notebook belongs to where it was opened from). */
    private fun navItemFor(m: Mode): Int = when (m) {
        Mode.HOME -> R.id.nav_shelf
        Mode.NOTEBOOKS -> navItemFor(if (folderReturn == Mode.NOTEBOOKS) Mode.HOME else folderReturn)
        Mode.ALL, Mode.TAG -> R.id.nav_all
        Mode.RECENT -> R.id.nav_recent
        Mode.FAVORITES -> R.id.nav_favorites
    }

    private var syncingNav = false

    private fun renderNav() {
        val want = navItemFor(mode)
        if (bottomNav.selectedItemId != want) {
            syncingNav = true
            bottomNav.selectedItemId = want
            syncingNav = false
        }
    }

    /** A place on the bottom bar: its list, from the top (search and the hidden shelf are left). */
    private fun goTo(itemId: Int) {
        if (syncingNav) return
        closeDial()
        if (itemId == R.id.nav_shelf) { goHome(); return }
        hiddenView = false
        folderId = null
        fromHome = false
        mode = when (itemId) {
            R.id.nav_recent -> Mode.RECENT
            R.id.nav_favorites -> Mode.FAVORITES
            else -> Mode.ALL
        }
        tag = null
        if (query.isNotBlank()) {
            query = ""
            searchItem?.collapseActionView()
        }
        render()
        list.scrollToPosition(0)
    }

    /** The bookshelf's tiles: Today, and Backup with how it stands. */
    private fun renderDashboard() {
        quickActions.isVisible = mode == Mode.HOME && !hiddenView && query.isBlank()
        if (!quickActions.isVisible) return
        val target = AutoBackup.target(this)
        val last = AutoBackup.lastBackupAt(this)
        findViewById<TextView>(R.id.tile_backup_sub).text = when {
            target == null -> getString(R.string.backup_tile_off)
            AutoBackup.lastError(this) != null -> getString(R.string.backup_tile_error)
            last > 0 -> getString(R.string.backup_tile_auto, relative(last))
            else -> getString(R.string.backup_tile_pending)
        }
    }

    // ------------------------------------------------------------------ the + menu

    private var dialOpen = false

    private val dialCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeDial()
    }

    private data class DialAction(val label: Int, val icon: Int, val run: () -> Unit)

    /** What + makes here: inside a notebook a note or a section; elsewhere a note or a notebook. */
    private fun dialActions(): List<DialAction> {
        val inFolder = mode == Mode.NOTEBOOKS && folderId != null && query.isBlank()
        val folder = if (inFolder) library.folder(folderId) else null
        return buildList {
            add(DialAction(R.string.dial_import, R.drawable.ic_import) { showImportDialog() })
            when {
                folder == null -> add(DialAction(R.string.dial_notebook, R.drawable.ic_notebook) { showFolderDialog(null, null) })
                // Sections go one level deep.
                folder.parentId == null -> add(DialAction(R.string.dial_section, R.drawable.ic_folder_add) { showFolderDialog(null, folder.id) })
            }
            add(DialAction(R.string.dial_note, R.drawable.ic_edit) { newNote() })
        }
    }

    private fun openDial() {
        val density = resources.displayMetrics.density
        dialItems.removeAllViews()
        val actions = dialActions()
        actions.forEachIndexed { i, a ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.END
                setPadding(0, 0, (4 * density).toInt(), (14 * density).toInt())
                clipChildren = false
                clipToPadding = false
            }
            val label = TextView(this).apply {
                setText(a.label)
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
                val pad = (12 * density).toInt()
                setPadding(pad, (6 * density).toInt(), pad, (6 * density).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 8 * density
                    setColor(com.google.android.material.color.MaterialColors.getColor(dialItems, com.google.android.material.R.attr.colorSurfaceContainerHigh))
                }
                elevation = 3 * density
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val mini = FloatingActionButton(this).apply {
                size = FloatingActionButton.SIZE_MINI
                setImageResource(a.icon)
                contentDescription = getString(a.label)
                compatElevation = 4 * density
            }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = (12 * density).toInt() }
            row.addView(label)
            row.addView(mini, lp)
            val go = View.OnClickListener { closeDial(); a.run() }
            label.setOnClickListener(go)
            mini.setOnClickListener(go)
            dialItems.addView(row)
            // Rise in from the + button, the nearest first.
            row.alpha = 0f
            row.translationY = 24 * density
            row.animate().alpha(1f).translationY(0f).setStartDelay(((actions.size - 1 - i) * 30).toLong()).setDuration(160).start()
        }
        dialItems.isVisible = true
        dialScrim.alpha = 0f
        dialScrim.isVisible = true
        dialScrim.animate().alpha(1f).setDuration(160).start()
        fab.setImageResource(R.drawable.ic_close)
        fab.contentDescription = getString(R.string.dial_close)
        dialOpen = true
        dialCallback.isEnabled = true
    }

    private fun closeDial() {
        if (!dialOpen) return
        dialOpen = false
        dialCallback.isEnabled = false
        dialItems.isVisible = false
        dialScrim.isVisible = false
        fab.setImageResource(R.drawable.ic_add)
        fab.contentDescription = getString(R.string.dial_open)
    }

    /** Back: out of a section, out of a notebook (to the shelf if it came from there), then home. */
    private fun goUp() {
        // Opened from a link: back from that notebook goes back to the note.
        if (linkFolder != null && mode == Mode.NOTEBOOKS && folderId == linkFolder) { finish(); return }
        if (mode == Mode.NOTEBOOKS && folderId != null) {
            val parent = library.folder(folderId)?.parentId
            if (parent == null) {
                // Back to the list the notebook was opened from.
                if (fromHome || folderReturn == Mode.HOME) { backToShelf(); return }
                mode = folderReturn
                folderId = null
                render()
                return
            }
            folderId = parent
            render()
        } else if (mode != Mode.HOME) {
            goHome()
        } else if (hiddenView) {
            goHome()
        }
    }

    private fun openFolder(f: Folder, fromShelf: Boolean = false) {
        unlockThen(library.folderLocks(f.id)) { showFolder(f, fromShelf) }
    }

    private fun showFolder(f: Folder, fromShelf: Boolean) {
        closeDial()
        if (fromShelf) fromHome = true
        else if (mode != Mode.NOTEBOOKS) fromHome = false
        if (mode != Mode.NOTEBOOKS) folderReturn = if (fromShelf || query.isNotBlank()) Mode.HOME else mode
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
        // Made on the hidden shelf: it stays there.
        val hidden = hiddenView && mode == Mode.HOME
        return if (folder != null || t != null || fav || hidden) NotePlacement(folderId = folder, tags = listOfNotNull(t), favorite = fav, hidden = hidden)
        else null
    }

    /** A note always starts with its name (and, if wanted, its author), asked first. */
    private fun newNote() {
        NameDialog.show(this, getString(R.string.new_note), getString(R.string.note_name)) { r ->
            val id = newId()
            val placement = (currentPlacement() ?: NotePlacement()).copy(author = r.author, authorShort = r.authorShort)
            lifecycleScope.launch {
                if (placement != NotePlacement()) withContext(repo.dispatcher) { repo.updateLibrary { lib -> lib.update(id) { placement } } }
                startActivity(EditorActivity.intent(this@MainActivity, id, r.name))
            }
        }
    }

    /** Name an imported note (the file's name to start with) before it is made. */
    private fun nameImport(suggested: String, then: (NameDialog.Result, NotePlacement?) -> Unit) {
        NameDialog.show(this, getString(R.string.new_note), getString(R.string.note_name), name = suggested) { r ->
            val base = currentPlacement()
            val placement = if (r.author.isEmpty() && base == null) null
            else (base ?: NotePlacement()).copy(author = r.author, authorShort = r.authorShort)
            then(r, placement)
        }
    }

    /** Make a note from a PDF (each page a sheet to write on) and open it. */
    private fun importPdf(uri: Uri) = nameImport(displayName(uri).substringBeforeLast('.').trim()) { r, placement ->
        val title = r.name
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

    private fun importPictures(uris: List<Uri>) =
        nameImport(if (uris.size == 1) displayName(uris[0]).substringBeforeLast('.').trim() else "") { r, placement ->
        val title = r.name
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

    private fun shareNote(note: NoteSummary) = unlockThen(library.noteLocks(note.id)) {
        val p = library.placement(note.id)
        val title = note.title.ifBlank { getString(R.string.untitled) }
        val color = library.path(p.folderId).firstOrNull()?.color ?: Library.COVER_COLORS[0]
        val book = NoteShare.BookInfo(title, p.author, color, listOf(NoteShare.OutlineItem(title, 0, note.id)))
        ShareDialog.show(this, note.title, notebook = false, book = book) {
            listOfNotNull(repo.load(note.id))
        }
    }

    /**
     * A whole notebook, in the order it is listed: its own notes, then each section (and its
     * notes). Printed as a book, that order becomes the table of contents.
     */
    private fun shareNotebook(f: Folder) = unlockThen(library.folderLocks(f.id)) {
        val ids = notes.map { it.id }
        val order = SortPrefs.list(this)
        val dates = Sorting.folderDates(library, notes)
        val untitled = getString(R.string.untitled)
        val outline = ArrayList<NoteShare.OutlineItem>()
        // Notes moved to the hidden shelf stay out of the book unless the notebook is hidden too.
        val showHidden = library.isFolderHidden(f.id)
        fun walk(folder: String, level: Int) {
            val here = library.notesIn(folder, ids).filter { showHidden || !library.isNoteHidden(it) }.toSet()
            for (n in Sorting.notes(notes.filter { it.id in here }, order, untitled)) {
                outline += NoteShare.OutlineItem(n.title.ifBlank { untitled }, level, n.id)
            }
            for (sec in Sorting.folders(library.children(folder), order, dates)) {
                outline += NoteShare.OutlineItem(sec.name, level, null, sec.id)
                if (level < 6) walk(sec.id, level + 1)
            }
        }
        walk(f.id, 0)
        val noteIds = outline.mapNotNull { it.noteId }
        if (noteIds.isEmpty()) {
            snack(getString(R.string.notebook_empty))
            return@unlockThen
        }
        // Notes with passwords of their own need them too before they go into the book.
        val noteLocks = noteIds.flatMap { library.noteLocks(it) }.distinctBy { it.first }
        unlockThen(noteLocks) {
            ShareDialog.show(this, f.name, notebook = true, book = NoteShare.BookInfo(f.name, f.author, f.color, outline, f.id)) {
                noteIds.mapNotNull { repo.load(it) }
            }
        }
    }

    private fun showNoteMenu(note: NoteSummary, anchor: View) {
        val p = library.placement(note.id)
        val locks = library.noteLocks(note.id)
        PopupMenu(this, anchor).apply {
            // Organise · share · privacy · delete, set apart by thin lines.
            menu.add(1, 1, 0, R.string.rename_and_author)
            menu.add(1, 2, 1, R.string.move_to)
            menu.add(1, 3, 2, R.string.edit_tags)
            menu.add(1, 4, 3, if (p.favorite) R.string.unfavorite else R.string.favorite)
            menu.add(2, 6, 4, R.string.share_as)
            if (SideBySide.worthOffering(this@MainActivity)) menu.add(2, 10, 5, R.string.beside_open_note)
            menu.add(3, 7, 5, if (p.lock == null) R.string.protect else R.string.unprotect)
            if (p.lock != null) menu.add(3, 9, 6, R.string.change_password)
            menu.add(3, 8, 7, if (p.hidden) R.string.unhide else R.string.hide)
            menu.add(4, 5, 8, R.string.delete)
            androidx.core.view.MenuCompat.setGroupDividerEnabled(menu, true)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    6 -> shareNote(note)
                    10 -> SideBySide.open(this@MainActivity, note.id)
                    1 -> unlockThen(locks) { rename(note) }
                    2 -> unlockThen(locks) { showMoveDialog(note) }
                    3 -> showTagsDialog(note)
                    4 -> editLibrary { lib -> lib.toggleFavorite(note.id) }
                    7 -> if (p.lock == null) protectNote(note) else unprotect(note.id, p.lock) { lib -> lib.update(note.id) { x -> x.copy(lock = null) } }
                    9 -> p.lock?.let { old ->
                        changePassword(note.id, old, note.title.ifBlank { getString(R.string.untitled) }) { lib, new -> lib.update(note.id) { x -> x.copy(lock = new) } }
                    }
                    8 -> if (p.hidden) editLibrary { lib -> lib.update(note.id) { x -> x.copy(hidden = false) } }
                    else toHiddenShelf { lib -> lib.update(note.id) { x -> x.copy(hidden = true) } }
                    5 -> confirmDelete(note)
                }
                true
            }
            show()
        }
    }

    // ------------------------------------------------------------------ passwords & the hidden shelf

    private fun protectNote(note: NoteSummary) = PasswordDialogs.create(
        this, getString(R.string.protect_title, note.title.ifBlank { getString(R.string.untitled) }), getString(R.string.protect_warning),
    ) { lock -> editLibrary { it.update(note.id) { p -> p.copy(lock = lock) } } }

    private fun protectFolder(f: Folder) = PasswordDialogs.create(
        this, getString(R.string.protect_title, f.name), getString(R.string.protect_warning),
    ) { lock -> editLibrary { it.updateFolder(f.id) { x -> x.copy(lock = lock) } } }

    /** Removing a password needs that password. */
    private fun unprotect(id: String, lock: com.inknotes.app.model.Lock, change: (Library) -> Unit) =
        PasswordDialogs.check(this, getString(R.string.unprotect), getString(R.string.password_for, nameOf(id)), lock, biometric = false) {
            editLibrary(change)
            snack(getString(R.string.unprotected))
        }

    /**
     * A new password for a notebook or note ([id], now locked by [old]): the old one first, then
     * the new one twice. Its notes are re-keyed to the new password (their files stay as they are).
     */
    private fun changePassword(id: String, old: com.inknotes.app.model.Lock, name: String, put: (Library, com.inknotes.app.model.Lock) -> Unit) =
        PasswordDialogs.check(this, getString(R.string.change_password_title), getString(R.string.password_current_for, name), old, biometric = false) {
            PasswordDialogs.create(this, getString(R.string.protect_title, name), getString(R.string.protect_warning)) { new ->
                editLibrary { lib -> put(lib, new) }
                snack(getString(R.string.password_changed))
            }
        }

    /** Hidden shelf ⋮ → Change hidden shelf password…: the current one, then the new one. */
    private fun changeHiddenShelfPassword() {
        val old = library.hiddenShelfLock ?: return
        PasswordDialogs.check(this, getString(R.string.hidden_password_change), getString(R.string.hidden_password_current), old, biometric = false) {
            PasswordDialogs.create(this, getString(R.string.hidden_password_new), getString(R.string.hidden_setup_msg)) { new ->
                Vault.hiddenShelf = true
                editLibrary { lib -> lib.hiddenShelfLock = new }
                snack(getString(R.string.password_changed))
            }
        }
    }

    /** Put something on the hidden shelf, setting up the shelf's password the first time. */
    private fun toHiddenShelf(change: (Library) -> Unit) {
        val shelf = library.hiddenShelfLock
        if (shelf != null) {
            val move = {
                editLibrary(change)
                snack(getString(R.string.hidden_done))
            }
            // Hidden notes are encrypted with the shelf's key, so its password is needed (once per visit).
            if (Vault.hiddenShelf) move()
            else PasswordDialogs.check(this, getString(R.string.hidden_shelf), getString(R.string.hidden_enter), shelf) {
                Vault.hiddenShelf = true
                move()
            }
            return
        }
        PasswordDialogs.create(this, getString(R.string.hidden_setup_title), getString(R.string.hidden_setup_msg)) { lock ->
            Vault.hiddenShelf = true
            editLibrary { lib ->
                lib.hiddenShelfLock = lock
                change(lib)
            }
            snack(getString(R.string.hidden_done))
        }
    }

    /** ⋮ → Hidden shelf: its password (chosen the first time), then the shelf. */
    private fun openHiddenShelf() {
        val lock = library.hiddenShelfLock
        val open = {
            Vault.hiddenShelf = true
            hiddenView = true
            backToShelf()
        }
        if (lock == null) {
            PasswordDialogs.create(this, getString(R.string.hidden_setup_title), getString(R.string.hidden_setup_msg)) { l ->
                editLibrary { it.hiddenShelfLock = l }
                open()
            }
        } else if (Vault.hiddenShelf) {
            open()
        } else {
            PasswordDialogs.check(this, getString(R.string.hidden_shelf), getString(R.string.hidden_enter), lock) { open() }
        }
    }

    private fun padded(v: View): View {
        val pad = (20 * resources.displayMetrics.density).toInt()
        return FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(v) }
    }

    /** The note's name (never blank) and author. */
    private fun rename(note: NoteSummary) {
        val p = library.placement(note.id)
        NameDialog.show(this, getString(R.string.rename_and_author), getString(R.string.note_name), note.title, p.author, p.authorShort) { r ->
            lifecycleScope.launch {
                withContext(repo.dispatcher) {
                    repo.rename(note.id, r.name)
                    repo.updateLibrary { lib -> lib.update(note.id) { x -> x.copy(author = r.author, authorShort = r.authorShort) } }
                }
                refresh()
            }
        }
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
                d.dismiss()
                // Into a protected notebook: its password, so the note can be encrypted with its key.
                unlockThen(library.folderLocks(target)) { editLibrary { it.moveNote(note.id, target) } }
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

    /** Deleting a protected note always needs its password(s) first, then a confirmation. */
    private fun confirmDelete(note: NoteSummary) {
        val locks = library.noteLocks(note.id)
        if (locks.isEmpty()) askDelete(note)
        else PasswordDialogs.checkAll(this, getString(R.string.password_needed), locks, { getString(R.string.password_for, nameOf(it)) }, remember = false) {
            askDelete(note)
        }
    }

    private fun askDelete(note: NoteSummary) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_note_q)
            .setMessage(resources.getQuantityString(R.plurals.delete_note_msg, Trash.KEEP_DAYS, Trash.KEEP_DAYS))
            .setPositiveButton(R.string.delete) { _, _ ->
                lifecycleScope.launch {
                    withContext(repo.dispatcher) { repo.trashNote(note.id) }
                    refresh()
                    undoSnack(getString(R.string.trash_moved_note)) { it.restoreNote(note.id) }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ notebooks

    private fun showFolderMenu(f: Folder, anchor: View) {
        PopupMenu(this, anchor).apply {
            addFolderItems(menu, f, 1)
            androidx.core.view.MenuCompat.setGroupDividerEnabled(menu, true)
            setOnMenuItemClickListener { onFolderItem(f, it.itemId); true }
            show()
        }
    }

    /**
     * A notebook's (or section's) options, in its long-press menu and in its ⋮ menu when open,
     * in four groups from [group]: organise · share · privacy · delete.
     */
    private fun addFolderItems(menu: Menu, f: Folder, group: Int, base: Int = 0) {
        val top = f.parentId == null
        menu.add(group, base + 1, 0, R.string.edit_notebook)
        if (top) menu.add(group, base + 2, 1, R.string.new_section)
        menu.add(group, base + 5, 2, if (f.favorite) R.string.unfavorite else R.string.favorite)
        menu.add(group + 1, base + 4, 3, R.string.share_notebook)
        menu.add(group + 2, base + 6, 4, if (f.lock == null) R.string.protect else R.string.unprotect)
        if (f.lock != null) menu.add(group + 2, base + 8, 5, R.string.change_password)
        if (top) menu.add(group + 2, base + 7, 6, if (f.hidden) R.string.unhide else R.string.hide)
        menu.add(group + 3, base + 3, 7, R.string.delete)
    }

    private fun onFolderItem(f: Folder, id: Int) {
        val locks = library.folderLocks(f.id)
        when (id) {
            4 -> shareNotebook(f)
            1 -> unlockThen(locks) { showFolderDialog(f, f.parentId) }
            2 -> unlockThen(locks) { showFolderDialog(null, f.id) }
            5 -> editLibrary { lib -> lib.toggleFolderFavorite(f.id) }
            6 -> if (f.lock == null) unlockThen(locks) { protectFolder(f) }
            else unprotect(f.id, f.lock) { lib -> lib.updateFolder(f.id) { x -> x.copy(lock = null) } }
            8 -> f.lock?.let { old -> changePassword(f.id, old, f.name) { lib, new -> lib.updateFolder(f.id) { x -> x.copy(lock = new) } } }
            7 -> if (f.hidden) editLibrary { lib -> lib.updateFolder(f.id) { x -> x.copy(hidden = false) } }
            else toHiddenShelf { lib -> lib.updateFolder(f.id) { x -> x.copy(hidden = true) } }
            3 -> confirmDeleteFolder(f)
        }
    }

    /**
     * Create ([existing] null) or edit a notebook / section: its name (required), author (and
     * a short form when too long for the shelf) and cover colour.
     */
    private fun showFolderDialog(existing: Folder?, parentId: String?) {
        val density = resources.displayMetrics.density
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
        val extra = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                setText(R.string.cover_colour)
                setPadding(0, (12 * density).toInt(), 0, 0)
            })
            addView(swatches)
        }
        val section = (existing?.parentId ?: parentId) != null
        val title = when {
            existing != null -> R.string.edit_notebook
            parentId == null -> R.string.new_notebook
            else -> R.string.new_section
        }
        NameDialog.show(
            this, getString(title), getString(if (section) R.string.section_name else R.string.notebook_name),
            existing?.name.orEmpty(), existing?.author.orEmpty(), existing?.authorShort.orEmpty(),
            withAuthor = !section, extra = extra,
        ) { r ->
            if (existing != null) {
                editLibrary { it.updateFolder(existing.id) { f -> f.copy(name = r.name, color = color, author = r.author, authorShort = r.authorShort) } }
            } else {
                // Made on the hidden shelf: it stays there.
                val hidden = parentId == null && hiddenView && mode == Mode.HOME
                val f = Folder(newId(), r.name, color, parentId, System.currentTimeMillis(), r.author, r.authorShort, hidden = hidden)
                editLibrary { it.addFolder(f) }
            }
        }
    }

    /** Deleting a protected notebook or section always needs its password first. */
    private fun confirmDeleteFolder(f: Folder) {
        val locks = library.folderLocks(f.id)
        if (locks.isEmpty()) askDeleteFolder(f)
        else PasswordDialogs.checkAll(this, getString(R.string.password_needed), locks, { getString(R.string.password_for, nameOf(it)) }, remember = false) {
            askDeleteFolder(f)
        }
    }

    private fun askDeleteFolder(f: Folder) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.delete_folder_q, f.name))
            .setMessage(resources.getQuantityString(R.plurals.delete_folder_msg, Trash.KEEP_DAYS, Trash.KEEP_DAYS))
            .setPositiveButton(R.string.delete) { _, _ ->
                lifecycleScope.launch {
                    withContext(repo.dispatcher) { repo.trashFolder(f.id) }
                    refresh()
                    undoSnack(getString(R.string.trash_moved_folder, f.name)) { it.restoreFolder(f.id) }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ backup

    /** "Moved to Recently deleted", with Undo. */
    private fun undoSnack(text: String, undo: (Library) -> Unit) {
        Snackbar.make(findViewById(R.id.root), text, Snackbar.LENGTH_LONG)
            .setAnchorView(fab)
            .setAction(R.string.undo) { editLibrary(undo) }
            .show()
    }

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

    /** The Backup tile: make a copy now, keep one automatically, or bring one back. */
    private fun showBackupSheet() {
        val target = AutoBackup.target(this)
        val last = AutoBackup.lastBackupAt(this)
        val autoSub = if (target == null) getString(R.string.auto_backup_row_off)
        else getString(R.string.auto_backup_row_on, displayName(target), if (last > 0) relative(last) else getString(R.string.backup_pending))
        OptionSheet(this, getString(R.string.backup_title))
            .section(null)
            .action(getString(R.string.backup_now), getString(R.string.backup_now_sub), R.drawable.ic_save) { createBackup.launch(backupFileName()) }
            .action(getString(R.string.auto_backup_row), autoSub, R.drawable.ic_backup) { showAutoBackupDialog() }
            .action(getString(R.string.restore_backup), getString(R.string.restore_sub), R.drawable.ic_restore) {
                openBackup.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            }
            .show()
    }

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
                    renderDashboard()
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
        // Inside a notebook, ⋮ is about that notebook; elsewhere it holds the app's few settings.
        val open = if (mode == Mode.NOTEBOOKS && query.isBlank()) library.folder(folderId) else null
        for (g in 0 until 4) menu.removeGroup(FOLDER_GROUP + g)
        menu.setGroupVisible(R.id.group_app, open == null)
        menu.setGroupVisible(R.id.group_settings, open == null)
        if (open != null) {
            addFolderItems(menu, open, FOLDER_GROUP, FOLDER_ITEM_BASE)
        } else {
            menu.findItem(R.id.action_hidden_shelf)?.isVisible = !hiddenView
            menu.findItem(R.id.action_hidden_password)?.isVisible = hiddenView && library.hiddenShelfLock != null
            menu.findItem(R.id.action_biometric)?.apply {
                isVisible = BiometricUnlock.hasHardware(this@MainActivity)
                isChecked = isVisible && BiometricUnlock.isOn(this@MainActivity)
            }
            menu.findItem(R.id.action_review)?.isVisible = hasCards
        }
        androidx.core.view.MenuCompat.setGroupDividerEnabled(menu, true)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.groupId in FOLDER_GROUP until FOLDER_GROUP + 4) {
            library.folder(folderId)?.let { onFolderItem(it, item.itemId - FOLDER_ITEM_BASE) }
            return true
        }
        when (item.itemId) {
            R.id.action_hidden_shelf -> openHiddenShelf()
            R.id.action_hidden_password -> changeHiddenShelfPassword()
            R.id.action_theme -> ThemeSettings.showDialog(this)
            R.id.action_biometric -> {
                val on = !BiometricUnlock.isOn(this)
                BiometricUnlock.setOn(this, on)
                snack(getString(if (on) R.string.biometric_setting_on else R.string.biometric_setting_off))
                invalidateOptionsMenu()
            }
            R.id.action_privacy -> PrivacyPolicy.show(this)
            R.id.action_trash -> startActivity(android.content.Intent(this, TrashActivity::class.java))
            R.id.action_review -> reviewDueCards()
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
                val lib = repo.library()
                Srs.dueToday(repo.deck().all.filter { !lib.isNoteTrashed(it.noteId) }, System.currentTimeMillis())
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
            h.name.text = if (row.folder.lock != null) "\uD83D\uDD12 " + row.folder.name else row.folder.name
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
            // A protected note shows a padlock instead of its first page.
            val locked = library.isNoteProtected(note.id)
            val bmp = if (locked) null else note.thumbnailPath?.let { BitmapFactory.decodeFile(it) }
            when {
                bmp != null -> { h.thumb.scaleType = ImageView.ScaleType.CENTER_CROP; h.thumb.setImageBitmap(bmp) }
                locked -> { h.thumb.scaleType = ImageView.ScaleType.CENTER; h.thumb.setImageResource(R.drawable.ic_lock) }
                else -> h.thumb.setImageDrawable(null)
            }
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
        /** A notebook or section to open (a link to it was followed). */
        const val EXTRA_OPEN_FOLDER = "open_folder"
        private const val STATE_LINK_FOLDER = "link_folder"
        private const val STATE_MODE = "mode"
        private const val STATE_FOLDER = "folder"
        private const val STATE_TAG = "tag"
        private const val STATE_FROM_HOME = "from_home"
        private const val STATE_OPEN_SECTIONS = "open_sections"
        private const val STATE_RETURN = "folder_return"
        /** The open notebook's own options in ⋮ (ids well above generated ones). */
        private const val FOLDER_GROUP = 0x7D
        private const val FOLDER_ITEM_BASE = 0x7D000000
        private const val RECENT_LIMIT = 50
        /** Ids for tag chips (well above generated view ids in this screen). */
        private const val TAG_CHIP_BASE = 0x7E000000

        private val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(a: Row, b: Row) = a.key == b.key
            override fun areContentsTheSame(a: Row, b: Row) = a == b
        }
    }
}
