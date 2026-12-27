package com.inknotes.app.canvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import com.inknotes.app.R
import com.inknotes.app.model.AudioMark
import com.inknotes.app.model.AudioSync
import com.inknotes.app.model.BoxObject
import com.inknotes.app.model.CropMask
import com.inknotes.app.model.CropMath
import com.inknotes.app.model.DarkInk
import com.inknotes.app.model.Geometry
import com.inknotes.app.model.ImageItem
import com.inknotes.app.model.InkLines
import com.inknotes.app.model.InkEdit
import com.inknotes.app.model.InkStyle
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.PageObject
import com.inknotes.app.model.ShapeItem
import com.inknotes.app.model.ShapeKind
import com.inknotes.app.model.ShapeStyle
import com.inknotes.app.model.SmartInk
import com.inknotes.app.model.Stroke
import com.inknotes.app.model.StrokeTool
import com.inknotes.app.model.TextAlign
import com.inknotes.app.model.TextAudioMark
import com.inknotes.app.model.TextItem
import com.inknotes.app.model.TextLists
import com.inknotes.app.model.TextRanges
import com.inknotes.app.model.TextSpan
import com.inknotes.app.model.newId
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** [PAN]: input is off; every touch only scrolls and zooms the page. */
enum class Tool { PAN, SELECT, PEN, HIGHLIGHTER, ERASER, LASSO, TEXT }

/**
 * Infinite (or paged), zoomable note page that accepts ink (stylus or finger), text boxes
 * and pictures.
 *
 * Pictures, shapes and text boxes are "page objects" and behave the same way:
 *  - Unpinned objects float above the page. Tap to select; drag to move; use the handles to
 *    resize (pictures: width, height or both freely; text: wrap width) and rotate (free
 *    handle above the box, or the 90° button); pinch with two fingers to rotate (and, for
 *    pictures, scale). Buttons on the selection delete it or pin it.
 *  - Pinned objects become part of the page: any tool works over them, so you can write and
 *    highlight on top. Ink that lies entirely on a pinned picture is attached to it and
 *    follows it later. Tap the small pin badge to unpin.
 *  - Pinned pictures also get a crop badge, which opens crop mode ([startCrop]): only the
 *    part inside the crop stays visible, while the picture keeps its full box for moving,
 *    resizing and rotating.
 *
 * Gestures: two fingers pan/zoom the page (or manipulate the object they started on).
 * With [stylusOnly] on, a single finger pans and only the stylus draws (palm rejection).
 */
class NoteCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    interface Listener {
        /** Edit [existing] text (cursor near pageX/pageY), or create a new box at (pageX, pageY). */
        fun onTextRequested(existing: TextItem?, pageX: Float, pageY: Float)
        fun onDocumentChanged()
        fun onHistoryChanged(canUndo: Boolean, canRedo: Boolean)
        fun onStylusDetected()
        fun onLayoutChanged(layout: PageLayout) {}
        /** The user tapped the canvas outside the text box being edited. */
        fun onTextTapOutside() {}
        /** Zoom or scroll position changed (the text editor follows it). */
        fun onViewportChanged() {}
        /** A different object (or none) is selected. */
        fun onSelectionChanged() {}
        /** Crop mode started or ended. */
        fun onCropModeChanged(active: Boolean) {}
        /** Ink was lassoed, or the lasso selection was cleared. */
        fun onLassoSelectionChanged(hasSelection: Boolean) {}
        /**
         * A tap in listening mode ([audioTapMode]) at a page point, with a touch radius; [text]
         * is the text box under it and the character tapped, [shape] the shape under it.
         */
        fun onAudioTap(pageX: Float, pageY: Float, radius: Float, text: Pair<TextItem, Int>?, shape: ShapeItem?) {}

