package com.inknotes.app.model

import java.util.UUID

fun newId(): String = UUID.randomUUID().toString()

enum class StrokeTool { PEN, HIGHLIGHTER }

enum class PageBackground { PLAIN, RULED, GRID, DOTS }

/**
 * An immutable ink stroke.
 *
 * [points] is packed as x0, y0, p0, x1, y1, p1, ... where p is pen pressure in 0..1.
 *
 * When [anchorId] is null the coordinates are page coordinates. When it names an image,
 * the stroke was written on top of that (pinned) image and its coordinates — and [width] —
 * are stored in the image's local space, normalised by the image width. That way the ink
 * follows the picture when it is later unpinned, moved or resized.
 */
class Stroke(
    val id: String,
    val tool: StrokeTool,
    val color: Int,
    val width: Float,
    val points: FloatArray,
    val anchorId: String? = null,
) {
    val pointCount: Int get() = points.size / 3

    /** True when every point has (almost) the same pressure, e.g. finger input. */
    val uniformPressure: Boolean by lazy {
        if (pointCount < 2) return@lazy true
        val p0 = points[2]
        var i = 5
        while (i < points.size) {
            if (kotlin.math.abs(points[i] - p0) > 0.02f) return@lazy false
            i += 3
        }
        true
    }

    /** Bounds of the point centres (not inflated by width): [left, top, right, bottom]. */
    val bounds: FloatArray by lazy { Geometry.pointBounds(points) }

    /** Cache slot for the renderer (an android.graphics.Path). */
    @Volatile
    var renderCache: Any? = null

    fun withAnchor(anchorId: String?, newPoints: FloatArray, newWidth: Float) =
        Stroke(id, tool, color, newWidth, newPoints, anchorId)
}

/** A picture placed on the page. Position/size are in page coordinates. */
data class ImageItem(
    val id: String,
    val fileName: String,
    var x: Float,
    var y: Float,
    var width: Float,
    var height: Float,
    var pinned: Boolean = false,
) {
    val aspect: Float get() = if (width == 0f) 1f else height / width
    fun contains(px: Float, py: Float) = px >= x && px <= x + width && py >= y && py <= y + height
    fun containsRect(l: Float, t: Float, r: Float, b: Float) =
        l >= x && t >= y && r <= x + width && b <= y + height
}

/** A typed text box. [width] is the wrap width in page units. */
data class TextItem(
    val id: String,
    var x: Float,
    var y: Float,
    var width: Float,
    var text: String,
    var color: Int,
    var size: Float,
)

class NoteDocument(
    val id: String,
    var title: String,
    val createdAt: Long,
    var updatedAt: Long,
    var background: PageBackground = PageBackground.RULED,
    val strokes: MutableList<Stroke> = mutableListOf(),
    val images: MutableList<ImageItem> = mutableListOf(),
    val texts: MutableList<TextItem> = mutableListOf(),
) {
    fun image(id: String?): ImageItem? = if (id == null) null else images.firstOrNull { it.id == id }
    fun text(id: String?): TextItem? = if (id == null) null else texts.firstOrNull { it.id == id }

    /** A copy that is safe to hand to a background thread (strokes are immutable). */
    fun snapshotCopy() = NoteDocument(
        id, title, createdAt, updatedAt, background,
        strokes.toMutableList(),
        images.mapTo(mutableListOf()) { it.copy() },
        texts.mapTo(mutableListOf()) { it.copy() },
    )

    val isEmpty: Boolean get() = strokes.isEmpty() && images.isEmpty() && texts.isEmpty()

    companion object {
        fun create(id: String = newId(), title: String = ""): NoteDocument {
            val now = System.currentTimeMillis()
            return NoteDocument(id, title, now, now)
        }
    }
}

data class NoteSummary(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val thumbnailPath: String?,
)
