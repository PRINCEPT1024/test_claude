package com.inknotes.app.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.LruCache
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import android.graphics.RectF
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.inknotes.app.R
import com.inknotes.app.canvas.BitmapProvider
import com.inknotes.app.canvas.CropMode
import com.inknotes.app.canvas.NoteCanvasView
import com.inknotes.app.canvas.NoteRenderer
import com.inknotes.app.canvas.Tool
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.ai.ClaudeClient
import com.inknotes.app.ai.StudyTools
import com.inknotes.app.audio.Transcriber
import com.inknotes.app.model.CornellBlock
import com.inknotes.app.model.CornellFill
import com.inknotes.app.model.CornellPage
import com.inknotes.app.model.CornellSheet
import com.inknotes.app.model.Srs
import com.inknotes.app.model.StudyAi
import com.inknotes.app.model.TextRegion
import com.inknotes.app.model.Transcript
import com.inknotes.app.text.AutoCorrector
import com.inknotes.app.model.DarkInk
import com.inknotes.app.model.ImageItem
import com.inknotes.app.canvas.ObjectClip
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.data.PdfPageCache
import com.inknotes.app.export.NoteShare
import com.inknotes.app.export.PdfExporter
import com.inknotes.app.model.InkLines
import com.inknotes.app.model.MathEngine
import com.inknotes.app.recognition.HandwritingRecognizer
import com.inknotes.app.text.RichText
import com.inknotes.app.model.PageBackground
import com.inknotes.app.model.LineStyle
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.PaperColors
import com.inknotes.app.model.ShapeItem
import com.inknotes.app.model.ShapeKind
import com.inknotes.app.model.ShapeStyle
import com.inknotes.app.model.StrokeTool
import com.inknotes.app.model.TextAlign
import com.inknotes.app.model.TextItem
import com.inknotes.app.model.Library
import com.inknotes.app.model.newId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class EditorActivity : AppCompatActivity(), NoteCanvasView.Listener {

    private lateinit var repo: NoteRepository
    private lateinit var canvasView: NoteCanvasView
    private lateinit var toolbar: MaterialToolbar
    private lateinit var noteInfo: TextView
    private lateinit var optionsBar: View
    private lateinit var swatchRow: LinearLayout
    private lateinit var sizeSlider: Slider
    private lateinit var textFormatBar: View
    private lateinit var shapeBar: View
    private lateinit var shapeTarget: MaterialButtonToggleGroup
    private lateinit var shapeFillButton: MaterialButton
    private lateinit var shapeLineStyleButton: MaterialButton
    private lateinit var cropBar: View
    private lateinit var cropModeGroup: MaterialButtonToggleGroup
    private lateinit var eraserModeGroup: MaterialButtonToggleGroup
    private lateinit var penTypeButton: MaterialButton
    private lateinit var objectBar: View
    private lateinit var lassoHint: TextView
    private lateinit var lassoCopy: MaterialButton
    private lateinit var lassoDuplicate: MaterialButton
    private lateinit var lassoDelete: MaterialButton
    private lateinit var lassoMore: MaterialButton
    private lateinit var textController: TextEditingController
    private lateinit var audio: AudioController

    private var doc: NoteDocument? = null
    /** Pages of the note's imported PDF (null for ordinary notes). */
    private var pdfCache: PdfPageCache? = null
    private var dirty = false
    private var autosaveJob: Job? = null
    private var canUndo = false
    private var canRedo = false

    private val prefs by lazy { getSharedPreferences("settings", Context.MODE_PRIVATE) }

    // Per-tool settings.
    private var penColor = PEN_COLORS[0]
    private var highlighterColor = HIGHLIGHTER_COLORS[0]
    private var penWidth = 3f
    private var highlighterWidth = 22f
    private var eraserRadius = 12f

    /** Style for the next new shape: the last one chosen, remembered between sessions. */
    private var shapeStyle = ShapeStyle()

    private val bitmapCache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 4).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val d = doc ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val imported = withContext(repo.dispatcher) { repo.importImage(d.id, uri) }
            if (imported == null) {
                Toast.makeText(this@EditorActivity, R.string.image_import_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            bitmapCache.put(imported.fileName, imported.bitmap)
            canvasView.addImage(imported.fileName, imported.bitmap.width, imported.bitmap.height)
            if (prefs.getBoolean(KEY_PIN_HINT_SHOWN, false).not()) {
                prefs.edit().putBoolean(KEY_PIN_HINT_SHOWN, true).apply()
                Snackbar.make(canvasView, R.string.hint_pin, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    private val exportPdf = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val d = doc ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        val copy = d.snapshotCopy()
        val bitmaps = canvasView.bitmapProvider
        lifecycleScope.launch {
            val pages = withContext(Dispatchers.IO) {
                runCatching {
                    // Its own copy of the PDF pages, so closing the editor can't cut the export short.
                    val pdf = copy.pdf?.let { repo.openPdf(copy.id, it.fileName) }
                    try {
                        contentResolver.openOutputStream(uri)?.use { PdfExporter.export(copy, bitmaps, it, pdf) }
                    } finally {
                        pdf?.close()
                    }
                }.getOrNull()
            }
            val msg = if (pages != null) resources.getQuantityString(R.plurals.pdf_exported, pages, pages)
            else getString(R.string.pdf_export_failed)
            Snackbar.make(canvasView, msg, Snackbar.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_editor)
        repo = NoteRepository.get(this)

        // Pad for system bars and the keyboard, so the page shrinks above the keyboard
        // instead of hiding the text being typed.
        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, max(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }

        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }

        canvasView = findViewById(R.id.canvas)
        noteInfo = findViewById(R.id.note_info)
        optionsBar = findViewById(R.id.options_bar)
        swatchRow = findViewById(R.id.swatches)
        sizeSlider = findViewById(R.id.size_slider)
        textFormatBar = findViewById(R.id.text_format_bar)
        shapeBar = findViewById(R.id.shape_bar)
        shapeTarget = findViewById(R.id.shape_target)
        shapeFillButton = findViewById(R.id.shape_target_fill)
        shapeLineStyleButton = findViewById(R.id.shape_line_style)
        shapeStyle = loadShapeStyle()
        shapeTarget.addOnButtonCheckedListener { _, _, isChecked -> if (isChecked) refreshOptionsBar() }
        shapeLineStyleButton.setOnClickListener { showLineStyleMenu() }
        setupCropBar()
        setupEraserAndLasso()
        setupObjectBar()
        textController = TextEditingController(
            this, canvasView, findViewById(R.id.canvas_container), textFormatBar,
        ) { onTextStateChanged() }
        textController.editor.onPasteObject = { paste() }
        textController.editor.spellCheck = prefs.getBoolean(KEY_SPELLCHECK, true)
        textController.editor.onSpellCheckerMissing = { showSpellCheckerOff() }
        clipboard.addPrimaryClipChangedListener(clipListener)
        setupDictation()
        onBackPressedDispatcher.addCallback(this, closeEditorOnBack)

        canvasView.listener = this
        canvasView.confirmDelete = { delete -> askDelete(R.string.delete_item_q, R.string.delete_item_msg, delete) }
        focusPill = FocusPill(this, findViewById(R.id.canvas_container), listOf(noteInfo), ::askNotifications)
        audio = AudioController(
            this, repo, canvasView, { doc },
            onChanged = { onDocumentChanged() },
            onRecordingChanged = { invalidateOptionsMenu() },
        )
        canvasView.stylusOnly = prefs.getBoolean(KEY_STYLUS_ONLY, false)
        canvasView.shapeSnap = prefs.getBoolean(KEY_SHAPE_SNAP, true)
        canvasView.bitmapProvider = BitmapProvider { name -> loadBitmap(name) }
        canvasView.partialEraser = prefs.getBoolean(KEY_PARTIAL_ERASER, true)
        canvasView.penType = runCatching { StrokeTool.valueOf(prefs.getString(KEY_PEN_TYPE, null)!!) }
            .getOrNull()?.takeIf { !it.isHighlighter } ?: StrokeTool.PEN
        eraserModeGroup.check(if (canvasView.partialEraser) R.id.eraser_partial else R.id.eraser_whole)
        applyToolSettings()
        applyDarkPages()

        setupToolButtons()
        sizeSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            if (selectedShape() != null) {
                // Dragging the slider is one undo step.
                restyleShape(merge = true) { it.copy(outlineWidth = value) }
                return@addOnChangeListener
            }
            when (canvasView.tool) {
                Tool.PEN -> penWidth = value
                Tool.HIGHLIGHTER -> highlighterWidth = value
                Tool.ERASER -> eraserRadius = value
                Tool.TEXT, Tool.SELECT, Tool.LASSO, Tool.PAN -> Unit
            }
            applyToolSettings()
        }

        val noteId = intent.getStringExtra(EXTRA_NOTE_ID)
        if (noteId == null) {
            openDocument(null)
        } else {
            // A protected note (or one in a protected notebook, or on the hidden shelf) shows
            // nothing until its passwords are given.
            canvasView.visibility = View.INVISIBLE
            unlock(noteId) {
                canvasView.visibility = View.VISIBLE
                openDocument(noteId)
            }
        }
    }

    /** Asks for whatever passwords [noteId] needs that this visit hasn't had yet; cancel closes the note. */
    private fun unlock(noteId: String, then: () -> Unit) {
        lifecycleScope.launch {
            val (lib, title) = withContext(repo.dispatcher) { repo.library() to repo.titleOf(noteId) }
            val noteName = title?.ifBlank { null } ?: intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.untitled)
            // Lock ids are notebook / section ids, or the note's own id.
            val names = { id: String -> getString(R.string.password_for, lib.folder(id)?.name ?: noteName) }
            val locks = lib.noteLocks(noteId)
            // Keep protected and hidden pages out of the recent-apps preview and screenshots.
            if (locks.isNotEmpty() || lib.isNoteHidden(noteId)) {
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
            val notes = {
                PasswordDialogs.checkAll(
                    this@EditorActivity, getString(R.string.password_needed), locks, names,
                    onCancel = { finish() }, onOk = then,
                )
            }
            val shelf = lib.hiddenShelfLock
            if (shelf != null && lib.isNoteHidden(noteId) && !Vault.hiddenShelf) {
                PasswordDialogs.check(this@EditorActivity, getString(R.string.hidden_shelf), getString(R.string.hidden_enter), shelf, onCancel = { finish() }) {
                    Vault.hiddenShelf = true
                    notes()
                }
            } else {
                notes()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Coming back after the app was away long enough to lock: hide the page and ask again.
        val d = doc ?: return
        if (relocking) return
        lifecycleScope.launch {
            val lib = withContext(repo.dispatcher) { repo.library() }
            val needs = lib.noteLocks(d.id).any { !Vault.isUnlocked(it.first) } ||
                (lib.isNoteHidden(d.id) && lib.hiddenShelfLock != null && !Vault.hiddenShelf)
            if (!needs) return@launch
            relocking = true
            textController.finish()
            canvasView.visibility = View.INVISIBLE
            unlock(d.id) {
                relocking = false
                canvasView.visibility = View.VISIBLE
            }
        }
    }

    private var relocking = false

    /** Set once the note's earlier password has been asked for (see [openDocument]). */
    private var askedOldPassword = false

    private fun openDocument(noteId: String?) {
        lifecycleScope.launch {
            val (loaded, exists) = withContext(repo.dispatcher) {
                if (noteId == null) return@withContext null to false
                // Keep this note's key while it is open, so it can still be saved after the app locks.
                com.inknotes.app.data.Keys.pin(noteId)
                // Seal recordings made since, and finish any encryption that was waiting for its password.
                runCatching { repo.secure(noteId) }
                repo.markOpened(noteId)
                repo.load(noteId) to repo.noteExists(noteId)
            }
            if (loaded == null && exists && noteId != null) {
                // Encrypted, but not with the key just unlocked: it was locked with an earlier
                // password (an old backup, or a change that couldn't finish). Its key file says which.
                val old = withContext(repo.dispatcher) { repo.cipher.keyInfo(noteId)?.lock }
                if (old != null && !askedOldPassword) {
                    askedOldPassword = true
                    PasswordDialogs.check(this@EditorActivity, getString(R.string.password_needed), getString(R.string.note_old_password), old, onCancel = { finish() }) {
                        openDocument(noteId)
                    }
                } else {
                    // Never replace an unreadable note with a blank one.
                    android.widget.Toast.makeText(this@EditorActivity, R.string.note_cant_open, android.widget.Toast.LENGTH_LONG).show()
                    finish()
                }
                return@launch
            }
            val d = loaded ?: NoteDocument.create(
                noteId ?: newId(),
                layout = defaultLayout(),
                paperColor = prefs.getInt(KEY_PAPER_COLOR, PaperColors.DEFAULT),
            ).also { doc ->
                dirty = true
                // The name asked for when the note was made.
                intent.getStringExtra(EXTRA_TITLE)?.let { doc.title = it }
            }
            doc = d
            d.pdf?.let { p ->
                pdfCache = withContext(repo.dispatcher) { repo.openPdf(d.id, p.fileName) { canvasView.invalidateBase() } }
                canvasView.pdfPages = pdfCache
            }
            canvasView.document = d
            updateTitle()
            invalidateOptionsMenu()
            refreshCardCount()
        }
    }

    private fun loadBitmap(fileName: String): Bitmap? {
        bitmapCache.get(fileName)?.let { return it }
        val d = doc ?: return null
        // Synchronous decode; pictures are downscaled on import so this is quick.
        return repo.decodeImage(d.id, fileName)?.also { bitmapCache.put(fileName, it) }
    }

    // ------------------------------------------------------------------ tools

    private fun setupToolButtons() {
        val group = findViewById<MaterialButtonToggleGroup>(R.id.tool_group)
        group.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val newTool = when (checkedId) {
                R.id.tool_pan -> Tool.PAN
                R.id.tool_select -> Tool.SELECT
                R.id.tool_pen -> Tool.PEN
                R.id.tool_highlighter -> Tool.HIGHLIGHTER
                R.id.tool_eraser -> Tool.ERASER
                R.id.tool_lasso -> Tool.LASSO
                R.id.tool_text -> Tool.TEXT
                else -> Tool.PEN
            }
            // Leaving the text tool closes (and saves) an open text box.
            if (newTool != Tool.TEXT && textController.isEditing) textController.finish()
            // Picking a tool leaves crop mode without cropping.
            canvasView.cancelCrop()
            canvasView.tool = newTool
            if (newTool == Tool.PAN) Snackbar.make(canvasView, R.string.pan_hint, Snackbar.LENGTH_SHORT).show()
            refreshOptionsBar()
        }
        group.check(R.id.tool_pen)
        findViewById<MaterialButton>(R.id.tool_image).setOnClickListener { insertImage() }
        findViewById<MaterialButton>(R.id.tool_shape).setOnClickListener { insertShape() }
        refreshOptionsBar()
    }

    private var shownPalette: IntArray? = null

    private fun selectedShape(): ShapeItem? = if (textController.isEditing) null else canvasView.selectedShape()

    private val shapeFillTarget: Boolean get() = shapeTarget.checkedButtonId == R.id.shape_target_fill

    private fun refreshOptionsBar() {
        // Crop mode replaces the tool options with the crop bar.
        val cropping = canvasView.isCropping
        cropBar.isVisible = cropping
        if (cropping) {
            optionsBar.isVisible = false
            textFormatBar.isVisible = false
            shapeBar.isVisible = false
            objectBar.isVisible = false
            return
        }
        val tool = canvasView.tool
        refreshObjectBar(tool)
        // A selected shape shows its style; otherwise the text bar shows for the Text tool,
        // while typing, and when a text box is selected.
        val shape = selectedShape()
        val shapeMode = shape != null
        val textMode = !shapeMode && (tool == Tool.TEXT || textController.isActive)
        optionsBar.isVisible = (tool != Tool.SELECT && tool != Tool.PAN) || textMode || shapeMode
        val lassoMode = !textMode && !shapeMode && tool == Tool.LASSO
        val lassoSelected = lassoMode && canvasView.hasLassoSelection
        // The scroller (not just the row) hides, so the slider gets the whole width.
        findViewById<View>(R.id.swatch_scroll).isVisible = tool == Tool.PEN || tool == Tool.HIGHLIGHTER || textMode || shapeMode || lassoSelected
        // Text uses the size menu in the format bar instead of the slider; the lasso has none.
        sizeSlider.isVisible = !textMode && !lassoMode
        textFormatBar.isVisible = textMode
        shapeBar.isVisible = shapeMode
        eraserModeGroup.isVisible = !textMode && !shapeMode && tool == Tool.ERASER
        penTypeButton.isVisible = !textMode && !shapeMode && tool == Tool.PEN
        penTypeButton.text = getString(R.string.dropdown, getString(penLabel(canvasView.penType)))
        lassoHint.isVisible = lassoMode
        lassoHint.setText(if (lassoSelected) R.string.lasso_selected_hint else R.string.lasso_hint)
        lassoCopy.isVisible = lassoSelected
        lassoDuplicate.isVisible = lassoSelected
        lassoDelete.isVisible = lassoSelected
        lassoMore.isVisible = lassoSelected

        val (from, to, value) = when {
            shape != null -> Triple(1f, 24f, shape.style.outlineWidth)
            tool == Tool.PEN -> Triple(1f, 20f, penWidth)
            tool == Tool.HIGHLIGHTER -> Triple(8f, 48f, highlighterWidth)
            tool == Tool.ERASER -> Triple(4f, 60f, eraserRadius)
            else -> Triple(1f, 20f, penWidth) // slider hidden for text and select
        }
        sizeSlider.contentDescription = getString(if (shapeMode) R.string.outline_thickness else R.string.size)
        if (sizeSlider.valueFrom != from || sizeSlider.valueTo != to) {
            sizeSlider.valueFrom = from
            sizeSlider.valueTo = to
        }
        sizeSlider.stepSize = 1f
        val v = Math.round(value.coerceIn(from, to)).toFloat()
        if (sizeSlider.value != v) sizeSlider.value = v

        val colors: IntArray
        val current: Int
        if (shape != null) {
            // Lines have no inside, and always keep their outline.
            if (shape.kind.isLine && shapeFillTarget) shapeTarget.check(R.id.shape_target_outline)
            shapeFillButton.isVisible = !shape.kind.isLine
            val st = shape.style
            shapeLineStyleButton.text = getString(R.string.dropdown, getString(lineStyleLabel(st.lineStyle)))
            if (shapeFillTarget) {
                colors = FILL_COLORS
                current = st.fillColor
            } else {
                colors = if (shape.kind.isLine) PEN_COLORS else OUTLINE_COLORS
                current = if (st.outline || shape.kind.isLine) st.outlineColor else NONE
            }
        } else if (lassoSelected) {
            colors = PEN_COLORS
            current = NONE // a recolour action: nothing is "current"
        } else {
            colors = if (tool == Tool.HIGHLIGHTER && !textMode) HIGHLIGHTER_COLORS else PEN_COLORS
            current = when {
                textMode -> textController.currentStyle.color
                tool == Tool.HIGHLIGHTER -> highlighterColor
                else -> penColor
            }
        }
        if (shownPalette === colors) {
            // Same palette: just move the selection ring (cheap; runs while typing).
            for (i in 0 until swatchRow.childCount) {
                (swatchRow.getChildAt(i) as? SwatchView)?.let { it.chosen = it.color == current }
            }
            return
        }
        shownPalette = colors
        swatchRow.removeAllViews()
        val size = resources.getDimensionPixelSize(R.dimen.swatch_size)
        val margin = resources.getDimensionPixelSize(R.dimen.swatch_margin)
        // On dark pages, colours look the way they'll be drawn (highlighters aren't changed).
        val dark = canvasView.darkPages && colors !== HIGHLIGHTER_COLORS
        for (c in colors) {
            val v = SwatchView(this, c, c == current, dark)
            v.layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = margin }
            v.contentDescription = getString(
                when {
                    c != NONE -> R.string.color_swatch
                    colors === FILL_COLORS -> R.string.no_fill
                    else -> R.string.no_outline
                }
            )
            v.setOnClickListener {
                when {
                    selectedShape() != null -> setShapeColor(c)
                    canvasView.tool == Tool.LASSO && canvasView.hasLassoSelection -> {
                        canvasView.recolorLassoSelection(c)
                        return@setOnClickListener
                    }
                    canvasView.tool == Tool.TEXT || textController.isActive -> textController.setColor(c)
                    canvasView.tool == Tool.HIGHLIGHTER -> highlighterColor = c
                    else -> penColor = c
                }
                applyToolSettings()
                refreshOptionsBar()
            }
            swatchRow.addView(v)
        }
    }

    // ------------------------------------------------------------------ shapes

    /** Inserting turns input back on (Select), so the new object can be placed. */
    private fun leaveMoveOnlyMode() {
        if (canvasView.tool == Tool.PAN) findViewById<MaterialButtonToggleGroup>(R.id.tool_group).check(R.id.tool_select)
    }

    private fun insertShape() {
        if (doc == null) return
        leaveMoveOnlyMode()
        textController.finish()
        canvasView.cancelCrop()
        ShapePickerDialog(this) { kind ->
            canvasView.addShape(kind, if (kind.isLine) shapeStyle.effectiveFor(kind) else shapeStyle)
            if (!prefs.getBoolean(KEY_SHAPE_HINT_SHOWN, false)) {
                prefs.edit().putBoolean(KEY_SHAPE_HINT_SHOWN, true).apply()
                Snackbar.make(canvasView, R.string.hint_pin, Snackbar.LENGTH_LONG).show()
            }
        }.show()
    }

    /** Apply a swatch to the selected shape's outline or fill ([NONE] removes it). */
    private fun setShapeColor(c: Int) {
        val shape = selectedShape() ?: return
        val st = shape.style
        val next = when {
            shapeFillTarget -> st.copy(fillColor = c)
            c == NONE -> st.copy(outline = false)
            else -> st.copy(outline = true, outlineColor = c)
        }
        if (!shape.kind.isLine && !next.outline && !next.hasFill) {
            Snackbar.make(canvasView, R.string.shape_needs_outline_or_fill, Snackbar.LENGTH_SHORT).show()
            return
        }
        restyleShape { next }
    }

    private fun restyleShape(merge: Boolean = false, change: (ShapeStyle) -> ShapeStyle) {
        val shape = selectedShape() ?: return
        canvasView.restyleSelectedShape(merge, change)
        // The next shape starts with this style (lines only carry the outline settings).
        val st = shape.style
        shapeStyle = if (shape.kind.isLine) {
            shapeStyle.copy(outlineColor = st.outlineColor, outlineWidth = st.outlineWidth, lineStyle = st.lineStyle)
        } else {
            st
        }
        saveShapeStyle()
    }

    private fun showLineStyleMenu() {
        val menu = PopupMenu(this, shapeLineStyleButton)
        LineStyle.entries.forEachIndexed { i, ls -> menu.menu.add(0, i, i, lineStyleLabel(ls)) }
        menu.setOnMenuItemClickListener { item ->
            val ls = LineStyle.entries[item.itemId]
            restyleShape { it.copy(lineStyle = ls) }
            refreshOptionsBar()
            true
        }
        menu.show()
    }

    private fun lineStyleLabel(ls: LineStyle) = when (ls) {
        LineStyle.SOLID -> R.string.line_solid
        LineStyle.DASHED -> R.string.line_dashed
        LineStyle.DOTTED -> R.string.line_dotted
    }

    private fun loadShapeStyle(): ShapeStyle {
        val def = ShapeStyle()
        return ShapeStyle(
            outline = prefs.getBoolean(KEY_SHAPE_OUTLINE, def.outline),
            outlineColor = prefs.getInt(KEY_SHAPE_OUTLINE_COLOR, def.outlineColor),
            outlineWidth = prefs.getFloat(KEY_SHAPE_OUTLINE_WIDTH, def.outlineWidth),
            lineStyle = runCatching { LineStyle.valueOf(prefs.getString(KEY_SHAPE_LINE_STYLE, null)!!) }
                .getOrDefault(def.lineStyle),
            fillColor = prefs.getInt(KEY_SHAPE_FILL, def.fillColor),
        ).let { if (!it.outline && !it.hasFill) it.copy(outline = true) else it }
    }

    private fun saveShapeStyle() {
        prefs.edit()
            .putBoolean(KEY_SHAPE_OUTLINE, shapeStyle.outline)
            .putInt(KEY_SHAPE_OUTLINE_COLOR, shapeStyle.outlineColor)
            .putFloat(KEY_SHAPE_OUTLINE_WIDTH, shapeStyle.outlineWidth)
            .putString(KEY_SHAPE_LINE_STYLE, shapeStyle.lineStyle.name)
            .putInt(KEY_SHAPE_FILL, shapeStyle.fillColor)
            .apply()
    }

    private fun applyToolSettings() {
        canvasView.penColor = penColor
        canvasView.penWidth = penWidth
        canvasView.highlighterColor = highlighterColor
        canvasView.highlighterWidth = highlighterWidth
        canvasView.eraserRadius = eraserRadius
    }

    private fun insertImage() {
        if (doc == null) return
        leaveMoveOnlyMode()
        canvasView.cancelCrop()
        pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    // ------------------------------------------------------------------ menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.editor, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_undo)?.let { it.isEnabled = canUndo; it.icon?.alpha = if (canUndo) 255 else 90 }
        menu.findItem(R.id.action_redo)?.let { it.isEnabled = canRedo; it.icon?.alpha = if (canRedo) 255 else 90 }
        menu.findItem(R.id.action_stylus_only)?.isChecked = canvasView.stylusOnly
        menu.findItem(R.id.action_shape_snap)?.isChecked = canvasView.shapeSnap
        menu.findItem(R.id.action_record)?.let {
            val rec = audio.isRecording
            it.setTitle(if (rec) R.string.rec_stop else R.string.rec_start)
            it.setIcon(if (rec) R.drawable.ic_stop else R.drawable.ic_mic)
        }
        menu.findItem(R.id.action_spellcheck)?.isChecked = textController.editor.spellCheck
        menu.findItem(R.id.action_paste)?.isEnabled = canPaste()
        menu.findItem(R.id.action_focus)?.setTitle(if (::focusPill.isInitialized && focusPill.isOn) R.string.focus_exit else R.string.focus_mode)
        menu.findItem(R.id.study_cornell)?.isVisible = doc?.background == PageBackground.CORNELL
        menu.findItem(R.id.study_review)?.let {
            it.isVisible = noteCardCount > 0
            it.title = getString(R.string.study_review_cards, noteCardCount)
        }
        menu.findItem(R.id.study_lecture)?.setTitle(if (doc?.recordings?.isNotEmpty() == true) R.string.study_lecture else R.string.study_summary)
        menu.findItem(R.id.action_dark_pages)?.let {
            // Only matters while the app is dark.
            it.isVisible = ThemeSettings.isNight(this)
            it.isChecked = ThemeSettings.darkPagesEnabled(this)
        }
        menu.findItem(layoutMenuId(doc?.layout ?: PageLayout.INFINITE))?.isChecked = true
        // A PDF's pages need sheets to sit on.
        menu.findItem(R.id.layout_infinite)?.isEnabled = doc?.pdf == null
        val bg = doc?.background
        menu.findItem(
            when (bg) {
                PageBackground.PLAIN -> R.id.bg_plain
                PageBackground.GRID -> R.id.bg_grid
                PageBackground.DOTS -> R.id.bg_dots
                PageBackground.TODO -> R.id.bg_todo
                PageBackground.CORNELL -> R.id.bg_cornell
                PageBackground.PLANNER -> R.id.bg_planner
                PageBackground.MUSIC -> R.id.bg_music
                else -> R.id.bg_ruled
            }
        )?.isChecked = true
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_undo -> { textController.finish(); canvasView.undo() }
            R.id.action_redo -> { textController.finish(); canvasView.redo() }
            R.id.action_rename -> showRenameDialog()
            R.id.action_stylus_only -> setStylusOnly(!canvasView.stylusOnly)
            R.id.action_shape_snap -> {
                canvasView.shapeSnap = !canvasView.shapeSnap
                prefs.edit().putBoolean(KEY_SHAPE_SNAP, canvasView.shapeSnap).apply()
                invalidateOptionsMenu()
                if (canvasView.shapeSnap) Snackbar.make(canvasView, R.string.shape_snap_hint, Snackbar.LENGTH_LONG).show()
            }
            R.id.action_reset_view -> canvasView.resetView()
            R.id.action_page_color -> showPaperColorDialog()
            R.id.action_record -> { textController.finish(); audio.toggleRecording() }
            R.id.action_recordings -> { textController.finish(); audio.showRecordings() }
            R.id.action_study -> { textController.finish(); canvasView.cancelCrop(); refreshCardCount() }
            R.id.study_cornell -> fillCornell()
            R.id.study_cards -> makeFlashcards()
            R.id.study_review -> reviewFlashcards()
            R.id.study_quiz -> startQuiz()
            R.id.study_lecture -> summariseLecture()
            R.id.study_key -> StudyDialogs.apiKey(this)
            R.id.action_focus -> { textController.finish(); focusPill.toggle(); invalidateOptionsMenu() }
            R.id.action_header_footer -> showHeaderFooterDialog()
            R.id.action_shortcuts -> requestShowKeyboardShortcuts()
            R.id.action_spellcheck -> {
                val on = !textController.editor.spellCheck
                textController.editor.spellCheck = on
                prefs.edit().putBoolean(KEY_SPELLCHECK, on).apply()
                if (on && !AutoCorrector.isSpellCheckerAvailable(this)) showSpellCheckerOff()
                else Snackbar.make(canvasView, if (on) R.string.spellcheck_on else R.string.spellcheck_off, Snackbar.LENGTH_LONG).show()
                invalidateOptionsMenu()
            }
            R.id.action_paste -> paste()
            R.id.action_theme -> { textController.finish(); ThemeSettings.showDialog(this) }
            R.id.action_dark_pages -> {
                ThemeSettings.setDarkPagesEnabled(this, !ThemeSettings.darkPagesEnabled(this))
                applyDarkPages()
                invalidateOptionsMenu()
            }
            R.id.bg_plain -> setBackgroundStyle(PageBackground.PLAIN)
            R.id.bg_ruled -> setBackgroundStyle(PageBackground.RULED)
            R.id.bg_grid -> setBackgroundStyle(PageBackground.GRID)
            R.id.bg_dots -> setBackgroundStyle(PageBackground.DOTS)
            R.id.bg_todo -> setBackgroundStyle(PageBackground.TODO)
            R.id.bg_cornell -> setBackgroundStyle(PageBackground.CORNELL)
            R.id.bg_planner -> setBackgroundStyle(PageBackground.PLANNER)
            R.id.bg_music -> setBackgroundStyle(PageBackground.MUSIC)
            R.id.action_delete_note -> confirmDeleteNote()
            R.id.action_export_pdf -> { textController.finish(); canvasView.cancelCrop(); startPdfExport() }
            R.id.action_share -> { textController.finish(); canvasView.cancelCrop(); shareNote() }
            R.id.layout_infinite -> changeLayout(PageLayout.INFINITE)
            R.id.layout_a4_portrait -> changeLayout(PageLayout.A4_PORTRAIT)
            R.id.layout_a4_landscape -> changeLayout(PageLayout.A4_LANDSCAPE)
            R.id.layout_letter_portrait -> changeLayout(PageLayout.LETTER_PORTRAIT)
            R.id.layout_letter_landscape -> changeLayout(PageLayout.LETTER_LANDSCAPE)
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun layoutMenuId(layout: PageLayout) = when (layout) {
        PageLayout.INFINITE -> R.id.layout_infinite
        PageLayout.A4_PORTRAIT -> R.id.layout_a4_portrait
        PageLayout.A4_LANDSCAPE -> R.id.layout_a4_landscape
        PageLayout.LETTER_PORTRAIT -> R.id.layout_letter_portrait
        PageLayout.LETTER_LANDSCAPE -> R.id.layout_letter_landscape
    }

    /** New notes start with whichever layout the user picked most recently. */
    private fun defaultLayout(): PageLayout =
        runCatching { PageLayout.valueOf(prefs.getString(KEY_DEFAULT_LAYOUT, null) ?: "") }
            .getOrDefault(PageLayout.INFINITE)

    private fun changeLayout(layout: PageLayout) {
        val d = doc ?: return
        textController.finish()
        canvasView.cancelCrop()
        if (d.layout == layout) return
        if (d.pdf != null && !layout.isPaged) return
        if (d.pdf == null) prefs.edit().putString(KEY_DEFAULT_LAYOUT, layout.name).apply()
        canvasView.setPageLayout(layout)
        invalidateOptionsMenu()
    }

    override fun onLayoutChanged(layout: PageLayout) {
        invalidateOptionsMenu()
    }

    // ------------------------------------------------------------------ focus mode

    private lateinit var focusPill: FocusPill

    private lateinit var dictation: Dictation
    private lateinit var dictateButton: com.google.android.material.button.MaterialButton

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startDictation() else {
            dictateButton.isChecked = false
            Snackbar.make(canvasView, R.string.dictate_no_permission, Snackbar.LENGTH_LONG).show()
        }
    }

    /** The microphone in the text bar: speak into the text box being edited (or a new one). */
    private fun setupDictation() {
        dictation = Dictation(
            this,
            onListening = { on ->
                dictateButton.isChecked = on
                dictateButton.contentDescription = getString(if (on) R.string.dictate_stop else R.string.dictate)
                if (on) Snackbar.make(canvasView, R.string.dictate_listening, Snackbar.LENGTH_SHORT).show()
            },
            onProblem = { msg -> Snackbar.make(canvasView, msg, Snackbar.LENGTH_LONG).show() },
        )
        dictateButton = textFormatBar.findViewById(R.id.text_dictate)
        dictateButton.setOnClickListener {
            if (dictation.listening) {
                dictation.stop()
                return@setOnClickListener
            }
            dictateButton.isChecked = false
            when {
                audio.isRecording -> Snackbar.make(canvasView, R.string.dictate_recording, Snackbar.LENGTH_LONG).show()
                androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED -> startDictation()
                else -> micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    private fun startDictation() {
        if (doc == null) return
        if (!dictation.available) {
            dictateButton.isChecked = false
            Snackbar.make(canvasView, R.string.dictate_unavailable, 8000).show()
            return
        }
        if (!textController.isEditing) {
            // Into the selected text box (at its end), or a new box near the top of the screen.
            val box = canvasView.selectedTextBox()
            if (box != null) {
                textController.start(box, box.x + box.width, box.y + 100_000f)
            } else {
                val p = canvasView.visibleTextSpot()
                textController.start(null, p.x, p.y)
            }
        }
        dictation.start(textController.editor)
    }

    private val notificationPermission = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }

    private fun askNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    // ------------------------------------------------------------------ study tools (Claude)

    private val study by lazy { StudyTools(this, repo) }

    /** Flashcards made from this note (for the Study menu). */
    private var noteCardCount = 0

    private fun refreshCardCount() {
        val id = doc?.id ?: return
        lifecycleScope.launch {
            val n = withContext(repo.dispatcher) { repo.deck().forNote(id).size }
            if (n != noteCardCount) { noteCardCount = n; invalidateOptionsMenu() }
        }
    }

    /** The note as it is now, for reading on another thread; null (with a message) if it's empty. */
    private fun studySnapshot(): NoteDocument? {
        val d = doc ?: return null
        textController.finish()
        if (!study.hasContent(d)) {
            Snackbar.make(canvasView, R.string.study_empty, Snackbar.LENGTH_LONG).show()
            return null
        }
        return d.snapshotCopy()
    }

    private fun makeFlashcards() {
        val snap = studySnapshot() ?: return
        StudyDialogs.runAi(this, R.string.ai_making_cards, { study.makeCards(snap) }) { added ->
            refreshCardCount()
            val bar = Snackbar.make(canvasView, resources.getQuantityString(R.plurals.cards_added, added, added), Snackbar.LENGTH_LONG)
            if (added > 0) bar.setAction(R.string.cards_review_now) { reviewFlashcards() }
            bar.show()
        }
    }

    /** Review this note's cards: the ones due, or (when none are due) all of them for practice. */
    private fun reviewFlashcards() {
        val d = doc ?: return
        textController.finish()
        lifecycleScope.launch {
            val cards = withContext(repo.dispatcher) { repo.deck().forNote(d.id) }
            val due = Srs.dueToday(cards, System.currentTimeMillis())
            val session = due.ifEmpty { cards.sortedBy { it.due } }
            StudyDialogs.review(this@EditorActivity, repo, session, d.title.ifBlank { getString(R.string.untitled) }) { refreshCardCount() }
        }
    }

    private fun startQuiz() {
        val snap = studySnapshot() ?: return
        val title = snap.title.ifBlank { getString(R.string.untitled) }
        StudyDialogs.runAi(this, R.string.ai_making_quiz, { study.quiz(snap) }) { questions ->
            StudyDialogs.quiz(this, questions, getString(R.string.quiz_title, title)) { missed ->
                lifecycleScope.launch {
                    var added = 0
                    withContext(repo.dispatcher) {
                        repo.updateDeck { deck ->
                            added = deck.addNew(snap.id, missed.map { q ->
                                q.question to (q.options[q.answer] + if (q.explanation.isNotBlank()) "\n" + q.explanation else "")
                            }, System.currentTimeMillis())
                        }
                    }
                    refreshCardCount()
                    Snackbar.make(canvasView, resources.getQuantityString(R.plurals.cards_added, added, added), Snackbar.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Transcribe any recordings not yet transcribed (on-device), then summarise the lecture. */
    private fun summariseLecture() {
        if (studySnapshot() == null) return
        val pending = audio.untranscribed()
        if (pending.isNotEmpty() && Transcriber.isSupported(this)) audio.transcribe(pending) { summariseNow() }
        else summariseNow()
    }

    private fun summariseNow() {
        val snap = studySnapshot() ?: return
        val transcript = snap.recordings.filter { it.transcript.isNotEmpty() }.joinToString("\n\n") { Transcript.timed(it.transcript) }
        StudyDialogs.runAi(this, R.string.ai_summarising, { study.lecture(snap) }) { lecture ->
            StudyDialogs.lecture(this, lecture, transcript) { text -> insertBelowContent(text) }
        }
    }

    /** Put a text box under everything in the note (on the next sheet if this one is full). */
    private fun insertBelowContent(text: String) {
        val d = doc ?: return
        val m = PageLayout.PAGE_MARGIN
        val bounds = canvasView.contentBounds()
        val size = RichText.DEFAULT_SIZE.toFloat()
        val width = if (d.layout.isPaged) d.layout.width - 2 * m else maxOf(480f, minOf(NoteRenderer.MAX_TEXT_WIDTH, bounds?.width() ?: 0f))
        val probe = TextItem("probe", 0f, 0f, width, text, textColorDefault(), size)
        val h = canvasView.textHeight(probe)
        val x = if (d.layout.isPaged) m else bounds?.left ?: 0f
        var y = (bounds?.bottom ?: 0f) + 40f
        if (d.layout.isPaged) {
            val page = d.layout.pageIndexAt(y)
            val pageTop = d.layout.pageTop(page)
            if (y < pageTop + m) y = pageTop + m
            if (y + h > pageTop + d.layout.height - m) y = d.layout.pageTop(page + 1) + m
        }
        canvasView.commitTextBox(null, x, y, width, text, emptyList(), size, textColorDefault())
        Snackbar.make(canvasView, R.string.lecture_inserted, Snackbar.LENGTH_LONG).show()
    }

    /** Fill the cue column and summary box of each Cornell sheet that has notes but no cues yet. */
    private fun fillCornell() {
        val snap = studySnapshot() ?: return
        StudyDialogs.runAi(this, R.string.ai_cornell_working, { cornellTexts(snap) }) { items ->
            if (items.isEmpty()) {
                Snackbar.make(canvasView, R.string.cornell_nothing, Snackbar.LENGTH_LONG).show()
            } else {
                canvasView.addTexts(items)
                Snackbar.make(canvasView, R.string.cornell_done, Snackbar.LENGTH_LONG)
                    .setAction(R.string.undo) { canvasView.undo() }.show()
            }
        }
    }

    private suspend fun cornellTexts(d: NoteDocument): List<TextItem> {
        val bottom = canvasView.contentBounds()?.bottom ?: return emptyList()
        // What is on the pages: typed text, pictures and shapes, and lines of handwriting.
        val regions = ArrayList<TextRegion>()
        for (t in d.texts) {
            if (t.text.isBlank()) continue
            regions += TextRegion(t.x, t.y, t.x + t.width, t.y + canvasView.textHeight(t), t.text)
        }
        for (img in d.images) regions += TextRegion(img.x, img.y, img.x + img.width, img.y + img.height, "[picture]")
        for (sh in d.shapes) regions += TextRegion(sh.x, sh.y, sh.x + sh.width, sh.y + sh.height, "")
        val lines = InkLines.group(HandwritingRecognizer.pageStrokes(d))
        val canRead = HandwritingRecognizer.isReady()
        for (line in lines) {
            val text = if (canRead) HandwritingRecognizer.recognizeLine(line).orEmpty() else ""
            regions += TextRegion(line.left, line.top, line.right, line.bottom, text)
        }

        data class Todo(val sheet: CornellSheet, val blocks: List<CornellBlock>, val cues: Boolean, val summary: Boolean)
        val todo = CornellSheet.of(d.layout, bottom).mapNotNull { sheet ->
            val blocks = CornellFill.blocks(sheet, regions)
            val cues = !CornellFill.cuesUsed(sheet, regions)
            val summary = !CornellFill.summaryUsed(sheet, regions)
            if (blocks.isEmpty() || (!cues && !summary)) null else Todo(sheet, blocks, cues, summary)
        }.take(MAX_CORNELL_SHEETS)
        if (todo.isEmpty()) return emptyList()

        val rects = todo.map { RectF(it.sheet.left, it.sheet.top, it.sheet.left + it.sheet.width, it.sheet.top + it.sheet.height) }
        val images = withContext(Dispatchers.IO) { NoteShare(this@EditorActivity, repo).regionImages(d, rects) }
        val parts = ArrayList<ClaudeClient.Part>()
        val pages = todo.mapIndexed { i, t -> CornellPage(t.sheet.index + 1, i + 1, t.blocks) }
        todo.forEachIndexed { i, t ->
            parts += ClaudeClient.Part.Text("Image ${i + 1}: page ${t.sheet.index + 1}")
            parts += ClaudeClient.Part.Jpeg(images[i])
        }
        parts += ClaudeClient.Part.Text(StudyAi.cornellPrompt(pages))
        val fills = StudyAi.parseCornell(study.request(parts, StudyAi.cornellSchema))

        val color = textColorDefault()
        val out = ArrayList<TextItem>()
        for (t in todo) {
            val fill = fills.firstOrNull { it.page == t.sheet.index + 1 } ?: continue
            val s = t.sheet
            if (t.cues && fill.cues.isNotEmpty()) {
                val w = s.cueRight - s.cueLeft - 12f
                val measure = { text: String -> canvasView.textHeight(TextItem("m", 0f, 0f, w, text, color, CUE_SIZE)) }
                for ((y, text) in CornellFill.placeCues(s, t.blocks, fill.cues, measure)) {
                    out += TextItem(newId(), s.cueLeft + 4f, y, w, text, color, CUE_SIZE)
                }
            }
            if (t.summary && fill.summary.isNotBlank()) {
                val w = s.width - 2 * PageLayout.PAGE_MARGIN - 8f
                val room = s.bottom - s.summaryTop - 12f
                var size = CUE_SIZE
                while (size > 12f && canvasView.textHeight(TextItem("m", 0f, 0f, w, fill.summary, color, size)) > room) size -= 2f
                out += TextItem(newId(), s.left + PageLayout.PAGE_MARGIN + 4f, s.summaryTop + 8f, w, fill.summary, color, size)
            }
        }
        return out
    }

    // ------------------------------------------------------------------ handwriting

    /** Lassoed ink: convert to text, copy as text, or solve as maths. */
    private fun showSmartInkMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, R.string.hw_to_text)
            menu.add(0, 2, 1, R.string.hw_copy_text)
            menu.add(0, 3, 2, R.string.math_solve)
            menu.add(0, 4, 3, R.string.smart_shapes)
            menu.add(0, 5, 4, R.string.smart_tidy_writing)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    4 -> if (!canvasView.tidyLassoDiagram()) {
                        Snackbar.make(canvasView, R.string.smart_no_shapes, Snackbar.LENGTH_LONG).show()
                    }
                    5 -> if (!canvasView.tidyLassoHandwriting()) {
                        Snackbar.make(canvasView, R.string.smart_already_tidy, Snackbar.LENGTH_LONG).show()
                    }
                    1 -> recognizeLasso { text -> convertLassoToText(text) }
                    2 -> recognizeLasso { text ->
                        runCatching { clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text)) }
                        Snackbar.make(canvasView, getString(R.string.hw_copied, text.take(60)), Snackbar.LENGTH_LONG).show()
                    }
                    3 -> recognizeLasso { text -> showMath(text) }
                }
                true
            }
            show()
        }
    }

    /** Read the lassoed handwriting (downloading the recognition model the first time). */
    private fun recognizeLasso(onText: (String) -> Unit) {
        val strokes = canvasView.lassoPageStrokes()
        if (strokes.isEmpty()) return
        lifecycleScope.launch {
            if (!HandwritingRecognizer.isReady()) {
                val bar = Snackbar.make(canvasView, R.string.hw_downloading, Snackbar.LENGTH_INDEFINITE)
                bar.show()
                val ok = HandwritingRecognizer.download(wifiOnly = false)
                bar.dismiss()
                if (!ok) {
                    Snackbar.make(canvasView, R.string.hw_download_failed, Snackbar.LENGTH_LONG).show()
                    return@launch
                }
            }
            val text = HandwritingRecognizer.recognize(strokes)
            if (text.isBlank()) Snackbar.make(canvasView, R.string.hw_nothing, Snackbar.LENGTH_LONG).show()
            else onText(text)
        }
    }

    private fun convertLassoToText(text: String) {
        val strokes = canvasView.lassoPageStrokes()
        val lines = InkLines.group(strokes)
        val lineH = lines.map { it.height }.sorted().getOrElse(lines.size / 2) { 24f }
        val size = InkLines.textSizeFor(lineH, RichText.SIZES.map { it.toFloat() })
        val ink = strokes.firstOrNull { !it.tool.isHighlighter }?.color ?: textColorDefault()
        canvasView.replaceLassoWithText(text, size, ink or 0xFF000000.toInt())
    }

    private fun textColorDefault(): Int = 0xFF212121.toInt()

    private fun showMath(text: String) {
        val bounds = canvasView.lassoPageBounds()
        MathDialog.show(
            this, text,
            onInsertText = { answer -> insertTextBeside(bounds, answer) },
            onInsertGraph = { f, caption, degrees -> insertGraph(bounds, f, caption, degrees) },
        )
    }

    /** Write [text] to the right of [bounds] (or under it when there's no room). */
    private fun insertTextBeside(bounds: android.graphics.RectF, text: String) {
        val d = doc ?: return
        val size = InkLines.textSizeFor(bounds.height(), RichText.SIZES.map { it.toFloat() }).coerceAtMost(32f)
        val probe = TextItem("probe", 0f, 0f, NoteRenderer.MAX_TEXT_WIDTH, text, textColorDefault(), size)
        val w = canvasView.naturalTextWidth(probe) + 1f
        var x = bounds.right + 16f
        var y = bounds.centerY() - size * 0.7f
        if (d.layout.isPaged && x + w > d.layout.width) { x = bounds.left; y = bounds.bottom + 12f }
        canvasView.clearLassoSelection()
        canvasView.commitTextBox(null, x, y, w, text, emptyList(), size, textColorDefault())
    }

    private fun insertGraph(bounds: android.graphics.RectF, f: MathEngine.Plot, caption: String, degrees: Boolean) {
        val d = doc ?: return
        val trig = Regex("sin|cos|tan").containsMatchIn(MathEngine.show(f.node))
        val range = if (degrees && trig) 360.0 else 10.0
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.Default) {
                runCatching {
                    val bmp = GraphRenderer.render(f, caption, degrees, x0In = -range, x1In = range)
                    val name = withContext(repo.dispatcher) { repo.saveImage(d.id, bmp) }
                    Triple(name, bmp.width, bmp.height).also { bmp.recycle() }
                }.getOrNull()
            }
            if (saved == null) {
                Snackbar.make(canvasView, R.string.math_graph_failed, Snackbar.LENGTH_LONG).show()
                return@launch
            }
            val width = if (d.layout.isPaged) minOf(480f, d.layout.width - 2 * PageLayout.PAGE_MARGIN) else 480f
            canvasView.clearLassoSelection()
            canvasView.addImageAt(saved.first, saved.second, saved.third, bounds.left, bounds.bottom + 16f, width)
        }
    }

    /**
     * Read the note's handwriting in the background so search can find it. Runs when the
     * editor pauses, only if the ink changed and the recognition model is on the device.
     */
    private fun indexHandwriting() {
        val d = doc ?: return
        val key = InkLines.key(d)
        if (key == d.inkTextKey) return
        val strokes = HandwritingRecognizer.pageStrokes(d)
        val id = d.id
        if (strokes.isEmpty() && d.inkText.isEmpty()) return
        repo.appScope.launch {
            // The model downloads once, on Wi-Fi, the first time a note has handwriting.
            if (strokes.isNotEmpty() && !HandwritingRecognizer.download(wifiOnly = true)) return@launch
            val text = if (strokes.isEmpty()) "" else HandwritingRecognizer.recognize(strokes)
            repo.saveInkText(id, key, text)
            withContext(Dispatchers.Main) {
                val cur = doc
                if (cur != null && cur.id == id && InkLines.key(cur) == key) {
                    cur.inkText = text
                    cur.inkTextKey = key
                }
            }
        }
    }

    private fun shareNote() {
        val d = doc ?: return
        val copy = d.snapshotCopy()
        lifecycleScope.launch {
            val lib = withContext(repo.dispatcher) { repo.library() }
            val p = lib.placement(d.id)
            val title = copy.title.ifBlank { getString(R.string.untitled) }
            val color = lib.path(p.folderId).firstOrNull()?.color ?: Library.COVER_COLORS[0]
            val book = NoteShare.BookInfo(title, p.author, color, listOf(NoteShare.OutlineItem(title, 0, copy.id)))
            ShareDialog.show(this@EditorActivity, copy.title, notebook = false, book = book) { listOf(copy) }
        }
    }

    private fun startPdfExport() {
        val d = doc ?: return
        val base = d.title.ifBlank { getString(R.string.untitled) }
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        exportPdf.launch("$base.pdf")
    }

    private fun setStylusOnly(enabled: Boolean) {
        canvasView.stylusOnly = enabled
        prefs.edit().putBoolean(KEY_STYLUS_ONLY, enabled).apply()
        invalidateOptionsMenu()
    }

    /**
     * Android's spell checker is off: common typos and capitals are still fixed, but other
     * misspellings can't be found. Offer the settings screen where it is switched on.
     */
    private fun showSpellCheckerOff() {
        val intents = listOf(
            Intent("android.settings.SPELL_CHECKER_SETTINGS"),
            Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS),
            Intent(android.provider.Settings.ACTION_SETTINGS),
        )
        Snackbar.make(canvasView, R.string.spellchecker_off, 8000)
            .setAction(R.string.open_settings) {
                // Not every device has the spell-checker screen; fall back to wider ones.
                intents.firstOrNull { runCatching { startActivity(it) }.isSuccess }
            }
            .show()
    }

    private fun showHeaderFooterDialog() {
        val d = doc ?: return
        textController.finish()
        HeaderFooterDialog.show(this, d) { header ->
            d.pageHeader = header
            canvasView.invalidateBase()
            onDocumentChanged()
        }
    }

    private fun setBackgroundStyle(bg: PageBackground) {
        val d = doc ?: return
        d.background = bg
        canvasView.invalidateBase()
        onDocumentChanged()
        invalidateOptionsMenu()
    }

    private fun updateTitle() {
        val d = doc ?: return
        toolbar.title = d.title.ifBlank { getString(R.string.untitled) }
        updateNoteInfo()
    }

    /** "Created <date, time> · Modified <date, time>", in the user's date and 12/24 h format. */
    private fun updateNoteInfo() {
        val d = doc ?: return
        val created = getString(R.string.note_created)
        val modified = getString(R.string.note_modified)
        val text = getString(R.string.note_dates, created, formatDateTime(d.createdAt), modified, formatDateTime(d.updatedAt))
        val styled = SpannableStringBuilder(text)
        // Labels slightly bolder than the dates.
        for (label in arrayOf(created, modified)) {
            val start = text.indexOf(label).takeIf { it >= 0 } ?: continue
            styled.setSpan(StyleSpan(android.graphics.Typeface.BOLD), start, start + label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (noteInfo.text.toString() != text) noteInfo.text = styled
    }

    private val dateTimeFormat: SimpleDateFormat by lazy {
        val skeleton = if (android.text.format.DateFormat.is24HourFormat(this)) "EEEdMMMyyyyHHmm" else "EEEdMMMyyyyhmma"
        SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton), Locale.getDefault())
    }

    private fun formatDateTime(time: Long): String = dateTimeFormat.format(Date(time))

    private fun showPaperColorDialog() {
        val d = doc ?: return
        PaperColorDialog.show(this, d.paperColor, d.background, canvasView.darkPages) { color -> setPaperColor(color) }
    }

    private fun setPaperColor(color: Int) {
        val d = doc ?: return
        // New notes start with the colour chosen last.
        prefs.edit().putInt(KEY_PAPER_COLOR, color).apply()
        if (d.paperColor == color) return
        d.paperColor = PaperColors.sanitize(color)
        canvasView.invalidateBase()
        onDocumentChanged()
    }

    private fun showRenameDialog() {
        val d = doc ?: return
        lifecycleScope.launch {
            val p = withContext(repo.dispatcher) { repo.library().placement(d.id) }
            NameDialog.show(
                this@EditorActivity, getString(R.string.rename_and_author), getString(R.string.note_name),
                d.title, p.author, p.authorShort,
            ) { r ->
                d.title = r.name
                updateTitle()
                // The Cornell topic / page header falls back to the title.
                canvasView.invalidateBase()
                onDocumentChanged()
                repo.appScope.launch(repo.dispatcher) {
                    repo.updateLibrary { lib -> lib.update(d.id) { x -> x.copy(author = r.author, authorShort = r.authorShort) } }
                }
            }
        }
    }

    private fun askDelete(title: Int, message: Int, delete: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.delete) { _, _ -> delete() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun askDeleteObject() = askDelete(R.string.delete_item_q, R.string.delete_item_msg) { canvasView.deleteSelection() }

    private fun askDeleteInk() = askDelete(R.string.delete_ink_q, R.string.delete_ink_msg) { canvasView.deleteLassoSelection() }

    /** A protected note asks for its password (every time) before the usual "Delete?" question. */
    private fun confirmDeleteNote() {
        val d = doc ?: return
        lifecycleScope.launch {
            val locks = withContext(repo.dispatcher) { repo.library().noteLocks(d.id) }
            if (locks.isEmpty()) {
                askDeleteNote(d)
            } else {
                PasswordDialogs.checkAll(
                    this@EditorActivity, getString(R.string.password_needed), locks,
                    { getString(R.string.password_for, d.title.ifBlank { getString(R.string.untitled) }) },
                    remember = false,
                ) { askDeleteNote(d) }
            }
        }
    }

    private fun askDeleteNote(d: NoteDocument) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_note_q)
            .setMessage(R.string.delete_note_msg)
            .setPositiveButton(R.string.delete) { _, _ ->
                doc = null
                dirty = false
                repo.appScope.launch { repo.delete(d.id) }
                finish()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun padded(v: View): View {
        val pad = (20 * resources.displayMetrics.density).toInt()
        return FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    // ------------------------------------------------------------------ canvas callbacks

    override fun onTextRequested(existing: TextItem?, pageX: Float, pageY: Float) {
        textController.start(existing, pageX, pageY)
    }

    override fun onTextTapOutside() {
        textController.finish()
    }

    override fun onViewportChanged() {
        textController.reposition()
    }

    override fun onSelectionChanged() {
        textController.refreshFormatBar()
        refreshOptionsBar()
    }

    override fun onLassoSelectionChanged(hasSelection: Boolean) {
        refreshOptionsBar()
    }

    // ------------------------------------------------------------------ copy, paste, order

    private fun setupObjectBar() {
        objectBar = findViewById(R.id.object_bar)
        findViewById<MaterialButton>(R.id.object_copy).setOnClickListener { copySelection() }
        findViewById<MaterialButton>(R.id.object_paste).setOnClickListener { paste() }
        findViewById<MaterialButton>(R.id.object_duplicate).setOnClickListener { canvasView.duplicateSelection() }
        findViewById<MaterialButton>(R.id.object_front).setOnClickListener { canvasView.bringSelectionToFront() }
        findViewById<MaterialButton>(R.id.object_back).setOnClickListener { canvasView.sendSelectionToBack() }
    }

    /** Shown for a selected object, and with the Select tool when there is something to paste. */
    private fun refreshObjectBar(tool: Tool) {
        val selected = canvasView.hasObjectSelection
        // Text from other apps is pasted with Ctrl+V or the menu; the bar offers objects and pictures.
        val canPaste = ObjectClip.current != null || clipboardHasImage()
        objectBar.isVisible = selected || (tool == Tool.SELECT && canPaste && !textController.isEditing)
        for (id in intArrayOf(R.id.object_copy, R.id.object_duplicate, R.id.object_front, R.id.object_back)) {
            findViewById<View>(id).isVisible = selected
        }
        findViewById<View>(R.id.object_paste).isVisible = canPaste
    }

    /**
     * Copy (or cut) the selected object, or the handwriting chosen with the lasso. It goes on
     * the app's clipboard, and on the system clipboard too: a text box as plain text, a picture
     * as an image other apps can paste.
     */
    private fun copySelection(cut: Boolean = false) {
        if (doc == null) return
        if (!canvasView.hasObjectSelection && canvasView.hasLassoSelection) {
            val clip = canvasView.copyLassoSelection() ?: return
            onCopied(clip, cut)
            if (cut) canvasView.deleteLassoSelection()
            return
        }
        val clip = canvasView.copySelection() ?: return
        val img = clip.obj as? ImageItem
        if (img == null) {
            onCopied(clip, cut, text = (clip.obj as? TextItem)?.text)
            if (cut) canvasView.deleteSelection()
            return
        }
        val d = doc ?: return
        // Keep a private copy of the picture's file so it can be pasted anywhere, later.
        lifecycleScope.launch {
            val file = withContext(repo.dispatcher) { repo.stashClipImage(d.id, img.fileName) }
            if (file == null) {
                Snackbar.make(canvasView, R.string.paste_failed, Snackbar.LENGTH_SHORT).show()
            } else {
                onCopied(clip.withImageFile(file), cut, imageFile = file)
                if (cut && canvasView.copySelection()?.obj?.id == img.id) canvasView.deleteSelection()
            }
        }
    }

    private fun onCopied(clip: ObjectClip, cut: Boolean, text: String? = null, imageFile: java.io.File? = null) {
        ObjectClip.current = clip
        val system = runCatching {
            if (imageFile != null) {
                val uri = FileProvider.getUriForFile(this, "$packageName.files", imageFile)
                ClipData.newUri(contentResolver, ObjectClip.CLIP_LABEL, uri)
            } else {
                // Shapes and handwriting have no plain-text form; the label still marks the
                // clipboard as ours, so Ctrl+V here pastes the real object.
                ClipData.newPlainText(ObjectClip.CLIP_LABEL, text.orEmpty())
            }
        }.getOrNull()
        if (system != null) runCatching { clipboard.setPrimaryClip(system) }
        Snackbar.make(canvasView, if (cut) R.string.cut_done else R.string.copied, Snackbar.LENGTH_SHORT).show()
        refreshOptionsBar()
        invalidateOptionsMenu()
    }

    private val clipboard: ClipboardManager by lazy { getSystemService(ClipboardManager::class.java) }
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        refreshOptionsBar()
        invalidateOptionsMenu()
    }

    /** The clipboard's description when it holds something from another app. */
    private fun foreignClip(): ClipDescription? = runCatching { clipboard.primaryClipDescription }.getOrNull()
        ?.takeIf { it.label?.toString() != ObjectClip.CLIP_LABEL }

    /** Is there a picture from another app to paste? */
    private fun clipboardHasImage(): Boolean = foreignClip()?.hasMimeType("image/*") == true

    /** Anything at all to paste (an object, ink, a picture or text)? */
    private fun canPaste(): Boolean {
        if (ObjectClip.current != null) return true
        val d = foreignClip() ?: return false
        return d.hasMimeType("image/*") || d.hasMimeType("text/*")
    }

    /**
     * Paste: an object or ink copied in InkNotes, or a picture / text copied in another app
     * (whichever was copied last).
     */
    private fun paste() {
        val d = doc ?: return
        textController.finish()
        canvasView.cancelCrop()
        leaveMoveOnlyMode()
        val internal = ObjectClip.current
        val foreign = foreignClip()
        if (internal != null && foreign == null) {
            pasteObject(internal, d)
            return
        }
        val clip = runCatching { clipboard.primaryClip }.getOrNull()
        if (clip == null || clip.itemCount == 0) {
            if (internal != null) pasteObject(internal, d)
            else Snackbar.make(canvasView, R.string.nothing_to_paste, Snackbar.LENGTH_SHORT).show()
            return
        }
        val descImage = clip.description.hasMimeType("image/*")
        for (i in 0 until clip.itemCount) {
            val uri = clip.getItemAt(i).uri ?: continue
            val type = runCatching { contentResolver.getType(uri) }.getOrNull()
            if (descImage || type?.startsWith("image/") == true) {
                pasteImage(uri, d)
                return
            }
        }
        val text = (0 until clip.itemCount)
            .mapNotNull { runCatching { clip.getItemAt(it).coerceToText(this)?.toString() }.getOrNull() }
            .joinToString("\n").trim()
        when {
            text.isNotEmpty() -> {
                val st = textController.defaultStyle
                canvasView.addTextBox(text, st.size.toFloat(), st.color)
            }
            internal != null -> pasteObject(internal, d)
            else -> Snackbar.make(canvasView, R.string.nothing_to_paste, Snackbar.LENGTH_SHORT).show()
        }
    }

    private fun pasteObject(clip: ObjectClip, d: NoteDocument) {
        if (clip.isInk) {
            // Pasted handwriting arrives lassoed, ready to move.
            findViewById<MaterialButtonToggleGroup>(R.id.tool_group).check(R.id.tool_lasso)
            canvasView.paste(clip)
            return
        }
        if (clip.obj !is ImageItem) {
            canvasView.paste(clip)
            return
        }
        val file = clip.imageFile ?: return
        lifecycleScope.launch {
            val name = withContext(repo.dispatcher) { repo.importClipImage(file, d.id) }
            if (name == null) Snackbar.make(canvasView, R.string.paste_failed, Snackbar.LENGTH_SHORT).show()
            else canvasView.paste(clip, name)
        }
    }

    /** A picture copied in another app (the system lets us read it while the clip is current). */
    private fun pasteImage(uri: Uri, d: NoteDocument) {
        lifecycleScope.launch {
            val imported = withContext(repo.dispatcher) { repo.importImage(d.id, uri) }
            if (imported == null) {
                Snackbar.make(canvasView, R.string.paste_failed, Snackbar.LENGTH_SHORT).show()
                return@launch
            }
            bitmapCache.put(imported.fileName, imported.bitmap)
            canvasView.addImage(imported.fileName, imported.bitmap.width, imported.bitmap.height)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Other apps may have put something on the clipboard while we were away.
        if (hasFocus) {
            refreshOptionsBar()
            invalidateOptionsMenu()
        }
    }

    // ------------------------------------------------------------------ keyboard

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && handleShortcut(event)) return true
        return super.dispatchKeyEvent(event)
    }

    /** Keyboard shortcuts for a hardware keyboard. True when the key was used. */
    private fun handleShortcut(e: KeyEvent): Boolean {
        if (doc == null) return false
        val ctrl = e.isCtrlPressed || e.isMetaPressed
        val shift = e.isShiftPressed
        val code = e.keyCode
        val first = e.repeatCount == 0

        if (textController.isEditing) {
            if (code == KeyEvent.KEYCODE_ESCAPE) { textController.finish(); return true }
            // Everything else without Ctrl is typing; Ctrl+C / X / V / A / Z belong to the text box.
            return ctrl && first && formatShortcut(code, shift)
        }

        if (ctrl) {
            if (formatShortcut(code, shift)) return true
            return when (code) {
                KeyEvent.KEYCODE_Z -> { if (shift) canvasView.redo() else canvasView.undo(); true }
                KeyEvent.KEYCODE_Y -> { canvasView.redo(); true }
                KeyEvent.KEYCODE_C -> first.also { if (it) copySelection() }
                KeyEvent.KEYCODE_X -> first.also { if (it) copySelection(cut = true) }
                KeyEvent.KEYCODE_V -> first.also { if (it) paste() }
                KeyEvent.KEYCODE_D -> first.also {
                    if (it) {
                        if (canvasView.hasObjectSelection) canvasView.duplicateSelection()
                        else canvasView.duplicateLassoSelection()
                    }
                }
                KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_NUMPAD_ADD -> { canvasView.zoomBy(1.25f); true }
                KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> { canvasView.zoomBy(0.8f); true }
                KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> { canvasView.resetView(); true }
                KeyEvent.KEYCODE_RIGHT_BRACKET -> { canvasView.bringSelectionToFront(); true }
                KeyEvent.KEYCODE_LEFT_BRACKET -> { canvasView.sendSelectionToBack(); true }
                KeyEvent.KEYCODE_S -> first.also {
                    if (it) {
                        save()
                        Snackbar.make(canvasView, R.string.saved, Snackbar.LENGTH_SHORT).show()
                    }
                }
                KeyEvent.KEYCODE_P -> first.also { if (it) { canvasView.cancelCrop(); startPdfExport() } }
                else -> false
            }
        }
        if (e.isAltPressed) return false

        when (code) {
            KeyEvent.KEYCODE_ESCAPE -> return when {
                canvasView.isCropping -> { canvasView.cancelCrop(); true }
                canvasView.hasLassoSelection -> { canvasView.clearLassoSelection(); true }
                else -> canvasView.clearObjectSelection()
            }
            KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> return when {
                canvasView.hasObjectSelection -> { askDeleteObject(); true }
                canvasView.hasLassoSelection -> { askDeleteInk(); true }
                else -> false
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                // Nudge the selection (Shift: further). Without one, arrows move focus as usual.
                val step = if (shift) 10f else 1f
                val dx = when (code) { KeyEvent.KEYCODE_DPAD_LEFT -> -step; KeyEvent.KEYCODE_DPAD_RIGHT -> step; else -> 0f }
                val dy = when (code) { KeyEvent.KEYCODE_DPAD_UP -> -step; KeyEvent.KEYCODE_DPAD_DOWN -> step; else -> 0f }
                return canvasView.nudgeSelection(dx, dy)
            }
            KeyEvent.KEYCODE_PAGE_UP -> { canvasView.scrollByScreens(0f, -0.85f); return true }
            KeyEvent.KEYCODE_PAGE_DOWN -> { canvasView.scrollByScreens(0f, 0.85f); return true }
        }
        // Single keys pick a tool.
        if (shift || !first) return false
        val toolId = when (code) {
            KeyEvent.KEYCODE_V -> R.id.tool_select
            KeyEvent.KEYCODE_P -> R.id.tool_pen
            KeyEvent.KEYCODE_H -> R.id.tool_highlighter
            KeyEvent.KEYCODE_E -> R.id.tool_eraser
            KeyEvent.KEYCODE_L -> R.id.tool_lasso
            KeyEvent.KEYCODE_T -> R.id.tool_text
            KeyEvent.KEYCODE_M -> R.id.tool_pan
            else -> return false
        }
        findViewById<MaterialButtonToggleGroup>(R.id.tool_group).check(toolId)
        return true
    }

    /** Ctrl+B / I / U, Ctrl+Shift+8 / 9 (lists), Ctrl+Shift+L / E / R / J (alignment), Ctrl+Shift+. / , (size). */
    private fun formatShortcut(code: Int, shift: Boolean): Boolean {
        val t = textController
        if (!shift) return when (code) {
            KeyEvent.KEYCODE_B -> t.toggleBold()
            KeyEvent.KEYCODE_I -> t.toggleItalic()
            KeyEvent.KEYCODE_U -> t.toggleUnderline()
            else -> false
        }
        return when (code) {
            KeyEvent.KEYCODE_8 -> t.toggleList(checklist = false)
            KeyEvent.KEYCODE_9 -> t.toggleList(checklist = true)
            KeyEvent.KEYCODE_L -> t.alignFromKeyboard(TextAlign.LEFT)
            KeyEvent.KEYCODE_E -> t.alignFromKeyboard(TextAlign.CENTER)
            KeyEvent.KEYCODE_R -> t.alignFromKeyboard(TextAlign.RIGHT)
            KeyEvent.KEYCODE_J -> t.alignFromKeyboard(TextAlign.JUSTIFY)
            KeyEvent.KEYCODE_PERIOD -> t.stepSize(up = true)
            KeyEvent.KEYCODE_COMMA -> t.stepSize(up = false)
            else -> false
        }
    }

    /** The list shown by the system's keyboard-shortcut helper (Meta + /). */
    override fun onProvideKeyboardShortcuts(
        data: MutableList<KeyboardShortcutGroup>, menu: Menu?, deviceId: Int,
    ) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        val c = KeyEvent.META_CTRL_ON
        val cs = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
        fun k(label: Int, key: Int, meta: Int = 0) = KeyboardShortcutInfo(getString(label), key, meta)
        data += KeyboardShortcutGroup(getString(R.string.shortcuts_edit), listOf(
            k(R.string.undo, KeyEvent.KEYCODE_Z, c),
            k(R.string.redo, KeyEvent.KEYCODE_Y, c),
            k(R.string.copy, KeyEvent.KEYCODE_C, c),
            k(R.string.cut, KeyEvent.KEYCODE_X, c),
            k(R.string.paste, KeyEvent.KEYCODE_V, c),
            k(R.string.duplicate, KeyEvent.KEYCODE_D, c),
            k(R.string.delete, KeyEvent.KEYCODE_DEL),
            k(R.string.bring_to_front, KeyEvent.KEYCODE_RIGHT_BRACKET, c),
            k(R.string.send_to_back, KeyEvent.KEYCODE_LEFT_BRACKET, c),
            k(R.string.shortcut_save, KeyEvent.KEYCODE_S, c),
            k(R.string.export_pdf, KeyEvent.KEYCODE_P, c),
        ))
        data += KeyboardShortcutGroup(getString(R.string.shortcuts_text), listOf(
            k(R.string.bold, KeyEvent.KEYCODE_B, c),
            k(R.string.italic, KeyEvent.KEYCODE_I, c),
            k(R.string.underline, KeyEvent.KEYCODE_U, c),
            k(R.string.bullet_list, KeyEvent.KEYCODE_8, cs),
            k(R.string.checklist, KeyEvent.KEYCODE_9, cs),
            k(R.string.align_left, KeyEvent.KEYCODE_L, cs),
            k(R.string.align_center, KeyEvent.KEYCODE_E, cs),
            k(R.string.align_right, KeyEvent.KEYCODE_R, cs),
            k(R.string.align_justify, KeyEvent.KEYCODE_J, cs),
            k(R.string.shortcut_bigger, KeyEvent.KEYCODE_PERIOD, cs),
            k(R.string.shortcut_smaller, KeyEvent.KEYCODE_COMMA, cs),
            k(R.string.shortcut_done, KeyEvent.KEYCODE_ESCAPE),
        ))
        data += KeyboardShortcutGroup(getString(R.string.shortcuts_view), listOf(
            k(R.string.shortcut_zoom_in, KeyEvent.KEYCODE_EQUALS, c),
            k(R.string.shortcut_zoom_out, KeyEvent.KEYCODE_MINUS, c),
            k(R.string.reset_view, KeyEvent.KEYCODE_0, c),
            k(R.string.shortcut_page_down, KeyEvent.KEYCODE_PAGE_DOWN),
            k(R.string.shortcut_page_up, KeyEvent.KEYCODE_PAGE_UP),
            k(R.string.shortcut_nudge, KeyEvent.KEYCODE_DPAD_RIGHT),
            k(R.string.shortcut_deselect, KeyEvent.KEYCODE_ESCAPE),
        ))
        data += KeyboardShortcutGroup(getString(R.string.shortcuts_tools), listOf(
            k(R.string.tool_select, KeyEvent.KEYCODE_V),
            k(R.string.tool_pen, KeyEvent.KEYCODE_P),
            k(R.string.tool_highlighter, KeyEvent.KEYCODE_H),
            k(R.string.tool_eraser, KeyEvent.KEYCODE_E),
            k(R.string.tool_lasso, KeyEvent.KEYCODE_L),
            k(R.string.tool_text, KeyEvent.KEYCODE_T),
            k(R.string.tool_pan, KeyEvent.KEYCODE_M),
        ))
    }

    // ------------------------------------------------------------------ eraser, lasso, dark pages

    private fun penLabel(t: StrokeTool) = when (t) {
        StrokeTool.FOUNTAIN -> R.string.pen_fountain
        StrokeTool.PENCIL -> R.string.pen_pencil
        else -> R.string.pen_ballpoint
    }

    private fun showPenTypeMenu() {
        val types = listOf(StrokeTool.PEN, StrokeTool.FOUNTAIN, StrokeTool.PENCIL)
        val menu = android.widget.PopupMenu(this, penTypeButton)
        types.forEachIndexed { i, t ->
            menu.menu.add(0, i, i, penLabel(t)).apply { isCheckable = true; isChecked = t == canvasView.penType }
        }
        menu.menu.setGroupCheckable(0, true, true)
        menu.setOnMenuItemClickListener { item ->
            val t = types[item.itemId]
            canvasView.penType = t
            prefs.edit().putString(KEY_PEN_TYPE, t.name).apply()
            refreshOptionsBar()
            true
        }
        menu.show()
    }

    private fun setupEraserAndLasso() {
        penTypeButton = findViewById(R.id.pen_type)
        penTypeButton.setOnClickListener { showPenTypeMenu() }
        eraserModeGroup = findViewById(R.id.eraser_mode)
        eraserModeGroup.addOnButtonCheckedListener { _, id, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val partial = id == R.id.eraser_partial
            canvasView.partialEraser = partial
            prefs.edit().putBoolean(KEY_PARTIAL_ERASER, partial).apply()
        }
        lassoHint = findViewById(R.id.lasso_hint)
        lassoCopy = findViewById(R.id.lasso_copy)
        lassoCopy.setOnClickListener { copySelection() }
        lassoDuplicate = findViewById(R.id.lasso_duplicate)
        lassoDelete = findViewById(R.id.lasso_delete)
        lassoMore = findViewById(R.id.lasso_more)
        lassoMore.setOnClickListener { showSmartInkMenu(it) }
        lassoDuplicate.setOnClickListener { canvasView.duplicateLassoSelection() }
        lassoDelete.setOnClickListener { askDeleteInk() }
    }

    /** Dark pages follow the theme (and the menu switch); the open text box matches them. */
    private fun applyDarkPages() {
        val dark = ThemeSettings.darkPages(this)
        canvasView.darkPages = dark
        val editor = textController.editor
        if (dark) {
            val paint = android.graphics.Paint().apply {
                colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(DarkInk.MATRIX))
            }
            editor.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        } else {
            editor.setLayerType(View.LAYER_TYPE_NONE, null)
        }
        shownPalette = null
        refreshOptionsBar()
    }

    /** Back closes the text editor or leaves crop mode before leaving the note. */
    private val closeEditorOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (canvasView.isCropping) canvasView.cancelCrop() else textController.finish()
        }
    }

    private fun updateBackHandling() {
        closeEditorOnBack.isEnabled = textController.isEditing || canvasView.isCropping
    }

    private fun onTextStateChanged() {
        if (!textController.isEditing && ::dictation.isInitialized && dictation.listening) dictation.stop()
        updateBackHandling()
        refreshOptionsBar()
    }

    // ------------------------------------------------------------------ cropping

    private fun setupCropBar() {
        cropBar = findViewById(R.id.crop_bar)
        cropModeGroup = findViewById(R.id.crop_mode)
        cropModeGroup.addOnButtonCheckedListener { _, id, isChecked ->
            if (!isChecked || !canvasView.isCropping) return@addOnButtonCheckedListener
            val mode = cropModeFor(id)
            if (mode == canvasView.cropMode) return@addOnButtonCheckedListener
            canvasView.cropMode = mode
            showCropHint()
        }
        findViewById<MaterialButton>(R.id.crop_reset).setOnClickListener { canvasView.resetCrop() }
        findViewById<MaterialButton>(R.id.crop_cancel).setOnClickListener { canvasView.cancelCrop() }
        findViewById<MaterialButton>(R.id.crop_apply).setOnClickListener { canvasView.applyCrop() }
    }

    private fun cropModeFor(id: Int) = when (id) {
        R.id.crop_oval -> CropMode.OVAL
        R.id.crop_circle -> CropMode.CIRCLE
        R.id.crop_freehand -> CropMode.FREEHAND
        else -> CropMode.RECT
    }

    private fun buttonFor(mode: CropMode) = when (mode) {
        CropMode.RECT -> R.id.crop_rect
        CropMode.OVAL -> R.id.crop_oval
        CropMode.CIRCLE -> R.id.crop_circle
        CropMode.FREEHAND -> R.id.crop_freehand
    }

    private fun showCropHint() {
        val hint = if (canvasView.cropMode == CropMode.FREEHAND) R.string.crop_freehand_hint else R.string.crop_hint
        Snackbar.make(canvasView, hint, Snackbar.LENGTH_LONG).show()
    }

    override fun onCropModeChanged(active: Boolean) {
        if (active) {
            textController.finish()
            cropModeGroup.check(buttonFor(canvasView.cropMode))
            showCropHint()
        }
        updateBackHandling()
        refreshOptionsBar()
    }

    override fun onAudioTap(pageX: Float, pageY: Float, radius: Float, text: Pair<TextItem, Int>?, shape: ShapeItem?) =
        audio.onTap(pageX, pageY, radius, text, shape)

    override fun onDocumentChanged() {
        dirty = true
        doc?.let { it.updatedAt = System.currentTimeMillis() }
        updateNoteInfo()
        // A selected text box or shape may have been restyled (or undone): update the bars.
        if ((textController.isActive && !textController.isEditing) || selectedShape() != null) onSelectionChanged()
        autosaveJob?.cancel()
        autosaveJob = lifecycleScope.launch {
            delay(AUTOSAVE_DELAY_MS)
            save()
        }
    }

    override fun onHistoryChanged(canUndo: Boolean, canRedo: Boolean) {
        if (this.canUndo != canUndo || this.canRedo != canRedo) {
            this.canUndo = canUndo
            this.canRedo = canRedo
            invalidateOptionsMenu()
        }
    }

    override fun onStylusDetected() {
        if (canvasView.stylusOnly || prefs.getBoolean(KEY_STYLUS_PROMPTED, false)) return
        prefs.edit().putBoolean(KEY_STYLUS_PROMPTED, true).apply()
        setStylusOnly(true)
        Snackbar.make(canvasView, R.string.stylus_detected, Snackbar.LENGTH_LONG)
            .setAction(R.string.undo_short) { setStylusOnly(false) }
            .show()
    }

    // ------------------------------------------------------------------ saving

    override fun onPause() {
        super.onPause()
        if (::dictation.isInitialized) dictation.stop()
        textController.finish()
        autosaveJob?.cancel()
        save()
        indexHandwriting()
    }

    override fun onDestroy() {
        super.onDestroy()
        clipboard.removePrimaryClipChangedListener(clipListener)
        audio.release(isFinishing)
        canvasView.pdfPages = null
        pdfCache?.close()
        pdfCache = null
        if (isFinishing) {
            doc?.let { d ->
                val copy = d.snapshotCopy()
                repo.appScope.launch {
                    if (copy.isEmpty && copy.title.isBlank()) repo.delete(copy.id) // don't keep empty notes
                    else repo.deleteUnusedImages(copy)
                }
            }
        }
        // After the last save (queued on the same thread), the note's key need not be kept any more.
        intent.getStringExtra(EXTRA_NOTE_ID)?.let { id -> repo.appScope.launch { com.inknotes.app.data.Keys.unpin(id) } }
    }

    /** Snapshot on the main thread, write on the IO thread. */
    private fun save() {
        val d = doc ?: return
        if (!dirty) return
        dirty = false
        // updatedAt is the time of the last change (set in onDocumentChanged), not of the save.
        val copy = d.snapshotCopy()
        if (copy.isEmpty && copy.title.isBlank()) return
        val thumb = runCatching {
            NoteRenderer().apply { pdfPages = pdfCache }
                .renderThumbnail(copy, canvasView.bitmapProvider, THUMB_W, THUMB_H)
        }.getOrNull()
        repo.appScope.launch {
            repo.save(copy, thumb)
            thumb?.recycle()
        }
    }

    /** A round colour chip; [NONE] shows a crossed-out chip ("no outline" / "no fill"). */
    private class SwatchView(context: Context, val color: Int, selected: Boolean, dark: Boolean = false) : View(context) {
        var chosen = selected
            set(value) { if (field != value) { field = value; invalidate() } }

        private val density = context.resources.displayMetrics.density
        private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.color = when {
                color == NONE -> Color.WHITE
                dark -> DarkInk.map(ColorUtils.setAlphaComponent(color, 255))
                else -> ColorUtils.setAlphaComponent(color, 255)
            }
        }
        private val slash = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 2f * density
            strokeCap = android.graphics.Paint.Cap.ROUND
            this.color = Color.rgb(0xE5, 0x39, 0x35)
        }
        private val ring = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 3f * density
            this.color = Color.rgb(0x1E, 0x88, 0xE5)
        }
        private val outline = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 1f * density
            this.color = Color.argb(60, 0, 0, 0)
        }

        init {
            isClickable = true
            isFocusable = true
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) / 2f
            canvas.drawCircle(cx, cy, r * 0.62f, fill)
            canvas.drawCircle(cx, cy, r * 0.62f, outline)
            if (color == NONE) {
                val d = r * 0.62f * 0.7071f
                canvas.drawLine(cx - d, cy + d, cx + d, cy - d, slash)
            }
            if (chosen) canvas.drawCircle(cx, cy, r * 0.88f, ring)
        }
    }

    companion object {
        const val EXTRA_NOTE_ID = "note_id"
        private const val CUE_SIZE = 16f
        private const val MAX_CORNELL_SHEETS = 10
        private const val KEY_STYLUS_ONLY = "stylus_only"
        private const val KEY_SHAPE_SNAP = "shape_snap"
        private const val KEY_SPELLCHECK = "spellcheck"
        private const val KEY_STYLUS_PROMPTED = "stylus_prompted"
        private const val KEY_PIN_HINT_SHOWN = "pin_hint_shown"
        private const val KEY_DEFAULT_LAYOUT = "default_layout"
        private const val KEY_PAPER_COLOR = "paper_color"
        private const val KEY_PARTIAL_ERASER = "partial_eraser"
        private const val KEY_PEN_TYPE = "pen_type"
        private const val KEY_SHAPE_HINT_SHOWN = "shape_hint_shown"
        private const val KEY_SHAPE_OUTLINE = "shape_outline"
        private const val KEY_SHAPE_OUTLINE_COLOR = "shape_outline_color"
        private const val KEY_SHAPE_OUTLINE_WIDTH = "shape_outline_width"
        private const val KEY_SHAPE_LINE_STYLE = "shape_line_style"
        private const val KEY_SHAPE_FILL = "shape_fill"
        private const val AUTOSAVE_DELAY_MS = 1500L
        private const val THUMB_W = 480
        private const val THUMB_H = 360

        val PEN_COLORS = intArrayOf(
            Color.rgb(0x21, 0x21, 0x21), Color.rgb(0x1E, 0x60, 0xD6), Color.rgb(0xE5, 0x39, 0x35),
            Color.rgb(0x2E, 0x9D, 0x4F), Color.rgb(0xF5, 0x7C, 0x00), Color.rgb(0x8E, 0x24, 0xAA),
            Color.rgb(0x6D, 0x4C, 0x41), Color.rgb(0x9E, 0x9E, 0x9E),
        )
        /** "No colour" swatch: no outline / no fill. */
        const val NONE = ShapeStyle.NO_FILL

        val OUTLINE_COLORS = intArrayOf(NONE) + PEN_COLORS
        val FILL_COLORS = intArrayOf(
            NONE,
            Color.WHITE, Color.rgb(0xEE, 0xEE, 0xEE), Color.rgb(0xFF, 0xF5, 0x9D), Color.rgb(0xC8, 0xE6, 0xC9),
            Color.rgb(0xBB, 0xDE, 0xFB), Color.rgb(0xF8, 0xBB, 0xD0), Color.rgb(0xFF, 0xE0, 0xB2),
            Color.rgb(0xE1, 0xBE, 0xE7),
        ) + PEN_COLORS
        val HIGHLIGHTER_COLORS = intArrayOf(
            Color.argb(0x66, 0xFF, 0xEB, 0x3B), Color.argb(0x66, 0x76, 0xFF, 0x03),
            Color.argb(0x66, 0x40, 0xC4, 0xFF), Color.argb(0x66, 0xFF, 0x40, 0x81),
            Color.argb(0x66, 0xFF, 0x91, 0x00),
        )

        const val EXTRA_TITLE = "title"

        /** Open [noteId] (null: a new note). [title] names a note that doesn't exist yet. */
        fun intent(context: Context, noteId: String?, title: String? = null) =
            Intent(context, EditorActivity::class.java).putExtra(EXTRA_NOTE_ID, noteId).putExtra(EXTRA_TITLE, title)
    }
}