        /** A link was tapped ([long]: pressed and held) at screen point ([hit].screenX, screenY). */
        fun onLinkTap(hit: LinkHit, long: Boolean) {}
    }

    /**
     * A link under the finger: words [start, end) of text box [textId], or the handwriting of
     * ink link [inkLinkId]. [uri] is the [com.inknotes.app.model.NoteLink] it opens.
     */
    data class LinkHit(
        val uri: String,
        val textId: String?,
        val start: Int,
        val end: Int,
        val inkLinkId: String?,
        val screenX: Float,
        val screenY: Float,
    )

    var listener: Listener? = null

    /** Asks before the × button deletes the selected object; calls the block on "Delete". */
    var confirmDelete: ((delete: () -> Unit) -> Unit)? = null
    var bitmapProvider: BitmapProvider = BitmapProvider { null }

    var document: NoteDocument? = null
        set(value) {
            if (crop != null) endCrop()
            clearLassoSelection()
            field = value
            selectedId = null
            undoStack.clear(); redoStack.clear()
            notifyHistory()
            updatePageCount()
            pendingFit = true
            if (width > 0) resetView() else invalidateBase()
        }

    /** Sheets shown in page mode: every sheet with content plus one blank one to continue on. */
    var pageCount = 1
        private set
    private var pendingFit = true

    var tool: Tool = Tool.PEN
        set(value) {
            if (value != field) clearLassoSelection()
            field = value
            // Nothing stays selected (or editable) while input is off.
            if (value == Tool.PAN && selectedId != null) selectedId = null
            invalidate()
        }

    /** Eraser rubs out only the ink under it (true) or whole strokes (false). */
    var partialEraser: Boolean = true

    /** While recording: the moment to stamp on each new stroke (null when not recording). */
    var audioClock: (() -> AudioMark?)? = null

    /**
     * Listening mode (a recording is open for playback): one finger scrolls, taps go to
     * [Listener.onAudioTap] instead of writing.
     */
    var audioTapMode: Boolean = false
        set(value) {
            if (value == field) return
            field = value
            if (value) {
                clearLassoSelection()
                if (selectedId != null) selectedId = null
            }
            invalidate()
        }

    /** Strokes drawn faded (written later in the recording being replayed). */
    fun setFadedStrokes(ids: Set<String>) {
        if (ids == renderer.fadedStrokeIds) return
        renderer.fadedStrokeIds = ids
        invalidateBase()
    }

    /** Pages of the note's imported PDF, drawn under the writing. */
    var pdfPages: PdfPages?
        get() = renderer.pdfPages
        set(value) {
            renderer.pdfPages = value
            invalidateBase()
        }

    /** Show pages dark (display only; see [NoteRenderer.darkPages]). */
    var darkPages: Boolean = false
        set(value) {
            if (value == field) return
            field = value
            renderer.darkPages = value
            invalidateBase()
        }

    /** Which pen the Pen tool writes with: ballpoint ([StrokeTool.PEN]), fountain or pencil. */
    var penType: StrokeTool = StrokeTool.PEN

    var penColor: Int = Color.BLACK
    var penWidth: Float = 3f
    var highlighterColor: Int = Color.argb(0x66, 0xFF, 0xEB, 0x3B)
    var highlighterWidth: Float = 22f
    var eraserRadius: Float = 12f
    var stylusOnly: Boolean = false

    // ------------------------------------------------------------------ transform

    private val density = resources.displayMetrics.density
    private var scale = density
    private var tx = 0f
    private var ty = 0f
    private val minScale get() = density * 0.25f
    private val maxScale get() = density * 8f

    /** The page point near the top middle of what is on screen (where a new text box goes). */
    fun visibleTextSpot(): android.graphics.PointF = android.graphics.PointF(toPageX(width * 0.15f), toPageY(height * 0.3f))

    private fun toPageX(sx: Float) = (sx - tx) / scale
    private fun toPageY(sy: Float) = (sy - ty) / scale
    private fun toScreenX(px: Float) = px * scale + tx
    private fun toScreenY(py: Float) = py * scale + ty

    /** Infinite canvas: 100% at the origin. Page mode: fit the sheet width to the screen. */
    fun resetView() {
        val layout = document?.layout
        if (layout != null && layout.isPaged && width > 0) {
            val margin = 16f * density
            scale = ((width - 2 * margin) / layout.width).coerceIn(minScale, maxScale)
            tx = (width - layout.width * scale) / 2f
            ty = margin
        } else {
            scale = density; tx = 0f; ty = 0f
        }
        pendingFit = false
        invalidateBase()
    }

    /** Page mode: keep the sheets on screen (centred horizontally when narrower than the view). */
    private fun clampTransform() {
        val layout = document?.layout ?: return
        if (!layout.isPaged || width == 0) return
        val margin = 16f * density
        val contentW = layout.width * scale
        val contentH = (layout.pageTop(pageCount - 1) + layout.height + LABEL_ROOM) * scale
        tx = if (contentW + 2 * margin <= width) (width - contentW) / 2f
        else tx.coerceIn(width - contentW - margin, margin)
        ty = if (contentH + 2 * margin <= height) margin
        else ty.coerceIn(height - contentH - margin, margin)
    }

    private fun updatePageCount() {
        val d = document ?: return
        pageCount = if (d.layout.isPaged) {
            if (d.isEmpty) 1 else renderer.contentPageCount(d) + 1
        } else 1
    }

    /** Page-space centre of what is currently on screen. */
    fun viewportCenter(): Pair<Float, Float> = toPageX(width / 2f) to toPageY(height / 2f)
    fun viewportPageWidth(): Float = width / scale

    /** Current zoom: screen pixels per page unit. */
    val zoom: Float get() = scale
    fun pageToScreenX(px: Float) = toScreenX(px)
    fun pageToScreenY(py: Float) = toScreenY(py)

    /** Scroll just enough to bring the page rectangle on screen (e.g. the text cursor). */
    fun ensureVisible(left: Float, top: Float, right: Float, bottom: Float) {
        if (width == 0 || height == 0) return
        val m = 24f * density
        var dx = 0f
        var dy = 0f
        val sl = toScreenX(left); val sr = toScreenX(right)
        val st = toScreenY(top); val sb = toScreenY(bottom)
        if (sb > height - m) dy = height - m - sb
        if (st + dy < m) dy = m - st
        if (sr > width - m) dx = width - m - sr
        if (sl + dx < m) dx = m - sl
        if (dx == 0f && dy == 0f) return
        tx += dx; ty += dy
        clampTransform()
        invalidateBase()
    }

    // ------------------------------------------------------------------ text editing state

    /** True while the on-canvas text editor is open; taps then close it instead of drawing. */
    var textEditing = false
        set(value) {
            field = value
            if (!value) {
                editBox = null
                if (renderer.hiddenTextId != null) {
                    renderer.hiddenTextId = null
                    invalidateBase()
                }
            }
            invalidate()
        }

    /** Page-space box of the open text editor (before rotation), outlined on screen. */
    var editBox: RectF? = null
        set(value) { field = value; invalidate() }
    var editBoxRotation = 0f

    /** Hide this text box from the canvas while the editor shows it. */
    fun hideTextWhileEditing(id: String?) {
        renderer.hiddenTextId = id
        if (id != null && selectedId == id) selectedId = null
        invalidateBase()
    }

    private var notifiedScale = 0f
    private var notifiedTx = Float.NaN
    private var notifiedTy = Float.NaN
    private var notifiedW = 0
    private var notifiedH = 0

    // ------------------------------------------------------------------ rendering state

    private val renderer = NoteRenderer()
    private var baseBitmap: Bitmap? = null
    private var baseCanvas: Canvas? = null
    private var baseValid = false
    private var liveTransform = false // pan/zoom in progress: draw directly, skip the cache
    private val visibleRect = RectF()
    private val pt = FloatArray(2)
    private val pt2 = FloatArray(2)
    private val outlinePath = Path()

    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = ACCENT
        strokeWidth = 2f * density
        pathEffect = DashPathEffect(floatArrayOf(8f * density, 5f * density), 0f)
    }
    private val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = ACCENT; strokeWidth = 2f * density
    }
    private val buttonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
    private val dangerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xE5, 0x39, 0x35) }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(0xCC, 0x37, 0x47, 0x4F) }
    private val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 2f * density
    }
    private val accentRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = ACCENT; strokeWidth = 2.5f * density
    }
    private val eraserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.GRAY; strokeWidth = 1.5f * density
    }

    private val iconPin = icon(R.drawable.ic_pin)
    private val iconDelete = icon(R.drawable.ic_close)
    private val iconEdit = icon(R.drawable.ic_edit)
    private val iconResize = icon(R.drawable.ic_resize)
    private val iconRotate90 = icon(R.drawable.ic_rotate_90)
    private val iconRotateFree = icon(R.drawable.ic_rotate_free)
    private val iconCrop = icon(R.drawable.ic_crop)

    private fun icon(res: Int): Drawable = ContextCompat.getDrawable(context, res)!!.mutate().apply { setTint(Color.WHITE) }

    private val buttonRadius = 16f * density
    private val edgeHandleRadius = 9f * density
    private val handleTouchRadius = 24f * density
    private val badgeRadius = 13f * density
    private val rotateHandleOffset = 40f * density
    private val textPadPx = 6f * density

    // ------------------------------------------------------------------ page objects

    private fun objW(o: PageObject): Float = when (o) {
        is BoxObject -> o.width
        is TextItem -> o.width
        else -> 0f
    }

    private fun objH(o: PageObject): Float = when (o) {
        is BoxObject -> o.height
        is TextItem -> renderer.textHeight(o)
        else -> 0f
    }

    private fun findObject(d: NoteDocument, id: String?): PageObject? = d.image(id) ?: d.shape(id) ?: d.text(id)

    /** The selected (always unpinned) object, if any. */
    private fun selectedObject(): PageObject? {
        val d = document ?: return null
        return findObject(d, selectedId)?.takeIf { !it.pinned }
    }

    /** Page point -> object-local point (into [pt]). */
    private fun local(o: PageObject, px: Float, py: Float): FloatArray =
        Geometry.toLocal(px, py, o.x, o.y, objW(o), objH(o), o.rotation, pt)

    /** Object-local point -> screen point (into [out]). */
    private fun localToScreen(o: PageObject, lx: Float, ly: Float, out: FloatArray): FloatArray {
        Geometry.localToPage(lx, ly, o.x, o.y, objW(o), objH(o), o.rotation, out)
        out[0] = toScreenX(out[0]); out[1] = toScreenY(out[1])
        return out
    }

    private fun hitObject(o: PageObject, px: Float, py: Float, slop: Float = 0f): Boolean {
        val w = objW(o)
        val h = objH(o)
        val p = local(o, px, py)
        return p[0] >= -slop && p[1] >= -slop && p[0] <= w + slop && p[1] <= h + slop
    }

    /** Floating objects from bottom to top (pictures, then shapes, then text). */
    /** Floating objects, bottom to top (hit-tests walk it backwards: topmost first). */
    private fun floatingObjects(d: NoteDocument): List<PageObject> =
        d.stack(pinned = false).filter { it.id != renderer.hiddenTextId }

    // ------------------------------------------------------------------ selection & history

    /** Id of the selected unpinned picture or text box. */
    private var selectedId: String? = null
        set(value) {
            if (field == value) return
            field = value
            listener?.onSelectionChanged()
        }

    /** Deselect the selected object (Esc). False when nothing was selected. */
    fun clearObjectSelection(): Boolean {
        if (selectedId == null) return false
        selectedId = null
        invalidate()
        return true
    }

    /** The selected text box while the editor is closed (the format bar then styles all of it). */
    fun selectedTextBox(): TextItem? = if (textEditing) null else selectedObject() as? TextItem

    fun naturalTextWidth(t: TextItem): Float = renderer.naturalTextWidth(t)

    /** Height of a text box as it would be drawn. */
    fun textHeight(t: TextItem): Float = renderer.textHeight(t)

    /** Where the note's content ends (page units), or null when it is empty. */
    fun contentBounds(): RectF? = document?.let { renderer.contentBounds(it) }

    /** Add several text boxes at once (one undo step), e.g. cues and a summary filled in for the student. */
    fun addTexts(items: List<TextItem>) {
        val d = document ?: return
        if (items.isEmpty()) return
        cancelGesture()
        pushUndo()
        d.texts += items
        changed()
    }

    /**
     * Replace the formatting of a whole text box (undoable). A box that fitted its text
     * exactly is refitted, so bigger or bolder text doesn't wrap onto a second line.
     */
    fun restyleText(t: TextItem, spans: List<TextSpan>) {
        var width = t.width
        if (TextRanges.fitsContent(t.width, renderer.naturalTextWidth(t))) {
            val natural = renderer.naturalTextWidth(t.copy(spans = spans))
            width = min(natural + 1f, max(NoteRenderer.MAX_TEXT_WIDTH, t.width)).coerceAtLeast(1f)
        }
        commitTextBox(t.id, t.x, t.y, width, t.text, spans, t.size, t.color, t.align, t.audio)
    }

    /** Change how a (selected, not edited) text box's lines are aligned. */
    fun realignText(t: TextItem, align: TextAlign) {
        commitTextBox(t.id, t.x, t.y, t.width, t.text, t.spans, t.size, t.color, align, t.audio)
    }

    private class Snapshot(
        val strokes: List<Stroke>,
        val images: List<ImageItem>,
        val texts: List<TextItem>,
        val shapes: List<ShapeItem>,
        val layout: PageLayout,
        val inkLinks: List<com.inknotes.app.model.InkLink> = emptyList(),
    )

    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()

    private fun snapshot(): Snapshot {
        val d = document!!
        return Snapshot(
            d.strokes.toList(), d.images.map { it.copy() }, d.texts.map { it.copy() },
            d.shapes.map { it.copy() }, d.layout, d.inkLinks.toList(),
        )
    }

    /** Bumped on every history change (used to merge a run of style edits into one undo). */
    private var historyVersion = 0

    private fun pushUndo(s: Snapshot = snapshot()) {
        historyVersion++
        undoStack.addLast(s)
        while (undoStack.size > MAX_UNDO) undoStack.removeFirst()
        redoStack.clear()
        notifyHistory()
    }

    private fun restore(s: Snapshot) {
        val d = document ?: return
        d.strokes.clear(); d.strokes.addAll(s.strokes)
        d.images.clear(); s.images.mapTo(d.images) { it.copy() }
        d.texts.clear(); s.texts.mapTo(d.texts) { it.copy() }
        d.shapes.clear(); s.shapes.mapTo(d.shapes) { it.copy() }
        d.inkLinks.clear(); d.inkLinks.addAll(s.inkLinks)
        historyVersion++
        val layoutChanged = d.layout != s.layout
        d.layout = s.layout
        if (selectedObject() == null) selectedId = null
        updatePageCount()
        if (layoutChanged) {
            resetView()
            listener?.onLayoutChanged(d.layout)
        } else {
            clampTransform()
        }
        invalidateBase()
        notifyHistory()
        listener?.onDocumentChanged()
    }

    fun canUndo() = undoStack.isNotEmpty()
    fun canRedo() = redoStack.isNotEmpty()

    fun undo() {
        if (undoStack.isEmpty() || document == null) return
        cancelGesture()
        if (crop != null) endCrop()
        clearLassoSelection()
        redoStack.addLast(snapshot())
        restore(undoStack.removeLast())
    }

    fun redo() {
        if (redoStack.isEmpty() || document == null) return
        cancelGesture()
        if (crop != null) endCrop()
        clearLassoSelection()
        undoStack.addLast(snapshot())
        restore(redoStack.removeLast())
    }

    private fun notifyHistory() = listener?.onHistoryChanged(canUndo(), canRedo())

    private fun changed(rebuildBase: Boolean = true) {
        val before = pageCount
        updatePageCount()
        if (pageCount != before) {
            clampTransform()
            invalidateBase()
        } else if (rebuildBase) invalidateBase() else invalidate()
        listener?.onDocumentChanged()
    }

    fun invalidateBase() {
        baseValid = false
        invalidate()
    }

    // ------------------------------------------------------------------ public editing API

    // ------------------------------------------------------------------ cropping

    private var crop: CropEditor? = null

    /** True while a picture's crop is being chosen (touches then go to the crop). */
    val isCropping: Boolean get() = crop != null

    /** Shape of the crop being chosen. */
    var cropMode: CropMode
        get() = crop?.mode ?: CropMode.RECT
        set(value) {
            crop?.setMode(value)
            invalidate()
        }

    /** Start choosing the crop of a picture. */
    fun startCrop(img: ImageItem) {
        cancelGesture()
        selectedId = null
        crop = CropEditor(img, density, img.crop)
        renderer.croppingImageId = img.id
        invalidateBase()
        listener?.onCropModeChanged(true)
    }

    /** Show the whole picture again (until applied). */
    fun resetCrop() {
        crop?.reset()
        invalidate()
    }

    /** Keep only what is inside the chosen crop (undoable). */
    fun applyCrop() {
        val c = crop ?: return
        val img = c.image
        val mask: CropMask? = c.region?.takeUnless { it.coversWholePicture }
        endCrop()
        if (document?.image(img.id) !== img || mask == img.crop) return
        pushUndo()
        img.crop = mask
        changed()
    }

    fun cancelCrop() {
        if (crop != null) endCrop()
    }

    private fun endCrop() {
        if (gesture == Gesture.CROP) endGesture()
        crop = null
        renderer.croppingImageId = null
        invalidateBase()
        listener?.onCropModeChanged(false)
    }

    private val cropMatrix = Matrix()

    /** Screen <-> unit square of the picture being cropped. */
    private val cropMapper = object : CropEditor.Mapper {
        private val img get() = crop!!.image

        override fun toUnit(sx: Float, sy: Float, out: FloatArray) {
            val i = img
            Geometry.toLocal(toPageX(sx), toPageY(sy), i.x, i.y, i.width, i.height, i.rotation, out)
            out[0] /= i.width
            out[1] /= i.height
        }

        override val unitToScreen: Matrix
            get() {
                val i = img
                cropMatrix.setScale(i.width, i.height)
                cropMatrix.postTranslate(i.x, i.y)
                cropMatrix.postRotate(i.rotation, i.x + i.width / 2f, i.y + i.height / 2f)
                cropMatrix.postScale(scale, scale)
                cropMatrix.postTranslate(tx, ty)
                return cropMatrix
            }

        override val pxPerU: Float get() = img.width * scale
        override val pxPerV: Float get() = img.height * scale
    }

    /**
     * Centre a w×h box in the viewport. In page mode it is shrunk to fit inside the margins
     * and kept on the sheet. Returns (x, y, w, h).
     */
    private fun placeBox(d: NoteDocument, w0: Float, h0: Float): FloatArray {
        var (cx, cy) = viewportCenter()
        var w = w0
        var h = h0
        val layout = d.layout
        if (layout.isPaged) {
            val f = min(
                1f,
                min((layout.width - 2 * PageLayout.PAGE_MARGIN) / w, (layout.height - 2 * PageLayout.PAGE_MARGIN) / h),
            )
            w *= f; h *= f
            val page = layout.pageIndexAt(cy).coerceIn(0, pageCount - 1)
            cx = cx.coerceIn(w / 2f, layout.width - w / 2f)
            cy = cy.coerceIn(layout.pageTop(page) + h / 2f, layout.pageTop(page) + layout.height - h / 2f)
        }
        return floatArrayOf(cx - w / 2f, cy - h / 2f, w, h)
    }

    /** Insert a picture centred in the current viewport, unpinned and selected. */
    fun addImage(fileName: String, pixelWidth: Int, pixelHeight: Int) {
        val d = document ?: return
        pushUndo()
        val w = min(viewportPageWidth() * 0.6f, max(pixelWidth / density, 120f))
        val h = w * pixelHeight / max(1, pixelWidth)
        val b = placeBox(d, w, h)
        val img = ImageItem(newId(), fileName, b[0], b[1], b[2], b[3], pinned = false, z = d.topZ())
        d.images += img
        selectedId = img.id
        changed(rebuildBase = false)
    }

    /** Insert a shape centred in the current viewport, unpinned and selected. */
    fun addShape(kind: ShapeKind, style: ShapeStyle) {
        val d = document ?: return
        cancelGesture()
        pushUndo()
        val b = if (kind.isLine) {
            placeBox(d, min(viewportPageWidth() * 0.5f, 260f), MIN_OBJECT_SIZE)
        } else {
            val size = min(viewportPageWidth() * 0.35f, 180f)
            placeBox(d, size, size)
        }
        val shape = ShapeItem(newId(), kind, b[0], b[1], b[2], b[3], style, pinned = false, z = d.topZ())
        d.shapes += shape
        selectedId = shape.id
        changed(rebuildBase = false)
    }

    /** The selected shape, if any. */
    fun selectedShape(): ShapeItem? = selectedObject() as? ShapeItem

    // ------------------------------------------------------------------ copy, paste, order

    /** Is a picture, shape or text box selected (and the text editor closed)? */
    val hasObjectSelection: Boolean get() = !textEditing && selectedObject() != null

    /** A copy of the selected object (with the ink written on a picture), for the clipboard. */
    fun copySelection(): ObjectClip? {
        val d = document ?: return null
        val o = selectedObject() ?: return null
        if (textEditing) return null
        return ObjectClip(d.id, copyOf(o, o.id), d.strokes.filter { it.anchorId == o.id })
    }

    /**
     * Paste [clip] into this note, centred on the screen, on top and selected. [fileName]
     * is the picture's file in this note (it may have been copied over from another note).
     */
    fun paste(clip: ObjectClip, fileName: String? = null) {
        val d = document ?: return
        val obj = clip.obj
        if (obj == null) {
            pasteInk(d, clip.ink)
            return
        }
        cancelGesture()
        pushUndo()
        val o = copyOf(obj, newId(), fileName)
        val (cx, cy) = viewportCenter()
        o.x = cx - objW(o) / 2f
        o.y = cy - objH(o) / 2f
        val layout = d.layout
        if (layout.isPaged) o.x = o.x.coerceIn(0f, max(0f, layout.width - objW(o)))
        insertCopy(d, o, clip.ink)
    }

    /** Handwriting copied with the lasso, centred on the screen; it becomes the lasso selection. */
    private fun pasteInk(d: NoteDocument, ink: List<Stroke>) {
        if (ink.isEmpty()) return
        cancelGesture()
        pushUndo()
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (st in ink) {
            val sb = st.bounds
            l = min(l, sb[0]); t = min(t, sb[1]); r = max(r, sb[2]); b = max(b, sb[3])
        }
        val (cx, cy) = viewportCenter()
        val dx = cx - (l + r) / 2f
        val dy = cy - (t + b) / 2f
        val copies = ink.map { st ->
            Geometry.anchorIfOnPinnedImage(InkEdit.transform(st, 1f, 0f, 0f, 1f, dx, dy, newId()), d.images)
        }
        d.strokes += copies
        selectedId = null
        selectLasso(d, copies.mapTo(LinkedHashSet()) { it.id })
        changed()
    }

    /** The lassoed ink, in page coordinates, for the clipboard. */
    fun copyLassoSelection(): ObjectClip? {
        val d = document ?: return null
        if (lassoStrokes.isEmpty()) return null
        return ObjectClip(d.id, null, lassoStrokes.map { it.page })
    }

    /**
     * A new text box holding plain [text] (pasted from another app), centred on the screen and
     * selected.
     */
    fun addTextBox(text: String, size: Float, color: Int, align: TextAlign = TextAlign.LEFT) {
        val d = document ?: return
        if (text.isBlank()) return
        cancelGesture()
        val probe = TextItem(newId(), 0f, 0f, NoteRenderer.MAX_TEXT_WIDTH, text, color, size, emptyList(), align = align)
        val maxW = if (d.layout.isPaged) max(160f, d.layout.width - 2 * PageLayout.PAGE_MARGIN) else NoteRenderer.MAX_TEXT_WIDTH
        val w = min(renderer.naturalTextWidth(probe) + 1f, maxW).coerceAtLeast(size)
        probe.width = w
        val h = renderer.textHeight(probe)
        val (cx, cy) = viewportCenter()
        var x = cx - w / 2f
        if (d.layout.isPaged) x = x.coerceIn(0f, max(0f, d.layout.width - w))
        commitTextBox(null, x, cy - h / 2f, w, text, emptyList(), size, color, align)
    }

    /** Zoom in or out about the centre of the screen (keyboard shortcuts). */
    fun zoomBy(factor: Float) {
        if (width == 0) return
        zoomAround(width / 2f, height / 2f, factor)
        clampTransform()
        invalidateBase()
    }

    /** Scroll the page by a fraction of the screen (keyboard shortcuts). */
    fun scrollByScreens(fx: Float, fy: Float) {
        tx -= fx * width
        ty -= fy * height
        clampTransform()
        invalidateBase()
    }

    private var nudgeVersion = -1

    /**
     * Move the selected object, or the lassoed ink, by (dx, dy) page units. A run of nudges is
     * one undo step. False when nothing is selected.
     */
    fun nudgeSelection(dx: Float, dy: Float): Boolean {
        val d = document ?: return false
        if (textEditing) return false
        val o = selectedObject()
        if (o == null && lassoStrokes.isEmpty()) return false
        if (nudgeVersion != historyVersion) pushUndo()
        nudgeVersion = historyVersion
        if (o != null) {
            o.x += dx
            o.y += dy
            changed(rebuildBase = false)
        } else {
            lassoMatrix.setTranslate(dx, dy)
            endLassoTransform(true)
        }
        return true
    }

    /** Copy the selected object next to itself; the copy is selected. */
    fun duplicateSelection() {
        val d = document ?: return
        val src = selectedObject() ?: return
        cancelGesture()
        pushUndo()
        val o = copyOf(src, newId())
        o.x += DUPLICATE_OFFSET
        o.y += DUPLICATE_OFFSET
        insertCopy(d, o, d.strokes.filter { it.anchorId == src.id })
    }

    private fun insertCopy(d: NoteDocument, o: PageObject, ink: List<Stroke>) {
        o.pinned = false
        o.z = d.topZ()
        when (o) {
            is ImageItem -> d.images += o
            is ShapeItem -> d.shapes += o
            is TextItem -> d.texts += o
        }
        // Ink on a picture is stored relative to the picture, so it just needs the new owner.
        for (s in ink) d.strokes += Stroke(newId(), s.tool, s.color, s.width, s.points, o.id, s.audio)
        selectedId = o.id
        changed()
    }

    private fun copyOf(o: PageObject, id: String, fileName: String? = null): PageObject = when (o) {
        is ImageItem -> o.copy(id = id, fileName = fileName ?: o.fileName)
        is ShapeItem -> o.copy(id = id)
        is TextItem -> o.copy(id = id)
        else -> error("unknown object")
    }

    /** Raise the selected object above everything else on its layer. */
    fun bringSelectionToFront() = reorderSelection { d, o -> d.bringToFront(o) }

    /** Lower the selected object below everything else on its layer. */
    fun sendSelectionToBack() = reorderSelection { d, o -> d.sendToBack(o) }

    private fun reorderSelection(op: (NoteDocument, PageObject) -> Boolean) {
        val d = document ?: return
        val o = selectedObject() ?: return
        val before = snapshot()
        if (op(d, o)) {
            pushUndo(before)
            changed()
        }
    }

    private var styleMergeKey: String? = null
    private var styleMergeVersion = -1

    /**
     * Change the selected shape's style (undoable). With [merge], a run of such changes (e.g.
     * dragging the thickness slider) becomes a single undo step.
     */
    fun restyleSelectedShape(merge: Boolean = false, change: (ShapeStyle) -> ShapeStyle) {
        val sh = selectedShape() ?: return
        val newStyle = change(sh.style)
        if (newStyle == sh.style) return
        val key = if (merge) sh.id else null
        if (key == null || key != styleMergeKey || styleMergeVersion != historyVersion) pushUndo()
        styleMergeKey = key
        styleMergeVersion = historyVersion
        sh.style = newStyle
        changed(rebuildBase = false)
    }

    /**
     * Save the result of on-canvas editing: creates a new (unpinned, selected) box when
     * [existingId] is null, updates an existing one, or deletes it when [text] is blank.
     * Undoable; no-op when nothing changed.
     */
    fun commitTextBox(
        existingId: String?, x: Float, y: Float, width: Float,
        text: String, spans: List<TextSpan>, baseSize: Float, baseColor: Int,
        align: TextAlign = TextAlign.LEFT,
        audio: List<TextAudioMark> = emptyList(),
    ) {
        val d = document ?: return
        val existing = d.text(existingId)
        if (existing == null && text.isBlank()) return
        if (existing != null && existing.text == text && existing.spans == spans && existing.width == width &&
            existing.align == align && existing.audio == audio
        ) {
            if (!existing.pinned) { selectedId = existing.id; invalidate() }
            return
        }
        pushUndo()
        if (existing != null) {
            if (text.isBlank()) {
                d.texts.remove(existing)
                if (selectedId == existing.id) selectedId = null
            } else {
                // Keep the box centred where it was if its height changed while rotated.
                val oldH = renderer.textHeight(existing)
                val oldW = existing.width
                existing.text = text
                existing.spans = spans
                existing.width = width
                existing.align = align
                existing.audio = audio
                if (existing.rotation != 0f) {
                    val tl = Geometry.resizeKeepingAnchor(
                        existing.x, existing.y, oldW, oldH, existing.rotation,
                        width, renderer.textHeight(existing), 0f, 0f,
                    )
                    existing.x = tl[0]; existing.y = tl[1]
                }
                if (!existing.pinned) selectedId = existing.id
            }
        } else {
            val item = TextItem(
                newId(), x, y, width, text, baseColor, baseSize, spans, pinned = false, align = align, z = d.topZ(),
                audio = audio,
            )
            d.texts += item
            selectedId = item.id
        }
        changed()
    }

    fun deleteSelection() {
        val d = document ?: return
        val id = selectedId ?: return
        pushUndo()
        d.images.removeAll { it.id == id }
        d.strokes.removeAll { it.anchorId == id }
        d.texts.removeAll { it.id == id }
        d.shapes.removeAll { it.id == id }
        selectedId = null
        changed()
    }

    /**
     * Switch between the infinite canvas and fixed-size sheets. When moving into page mode,
     * content that sits outside the sheet column is shifted so it starts on the first sheet.
     * Undoable.
     */
    fun setPageLayout(layout: PageLayout) {
        val d = document ?: return
        if (d.layout == layout) return
        cancelGesture()
        pushUndo()
        if (layout.isPaged) {
            renderer.contentBounds(d)?.let { b ->
                val fits = b.left >= 0f && b.top >= 0f && b.right <= layout.width
                if (!fits) {
                    Geometry.translateContent(d, PageLayout.PAGE_MARGIN - b.left, PageLayout.PAGE_MARGIN - b.top)
                }
            }
        }
        d.layout = layout
        updatePageCount()
        resetView()
        listener?.onDocumentChanged()
    }

    private fun setPinned(o: PageObject, pinned: Boolean) {
        val d = document ?: return
        pushUndo()
        o.pinned = pinned
        // Keep z-order intuitive: the object just (un)pinned goes on top of its layer.
        when (o) {
            is ImageItem -> { d.images.remove(o); d.images.add(o) }
            is TextItem -> { d.texts.remove(o); d.texts.add(o) }
            is ShapeItem -> { d.shapes.remove(o); d.shapes.add(o) }
        }
        selectedId = if (pinned) null else o.id
        changed()
    }

    private fun rotateBy90(o: PageObject) {
        pushUndo()
        o.rotation = Geometry.normalizeDegrees(o.rotation + 90f)
        changed(rebuildBase = false)
    }

    // ------------------------------------------------------------------ drawing

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        baseBitmap?.recycle()
        baseBitmap = if (w > 0 && h > 0) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) else null
        baseCanvas = baseBitmap?.let { Canvas(it) }
        baseValid = false
        if (pendingFit && document != null) resetView() else clampTransform()
    }

    override fun onDraw(canvas: Canvas) {
        val d = document
        if (d == null) {
            canvas.drawColor(if (darkPages) DarkInk.paper(renderer.paperColor) else renderer.paperColor); return
        }
        visibleRect.set(toPageX(0f), toPageY(0f), toPageX(width.toFloat()), toPageY(height.toFloat()))
        if (scale != notifiedScale || tx != notifiedTx || ty != notifiedTy || width != notifiedW || height != notifiedH) {
            notifiedScale = scale; notifiedTx = tx; notifiedTy = ty; notifiedW = width; notifiedH = height
            listener?.onViewportChanged()
        }

        val base = baseBitmap
        if (liveTransform || base == null) {
            drawPageLayerTo(canvas, d)
            baseValid = false
        } else {
            if (!baseValid) {
                drawPageLayerTo(baseCanvas!!, d)
                baseValid = true
            }
            canvas.drawBitmap(base, 0f, 0f, null)
        }

        canvas.save()
        canvas.translate(tx, ty)
        canvas.scale(scale, scale)
        renderer.drawFloatingLayer(canvas, d, bitmapProvider)
        val snapped = snapFit
        if (gesture == Gesture.DRAW && snapped != null) {
            drawSnapPreview(canvas, snapped)
        } else if (gesture == Gesture.DRAW && liveCount > 0 && !frontActive) {
            // Shown smoothed exactly as it will be kept, so nothing jumps on lift.
            val t = liveTool()
            val pts = displayPoints()
            renderer.drawInk(canvas, t, renderer.inkColor(t, liveColor), liveWidth, pts, pts.size / 3)
        }
        if (renderer.hiddenStrokeIds.isNotEmpty()) {
            // Lassoed ink being moved: drawn here, transformed, instead of in the page layer.
            canvas.save()
            canvas.concat(lassoMatrix)
            for (ls in lassoStrokes) {
                val s = ls.page
                if (ls.anchored) renderer.drawInk(canvas, s.tool, s.color, s.width, s.points, s.pointCount)
                else renderer.drawStroke(canvas, s)
            }
            canvas.restore()
        }
        val c = crop
        if (c != null) {
            // The parts being cut away are dimmed; what stays is shown at full strength.
            renderer.drawImageWithInk(canvas, d, c.image, bitmapProvider, null, CROP_DIM_ALPHA)
            renderer.drawImageWithInk(canvas, d, c.image, bitmapProvider, c.previewMask())
        }
        canvas.restore()

        if (c != null) c.drawOverlay(canvas, cropMapper) else drawOverlay(canvas, d)
    }

    private fun drawPageLayerTo(canvas: Canvas, d: NoteDocument) {
        canvas.save()
        canvas.translate(tx, ty)
        canvas.scale(scale, scale)
        renderer.pdfScale = scale
        renderer.drawPageLayer(canvas, d, bitmapProvider, visibleRect, pageCount)
        canvas.restore()
    }

    /** Append a just-committed free stroke to the cached page layer without a full redraw. */
    private fun appendToBase(s: Stroke) {
        val c = baseCanvas
        if (!baseValid || c == null || s.anchorId != null) {
            baseValid = false; return
        }
        c.save()
        c.translate(tx, ty)
        c.scale(scale, scale)
        val layout = document?.layout
        if (layout != null && layout.isPaged) {
            renderer.forEachVisiblePage(layout, pageCount, visibleRect) { _, page ->
                c.save()
                c.clipRect(page)
                renderer.drawStroke(c, s)
                c.restore()
            }
        } else {
            renderer.drawStroke(c, s)
        }
        c.restore()
    }

    /** Outline a (rotated) page-space box, padded by [padPx] screen pixels. */
    private fun drawBoxOutline(
        canvas: Canvas, x: Float, y: Float, w: Float, h: Float, rotation: Float, padPx: Float, paint: Paint,
    ) {
        val pad = padPx / scale
        outlinePath.reset()
        val corners = arrayOf(-pad to -pad, w + pad to -pad, w + pad to h + pad, -pad to h + pad)
        corners.forEachIndexed { i, (lx, ly) ->
            Geometry.localToPage(lx, ly, x, y, w, h, rotation, pt2)
            val sx = toScreenX(pt2[0]); val sy = toScreenY(pt2[1])
            if (i == 0) outlinePath.moveTo(sx, sy) else outlinePath.lineTo(sx, sy)
        }
        outlinePath.close()
        canvas.drawPath(outlinePath, paint)
    }

    private fun drawOverlay(canvas: Canvas, d: NoteDocument) {
        // Pin badges on pinned objects (tap to unpin).
        for (o in pinnedObjects(d)) {
            val b = badgeScreen(o) ?: continue
            canvas.drawCircle(b[0], b[1], badgeRadius, badgePaint)
            drawIcon(canvas, iconPin, b[0], b[1], badgeRadius * 0.62f)
            val c = cropBadgeScreen(o) ?: continue
            canvas.drawCircle(c[0], c[1], badgeRadius, badgePaint)
            drawIcon(canvas, iconCrop, c[0], c[1], badgeRadius * 0.62f)
        }

        selectedObject()?.let { o ->
            val w = objW(o)
            val h = objH(o)
            drawBoxOutline(canvas, o.x, o.y, w, h, o.rotation, padPx(o), selectionPaint)
            // Stem to the rotation handle.
            val top = localToScreen(o, w / 2f, -padPx(o) / scale, FloatArray(2))
            val rot = handleScreen(o, Handle.ROTATE, FloatArray(2))
            canvas.drawLine(top[0], top[1], rot[0], rot[1], linkPaint)
            for (hd in handlesFor(o)) {
                val p = handleScreen(o, hd, pt2)
                when (hd) {
                    Handle.DELETE -> drawButton(canvas, p[0], p[1], dangerPaint, iconDelete)
                    Handle.PIN -> drawButton(canvas, p[0], p[1], buttonPaint, iconPin)
                    Handle.ROTATE_90 -> drawButton(canvas, p[0], p[1], buttonPaint, iconRotate90)
                    Handle.ROTATE -> drawButton(canvas, p[0], p[1], buttonPaint, iconRotateFree)
                    Handle.EDIT -> drawButton(canvas, p[0], p[1], buttonPaint, iconEdit)
                    Handle.RESIZE_BOTH -> drawButton(canvas, p[0], p[1], buttonPaint, iconResize)
                    Handle.RESIZE_W, Handle.RESIZE_H -> {
                        canvas.drawCircle(p[0], p[1], edgeHandleRadius, whitePaint)
                        canvas.drawCircle(p[0], p[1], edgeHandleRadius, accentRingPaint)
                    }
                }
            }
        }

        editBox?.let { b ->
            drawBoxOutline(canvas, b.left, b.top, b.width(), b.height(), editBoxRotation, textPadPx, selectionPaint)
        }
        drawLinkOverlay(canvas, d)

        if (gesture == Gesture.ERASE && eraserVisible) {
            canvas.drawCircle(lastX, lastY, eraserRadius * scale, eraserPaint)
        }
        drawLassoOverlay(canvas)
    }

    private fun pinnedObjects(d: NoteDocument): List<PageObject> =
        d.stack(pinned = true).filter { it.id != renderer.hiddenTextId }

    /**
     * Screen centre of an object's pin badge. Every pinned object gets one, since the badge is
     * the only way back to editing it: a line or arrow (whose box is just a thin strip) or a
     * small shape gets it just outside, so it never goes missing.
     */
    private fun badgeScreen(o: PageObject): FloatArray? {
        val w = objW(o)
        val h = objH(o)
        val off = (badgeRadius + 4f * density) / scale
        return when {
            // Just past the line's end, on the line.
            o is ShapeItem && o.kind.isLine -> localToScreen(o, w + off, h / 2f, FloatArray(2))
            o is BoxObject -> {
                // Inside the top-right of the visible part (a cropped picture's crop).
                val cb = visibleBounds(o)
                if ((cb[2] - cb[0]) * w * scale < badgeRadius * 4 || (cb[3] - cb[1]) * h * scale < badgeRadius * 4) {
                    // Too small to hold it: just outside the top-right corner.
                    return localToScreen(o, cb[2] * w + off, cb[1] * h, FloatArray(2))
                }
                val inset = (badgeRadius + 6f * density) / scale
                localToScreen(o, cb[2] * w - inset, cb[1] * h + inset, FloatArray(2))
            }
            else -> {
                // Just outside the top-right corner, so it doesn't cover the text.
                localToScreen(o, w + off, min(h / 2f, off), FloatArray(2))
            }
        }
    }

    /** Visible part of a picture (its crop bounds) in its unit square; the whole box otherwise. */
    private fun visibleBounds(o: BoxObject): FloatArray = (o as? ImageItem)?.crop?.bounds ?: FULL_UNIT

    /** Screen centre of a pinned picture's crop badge (left of its pin badge), if there is room. */
    private fun cropBadgeScreen(o: PageObject): FloatArray? {
        if (o !is ImageItem || !o.pinned) return null
        val cb = visibleBounds(o)
        if ((cb[2] - cb[0]) * o.width * scale < badgeRadius * 8) return null
        if ((cb[3] - cb[1]) * o.height * scale < badgeRadius * 4) return null
        val inset = (badgeRadius + 6f * density) / scale
        val step = (badgeRadius * 2f + 8f * density) / scale
        return localToScreen(o, cb[2] * o.width - inset - step, cb[1] * o.height + inset, FloatArray(2))
    }

    private fun drawButton(canvas: Canvas, cx: Float, cy: Float, fill: Paint, icon: Drawable) {
        canvas.drawCircle(cx, cy, buttonRadius, fill)
        canvas.drawCircle(cx, cy, buttonRadius, ringPaint)
        drawIcon(canvas, icon, cx, cy, buttonRadius * 0.6f)
    }

    private fun drawIcon(canvas: Canvas, icon: Drawable, cx: Float, cy: Float, half: Float) {
        icon.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
        icon.draw(canvas)
    }

    // ------------------------------------------------------------------ selection handles

    private enum class Handle { ROTATE, DELETE, PIN, EDIT, RESIZE_BOTH, ROTATE_90, RESIZE_W, RESIZE_H }

    /** Handles in hit-test priority order. */
    private fun handlesFor(o: PageObject): List<Handle> = when {
        // Lines only have a length; their height is just a touch target.
        o is ShapeItem && o.kind.isLine -> listOf(
            Handle.ROTATE, Handle.DELETE, Handle.PIN, Handle.ROTATE_90, Handle.RESIZE_W,
        )
        o is BoxObject -> listOf(
            Handle.ROTATE, Handle.DELETE, Handle.PIN, Handle.RESIZE_BOTH,
            Handle.ROTATE_90, Handle.RESIZE_W, Handle.RESIZE_H,
        )
        else -> listOf(Handle.ROTATE, Handle.DELETE, Handle.PIN, Handle.EDIT, Handle.ROTATE_90, Handle.RESIZE_W)
    }

    /** Text boxes get a little breathing room around the glyphs (in screen pixels). */
    private fun padPx(o: PageObject) = if (o is TextItem) textPadPx else 0f

    private fun handleScreen(o: PageObject, hd: Handle, out: FloatArray): FloatArray {
        val w = objW(o)
        val h = objH(o)
        val p = padPx(o) / scale
        val (lx, ly) = when (hd) {
            Handle.DELETE -> -p to -p
            Handle.PIN -> w + p to -p
            Handle.ROTATE_90 -> -p to h + p
            Handle.EDIT, Handle.RESIZE_BOTH -> w + p to h + p
            Handle.RESIZE_W -> w + p to h / 2f
            Handle.RESIZE_H -> w / 2f to h + p
            Handle.ROTATE -> w / 2f to -p - rotateHandleOffset / scale
        }
        return localToScreen(o, lx, ly, out)
    }

    // ------------------------------------------------------------------ input

    private enum class Gesture {
        NONE, DRAW, ERASE, PAN, PINCH, MOVE_ITEM, RESIZE_ITEM, ROTATE_ITEM, PINCH_ITEM, BUTTON, TEXT_TAP, SELECT_TAP,
        CROP, LASSO_DRAW, LASSO_MOVE, LASSO_SCALE, LASSO_ROTATE, AUDIO_TAP, LINK_BADGE,
    }

    private enum class Button { DELETE, PIN, UNPIN_BADGE, CROP_BADGE, EDIT_TEXT, ROTATE_90 }

    private var gesture = Gesture.NONE
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downTime = 0L
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var lastSpan = 0f
    private var lastAngle = 0f
    private var drawingWithStylus = false
    private var activeIsStylus = false
    private var eraserVisible = false
    private var stylusSeen = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    /** Contacts wider than ~20 mm are treated as a palm (when the device reports size). */
    private val palmSizePx = resources.displayMetrics.xdpi * 0.8f

    // Object being manipulated + the undo snapshot taken before the gesture started.
    private var activeObj: PageObject? = null
    private var activeWasSelected = false
    private var resizeHandle = Handle.RESIZE_BOTH
    private var rotateStartAngle = 0f
    private var rotateStartValue = 0f
    private var pendingSnapshot: Snapshot? = null
    private var gestureModified = false
    private var pressedButton: Button? = null
    private var pressedButtonX = 0f
    private var pressedButtonY = 0f

    // Live stroke buffer (page coordinates, packed x,y,p).
    private var livePoints = FloatArray(3 * 256)
    private var liveCount = 0
    private var liveColor = 0
    private var liveWidth = 0f

    // Erase session snapshot (pushed on first actual erase).
    private var eraseSnapshot: Snapshot? = null

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val d = document ?: return false
        // The pen's next few points are predicted from how it moves, to draw a little ahead of it.
        if (tool == Tool.PEN || tool == Tool.HIGHLIGHTER) runCatching { predictor().record(event) }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { cancelLinkPress(); onDown(event, d, 0); armLink(event, d) }
            MotionEvent.ACTION_POINTER_DOWN -> { cancelLinkPress(); onPointerDown(event, d) }
            MotionEvent.ACTION_MOVE -> onMove(event, d)
            MotionEvent.ACTION_POINTER_UP -> onPointerUp(event, d)
            MotionEvent.ACTION_UP -> finishGesture(event.x, event.y, d)
            MotionEvent.ACTION_CANCEL -> { cancelLinkPress(); cancelGesture() }
        }
        return true
    }

    /** Start a gesture with the pointer at [index] (the first pointer, or a stylus taking over). */
    private fun onDown(ev: MotionEvent, d: NoteDocument, index: Int) {
        parent?.requestDisallowInterceptTouchEvent(true)
        val x = ev.getX(index)
        val y = ev.getY(index)
        activePointerId = ev.getPointerId(index)
        downX = x; downY = y; lastX = x; lastY = y
        downTime = SystemClock.uptimeMillis()
        gestureModified = false
        pendingSnapshot = null
        activeObj = null

        val toolType = ev.getToolType(index)
        val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
        activeIsStylus = isStylus
        if (isStylus && !stylusSeen) {
            stylusSeen = true
            listener?.onStylusDetected()
        }
        // With stylus-only on, a large contact is a resting palm: ignore it entirely
        // (a pen landing afterwards still takes over in onPointerDown).
        if (stylusOnly && !isStylus && ev.getTouchMajor(index) > palmSizePx) {
            gesture = Gesture.NONE
            return
        }

        // Listening: taps jump the recording to what was written there; drags scroll.
        if (audioTapMode && crop == null && !textEditing) {
            gesture = Gesture.AUDIO_TAP
            return
        }

        // Move-only mode: no drawing, erasing, selecting or typing; just scroll and zoom.
        if (tool == Tool.PAN) {
            gesture = Gesture.PAN
            return
        }

        val stylusErases = toolType == MotionEvent.TOOL_TYPE_ERASER ||
            (isStylus && (ev.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0)

        // Crop mode: touches shape the crop. With stylus-only on, fingers pan while drawing a
        // freehand outline (handles still work with a finger).
        crop?.let { c ->
            gesture = if (c.mode == CropMode.FREEHAND && stylusOnly && !isStylus) Gesture.PAN
            else if (c.down(x, y, cropMapper)) Gesture.CROP
            else Gesture.PAN
            invalidate()
            return
        }

        // 0. While the text editor is open, a tap elsewhere closes it (drags still pan/zoom).
        if (textEditing) {
            gesture = Gesture.TEXT_TAP
            return
        }

        // 1. Handles and buttons of the current selection; the lassoed ink.
        if (hitSelectionHandles(x, y)) return
        if (!stylusErases && hitLasso(x, y)) return

        // Chain badges on linked handwriting open the link in any tool (with the pen too).
        if (!stylusErases) inkBadgeAt(x, y, d)?.let { hit ->
            linkDown = hit
            gesture = Gesture.LINK_BADGE
            return
        }

        // 2. Badges on pinned objects: pin -> unpin; crop -> crop mode.
        for (o in pinnedObjects(d).asReversed()) {
            val b = badgeScreen(o) ?: continue
            if (hypot(x - b[0], y - b[1]) <= badgeRadius + 8f * density) {
                activeObj = o
                startButton(Button.UNPIN_BADGE, x, y)
                return
            }
            val c = cropBadgeScreen(o) ?: continue
            if (hypot(x - c[0], y - c[1]) <= badgeRadius + 6f * density) {
                activeObj = o
                startButton(Button.CROP_BADGE, x, y)
                return
            }
        }

        val px = toPageX(x)
        val py = toPageY(y)

        // 3. Floating objects grab the touch in any tool (drag = move, tap = select/edit).
        //    Eraser input skips this so erasing near a picture never drags it.
        if (!stylusErases && tool != Tool.ERASER) {
            val slop = 8f / scale
            for (o in floatingObjects(d).asReversed()) {
                if (hitObject(o, px, py, if (o is TextItem) slop else 0f)) {
                    clearLassoSelection()
                    activeWasSelected = selectedId == o.id
                    selectedId = o.id
                    activeObj = o
                    pendingSnapshot = snapshot()
                    gesture = Gesture.MOVE_ITEM
                    invalidate()
                    return
                }
            }
        }

        // 4. Select tool on empty space: tap clears the selection, drag pans.
        if (tool == Tool.SELECT && !stylusErases) {
            gesture = Gesture.SELECT_TAP
            return
        }

        if (selectedId != null) {
            selectedId = null
            invalidate()
        }
        clearLassoSelection()

        // 5. Palm rejection: with stylus-only on, fingers navigate instead of writing
        //    (but a finger can still tap to place a text box).
        if (stylusOnly && !isStylus && tool != Tool.TEXT) {
            gesture = Gesture.PAN
            return
        }

        if (!d.layout.isOnPage(px, py) && !stylusErases && tool != Tool.ERASER) {
            gesture = Gesture.PAN
            return
        }

        when {
            stylusErases || tool == Tool.ERASER -> {
                gesture = Gesture.ERASE
                eraseSnapshot = snapshot()
                eraserVisible = true
                eraseAt(px, py, d)
            }
            tool == Tool.TEXT -> gesture = Gesture.TEXT_TAP
            tool == Tool.LASSO -> {
                gesture = Gesture.LASSO_DRAW
                lassoCount = 0
                addLassoPoint(px, py)
                invalidate()
            }
            tool == Tool.PEN || tool == Tool.HIGHLIGHTER -> {
                gesture = Gesture.DRAW
                drawingWithStylus = isStylus
                liveCount = 0
                if (tool == Tool.HIGHLIGHTER) {
                    liveColor = highlighterColor; liveWidth = highlighterWidth
                } else {
                    liveColor = penColor; liveWidth = penWidth
                }
                addLivePoint(px, py, pressureOf(ev, index, isStylus))
                snapFit = null
                watchHold(x, y)
                // Pen moves are delivered as they happen rather than once per frame.
                requestUnbufferedDispatch(ev)
                startFrontInk()
                if (frontActive) renderFrontInk() else invalidate()
            }
            else -> gesture = Gesture.PAN
        }
    }

    private fun hitSelectionHandles(x: Float, y: Float): Boolean {
        val o = selectedObject() ?: return false
        for (hd in handlesFor(o)) {
            val p = handleScreen(o, hd, pt2)
            if (hypot(x - p[0], y - p[1]) > handleTouchRadius) continue
            activeObj = o
            when (hd) {
                Handle.DELETE -> startButton(Button.DELETE, x, y)
                Handle.PIN -> startButton(Button.PIN, x, y)
                Handle.EDIT -> startButton(Button.EDIT_TEXT, x, y)
                Handle.ROTATE_90 -> startButton(Button.ROTATE_90, x, y)
                Handle.RESIZE_BOTH, Handle.RESIZE_W, Handle.RESIZE_H -> {
                    resizeHandle = hd
                    pendingSnapshot = snapshot()
                    gesture = Gesture.RESIZE_ITEM
                }
                Handle.ROTATE -> {
                    val c = localToScreen(o, objW(o) / 2f, objH(o) / 2f, FloatArray(2))
                    rotateStartAngle = angleDeg(x - c[0], y - c[1])
                    rotateStartValue = o.rotation
                    pendingSnapshot = snapshot()
                    gesture = Gesture.ROTATE_ITEM
                }
            }
            return true
        }
        return false
    }

    private fun angleDeg(dx: Float, dy: Float) = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()

    private fun startButton(b: Button, x: Float, y: Float) {
        gesture = Gesture.BUTTON
        pressedButton = b
        pressedButtonX = x
        pressedButtonY = y
    }

    /** Topmost text box (pinned or floating) under a page point. */
    /** The text box at a page point and the character there (for jumping to when it was typed). */
    private fun textAt(px: Float, py: Float, d: NoteDocument): Pair<TextItem, Int>? {
        val t = hitText(px, py, d) ?: return null
        val p = local(t, px, py)
        val lx = p[0]
        val ly = p[1]
        val layout = renderer.textLayout(t)
        val line = layout.getLineForVertical(ly.toInt().coerceIn(0, max(0, layout.height - 1)))
        val offset = layout.getOffsetForHorizontal(line, lx).coerceIn(0, max(0, t.text.length - 1))
        return t to offset
    }

    /** The topmost shape at a page point. */
    private fun shapeAt(px: Float, py: Float, d: NoteDocument): ShapeItem? {
        val slop = 8f / scale
        return d.shapes.sortedBy { it.z }.lastOrNull { hitObject(it, px, py, slop) }
    }

    private fun hitText(px: Float, py: Float, d: NoteDocument): TextItem? {
        val slop = 8f / scale
        val floating = d.texts.filter { !it.pinned }
        val pinned = d.texts.filter { it.pinned }
        for (t in (pinned + floating).asReversed()) {
            if (hitObject(t, px, py, slop)) return t
        }
        return null
    }

    private fun pressureOf(ev: MotionEvent, index: Int, isStylus: Boolean, historical: Int = -1): Float {
        if (!isStylus) return 0.6f
        val p = if (historical >= 0) ev.getHistoricalPressure(index, historical) else ev.getPressure(index)
        return p.coerceIn(0f, 1f)
    }

    private fun onPointerDown(ev: MotionEvent, d: NoteDocument) {
        val index = ev.actionIndex
        val t = ev.getToolType(index)
        val newIsStylus = t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
        if (newIsStylus && !activeIsStylus && !textEditing) {
            // The pen landed after a palm or finger: drop whatever the finger was doing
            // (an unfinished finger stroke is discarded) and let the pen take over.
            liveCount = 0
            cancelGesture()
            onDown(ev, d, index)
            return
        }
        // While the pen is down, every other contact is a resting palm: ignore it.
        if (activeIsStylus && gesture != Gesture.NONE) return
        when (gesture) {
            Gesture.DRAW -> {
                if (drawingWithStylus) return
                // A finger stroke that just started becomes a pinch instead.
                if (SystemClock.uptimeMillis() - downTime < 250 || liveCount < 6) {
                    liveCount = 0
                    beginPinch(ev, Gesture.PINCH)
                }
            }
            Gesture.ERASE -> {
                eraserVisible = false
                finishErase()
                beginPinch(ev, Gesture.PINCH)
            }
            Gesture.MOVE_ITEM -> beginPinch(ev, if (activeObj != null) Gesture.PINCH_ITEM else Gesture.PINCH)
            Gesture.PAN, Gesture.TEXT_TAP, Gesture.SELECT_TAP, Gesture.AUDIO_TAP, Gesture.NONE, Gesture.BUTTON, Gesture.LINK_BADGE -> beginPinch(ev, Gesture.PINCH)
            Gesture.PINCH, Gesture.PINCH_ITEM -> resetPinchTracking(ev, -1)
            Gesture.RESIZE_ITEM, Gesture.ROTATE_ITEM -> Unit
            Gesture.LASSO_DRAW -> {
                // A second finger soon after starting means zoom/scroll, not a lasso.
                if (!activeIsStylus && (SystemClock.uptimeMillis() - downTime < 250 || lassoCount < 6)) {
                    lassoCount = 0
                    beginPinch(ev, Gesture.PINCH)
                }
            }
            Gesture.LASSO_MOVE, Gesture.LASSO_SCALE, Gesture.LASSO_ROTATE -> {
                if (!gestureModified) {
                    endLassoTransform(false)
                    beginPinch(ev, Gesture.PINCH)
                }
            }
            Gesture.CROP -> {
                // A second finger means zoom/scroll: undo the crop drag it interrupted.
                crop?.cancelDrag()
                beginPinch(ev, Gesture.PINCH)
            }
        }
    }

    private fun beginPinch(ev: MotionEvent, g: Gesture) {
        gesture = g
        pressedButton = null
        if (g == Gesture.PINCH) liveTransform = true
        resetPinchTracking(ev, -1)
        invalidate()
    }

    private fun resetPinchTracking(ev: MotionEvent, excludeIndex: Int) {
        val f = focusSpanAngle(ev, excludeIndex) ?: return
        lastFocusX = f[0]; lastFocusY = f[1]; lastSpan = f[2]; lastAngle = f[3]
    }

    /** Focus point, distance and angle (degrees) of the first two pointers. */
    private fun focusSpanAngle(ev: MotionEvent, excludeIndex: Int): FloatArray? {
        var a = -1
        var b = -1
        for (i in 0 until ev.pointerCount) {
            if (i == excludeIndex) continue
            if (a < 0) a = i else { b = i; break }
        }
        if (a < 0 || b < 0) return null
        val ax = ev.getX(a); val ay = ev.getY(a)
        val bx = ev.getX(b); val by = ev.getY(b)
        return floatArrayOf((ax + bx) / 2f, (ay + by) / 2f, hypot(ax - bx, ay - by), angleDeg(bx - ax, by - ay))
    }

    private fun onPointerUp(ev: MotionEvent, d: NoteDocument) {
        val upIndex = ev.actionIndex
        val remaining = ev.pointerCount - 1
        when (gesture) {
            Gesture.PINCH, Gesture.PINCH_ITEM -> {
                if (remaining >= 2) {
                    resetPinchTracking(ev, upIndex)
                } else {
                    // Continue with the remaining finger.
                    val keep = if (upIndex == 0) 1 else 0
                    activePointerId = ev.getPointerId(keep)
                    lastX = ev.getX(keep); lastY = ev.getY(keep)
                    gesture = if (gesture == Gesture.PINCH_ITEM) Gesture.MOVE_ITEM else Gesture.PAN
                }
            }
            Gesture.PAN, Gesture.SELECT_TAP, Gesture.AUDIO_TAP -> {
                if (ev.getPointerId(upIndex) == activePointerId) {
                    val keep = if (upIndex == 0) 1 else 0
                    activePointerId = ev.getPointerId(keep)
                    lastX = ev.getX(keep); lastY = ev.getY(keep)
                }
            }
            Gesture.NONE -> Unit
            else -> {
                // The pointer doing the work (e.g. the pen) lifted while a palm stays down:
                // finish now and ignore the remaining contacts until they lift.
                if (ev.getPointerId(upIndex) == activePointerId) {
                    finishGesture(ev.getX(upIndex), ev.getY(upIndex), d)
                }
            }
        }
    }

    private fun onMove(ev: MotionEvent, d: NoteDocument) {
        val idx = ev.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
        val x = ev.getX(idx)
        val y = ev.getY(idx)
        if (linkDown != null && hypot(x - downX, y - downY) > touchSlop) {
            cancelLinkPress()
            if (gesture == Gesture.LINK_BADGE) gesture = Gesture.PAN
        }
        when (gesture) {
            Gesture.CROP -> {
                val c = crop ?: return
                for (h in 0 until ev.historySize) c.move(ev.getHistoricalX(idx, h), ev.getHistoricalY(idx, h), cropMapper)
                c.move(x, y, cropMapper)
                invalidate()
            }
            Gesture.DRAW -> {
                val isStylus = drawingWithStylus
                for (h in 0 until ev.historySize) {
                    addLivePoint(
                        toPageX(ev.getHistoricalX(idx, h)), toPageY(ev.getHistoricalY(idx, h)),
                        pressureOf(ev, idx, isStylus, h),
                    )
                }
                addLivePoint(toPageX(x), toPageY(y), pressureOf(ev, idx, isStylus))
                if (snapFit == null && hypot(x - holdX, y - holdY) > HOLD_SLOP_DP * density) watchHold(x, y)
                if (frontActive) renderFrontInk() else invalidate()
            }
            Gesture.ERASE -> {
                for (h in 0 until ev.historySize) {
                    eraseAt(toPageX(ev.getHistoricalX(idx, h)), toPageY(ev.getHistoricalY(idx, h)), d)
                }
                eraseAt(toPageX(x), toPageY(y), d)
                invalidate()
            }
            Gesture.PAN -> {
                if (!liveTransform && hypot(x - downX, y - downY) < touchSlop) return
                liveTransform = true
                tx += x - lastX
                ty += y - lastY
                clampTransform()
                invalidate()
            }
            Gesture.SELECT_TAP, Gesture.TEXT_TAP, Gesture.AUDIO_TAP -> {
                if (hypot(x - downX, y - downY) > touchSlop) {
                    gesture = Gesture.PAN
                    liveTransform = true
                    tx += x - lastX
                    ty += y - lastY
                    clampTransform()
                    invalidate()
                }
            }
            Gesture.PINCH -> {
                val f = focusSpanAngle(ev, -1) ?: return
                val factor = if (lastSpan > 0f) f[2] / lastSpan else 1f
                zoomAround(f[0], f[1], factor)
                tx += f[0] - lastFocusX
                ty += f[1] - lastFocusY
                clampTransform()
                lastFocusX = f[0]; lastFocusY = f[1]; lastSpan = f[2]; lastAngle = f[3]
                invalidate()
            }
            Gesture.PINCH_ITEM -> {
                val o = activeObj ?: return
                val f = focusSpanAngle(ev, -1) ?: return
                markModified()
                val fx = toPageX(f[0])
                val fy = toPageY(f[1])
                // Two-finger twist rotates the object about the fingers.
                var delta = f[3] - lastAngle
                if (delta > 180f) delta -= 360f
                if (delta < -180f) delta += 360f
                val tl = Geometry.rotateBoxAbout(o.x, o.y, objW(o), objH(o), delta, fx, fy)
                o.x = tl[0]; o.y = tl[1]
                o.rotation = Geometry.normalizeDegrees(o.rotation + delta)
                // Pinch scales pictures and shapes (keeping their proportions).
                if (o is BoxObject && lastSpan > 0f) {
                    Geometry.scaleBoxAbout(o, f[2] / lastSpan, fx, fy, MIN_OBJECT_SIZE, MAX_OBJECT_SIZE)
                }
                o.x += (f[0] - lastFocusX) / scale
                o.y += (f[1] - lastFocusY) / scale
                lastFocusX = f[0]; lastFocusY = f[1]; lastSpan = f[2]; lastAngle = f[3]
                invalidate()
            }
            Gesture.MOVE_ITEM -> {
                val o = activeObj ?: return
                if (!gestureModified && hypot(x - downX, y - downY) < touchSlop) return
                markModified()
                o.x += (x - lastX) / scale
                o.y += (y - lastY) / scale
                invalidate()
            }
            Gesture.RESIZE_ITEM -> {
                val o = activeObj ?: return
                markModified()
                resizeTo(o, toPageX(x), toPageY(y))
                invalidate()
            }
            Gesture.ROTATE_ITEM -> {
                val o = activeObj ?: return
                markModified()
                val c = localToScreen(o, objW(o) / 2f, objH(o) / 2f, FloatArray(2))
                val angle = angleDeg(x - c[0], y - c[1])
                o.rotation = Geometry.snapRotation(rotateStartValue + angle - rotateStartAngle)
                invalidate()
            }
            Gesture.LASSO_DRAW -> {
                for (h in 0 until ev.historySize) {
                    addLassoPoint(toPageX(ev.getHistoricalX(idx, h)), toPageY(ev.getHistoricalY(idx, h)))
                }
                addLassoPoint(toPageX(x), toPageY(y))
                invalidate()
            }
            Gesture.LASSO_MOVE, Gesture.LASSO_SCALE, Gesture.LASSO_ROTATE -> {
                if (!gestureModified && hypot(x - downX, y - downY) < touchSlop) return
                markModified()
                moveLasso(x, y)
                invalidate()
            }
            Gesture.BUTTON, Gesture.NONE, Gesture.LINK_BADGE -> Unit
        }
        lastX = x
        lastY = y
    }

    /** Drag a resize handle to page point (px, py); the opposite edge/corner stays put. */
    private fun resizeTo(o: PageObject, px: Float, py: Float) {
        val w = objW(o)
        val h = objH(o)
        val p = local(o, px, py)
        val pad = padPx(o) / scale
        when (o) {
            is BoxObject -> {
                var newW = w
                var newH = h
                var ax = 0f
                var ay = 0f
                when (resizeHandle) {
                    Handle.RESIZE_W -> { newW = p[0]; ay = 0.5f }
                    Handle.RESIZE_H -> { newH = p[1]; ax = 0.5f }
                    else -> { newW = p[0]; newH = p[1] }
                }
                newW = newW.coerceIn(MIN_OBJECT_SIZE, MAX_OBJECT_SIZE)
                newH = newH.coerceIn(MIN_OBJECT_SIZE, MAX_OBJECT_SIZE)
                val tl = Geometry.resizeKeepingAnchor(o.x, o.y, w, h, o.rotation, newW, newH, ax, ay)
                o.x = tl[0]; o.y = tl[1]; o.width = newW; o.height = newH
            }
            is TextItem -> {
                // Text: the handle sets the wrap width; the height follows the text.
                val newW = (p[0] - pad).coerceIn(max(o.size * 2f, MIN_OBJECT_SIZE), MAX_OBJECT_SIZE)
                o.width = newW
                val tl = Geometry.resizeKeepingAnchor(o.x, o.y, w, h, o.rotation, newW, renderer.textHeight(o), 0f, 0f)
                o.x = tl[0]; o.y = tl[1]
            }
        }
    }

    private fun markModified() {
        if (!gestureModified) {
            gestureModified = true
            pendingSnapshot?.let { pushUndo(it) }
            pendingSnapshot = null
        }
    }

    private fun zoomAround(fx: Float, fy: Float, factor: Float) {
        val newScale = (scale * factor).coerceIn(minScale, maxScale)
        val real = newScale / scale
        tx = fx - (fx - tx) * real
        ty = fy - (fy - ty) * real
        scale = newScale
    }

    private fun finishGesture(x: Float, y: Float, d: NoteDocument) {
        val link = linkDown
        if (link != null) {
            cancelLinkPress()
            if (linkLongFired) {
                // The link's menu is open: the touch did nothing else.
                linkLongFired = false
                endGesture()
                return
            }
            if (hypot(x - downX, y - downY) <= touchSlop) {
                listener?.onLinkTap(link.copy(screenX = x, screenY = y), long = false)
                endGesture()
                return
            }
        }
        when (gesture) {
            Gesture.CROP -> crop?.up(cropMapper)
            Gesture.LASSO_DRAW -> finishLassoDraw(d)
            Gesture.LASSO_MOVE, Gesture.LASSO_SCALE, Gesture.LASSO_ROTATE -> endLassoTransform(gestureModified)
            Gesture.DRAW -> commitLiveStroke(d)
            Gesture.ERASE -> finishErase()
            Gesture.TEXT_TAP -> {
                if (textEditing) {
                    listener?.onTextTapOutside()
                } else {
                    val px = toPageX(x)
                    val py = toPageY(y)
                    val t = hitText(px, py, d)
                    // A tap on a checklist box ticks it instead of opening the editor.
                    if (t == null || !toggleCheckbox(t, px, py)) listener?.onTextRequested(t, px, py)
                }
            }
            Gesture.BUTTON -> {
                val b = pressedButton
                val o = activeObj
                if (b != null && hypot(x - pressedButtonX, y - pressedButtonY) < handleTouchRadius) {
                    when (b) {
                        Button.DELETE -> confirmDelete?.invoke { deleteSelection() } ?: deleteSelection()
                        Button.PIN -> o?.let { setPinned(it, true) }
                        Button.UNPIN_BADGE -> o?.let { setPinned(it, false) }
                        Button.CROP_BADGE -> (o as? ImageItem)?.let { startCrop(it) }
                        Button.ROTATE_90 -> o?.let { rotateBy90(it) }
                        Button.EDIT_TEXT -> (o as? TextItem)?.let { listener?.onTextRequested(it, it.x, it.y) }
                    }
                }
            }
            Gesture.MOVE_ITEM -> {
                val o = activeObj
                if (gestureModified) {
                    changed(rebuildBase = false)
                } else if (o is TextItem && toggleCheckbox(o, toPageX(x), toPageY(y))) {
                    // Ticked a checklist box.
                } else if (o is TextItem && (tool == Tool.TEXT || activeWasSelected)) {
                    // Tap on a text box with the Text tool, or a second tap on a selected
                    // one: start typing.
                    listener?.onTextRequested(o, toPageX(x), toPageY(y))
                }
            }
            Gesture.RESIZE_ITEM, Gesture.ROTATE_ITEM, Gesture.PINCH_ITEM -> {
                if (gestureModified) changed(rebuildBase = false)
            }
            Gesture.AUDIO_TAP -> {
                val px = toPageX(x)
                val py = toPageY(y)
                listener?.onAudioTap(px, py, AUDIO_TAP_RADIUS_DP * density / scale, textAt(px, py, d), shapeAt(px, py, d))
            }
            Gesture.SELECT_TAP -> {
                val px = toPageX(x)
                val py = toPageY(y)
                val t = hitText(px, py, d)
                if (t == null || !toggleCheckbox(t, px, py)) {
                    if (selectedId != null) { selectedId = null; invalidate() }
                }
            }
            else -> Unit
        }
        endGesture()
    }

    /** Tick or untick the checklist box under page point (px, py) in [t], if there is one. */
    private fun toggleCheckbox(t: TextItem, px: Float, py: Float): Boolean {
        val p = local(t, px, py)
        val ls = renderer.checkboxAt(t, p[0], p[1], CHECKBOX_SLOP_PX / scale)
        if (ls < 0) return false
        val e = TextLists.toggleCheck(t.text, ls) ?: return false
        commitTextBox(t.id, t.x, t.y, t.width, TextLists.applyTo(t.text, listOf(e)), t.spans, t.size, t.color, t.align, t.audio)
        return true
    }

    /** Rewrite a text box's text (undoable), refitting a box that fitted its text exactly. */
    fun rewriteText(t: TextItem, text: String, spans: List<TextSpan>) {
        var width = t.width
        if (TextRanges.fitsContent(t.width, renderer.naturalTextWidth(t))) {
            val natural = renderer.naturalTextWidth(t.copy(text = text, spans = spans))
            width = min(natural + 1f, max(NoteRenderer.MAX_TEXT_WIDTH, t.width)).coerceAtLeast(1f)
        }
        commitTextBox(t.id, t.x, t.y, width, text, spans, t.size, t.color, t.align, t.audio.filter { it.offset < text.length })
    }

    private fun cancelGesture() {
        if (gesture == Gesture.ERASE) finishErase()
        if (gesture == Gesture.CROP) crop?.cancelDrag()
        if (gesture == Gesture.LASSO_DRAW) lassoCount = 0
        if (gesture == Gesture.LASSO_MOVE || gesture == Gesture.LASSO_SCALE || gesture == Gesture.LASSO_ROTATE) {
            endLassoTransform(gestureModified)
        }
        if (gesture == Gesture.MOVE_ITEM || gesture == Gesture.RESIZE_ITEM ||
            gesture == Gesture.PINCH_ITEM || gesture == Gesture.ROTATE_ITEM
        ) {
            if (gestureModified) changed(rebuildBase = false)
        }
        removeCallbacks(holdRunnable)
        snapFit = null
        liveCount = 0
        stopFrontInk(now = true)
        endGesture()
    }

    private fun endGesture() {
        gesture = Gesture.NONE
        activeIsStylus = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        pressedButton = null
        activeObj = null
        pendingSnapshot = null
        eraserVisible = false
        if (liveTransform) {
            liveTransform = false
            baseValid = false
        }
        invalidate()
    }

    // ------------------------------------------------------------------ low-latency ink

    /**
     * The layer that draws the line being written straight to the screen ([FrontInkLayer],
     * Android 10+, when turned on in the settings). Null: the canvas draws it, as before.
     */
    var frontInk: FrontInkLayer? = null
        set(value) {
            field?.release()
            field = value
            frontActive = false
        }

    /** The stroke in progress is on [frontInk], not drawn by the canvas. */
    private var frontActive = false
    /** Where the last frame's changing tail was (view pixels), to wipe it on the next one. */
    private val frontTail = RectF()
    private val frontScratch = RectF()
    /** Points drawn as of the last frame (those well before it no longer change). */
    private var frontDrawn = 0
    /** Bumped by every new stroke, so a late "hide" never hides the next one. */
    private var frontGen = 0

    private var motionPredictor: androidx.input.motionprediction.MotionEventPredictor? = null

    private fun predictor() =
        motionPredictor ?: androidx.input.motionprediction.MotionEventPredictor.newInstance(this).also { motionPredictor = it }

    private fun startFrontInk() {
        frontGen++
        val layer = frontInk
        // The highlighter is see-through: drawn twice for a moment it would darken, so it stays on the canvas.
        frontActive = layer != null && layer.ready && tool == Tool.PEN
        if (!frontActive) return
        layer!!.hide()
        frontTail.setEmpty()
        frontDrawn = 0
    }

    /** Draw what changed of the stroke in progress (and its predicted tip) on the fast layer. */
    private fun renderFrontInk() {
        val layer = frontInk ?: return
        if (!frontActive || liveCount == 0) return
        val pts = displayPoints()
        val n = pts.size / 3
        // Smoothing still moves the last few points; everything before them is final.
        val from = (frontDrawn - SETTLE_POINTS).coerceIn(0, n - 1)
        val r = frontScratch
        r.set(toScreenX(pts[from * 3]), toScreenY(pts[from * 3 + 1]), toScreenX(pts[from * 3]), toScreenY(pts[from * 3 + 1]))
        for (i in from + 1 until n) r.union(toScreenX(pts[i * 3]), toScreenY(pts[i * 3 + 1]))
        val pad = liveWidth * scale * 1.5f + 3f * density
        r.inset(-pad, -pad)
        val dirty = RectF(r)
        if (!frontTail.isEmpty) dirty.union(frontTail)
        frontTail.set(r)
        frontDrawn = liveCount
        val t = liveTool()
        layer.draw(FrontInkLayer.Frame(t, renderer.inkColor(t, liveColor), liveWidth, pts, n, tx, ty, scale, dirty))
    }

    /**
     * The stroke is finished (or cancelled): hide the fast layer, [now] or once the canvas has
     * put the finished stroke on screen (two frames), so it never blinks.
     */
    private fun stopFrontInk(now: Boolean) {
        if (!frontActive) return
        frontActive = false
        val layer = frontInk ?: return
        if (now) {
            layer.hide()
            return
        }
        val gen = frontGen
        postOnAnimation { postOnAnimation { if (gen == frontGen && !frontActive) layer.hide() } }
    }

    /**
     * The stroke in progress as shown: smoothed as it will be kept, plus a few points where a
     * stylus is predicted to be next (shown only; never kept).
     */
    private fun displayPoints(): FloatArray {
        val live = livePoints.copyOf(liveCount * 3)
        val smoothed = if (liveCount >= 3) InkStyle.smooth(live) else live
        if (!drawingWithStylus || liveCount < 2) return smoothed
        val predicted = runCatching { predictor().predict() }.getOrNull() ?: return smoothed
        try {
            val k = predicted.historySize + 1
            if (k <= 0) return smoothed
            val p = livePoints[(liveCount - 1) * 3 + 2]
            val out = smoothed.copyOf(smoothed.size + k.coerceAtMost(MAX_PREDICTED) * 3)
            var j = smoothed.size
            for (h in 0 until k.coerceAtMost(MAX_PREDICTED)) {
                val sx = if (h < predicted.historySize) predicted.getHistoricalX(0, h) else predicted.getX(0)
                val sy = if (h < predicted.historySize) predicted.getHistoricalY(0, h) else predicted.getY(0)
                out[j] = toPageX(sx); out[j + 1] = toPageY(sy); out[j + 2] = p
                j += 3
            }
            return out
        } finally {
            predicted.recycle()
        }
    }

    // ------------------------------------------------------------------ ink helpers

    private fun addLivePoint(x: Float, y: Float, p: Float) {
        if (liveCount > 0) {
            val i = (liveCount - 1) * 3
            val minDist = 0.6f * density / scale
            val dx = x - livePoints[i]
            val dy = y - livePoints[i + 1]
            if (dx * dx + dy * dy < minDist * minDist) {
                // Too close: just refresh pressure so lifts/landings stay smooth.
                livePoints[i + 2] = max(livePoints[i + 2], p)
                return
            }
        }
        if ((liveCount + 1) * 3 > livePoints.size) livePoints = livePoints.copyOf(livePoints.size * 2)
        val j = liveCount * 3
        livePoints[j] = x; livePoints[j + 1] = y; livePoints[j + 2] = p
        liveCount++
    }

    private fun liveTool(): StrokeTool = if (tool == Tool.HIGHLIGHTER) StrokeTool.HIGHLIGHTER else penType

    private fun commitLiveStroke(d: NoteDocument) {
        if (liveCount == 0) return
        // Smoothing takes the hand jitter out of the line (the ends stay put).
        val points = InkStyle.smooth(livePoints.copyOf(liveCount * 3))
        var stroke = Stroke(newId(), liveTool(), liveColor, liveWidth, points, audio = audioClock?.invoke())
        val fit = snapFit
        snapFit = null
        removeCallbacks(holdRunnable)
        if (fit != null) {
            stopFrontInk(now = true)
            if (stroke.tool.isHighlighter) {
                // Highlighter stays highlighter ink, just straight.
                if (fit.kind == ShapeKind.LINE) stroke = SmartInk.straightened(stroke, fit)
            } else {
                pushUndo()
                d.shapes += fit.toShape(newId(), styleForInk(liveColor, liveWidth), d.topZ()).copy(audio = stroke.audio)
                liveCount = 0
                changed()
                return
            }
        }
        stroke = Geometry.anchorIfOnPinnedImage(stroke, d.images)
        pushUndo()
        d.strokes += stroke
        liveCount = 0
        appendToBase(stroke)
        changed(rebuildBase = !baseValid)
        stopFrontInk(now = false)
    }

    private fun eraseAt(px: Float, py: Float, d: NoteDocument) {
        val r = eraserRadius
        var removed = false
        var i = 0
        while (i < d.strokes.size) {
            val s = d.strokes[i]
            val anchor = s.anchorId
            var img: ImageItem? = null
            if (anchor != null) {
                img = d.image(anchor)
                // Ink on a floating (unpinned) picture is protected while erasing.
                if (img == null || !img.pinned) { i++; continue }
                val b = Geometry.rotatedBounds(img.x, img.y, img.width, img.height, img.rotation)
                if (px < b[0] - r || px > b[2] + r || py < b[1] - r || py > b[3] + r) { i++; continue }
            }
            val page = if (img != null) Geometry.anchoredToPage(s, img) else s
            if (!Geometry.strokeHit(page, px, py, r)) { i++; continue }
            if (!partialEraser) {
                d.strokes.removeAt(i)
                removed = true
                continue
            }
            // Partial: cut out the part under the eraser, keep the rest as new strokes.
            val pieces = InkEdit.erase(page.points, px, py, r + page.width / 2f)
            if (pieces == null) { i++; continue }
            d.strokes.removeAt(i)
            removed = true
            for (pts in pieces) {
                val free = Stroke(newId(), s.tool, s.color, page.width, pts, audio = s.audio)
                d.strokes.add(i++, if (img != null) Geometry.anchorTo(free, img) else free)
            }
        }
        if (removed) {
            clearLassoSelection()
            eraseSnapshot?.let { pushUndo(it) }
            eraseSnapshot = null
            invalidateBase()
            listener?.onDocumentChanged()
        }
    }

    private fun finishErase() {
        eraseSnapshot = null
    }

    // ------------------------------------------------------------------ lasso

    /** A lassoed stroke and its page-space copy (anchored ink converted out of its picture). */
    private class LassoStroke(val id: String, val page: Stroke, val anchored: Boolean)

    private var lassoIds: Set<String> = emptySet()
    private var lassoStrokes: List<LassoStroke> = emptyList()
    private val lassoBounds = RectF()
    private val lassoMatrix = Matrix()
    private val lassoStartBounds = RectF()
    private var lassoStartDist = 1f
    private var lassoAnchorX = 0f
    private var lassoAnchorY = 0f
    private var lassoPts = FloatArray(512)
    private var lassoCount = 0
    private val lassoPath = Path()
    private val lassoBoxPts = FloatArray(8)
    private val lassoLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = ACCENT
        strokeWidth = 2f * density
        strokeJoin = Paint.Join.ROUND
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
    }
    private val lassoFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(0x1A, 0x1E, 0x88, 0xE5) }

    val hasLassoSelection: Boolean get() = lassoIds.isNotEmpty()

    fun clearLassoSelection() {
        if (lassoIds.isEmpty() && lassoCount == 0) return
        lassoIds = emptySet()
        lassoStrokes = emptyList()
        lassoCount = 0
        lassoMatrix.reset()
        if (renderer.hiddenStrokeIds.isNotEmpty()) {
            renderer.hiddenStrokeIds = emptySet()
            invalidateBase()
        } else invalidate()
        listener?.onLassoSelectionChanged(false)
    }

    // ------------------------------------------------------------------ smart ink

    /** Draw a shape and hold the pen still for a moment: it snaps to a clean shape. */
    var shapeSnap: Boolean = true

    private var snapFit: SmartInk.Fit? = null
    private var holdX = 0f
    private var holdY = 0f
    private val snapPainter = ShapePainter()
    private val holdRunnable = Runnable { trySnap() }

    private fun watchHold(x: Float, y: Float) {
        holdX = x; holdY = y
        removeCallbacks(holdRunnable)
        if (shapeSnap) postDelayed(holdRunnable, HOLD_TO_SNAP_MS)
    }

    private fun trySnap() {
        if (gesture != Gesture.DRAW || liveCount < 5 || snapFit != null) return
        val fit = SmartInk.recognize(InkStyle.smooth(livePoints.copyOf(liveCount * 3))) ?: return
        if (!SmartInk.worthSnapping(fit, liveWidth)) return
        if (liveTool().isHighlighter && fit.kind != ShapeKind.LINE) return
        snapFit = fit
        // The canvas shows the shape preview; the fast layer steps aside.
        stopFrontInk(now = true)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    private fun drawSnapPreview(canvas: Canvas, fit: SmartInk.Fit) {
        val t = liveTool()
        if (t.isHighlighter) {
            val s = SmartInk.straightened(Stroke("preview", t, liveColor, liveWidth, floatArrayOf(0f, 0f, 0.5f)), fit)
            renderer.drawInk(canvas, t, renderer.inkColor(t, liveColor), liveWidth, s.points, s.pointCount)
        } else {
            snapPainter.draw(canvas, fit.toShape("preview", styleForInk(liveColor, liveWidth), 0), darkPages)
        }
    }

    /** A shape drawn like the pen that drew it. */
    private fun styleForInk(color: Int, width: Float) =
        ShapeStyle(outlineColor = color or 0xFF000000.toInt(), outlineWidth = width.coerceIn(1f, 24f))

    /**
     * Turn the lassoed sketch into clean shapes, arrows and tables. Returns false when nothing
     * in it looked like a shape.
     */
    fun tidyLassoDiagram(): Boolean {
        val d = document ?: return false
        val diagram = SmartInk.tidyDiagram(lassoPageStrokes())
        if (diagram.shapes.isEmpty()) return false
        cancelGesture()
        pushUndo()
        val byId = lassoStrokes.associateBy { it.id }
        diagram.shapes.forEachIndexed { i, fit ->
            val src = byId[diagram.sources[i]]?.page
            val style = if (src != null) styleForInk(src.color, src.width) else ShapeStyle()
            d.shapes += fit.toShape(newId(), style, d.topZ())
        }
        d.strokes.removeAll { it.id in diagram.replaced }
        clearLassoSelection()
        changed()
        return true
    }

    /** Level, size and line up the lassoed handwriting. Returns false when it was already tidy. */
    fun tidyLassoHandwriting(): Boolean {
        val d = document ?: return false
        val moved = SmartInk.tidyHandwriting(lassoPageStrokes()).associateBy { it.id }
        if (moved.isEmpty()) return false
        cancelGesture()
        pushUndo()
        for (i in d.strokes.indices) {
            val s = d.strokes[i]
            val m = moved[s.id] ?: continue
            val img = s.anchorId?.let { d.image(it) }
            d.strokes[i] = if (img != null) Geometry.anchorTo(m, img) else m
        }
        selectLasso(d, lassoIds)
        changed()
        return true
    }

    /** The lassoed ink in page coordinates (for recognition). */
    fun lassoPageStrokes(): List<Stroke> = lassoStrokes.map { it.page }

    /** Bounds of the lassoed ink in page coordinates. */
    fun lassoPageBounds(): RectF = RectF(lassoBounds)

    /** Replace the lassoed handwriting with typed [text] where it was (one undo step). */
    fun replaceLassoWithText(text: String, size: Float, color: Int) {
        val d = document ?: return
        if (lassoIds.isEmpty() || text.isBlank()) return
        cancelGesture()
        val ids = lassoIds
        val left = lassoBounds.left
        val top = lassoBounds.top
        // Each line of text keeps the time its handwriting was written during a recording.
        val lineMarks = InkLines.group(lassoPageStrokes()).map { line ->
            line.strokes.mapNotNull { it.audio }.minByOrNull { it.atMs }
        }
        val audio = AudioSync.marksForLines(text, lineMarks)
        pushUndo()
        d.strokes.removeAll { it.id in ids }
        clearLassoSelection()
        val probe = TextItem(newId(), 0f, 0f, NoteRenderer.MAX_TEXT_WIDTH, text, color, size, emptyList())
        val maxW = if (d.layout.isPaged) max(160f, d.layout.width - 2 * PageLayout.PAGE_MARGIN) else NoteRenderer.MAX_TEXT_WIDTH
        val w = min(renderer.naturalTextWidth(probe) + 1f, maxW).coerceAtLeast(size)
        val x = if (d.layout.isPaged) left.coerceIn(0f, max(0f, d.layout.width - w)) else left
        val item = TextItem(newId(), x, top, w, text, color, size, emptyList(), pinned = false, z = d.topZ(), audio = audio)
        d.texts += item
        selectedId = item.id
        changed()
    }

    /** Insert a picture at a page position and width (e.g. a graph beside the sum it plots). */
    fun addImageAt(fileName: String, pixelWidth: Int, pixelHeight: Int, x: Float, y: Float, width: Float) {
        val d = document ?: return
        cancelGesture()
        pushUndo()
        val h = width * pixelHeight / max(1, pixelWidth)
        var px = x
        if (d.layout.isPaged) px = px.coerceIn(0f, max(0f, d.layout.width - width))
        val img = ImageItem(newId(), fileName, px, y, width, h, pinned = false, z = d.topZ())
        d.images += img
        selectedId = img.id
        changed(rebuildBase = false)
    }

    /** Remove the lassoed ink. */
    fun deleteLassoSelection() {
        val d = document ?: return
        if (lassoIds.isEmpty()) return
        pushUndo()
        val ids = lassoIds
        d.strokes.removeAll { it.id in ids }
        clearLassoSelection()
        changed()
    }

    /** Copy the lassoed ink (offset a little); the copy becomes the selection. */
    fun duplicateLassoSelection() {
        val d = document ?: return
        if (lassoStrokes.isEmpty()) return
        pushUndo()
        val off = 24f
        val copies = lassoStrokes.map { ls ->
            Geometry.anchorIfOnPinnedImage(InkEdit.transform(ls.page, 1f, 0f, 0f, 1f, off, off, newId()), d.images)
        }
        d.strokes += copies
        selectLasso(d, copies.mapTo(LinkedHashSet()) { it.id })
        changed()
    }

    /** Give the lassoed ink a new colour (highlighter ink keeps its transparency). */
    fun recolorLassoSelection(color: Int) {
        val d = document ?: return
        if (lassoIds.isEmpty()) return
        if (d.strokes.none { it.id in lassoIds && InkEdit.recolored(it, color) !== it }) return
        pushUndo()
        for (i in d.strokes.indices) {
            val s = d.strokes[i]
            if (s.id in lassoIds) d.strokes[i] = InkEdit.recolored(s, color)
        }
        selectLasso(d, lassoIds)
        changed()
    }

    private fun addLassoPoint(x: Float, y: Float) {
        if (lassoCount > 0) {
            val dx = x - lassoPts[lassoCount * 2 - 2]
            val dy = y - lassoPts[lassoCount * 2 - 1]
            val minDist = 2f * density / scale
            if (dx * dx + dy * dy < minDist * minDist) return
        }
        if ((lassoCount + 1) * 2 > lassoPts.size) lassoPts = lassoPts.copyOf(lassoPts.size * 2)
        lassoPts[lassoCount * 2] = x
        lassoPts[lassoCount * 2 + 1] = y
        lassoCount++
    }

    /** Page-space copy of a stroke, or null when it can't be lassoed (ink on a floating picture). */
    private fun pageCopy(d: NoteDocument, s: Stroke): LassoStroke? {
        val anchor = s.anchorId ?: return LassoStroke(s.id, s, false)
        val img = d.image(anchor)?.takeIf { it.pinned } ?: return null
        return LassoStroke(s.id, Geometry.anchoredToPage(s, img), true)
    }

    private fun finishLassoDraw(d: NoteDocument) {
        val n = lassoCount
        lassoCount = 0
        if (n < 3) { invalidate(); return }
        val poly = lassoPts.copyOf(n * 2)
        val lb = CropMath.bounds(poly)
        val ids = LinkedHashSet<String>()
        for (s in d.strokes) {
            val ls = pageCopy(d, s) ?: continue
            val b = ls.page.bounds
            if (b[2] < lb[0] || b[0] > lb[2] || b[3] < lb[1] || b[1] > lb[3]) continue
            if (InkEdit.inLasso(poly, ls.page.points)) ids += s.id
        }
        selectLasso(d, ids)
    }

    /** Make [ids] the lasso selection and work out its bounds. */
    private fun selectLasso(d: NoteDocument, ids: Set<String>) {
        lassoStrokes = d.strokes.filter { it.id in ids }.mapNotNull { pageCopy(d, it) }
        lassoIds = lassoStrokes.mapTo(LinkedHashSet()) { it.id }
        lassoMatrix.reset()
        if (lassoStrokes.isNotEmpty()) {
            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
            for (ls in lassoStrokes) {
                val sb = ls.page.bounds
                val half = ls.page.width / 2f
                l = min(l, sb[0] - half); t = min(t, sb[1] - half)
                r = max(r, sb[2] + half); b = max(b, sb[3] + half)
            }
            lassoBounds.set(l, t, r, b)
        }
        invalidate()
        listener?.onLassoSelectionChanged(lassoIds.isNotEmpty())
    }

    /** Screen positions of the lasso box corners (tl, tr, br, bl), following the live transform. */
    private fun lassoCorners(): FloatArray {
        val pad = 6f * density / scale
        val r = lassoBounds
        val p = lassoBoxPts
        p[0] = r.left - pad; p[1] = r.top - pad
        p[2] = r.right + pad; p[3] = r.top - pad
        p[4] = r.right + pad; p[5] = r.bottom + pad
        p[6] = r.left - pad; p[7] = r.bottom + pad
        lassoMatrix.mapPoints(p)
        for (i in 0 until 4) {
            p[2 * i] = toScreenX(p[2 * i]); p[2 * i + 1] = toScreenY(p[2 * i + 1])
        }
        return p
    }

    /** Rotation handle: above the middle of the box's top edge. */
    private fun lassoRotateHandle(c: FloatArray, out: FloatArray): FloatArray {
        val mx = (c[0] + c[2]) / 2f
        val my = (c[1] + c[3]) / 2f
        // Outward normal of the top edge (towards the outside of the box).
        var nx = c[1] - c[3]
        var ny = c[2] - c[0]
        val len = hypot(nx, ny).takeIf { it > 0f } ?: 1f
        nx /= len; ny /= len
        // Make sure it points away from the bottom edge.
        val bx = (c[4] + c[6]) / 2f - mx
        val by = (c[5] + c[7]) / 2f - my
        if (nx * bx + ny * by > 0f) { nx = -nx; ny = -ny }
        out[0] = mx + nx * rotateHandleOffset
        out[1] = my + ny * rotateHandleOffset
        return out
    }

    private fun drawLassoOverlay(canvas: Canvas) {
        if (gesture == Gesture.LASSO_DRAW && lassoCount > 1) {
            lassoPath.rewind()
            lassoPath.moveTo(toScreenX(lassoPts[0]), toScreenY(lassoPts[1]))
            for (i in 1 until lassoCount) lassoPath.lineTo(toScreenX(lassoPts[2 * i]), toScreenY(lassoPts[2 * i + 1]))
            lassoPath.close()
            canvas.drawPath(lassoPath, lassoFillPaint)
            canvas.drawPath(lassoPath, lassoLinePaint)
        }
        if (lassoIds.isEmpty()) return
        val c = lassoCorners()
        lassoPath.rewind()
        lassoPath.moveTo(c[0], c[1])
        lassoPath.lineTo(c[2], c[3]); lassoPath.lineTo(c[4], c[5]); lassoPath.lineTo(c[6], c[7])
        lassoPath.close()
        canvas.drawPath(lassoPath, lassoFillPaint)
        canvas.drawPath(lassoPath, selectionPaint)
        val rot = lassoRotateHandle(c, FloatArray(2))
        canvas.drawLine((c[0] + c[2]) / 2f, (c[1] + c[3]) / 2f, rot[0], rot[1], linkPaint)
        drawButton(canvas, rot[0], rot[1], buttonPaint, iconRotateFree)
        drawButton(canvas, c[4], c[5], buttonPaint, iconResize)
    }

    /** Start moving, scaling or rotating the lassoed ink if the touch is on it. */
    private fun hitLasso(x: Float, y: Float): Boolean {
        if (lassoIds.isEmpty() || tool != Tool.LASSO) return false
        val c = lassoCorners()
        val rot = lassoRotateHandle(c, FloatArray(2))
        val g = when {
            hypot(x - c[4], y - c[5]) <= handleTouchRadius -> Gesture.LASSO_SCALE
            hypot(x - rot[0], y - rot[1]) <= handleTouchRadius -> Gesture.LASSO_ROTATE
            lassoBounds.contains(toPageX(x), toPageY(y)) -> Gesture.LASSO_MOVE
            else -> return false
        }
        gesture = g
        pendingSnapshot = snapshot()
        lassoMatrix.reset()
        lassoStartBounds.set(lassoBounds)
        lassoAnchorX = lassoBounds.left
        lassoAnchorY = lassoBounds.top
        when (g) {
            Gesture.LASSO_SCALE ->
                lassoStartDist = max(1f, hypot(toPageX(x) - lassoAnchorX, toPageY(y) - lassoAnchorY))
            Gesture.LASSO_ROTATE -> {
                rotateStartAngle = angleDeg(toPageX(x) - lassoBounds.centerX(), toPageY(y) - lassoBounds.centerY())
            }
            else -> Unit
        }
        // The ink is drawn live (transformed) instead of from the page layer.
        renderer.hiddenStrokeIds = lassoIds
        invalidateBase()
        return true
    }

    private fun moveLasso(x: Float, y: Float) {
        val px = toPageX(x)
        val py = toPageY(y)
        when (gesture) {
            Gesture.LASSO_MOVE -> lassoMatrix.setTranslate(px - toPageX(downX), py - toPageY(downY))
            Gesture.LASSO_SCALE -> {
                val f = (hypot(px - lassoAnchorX, py - lassoAnchorY) / lassoStartDist).coerceIn(0.1f, 10f)
                lassoMatrix.setScale(f, f, lassoAnchorX, lassoAnchorY)
            }
            Gesture.LASSO_ROTATE -> {
                val cx = lassoStartBounds.centerX()
                val cy = lassoStartBounds.centerY()
                val a = Geometry.snapRotation(angleDeg(px - cx, py - cy) - rotateStartAngle)
                lassoMatrix.setRotate(a, cx, cy)
            }
            else -> Unit
        }
    }

    /** Finish a lasso move/scale/rotate; [apply] writes the transform into the note. */
    private fun endLassoTransform(apply: Boolean) {
        val d = document
        renderer.hiddenStrokeIds = emptySet()
        if (apply && d != null && !lassoMatrix.isIdentity) {
            val v = FloatArray(9)
            lassoMatrix.getValues(v)
            val moved = HashMap<String, Stroke>()
            for (ls in lassoStrokes) {
                val t = InkEdit.transform(
                    ls.page, v[Matrix.MSCALE_X], v[Matrix.MSKEW_Y], v[Matrix.MSKEW_X], v[Matrix.MSCALE_Y],
                    v[Matrix.MTRANS_X], v[Matrix.MTRANS_Y],
                )
                // Ink that lands on a pinned picture belongs to it again.
                moved[ls.id] = Geometry.anchorIfOnPinnedImage(t, d.images)
            }
            for (i in d.strokes.indices) moved[d.strokes[i].id]?.let { d.strokes[i] = it }
            selectLasso(d, lassoIds)
            changed()
        } else {
            lassoMatrix.reset()
            invalidateBase()
        }
    }

    // ------------------------------------------------------------------ links

    /** The link pressed at the start of this touch (opened on lift, or its menu on a long press). */
    private var linkDown: LinkHit? = null
    private var linkLongFired = false
    private val linkLongPress = Runnable {
        val hit = linkDown ?: return@Runnable
        linkLongFired = true
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        listener?.onLinkTap(hit, long = true)
    }

    private val linkBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = com.inknotes.app.text.RichText.LINK_COLOR }
    private val linkBadgeMissingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = com.inknotes.app.text.RichText.MISSING_LINK_COLOR }
    private val iconLink = icon(R.drawable.ic_link)
    private val linkBadgeRadius = 11f * density
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xFF, 0xD5, 0x4F) }
    private var flashRect: RectF? = null
    private var flashStart = 0L

    private fun cancelLinkPress() {
        removeCallbacks(linkLongPress)
        if (!linkLongFired) linkDown = null
    }

    /**
     * Links open with a tap when the touch can't write: the move or select tool, or a finger
     * while "draw with stylus only" is on. (With the pen, the chain badge on linked handwriting
     * still works, see [inkBadgeAt].)
     */
    private fun armLink(ev: MotionEvent, d: NoteDocument) {
        linkLongFired = false
        if (gesture == Gesture.LINK_BADGE) {
            postDelayed(linkLongPress, ViewConfiguration.getLongPressTimeout().toLong())
            return
        }
        linkDown = null
        if (audioTapMode || textEditing || crop != null) return
        val finger = !activeIsStylus && stylusOnly
        val ok = when (gesture) {
            Gesture.PAN -> tool == Tool.PAN || tool == Tool.SELECT || finger
            Gesture.SELECT_TAP -> true
            Gesture.MOVE_ITEM -> activeObj is TextItem && (tool == Tool.SELECT || finger)
            else -> false
        }
        if (!ok) return
        val x = ev.getX(0)
        val y = ev.getY(0)
        linkDown = linkAt(toPageX(x), toPageY(y), d)?.copy(screenX = x, screenY = y) ?: return
        postDelayed(linkLongPress, ViewConfiguration.getLongPressTimeout().toLong())
    }

    /** The link (text or handwriting) at a page point. */
    private fun linkAt(px: Float, py: Float, d: NoteDocument): LinkHit? {
        textAt(px, py, d)?.let { (t, off) ->
            val sp = com.inknotes.app.model.Links.at(t, off)
            if (sp != null) {
                // Past the end of a line isn't on the link.
                val layout = renderer.textLayout(t)
                val lx = local(t, px, py)[0]
                val line = layout.getLineForOffset(off)
                if (lx <= layout.getLineRight(line) + 6f / scale) return LinkHit(sp.value, t.id, sp.start, sp.end, null, 0f, 0f)
            }
        }
        val pad = 6f / scale
        for (l in d.inkLinks.asReversed()) {
            val b = inkLinkBounds(d, l) ?: continue
            if (px >= b.left - pad && px <= b.right + pad && py >= b.top - pad && py <= b.bottom + pad) {
                return LinkHit(l.link, null, 0, 0, l.id, 0f, 0f)
            }
        }
        return null
    }

    /** Page-space area of a link's handwriting (null when none of it is left). */
    private fun inkLinkBounds(d: NoteDocument, l: com.inknotes.app.model.InkLink): RectF? = strokeBounds(d, l.strokes)

    private fun strokeBounds(d: NoteDocument, ids: Collection<String>): RectF? {
        var r: RectF? = null
        for (s in d.strokes) {
            if (s.id !in ids) continue
            val ls = pageCopy(d, s) ?: continue
            val b = ls.page.bounds
            val half = ls.page.width / 2f
            val sr = RectF(b[0] - half, b[1] - half, b[2] + half, b[3] + half)
            if (r == null) r = sr else r.union(sr)
        }
        return r
    }

    /** Screen centre of a link's chain badge: just outside the top-right corner of its ink. */
    private fun inkBadgeScreen(b: RectF): FloatArray =
        floatArrayOf(toScreenX(b.right) + linkBadgeRadius * 0.6f, toScreenY(b.top) - linkBadgeRadius * 0.6f)

    private fun inkBadgeAt(x: Float, y: Float, d: NoteDocument): LinkHit? {
        if (d.inkLinks.isEmpty() || textEditing || crop != null) return null
        for (l in d.inkLinks.asReversed()) {
            val b = inkLinkBounds(d, l) ?: continue
            val c = inkBadgeScreen(b)
            if (hypot(x - c[0], y - c[1]) <= linkBadgeRadius + 8f * density) return LinkHit(l.link, null, 0, 0, l.id, x, y)
        }
        return null
    }

    private fun drawLinkOverlay(canvas: Canvas, d: NoteDocument) {
        if (renderer.hiddenStrokeIds.isEmpty()) {
            val missing = com.inknotes.app.text.RichText.missingTargets
            for (l in d.inkLinks) {
                val b = inkLinkBounds(d, l) ?: continue
                val c = inkBadgeScreen(b)
                val gone = com.inknotes.app.model.NoteLink.parse(l.link)?.targetId in missing
                canvas.drawCircle(c[0], c[1], linkBadgeRadius, if (gone) linkBadgeMissingPaint else linkBadgePaint)
                drawIcon(canvas, iconLink, c[0], c[1], linkBadgeRadius * 0.62f)
            }
        }
        val f = flashRect ?: return
        val t = (SystemClock.uptimeMillis() - flashStart) / FLASH_MS.toFloat()
        if (t >= 1f) { flashRect = null; return }
        // Fade in quickly, then out.
        val a = if (t < 0.15f) t / 0.15f else 1f - (t - 0.15f) / 0.85f
        flashPaint.alpha = (a * 110).toInt().coerceIn(0, 255)
        val pad = 4f
        val r = 6f * density
        canvas.drawRoundRect(
            toScreenX(f.left - pad), toScreenY(f.top - pad), toScreenX(f.right + pad), toScreenY(f.bottom + pad),
            r, r, flashPaint,
        )
        postInvalidateOnAnimation()
    }

    /** Scroll to a link's place and flash it briefly. */
    fun reveal(spot: com.inknotes.app.model.LinkSpot) {
        val d = document ?: return
        val rect: RectF = when (spot) {
            is com.inknotes.app.model.LinkSpot.Text -> {
                val t = d.text(spot.textId) ?: return
                val layout = renderer.textLayout(t)
                val n = t.text.length
                val s = spot.start.coerceIn(0, n)
                val e = spot.end.coerceIn(s, n)
                val l0 = layout.getLineForOffset(s)
                val l1 = layout.getLineForOffset(if (e > s) e - 1 else e)
                val (left, right) = if (l0 == l1 && e > s) {
                    layout.getPrimaryHorizontal(s) to layout.getPrimaryHorizontal(e).let { if (it <= layout.getPrimaryHorizontal(s)) layout.getLineRight(l1) else it }
                } else layout.getLineLeft(l0).coerceAtMost(0f) to layout.width.toFloat()
                RectF(t.x + left, t.y + layout.getLineTop(l0), t.x + right, t.y + layout.getLineBottom(l1))
            }
            is com.inknotes.app.model.LinkSpot.Ink -> strokeBounds(d, spot.strokes) ?: return
            is com.inknotes.app.model.LinkSpot.Area -> RectF(spot.left, spot.top, spot.right, spot.bottom)
            is com.inknotes.app.model.LinkSpot.Page -> {
                if (!d.layout.isPaged) return
                val top = d.layout.pageTop(spot.index)
                RectF(0f, top, d.layout.width, top + d.layout.height)
            }
        }
        if (width == 0 || height == 0) {
            post { reveal(spot) }
            return
        }
        val m = 24f * density
        tx = if (rect.width() * scale <= width - 2 * m) width / 2f - rect.centerX() * scale else m - rect.left * scale
        ty = if (spot is com.inknotes.app.model.LinkSpot.Page) m - rect.top * scale
        else if (rect.height() * scale <= height * 0.6f) height * 0.3f - rect.top * scale else m - rect.top * scale
        clampTransform()
        invalidateBase()
        if (spot !is com.inknotes.app.model.LinkSpot.Page) {
            flashRect = rect
            flashStart = SystemClock.uptimeMillis()
        }
        invalidate()
    }

    /** The lassoed strokes, in note order. */
    fun lassoStrokeIds(): List<String> = lassoIds.toList()

    /** The link the lassoed handwriting already has, if any. */
    fun lassoInkLink(): com.inknotes.app.model.InkLink? {
        val d = document ?: return null
        return lassoIds.firstNotNullOfOrNull { com.inknotes.app.model.Links.inkLinkOf(d, it) }
    }

    /** Make the lassoed handwriting a link to [uri] (null: no longer a link). Undoable. */
    fun linkLassoInk(uri: String?): Boolean {
        val d = document ?: return false
        val ids = lassoIds.toList()
        if (ids.isEmpty()) return false
        pushUndo()
        val it = d.inkLinks.listIterator()
        while (it.hasNext()) {
            val l = it.next()
            val keep = l.strokes.filter { s -> s !in lassoIds }
            if (keep.isEmpty()) it.remove() else if (keep.size != l.strokes.size) it.set(l.copy(strokes = keep))
        }
        if (uri != null) d.inkLinks += com.inknotes.app.model.InkLink(com.inknotes.app.model.newId(), ids, uri)
        changed(rebuildBase = false)
        return true
    }

    /** Point ink link [id] somewhere else ([uri]) or remove it (null). Undoable. */
    fun setInkLink(id: String, uri: String?) {
        val d = document ?: return
        val i = d.inkLinks.indexOfFirst { it.id == id }
        if (i < 0) return
        pushUndo()
        if (uri == null) d.inkLinks.removeAt(i) else d.inkLinks[i] = d.inkLinks[i].copy(link = uri)
        changed(rebuildBase = false)
    }

    /** Link words [start, end) of text box [textId] to [uri] (null: remove the link). Undoable. */
    fun setTextLink(textId: String, start: Int, end: Int, uri: String?) {
        val t = document?.text(textId) ?: return
        restyleText(t, com.inknotes.app.model.Links.setLink(t.spans, start, end, uri))
    }

    /** Page-space bounds of the lassoed ink. */
    fun lassoLinkBounds(): FloatArray = floatArrayOf(lassoBounds.left, lassoBounds.top, lassoBounds.right, lassoBounds.bottom)

    /** The sheet in the upper part of the screen (0 on the infinite canvas). */
    fun currentPageIndex(): Int = document?.layout?.pageIndexAt(toPageY(height * 0.3f)) ?: 0

    /** The part of the page on screen, [left, top, right, bottom]. */
    fun visiblePageArea(): FloatArray = floatArrayOf(toPageX(0f), toPageY(0f), toPageX(width.toFloat()), toPageY(height.toFloat()))

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        baseBitmap?.recycle()
        baseBitmap = null
        baseCanvas = null
    }

    companion object {
        private const val MAX_UNDO = 100
        /** How long the place a link opened at stays lit. */
        private const val FLASH_MS = 1600L
        /** How far a duplicate sits from its original (page units). */
        private const val DUPLICATE_OFFSET = 24f
        /** Extra reach around a checklist box for taps (screen pixels). */
        private const val CHECKBOX_SLOP_PX = 10f
        /** Reach of a tap on ink in listening mode (dp). */
        private const val AUDIO_TAP_RADIUS_DP = 16f
        /** Hold the pen this long at the end of a stroke to snap it to a shape. */
        private const val HOLD_TO_SNAP_MS = 550L
        /** Points at the end of a stroke that smoothing can still move. */
        private const val SETTLE_POINTS = 6
        /** Most predicted points drawn ahead of a stylus. */
        private const val MAX_PREDICTED = 8
        /** Movement (dp) that still counts as holding still. */
        private const val HOLD_SLOP_DP = 4f
        const val MIN_OBJECT_SIZE = 40f
        const val MAX_OBJECT_SIZE = 6000f
        /** Room below the last sheet for its page number. */
        private const val LABEL_ROOM = 40f
        private val ACCENT = Color.rgb(0x1E, 0x88, 0xE5)
        private val FULL_UNIT = floatArrayOf(0f, 0f, 1f, 1f)
        /** How visible the cut-away parts are while choosing a crop. */
        private const val CROP_DIM_ALPHA = 80
    }
}
