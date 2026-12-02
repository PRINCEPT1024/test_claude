package com.inknotes.app.canvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import com.inknotes.app.R
import com.inknotes.app.model.Geometry
import com.inknotes.app.model.ImageItem
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.Stroke
import com.inknotes.app.model.StrokeTool
import com.inknotes.app.model.TextItem
import com.inknotes.app.model.TextSpan
import com.inknotes.app.model.newId
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class Tool { SELECT, PEN, HIGHLIGHTER, ERASER, TEXT }

/**
 * Infinite, zoomable note page that accepts ink (stylus or finger), typed text and pictures.
 *
 * Pictures:
 *  - Unpinned pictures float above the page. Drag to move, drag the corner handle or pinch
 *    with two fingers to resize. Tap the pin button to pin.
 *  - Pinned pictures become part of the page: any tool works over them, so you can write
 *    and highlight on top. Ink that lies entirely on a pinned picture is attached to it and
 *    travels with it if it is unpinned and moved later. Tap the small pin badge to unpin.
 *
 * Gestures: two fingers always pan/zoom the page (or resize the picture they started on).
 * With [stylusOnly] on, a single finger pans and only the stylus draws (palm rejection).
 */
class NoteCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    interface Listener {
        /** Text tool tapped: edit [existing], or create a new box at (pageX, pageY). */
        fun onTextRequested(existing: TextItem?, pageX: Float, pageY: Float)
        fun onDocumentChanged()
        fun onHistoryChanged(canUndo: Boolean, canRedo: Boolean)
        fun onStylusDetected()
        fun onLayoutChanged(layout: PageLayout) {}
        /** The user tapped the canvas outside the text box being edited. */
        fun onTextTapOutside() {}
        /** Zoom or scroll position changed (the text editor follows it). */
        fun onViewportChanged() {}
    }

    var listener: Listener? = null
    var bitmapProvider: BitmapProvider = BitmapProvider { null }

    var document: NoteDocument? = null
        set(value) {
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
            field = value
            if (value != Tool.SELECT && document?.text(selectedId) != null) selectedId = null
            invalidate()
        }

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
        val contentH = (layout.pageTop(pageCount - 1) + layout.height + LayoutGapForLabel) * scale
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

    /** Page-space bounds of the open text editor, outlined on screen. */
    var editBox: RectF? = null
        set(value) { field = value; invalidate() }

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
    private val tmpRect = RectF()
    private val tmpRect2 = RectF()

    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(0x1E, 0x88, 0xE5)
        strokeWidth = 2f * density
        pathEffect = DashPathEffect(floatArrayOf(8f * density, 5f * density), 0f)
    }
    private val buttonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x1E, 0x88, 0xE5) }
    private val dangerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xE5, 0x39, 0x35) }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(0xCC, 0x37, 0x47, 0x4F) }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 2f * density
    }
    private val eraserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.GRAY; strokeWidth = 1.5f * density
    }

    private val iconPin = icon(R.drawable.ic_pin)
    private val iconDelete = icon(R.drawable.ic_close)
    private val iconEdit = icon(R.drawable.ic_edit)
    private val iconResize = icon(R.drawable.ic_resize)

    private fun icon(res: Int): Drawable = ContextCompat.getDrawable(context, res)!!.mutate().apply { setTint(Color.WHITE) }

    private val buttonRadius = 16f * density
    private val buttonTouchRadius = 26f * density
    private val badgeRadius = 13f * density

    // ------------------------------------------------------------------ selection & history

    /** Id of the selected unpinned image or text box. */
    private var selectedId: String? = null

    private class Snapshot(
        val strokes: List<Stroke>,
        val images: List<ImageItem>,
        val texts: List<TextItem>,
        val layout: PageLayout,
    )

    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()

    private fun snapshot(): Snapshot {
        val d = document!!
        return Snapshot(d.strokes.toList(), d.images.map { it.copy() }, d.texts.map { it.copy() }, d.layout)
    }

    private fun pushUndo(s: Snapshot = snapshot()) {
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
        val layoutChanged = d.layout != s.layout
        d.layout = s.layout
        if (d.image(selectedId)?.pinned != false && d.text(selectedId) == null) selectedId = null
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
        redoStack.addLast(snapshot())
        restore(undoStack.removeLast())
    }

    fun redo() {
        if (redoStack.isEmpty() || document == null) return
        cancelGesture()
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

    /** Insert a picture centred in the current viewport, unpinned and selected. */
    fun addImage(fileName: String, pixelWidth: Int, pixelHeight: Int) {
        val d = document ?: return
        pushUndo()
        var (cx, cy) = viewportCenter()
        var w = min(viewportPageWidth() * 0.6f, max(pixelWidth / density, 120f))
        val layout = d.layout
        if (layout.isPaged) {
            w = min(w, layout.width - 2 * PageLayout.PAGE_MARGIN)
            val page = layout.pageIndexAt(cy).coerceIn(0, pageCount - 1)
            cx = cx.coerceIn(w / 2f, layout.width - w / 2f)
            cy = cy.coerceIn(layout.pageTop(page) + PageLayout.PAGE_MARGIN, layout.pageTop(page) + layout.height)
        }
        var h = w * pixelHeight / max(1, pixelWidth)
        if (layout.isPaged && h > layout.height - 2 * PageLayout.PAGE_MARGIN) {
            h = layout.height - 2 * PageLayout.PAGE_MARGIN
            w = h * max(1, pixelWidth) / max(1, pixelHeight)
        }
        if (layout.isPaged) {
            val page = layout.pageIndexAt(cy).coerceIn(0, pageCount - 1)
            cy = cy.coerceIn(layout.pageTop(page) + h / 2f, layout.pageTop(page) + layout.height - h / 2f)
        }
        val img = ImageItem(newId(), fileName, cx - w / 2f, cy - h / 2f, w, h, pinned = false)
        d.images += img
        selectedId = img.id
        changed(rebuildBase = false)
    }

    /**
     * Save the result of on-canvas editing: creates a new box ([existingId] null), updates an
     * existing one, or deletes it when [text] is blank. Undoable; no-op when nothing changed.
     */
    fun commitTextBox(
        existingId: String?, x: Float, y: Float, width: Float,
        text: String, spans: List<TextSpan>, baseSize: Float, baseColor: Int,
    ) {
        val d = document ?: return
        val existing = d.text(existingId)
        if (existing == null && text.isBlank()) return
        if (existing != null && existing.text == text && existing.spans == spans && existing.width == width) return
        pushUndo()
        if (existing != null) {
            if (text.isBlank()) {
                d.texts.remove(existing)
                if (selectedId == existing.id) selectedId = null
            } else {
                existing.text = text
                existing.spans = spans
                existing.width = width
            }
        } else {
            d.texts += TextItem(newId(), x, y, width, text, baseColor, baseSize, spans)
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

    private fun setPinned(img: ImageItem, pinned: Boolean) {
        pushUndo()
        img.pinned = pinned
        // Keep z-order intuitive: newly pinned pictures go on top of other pinned ones,
        // newly unpinned ones float on top of everything.
        document!!.images.remove(img)
        document!!.images.add(img)
        selectedId = if (pinned) null else img.id
        changed()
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
            canvas.drawColor(renderer.paperColor); return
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
        if (gesture == Gesture.DRAW && liveCount > 0) {
            val t = if (tool == Tool.HIGHLIGHTER) StrokeTool.HIGHLIGHTER else StrokeTool.PEN
            renderer.drawInk(canvas, t, liveColor, liveWidth, livePoints, liveCount)
        }
        canvas.restore()

        drawOverlay(canvas, d)
    }

    private fun drawPageLayerTo(canvas: Canvas, d: NoteDocument) {
        canvas.save()
        canvas.translate(tx, ty)
        canvas.scale(scale, scale)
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

    private fun screenRect(img: ImageItem, out: RectF): RectF {
        out.set(toScreenX(img.x), toScreenY(img.y), toScreenX(img.x + img.width), toScreenY(img.y + img.height))
        return out
    }

    private fun screenRect(t: TextItem, out: RectF): RectF {
        renderer.textBounds(t, out)
        out.set(toScreenX(out.left), toScreenY(out.top), toScreenX(out.right), toScreenY(out.bottom))
        return out
    }

    private fun drawOverlay(canvas: Canvas, d: NoteDocument) {
        // Pin badges on pinned pictures (tap to unpin).
        for (img in d.images) {
            if (!img.pinned) continue
            val r = screenRect(img, tmpRect)
            if (r.width() < badgeRadius * 4 || r.height() < badgeRadius * 4) continue
            val (bx, by) = badgeCenter(r)
            canvas.drawCircle(bx, by, badgeRadius, badgePaint)
            drawIcon(canvas, iconPin, bx, by, badgeRadius * 0.62f)
        }

        d.image(selectedId)?.takeIf { !it.pinned }?.let { img ->
            val r = screenRect(img, tmpRect)
            canvas.drawRect(r, selectionPaint)
            drawButton(canvas, r.left, r.top, dangerPaint, iconDelete)
            drawButton(canvas, r.right, r.top, buttonPaint, iconPin)
            drawButton(canvas, r.right, r.bottom, buttonPaint, iconResize)
        }
        d.text(selectedId)?.let { t ->
            val r = screenRect(t, tmpRect)
            r.inset(-6f * density, -6f * density)
            canvas.drawRect(r, selectionPaint)
            drawButton(canvas, r.left, r.top, dangerPaint, iconDelete)
            drawButton(canvas, r.right, r.top, buttonPaint, iconEdit)
        }

        editBox?.let { b ->
            tmpRect.set(toScreenX(b.left), toScreenY(b.top), toScreenX(b.right), toScreenY(b.bottom))
            tmpRect.inset(-6f * density, -4f * density)
            canvas.drawRect(tmpRect, selectionPaint)
        }

        if (gesture == Gesture.ERASE && eraserVisible) {
            canvas.drawCircle(lastX, lastY, eraserRadius * scale, eraserPaint)
        }
    }

    private fun badgeCenter(r: RectF) = (r.right - badgeRadius - 6f * density) to (r.top + badgeRadius + 6f * density)

    private fun drawButton(canvas: Canvas, cx: Float, cy: Float, fill: Paint, icon: Drawable) {
        canvas.drawCircle(cx, cy, buttonRadius, fill)
        canvas.drawCircle(cx, cy, buttonRadius, ringPaint)
        drawIcon(canvas, icon, cx, cy, buttonRadius * 0.6f)
    }

    private fun drawIcon(canvas: Canvas, icon: Drawable, cx: Float, cy: Float, half: Float) {
        icon.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
        icon.draw(canvas)
    }

    // ------------------------------------------------------------------ input

    private enum class Gesture { NONE, DRAW, ERASE, PAN, PINCH, MOVE_ITEM, RESIZE_ITEM, PINCH_ITEM, BUTTON, TEXT_TAP, SELECT_TAP }
    private enum class Button { DELETE, PIN, EDIT_TEXT, UNPIN_BADGE }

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
    private var drawingWithStylus = false
    private var activeIsStylus = false
    private var eraserVisible = false
    private var stylusSeen = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    /** Contacts wider than ~20 mm are treated as a palm (when the device reports size). */
    private val palmSizePx = resources.displayMetrics.xdpi * 0.8f

    // Item being manipulated + the undo snapshot taken before the gesture started.
    private var activeImage: ImageItem? = null
    private var activeText: TextItem? = null
    private var pendingSnapshot: Snapshot? = null
    private var gestureModified = false
    private var pressedButton: Button? = null
    private var pressedButtonX = 0f
    private var pressedButtonY = 0f
    private var resizeAnchorX = 0f
    private var resizeAnchorY = 0f

    // Live stroke buffer (page coordinates, packed x,y,p).
    private var livePoints = FloatArray(3 * 256)
    private var liveCount = 0
    private var liveColor = 0
    private var liveWidth = 0f

    // Erase session snapshot (pushed on first actual erase).
    private var eraseSnapshot: Snapshot? = null

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val d = document ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> onDown(event, d, 0)
            MotionEvent.ACTION_POINTER_DOWN -> onPointerDown(event, d)
            MotionEvent.ACTION_MOVE -> onMove(event, d)
            MotionEvent.ACTION_POINTER_UP -> onPointerUp(event, d)
            MotionEvent.ACTION_UP -> finishGesture(event.x, event.y, d)
            MotionEvent.ACTION_CANCEL -> cancelGesture()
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
        activeImage = null
        activeText = null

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

        val stylusErases = toolType == MotionEvent.TOOL_TYPE_ERASER ||
            (isStylus && (ev.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0)

        // 0. While the text editor is open, a tap elsewhere closes it (drags still pan/zoom).
        if (textEditing) {
            gesture = Gesture.TEXT_TAP
            return
        }

        // 1. Controls on the current selection.
        if (hitSelectionControls(x, y, d)) return

        // 2. Pin badge on a pinned picture -> unpin on tap.
        for (i in d.images.indices.reversed()) {
            val img = d.images[i]
            if (!img.pinned) continue
            val r = screenRect(img, tmpRect)
            if (r.width() < badgeRadius * 4 || r.height() < badgeRadius * 4) continue
            val (bx, by) = badgeCenter(r)
            if (hypot(x - bx, y - by) <= badgeRadius + 8f * density) {
                startButton(Button.UNPIN_BADGE, x, y)
                activeImage = img
                return
            }
        }

        val px = toPageX(x)
        val py = toPageY(y)

        // 3. Unpinned pictures float on top and grab the touch in any tool.
        //    (Eraser input skips this so erasing near a picture never drags it.)
        if (!stylusErases && tool != Tool.ERASER) {
            for (i in d.images.indices.reversed()) {
                val img = d.images[i]
                if (!img.pinned && img.contains(px, py)) {
                    selectedId = img.id
                    activeImage = img
                    pendingSnapshot = snapshot()
                    gesture = Gesture.MOVE_ITEM
                    invalidate()
                    return
                }
            }
        }

        // 4. Select tool: grab text boxes, otherwise pan.
        if (tool == Tool.SELECT && !stylusErases) {
            val t = hitText(px, py, d)
            if (t != null) {
                selectedId = t.id
                activeText = t
                pendingSnapshot = snapshot()
                gesture = Gesture.MOVE_ITEM
            } else {
                gesture = Gesture.SELECT_TAP
            }
            invalidate()
            return
        }

        if (selectedId != null) {
            selectedId = null
            invalidate()
        }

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
                invalidate()
            }
            else -> gesture = Gesture.PAN
        }
    }

    private fun hitSelectionControls(x: Float, y: Float, d: NoteDocument): Boolean {
        d.image(selectedId)?.takeIf { !it.pinned }?.let { img ->
            val r = screenRect(img, tmpRect)
            when {
                near(x, y, r.left, r.top) -> { startButton(Button.DELETE, x, y); return true }
                near(x, y, r.right, r.top) -> { activeImage = img; startButton(Button.PIN, x, y); return true }
                near(x, y, r.right, r.bottom) -> {
                    activeImage = img
                    pendingSnapshot = snapshot()
                    resizeAnchorX = img.x
                    resizeAnchorY = img.y
                    gesture = Gesture.RESIZE_ITEM
                    return true
                }
            }
        }
        d.text(selectedId)?.let { t ->
            val r = screenRect(t, tmpRect)
            r.inset(-6f * density, -6f * density)
            when {
                near(x, y, r.left, r.top) -> { startButton(Button.DELETE, x, y); return true }
                near(x, y, r.right, r.top) -> { activeText = t; startButton(Button.EDIT_TEXT, x, y); return true }
            }
        }
        return false
    }

    private fun near(x: Float, y: Float, cx: Float, cy: Float) = hypot(x - cx, y - cy) <= buttonTouchRadius

    private fun startButton(b: Button, x: Float, y: Float) {
        gesture = Gesture.BUTTON
        pressedButton = b
        pressedButtonX = x
        pressedButtonY = y
    }

    private fun hitText(px: Float, py: Float, d: NoteDocument): TextItem? {
        for (i in d.texts.indices.reversed()) {
            val t = d.texts[i]
            renderer.textBounds(t, tmpRect2)
            tmpRect2.inset(-8f, -8f)
            if (tmpRect2.contains(px, py)) return t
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
                // A stylus is writing: ignore the palm/fingers.
                if (drawingWithStylus) return
                // A finger stroke that just started becomes a pinch instead.
                if (SystemClock.uptimeMillis() - downTime < 250 || liveCount < 6) {
                    liveCount = 0
                    beginPinch(ev, Gesture.PINCH)
                }
            }
            Gesture.ERASE -> if (!isStylusEvent(ev)) {
                eraserVisible = false
                finishErase()
                beginPinch(ev, Gesture.PINCH)
            }
            Gesture.MOVE_ITEM -> if (activeImage != null) beginPinch(ev, Gesture.PINCH_ITEM) else beginPinch(ev, Gesture.PINCH)
            Gesture.PAN, Gesture.TEXT_TAP, Gesture.SELECT_TAP, Gesture.NONE, Gesture.BUTTON -> beginPinch(ev, Gesture.PINCH)
            Gesture.PINCH, Gesture.PINCH_ITEM -> resetPinchTracking(ev, -1)
            Gesture.RESIZE_ITEM -> Unit
        }
    }

    private fun isStylusEvent(ev: MotionEvent): Boolean {
        val t = ev.getToolType(0)
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
    }

    private fun beginPinch(ev: MotionEvent, g: Gesture) {
        gesture = g
        pressedButton = null
        if (g == Gesture.PINCH) liveTransform = true
        resetPinchTracking(ev, -1)
        invalidate()
    }

    private fun resetPinchTracking(ev: MotionEvent, excludeIndex: Int) {
        val f = focusAndSpan(ev, excludeIndex) ?: return
        lastFocusX = f[0]; lastFocusY = f[1]; lastSpan = f[2]
    }

    private fun focusAndSpan(ev: MotionEvent, excludeIndex: Int): FloatArray? {
        var a = -1
        var b = -1
        for (i in 0 until ev.pointerCount) {
            if (i == excludeIndex) continue
            if (a < 0) a = i else { b = i; break }
        }
        if (a < 0 || b < 0) return null
        val ax = ev.getX(a); val ay = ev.getY(a)
        val bx = ev.getX(b); val by = ev.getY(b)
        return floatArrayOf((ax + bx) / 2f, (ay + by) / 2f, hypot(ax - bx, ay - by))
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
                    if (gesture == Gesture.PINCH_ITEM) {
                        gesture = Gesture.MOVE_ITEM
                    } else {
                        gesture = Gesture.PAN
                    }
                }
            }
            Gesture.PAN, Gesture.SELECT_TAP -> {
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
        when (gesture) {
            Gesture.DRAW -> {
                val isStylus = drawingWithStylus
                for (h in 0 until ev.historySize) {
                    addLivePoint(
                        toPageX(ev.getHistoricalX(idx, h)), toPageY(ev.getHistoricalY(idx, h)),
                        pressureOf(ev, idx, isStylus, h),
                    )
                }
                addLivePoint(toPageX(x), toPageY(y), pressureOf(ev, idx, isStylus))
                invalidate()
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
            Gesture.SELECT_TAP, Gesture.TEXT_TAP -> {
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
                val f = focusAndSpan(ev, -1) ?: return
                val factor = if (lastSpan > 0f) f[2] / lastSpan else 1f
                zoomAround(f[0], f[1], factor)
                tx += f[0] - lastFocusX
                ty += f[1] - lastFocusY
                clampTransform()
                lastFocusX = f[0]; lastFocusY = f[1]; lastSpan = f[2]
                invalidate()
            }
            Gesture.PINCH_ITEM -> {
                val img = activeImage ?: return
                val f = focusAndSpan(ev, -1) ?: return
                val factor = if (lastSpan > 0f) f[2] / lastSpan else 1f
                markModified()
                Geometry.scaleImageAbout(img, factor, toPageX(f[0]), toPageY(f[1]), MIN_IMAGE_SIZE, MAX_IMAGE_SIZE)
                img.x += (f[0] - lastFocusX) / scale
                img.y += (f[1] - lastFocusY) / scale
                lastFocusX = f[0]; lastFocusY = f[1]; lastSpan = f[2]
                invalidate()
            }
            Gesture.MOVE_ITEM -> {
                if (!gestureModified && hypot(x - downX, y - downY) < touchSlop) return
                val dx = (x - lastX) / scale
                val dy = (y - lastY) / scale
                markModified()
                activeImage?.let { it.x += dx; it.y += dy; invalidate() }
                activeText?.let { it.x += dx; it.y += dy; invalidateBase() }
            }
            Gesture.RESIZE_ITEM -> {
                val img = activeImage ?: return
                markModified()
                // Keep the top-left corner fixed and preserve the aspect ratio.
                val aspect = img.aspect
                val wByX = toPageX(x) - resizeAnchorX
                val wByY = (toPageY(y) - resizeAnchorY) / aspect
                img.width = max(wByX, wByY).coerceIn(MIN_IMAGE_SIZE, MAX_IMAGE_SIZE)
                img.height = img.width * aspect
                invalidate()
            }
            Gesture.BUTTON, Gesture.NONE -> Unit
        }
        lastX = x
        lastY = y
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
        when (gesture) {
            Gesture.DRAW -> commitLiveStroke(d)
            Gesture.ERASE -> finishErase()
            Gesture.TEXT_TAP -> {
                if (textEditing) {
                    listener?.onTextTapOutside()
                } else {
                    val px = toPageX(x)
                    val py = toPageY(y)
                    listener?.onTextRequested(hitText(px, py, d), px, py)
                }
            }
            Gesture.BUTTON -> {
                val b = pressedButton
                if (b != null && hypot(x - pressedButtonX, y - pressedButtonY) < buttonTouchRadius) {
                    when (b) {
                        Button.DELETE -> deleteSelection()
                        Button.PIN -> activeImage?.let { setPinned(it, true) }
                        Button.UNPIN_BADGE -> activeImage?.let { setPinned(it, false) }
                        Button.EDIT_TEXT -> activeText?.let { listener?.onTextRequested(it, it.x, it.y) }
                    }
                }
            }
            Gesture.MOVE_ITEM, Gesture.RESIZE_ITEM, Gesture.PINCH_ITEM -> {
                if (gestureModified) changed(rebuildBase = activeText != null)
            }
            Gesture.SELECT_TAP -> {
                if (selectedId != null) { selectedId = null; invalidate() }
            }
            else -> Unit
        }
        endGesture()
    }

    private fun cancelGesture() {
        if (gesture == Gesture.ERASE) finishErase()
        if (gesture == Gesture.MOVE_ITEM || gesture == Gesture.RESIZE_ITEM || gesture == Gesture.PINCH_ITEM) {
            if (gestureModified) changed()
        }
        liveCount = 0
        endGesture()
    }

    private fun endGesture() {
        gesture = Gesture.NONE
        activeIsStylus = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        pressedButton = null
        activeImage = null
        activeText = null
        pendingSnapshot = null
        eraserVisible = false
        if (liveTransform) {
            liveTransform = false
            baseValid = false
        }
        invalidate()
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

    private fun commitLiveStroke(d: NoteDocument) {
        if (liveCount == 0) return
        val strokeTool = if (tool == Tool.HIGHLIGHTER) StrokeTool.HIGHLIGHTER else StrokeTool.PEN
        var stroke = Stroke(newId(), strokeTool, liveColor, liveWidth, livePoints.copyOf(liveCount * 3))
        stroke = Geometry.anchorIfOnPinnedImage(stroke, d.images)
        pushUndo()
        d.strokes += stroke
        liveCount = 0
        appendToBase(stroke)
        changed(rebuildBase = !baseValid)
    }

    private fun eraseAt(px: Float, py: Float, d: NoteDocument) {
        val r = eraserRadius
        val removed = d.strokes.removeAll { s ->
            val anchor = s.anchorId
            if (anchor == null) {
                Geometry.strokeHit(s, px, py, r)
            } else {
                val img = d.image(anchor)
                // Ink on a floating (unpinned) picture is protected while erasing.
                img != null && img.pinned &&
                    Geometry.strokeHit(s, (px - img.x) / img.width, (py - img.y) / img.width, r / img.width)
            }
        }
        if (removed) {
            eraseSnapshot?.let { pushUndo(it) }
            eraseSnapshot = null
            invalidateBase()
            listener?.onDocumentChanged()
        }
    }

    private fun finishErase() {
        eraseSnapshot = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        baseBitmap?.recycle()
        baseBitmap = null
        baseCanvas = null
    }

    companion object {
        private const val MAX_UNDO = 100
        const val MIN_IMAGE_SIZE = 40f
        const val MAX_IMAGE_SIZE = 6000f
        /** Room below the last sheet for its page number. */
        private const val LayoutGapForLabel = 40f
    }
}
