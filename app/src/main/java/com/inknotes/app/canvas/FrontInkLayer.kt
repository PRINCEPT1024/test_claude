package com.inknotes.app.canvas

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RectF
import android.os.Build
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.annotation.RequiresApi
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import com.inknotes.app.model.StrokeTool

/**
 * Low-latency pen: the line being written is drawn straight into the buffer the screen is
 * showing ("front-buffered rendering", androidx.graphics), instead of waiting for the next
 * frame to be composed, which takes one to three frames off the delay behind the pen.
 *
 * It is a see-through layer on top of the note ([surface], the same size as the canvas) that
 * only ever holds the stroke in progress, drawn with the app's own pens so nothing changes
 * when the pen lifts: the canvas then draws the finished stroke as usual, and this layer is
 * hidden once that frame is on screen. Only the part of the line that changed is redrawn each
 * time (the tail and the predicted bit), so the rest never flickers.
 */
// Only made on Android 10+ (its constructor requires it), so its methods may use that API.
@SuppressLint("NewApi")
class FrontInkLayer @RequiresApi(Build.VERSION_CODES.Q) constructor(container: ViewGroup, index: Int) {

    /** What to draw: the stroke so far (page units) and how the page is placed on screen. */
    class Frame(
        val tool: StrokeTool,
        val color: Int,
        val width: Float,
        val points: FloatArray,
        val count: Int,
        val tx: Float,
        val ty: Float,
        val scale: Float,
        /** The part of the layer to redraw (view pixels). */
        val dirty: RectF,
    )

    val surface = SurfaceView(container.context).apply {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        isClickable = false
        isFocusable = false
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** A renderer of its own: drawing happens on the layer's thread, not the UI thread. */
    private val painter = NoteRenderer()

    private val callback = object : CanvasFrontBufferedRenderer.Callback<Frame> {
        override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: Frame) {
            canvas.save()
            canvas.clipRect(param.dirty)
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            canvas.translate(param.tx, param.ty)
            canvas.scale(param.scale, param.scale)
            painter.drawInk(canvas, param.tool, param.color, param.width, param.points, param.count)
            canvas.restore()
        }

        override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<Frame>) {
            // Finished strokes are drawn by the canvas underneath; this layer stays empty.
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        }
    }

    private var renderer: CanvasFrontBufferedRenderer<Frame>? = null

    /** False if the phone couldn't set it up; the canvas then draws the line itself. */
    val ready: Boolean get() = renderer?.isValid() == true && surface.holder.surface?.isValid == true

    /** Something is showing (from [draw] until [hide]). */
    var showing = false
        private set

    init {
        container.addView(surface, index, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        renderer = runCatching { CanvasFrontBufferedRenderer(surface, callback) }.getOrNull()
    }

    fun draw(frame: Frame) {
        val r = renderer ?: return
        if (!r.isValid()) return
        runCatching { r.renderFrontBufferedLayer(frame) }
        showing = true
    }

    /** Hide and wipe the layer (the canvas shows the stroke now, or it was cancelled). */
    fun hide() {
        if (!showing) return
        showing = false
        runCatching { renderer?.cancel() }
    }

    fun release() {
        showing = false
        runCatching { renderer?.release(true) }
        renderer = null
        (surface.parent as? ViewGroup)?.removeView(surface)
    }
}
