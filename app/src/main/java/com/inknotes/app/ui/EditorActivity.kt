package com.inknotes.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.LruCache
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
import com.inknotes.app.model.DarkInk
import com.inknotes.app.model.ImageItem
import com.inknotes.app.canvas.ObjectClip
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.export.PdfExporter
import com.inknotes.app.model.PageBackground
import com.inknotes.app.model.LineStyle
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.PaperColors
import com.inknotes.app.model.ShapeItem
import com.inknotes.app.model.ShapeKind
import com.inknotes.app.model.ShapeStyle
import com.inknotes.app.model.StrokeTool
import com.inknotes.app.model.TextItem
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
    private lateinit var lassoDuplicate: MaterialButton
    private lateinit var lassoDelete: MaterialButton
    private lateinit var textController: TextEditingController

    private var doc: NoteDocument? = null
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
                    contentResolver.openOutputStream(uri)?.use { PdfExporter.export(copy, bitmaps, it) }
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
        onBackPressedDispatcher.addCallback(this, closeEditorOnBack)

        canvasView.listener = this
        canvasView.stylusOnly = prefs.getBoolean(KEY_STYLUS_ONLY, false)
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
        lifecycleScope.launch {
            val loaded = withContext(repo.dispatcher) { noteId?.let { repo.load(it) } }
            val d = loaded ?: NoteDocument.create(
                noteId ?: newId(),
                layout = defaultLayout(),
                paperColor = prefs.getInt(KEY_PAPER_COLOR, PaperColors.DEFAULT),
            ).also { dirty = true }
            doc = d
            canvasView.document = d
            updateTitle()
            invalidateOptionsMenu()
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
        lassoDuplicate.isVisible = lassoSelected
        lassoDelete.isVisible = lassoSelected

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
        menu.findItem(R.id.action_paste)?.isEnabled = ObjectClip.current != null
        menu.findItem(R.id.action_dark_pages)?.let {
            // Only matters while the app is dark.
            it.isVisible = ThemeSettings.isNight(this)
            it.isChecked = ThemeSettings.darkPagesEnabled(this)
        }
        menu.findItem(layoutMenuId(doc?.layout ?: PageLayout.INFINITE))?.isChecked = true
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
            R.id.action_reset_view -> canvasView.resetView()
            R.id.action_page_color -> showPaperColorDialog()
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
        prefs.edit().putString(KEY_DEFAULT_LAYOUT, layout.name).apply()
        canvasView.setPageLayout(layout)
        invalidateOptionsMenu()
    }

    override fun onLayoutChanged(layout: PageLayout) {
        invalidateOptionsMenu()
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
        val input = EditText(this).apply {
            setText(d.title)
            setSelection(text.length)
            hint = getString(R.string.untitled)
            isSingleLine = true
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rename)
            .setView(padded(input))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                d.title = input.text.toString().trim()
                updateTitle()
                onDocumentChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteNote() {
        val d = doc ?: return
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
        val canPaste = ObjectClip.current != null
        objectBar.isVisible = selected || (tool == Tool.SELECT && canPaste && !textController.isEditing)
        for (id in intArrayOf(R.id.object_copy, R.id.object_duplicate, R.id.object_front, R.id.object_back)) {
            findViewById<View>(id).isVisible = selected
        }
        findViewById<View>(R.id.object_paste).isVisible = canPaste
    }

    private fun copySelection() {
        val clip = canvasView.copySelection() ?: return
        val d = doc ?: return
        val img = clip.obj as? ImageItem
        if (img == null) {
            onCopied(clip)
            return
        }
        // Keep a private copy of the picture's file so it can be pasted anywhere, later.
        lifecycleScope.launch {
            val file = withContext(repo.dispatcher) { repo.stashClipImage(d.id, img.fileName) }
            if (file == null) {
                Snackbar.make(canvasView, R.string.paste_failed, Snackbar.LENGTH_SHORT).show()
            } else {
                onCopied(clip.withImageFile(file))
            }
        }
    }

    private fun onCopied(clip: ObjectClip) {
        ObjectClip.current = clip
        Snackbar.make(canvasView, R.string.copied, Snackbar.LENGTH_SHORT).show()
        refreshOptionsBar()
        invalidateOptionsMenu()
    }

    private fun paste() {
        val clip = ObjectClip.current ?: return
        val d = doc ?: return
        textController.finish()
        canvasView.cancelCrop()
        leaveMoveOnlyMode()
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
        lassoDuplicate = findViewById(R.id.lasso_duplicate)
        lassoDelete = findViewById(R.id.lasso_delete)
        lassoDuplicate.setOnClickListener { canvasView.duplicateLassoSelection() }
        lassoDelete.setOnClickListener { canvasView.deleteLassoSelection() }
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
        textController.finish()
        autosaveJob?.cancel()
        save()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            doc?.let { d ->
                val copy = d.snapshotCopy()
                repo.appScope.launch {
                    if (copy.isEmpty && copy.title.isBlank()) repo.delete(copy.id) // don't keep empty notes
                    else repo.deleteUnusedImages(copy)
                }
            }
        }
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
            NoteRenderer().renderThumbnail(copy, canvasView.bitmapProvider, THUMB_W, THUMB_H)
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
        private const val KEY_STYLUS_ONLY = "stylus_only"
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

        fun intent(context: Context, noteId: String?) =
            Intent(context, EditorActivity::class.java).putExtra(EXTRA_NOTE_ID, noteId)
    }
}
