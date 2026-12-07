package com.inknotes.app.model

import java.util.UUID

fun newId(): String = UUID.randomUUID().toString()

enum class StrokeTool { PEN, HIGHLIGHTER }

enum class PageBackground { PLAIN, RULED, GRID, DOTS }

/** Paper colours offered for a note's pages (opaque ARGB). */
object PaperColors {
    /** Warm off-white: the original paper. */
    const val DEFAULT = 0xFFFDFCF8.toInt()

    val ALL = intArrayOf(
        0xFFFFFFFF.toInt(), // white
        DEFAULT,            // cream
        0xFFFFF8E1.toInt(), // ivory
        0xFFFFF9C4.toInt(), // lemon
        0xFFFFF3E0.toInt(), // peach
        0xFFFCE4EC.toInt(), // blush
        0xFFF3E5F5.toInt(), // lavender
        0xFFE3F2FD.toInt(), // sky
        0xFFE0F7FA.toInt(), // aqua
        0xFFE8F5E9.toInt(), // mint
        0xFFF4ECD8.toInt(), // sepia
        0xFFEEEEEE.toInt(), // light grey
    )

    /** Only opaque colours are used (ink and pictures are drawn on top). */
    fun sanitize(color: Int): Int = color or 0xFF000000.toInt()
}

/**
 * How the note is laid out. [INFINITE] is an endless canvas; the others are fixed-size
 * sheets stacked vertically, like a document. Sizes are in page units, where
 * 96 units = 1 inch (so 1 unit = 0.75 PDF points).
 */
enum class PageLayout(val width: Float, val height: Float) {
    INFINITE(0f, 0f),
    A4_PORTRAIT(794f, 1123f),
    A4_LANDSCAPE(1123f, 794f),
    LETTER_PORTRAIT(816f, 1056f),
    LETTER_LANDSCAPE(1056f, 816f);

    val isPaged: Boolean get() = this != INFINITE

    /** Distance from one page's top edge to the next one's. */
    val pitch: Float get() = height + PAGE_GAP

    fun pageTop(index: Int): Float = index * pitch

    /** Page index for a y coordinate (may point into the gap below that page). */
    fun pageIndexAt(y: Float): Int = if (!isPaged || y < 0f) 0 else (y / pitch).toInt()

    /** Is the point on a sheet (not in a gap, not off the side)? */
    fun isOnPage(x: Float, y: Float): Boolean {
        if (!isPaged) return true
        if (x < 0f || x > width || y < 0f) return false
        return y - pageTop(pageIndexAt(y)) <= height
    }

    companion object {
        const val PAGE_GAP = 40f
        const val PAGE_MARGIN = 48f
        const val PT_PER_UNIT = 0.75f
    }
}

/**
 * An immutable ink stroke.
 *
 * [points] is packed as x0, y0, p0, x1, y1, p1, ... where p is pen pressure in 0..1.
 *
 * When [anchorId] is null the coordinates are page coordinates. When it names an image,
 * the stroke was written on top of that (pinned) image and is stored in the image's unit
 * square (x / width, y / height, width / sqrt(width × height)). That way the ink follows the
 * picture when it is later unpinned, moved, stretched or rotated.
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

/**
 * Something placed on the page that can float above it (unpinned: move, resize, rotate) or be
 * stuck to it (pinned: write over it). (x, y) is the top-left of the box before rotation;
 * [rotation] is in degrees, clockwise, about the box centre.
 */
interface PageObject {
    val id: String
    var x: Float
    var y: Float
    var rotation: Float
    var pinned: Boolean
}

/** A page object with a free width and height (pictures and shapes). */
interface BoxObject : PageObject {
    var width: Float
    var height: Float
    val aspect: Float get() = if (width == 0f) 1f else height / width
}

/**
 * A picture placed on the page. Position/size are in page coordinates. [crop] hides
 * everything outside it; the box (x, y, width, height) stays the full picture, so moving,
 * resizing and rotating work on the original frame.
 */
data class ImageItem(
    override val id: String,
    val fileName: String,
    override var x: Float,
    override var y: Float,
    override var width: Float,
    override var height: Float,
    override var pinned: Boolean = false,
    override var rotation: Float = 0f,
    var crop: CropMask? = null,
) : BoxObject

/** Basic shapes. Each one fills its box; lines run across the middle of the box. */
enum class ShapeKind {
    RECTANGLE, ROUNDED_RECT, ELLIPSE, TRIANGLE, RIGHT_TRIANGLE, DIAMOND,
    PARALLELOGRAM, PENTAGON, HEXAGON, STAR, LINE, ARROW;

    /** Lines and arrows have no inside: no fill, and the outline can't be turned off. */
    val isLine: Boolean get() = this == LINE || this == ARROW
}

enum class LineStyle { SOLID, DASHED, DOTTED }

/**
 * How a shape is drawn. The outline keeps its colour while switched off, so switching it
 * back on restores it. [fillColor] 0 means no fill. [outlineWidth] is in page units.
 */
data class ShapeStyle(
    val outline: Boolean = true,
    val outlineColor: Int = 0xFF212121.toInt(),
    val outlineWidth: Float = 3f,
    val lineStyle: LineStyle = LineStyle.SOLID,
    val fillColor: Int = NO_FILL,
) {
    val hasFill: Boolean get() = fillColor != NO_FILL

    /** What is actually drawn for [kind] (lines always have an outline and never a fill). */
    fun effectiveFor(kind: ShapeKind): ShapeStyle =
        if (kind.isLine) copy(outline = true, fillColor = NO_FILL)
        else if (!outline && !hasFill) copy(outline = true)
        else this

    companion object {
        const val NO_FILL = 0
    }
}

/** A shape placed on the page; behaves like a picture (move, resize, rotate, pin). */
data class ShapeItem(
    override val id: String,
    val kind: ShapeKind,
    override var x: Float,
    override var y: Float,
    override var width: Float,
    override var height: Float,
    var style: ShapeStyle = ShapeStyle(),
    override var pinned: Boolean = false,
    override var rotation: Float = 0f,
) : BoxObject

/** Character formatting kinds for rich text. */
enum class SpanKind { BOLD, ITALIC, UNDERLINE, SIZE, FONT, COLOR }

/**
 * One formatting run over text[start, end). [value] holds the size (page units), the font
 * family name or the ARGB colour, depending on [kind]; it is empty for bold/italic/underline.
 */
data class TextSpan(val start: Int, val end: Int, val kind: SpanKind, val value: String = "")

/**
 * A typed text box. [width] is the wrap width in page units. [size] and [color] are the base
 * style; [spans] override them per character (bold, italic, underline, size, font, colour).
 */
data class TextItem(
    override val id: String,
    override var x: Float,
    override var y: Float,
    var width: Float,
    var text: String,
    var color: Int,
    var size: Float,
    var spans: List<TextSpan> = emptyList(),
    /** Text boxes from older versions were part of the page, so they load pinned. */
    override var pinned: Boolean = true,
    override var rotation: Float = 0f,
    /** How lines sit in the box: left, centred, right, or justified (stretched to both edges). */
    var align: TextAlign = TextAlign.LEFT,
) : PageObject

/** Paragraph alignment of a text box (the whole box shares one). */
enum class TextAlign {
    LEFT, CENTER, RIGHT, JUSTIFY;

    companion object {
        /** Tolerant parse for stored notes: anything unknown is left-aligned. */
        fun parse(name: String?): TextAlign = entries.firstOrNull { it.name == name } ?: LEFT
    }
}

class NoteDocument(
    val id: String,
    var title: String,
    val createdAt: Long,
    var updatedAt: Long,
    var background: PageBackground = PageBackground.RULED,
    var layout: PageLayout = PageLayout.INFINITE,
    val strokes: MutableList<Stroke> = mutableListOf(),
    val images: MutableList<ImageItem> = mutableListOf(),
    val texts: MutableList<TextItem> = mutableListOf(),
    val shapes: MutableList<ShapeItem> = mutableListOf(),
    var paperColor: Int = PaperColors.DEFAULT,
) {
    fun image(id: String?): ImageItem? = if (id == null) null else images.firstOrNull { it.id == id }
    fun text(id: String?): TextItem? = if (id == null) null else texts.firstOrNull { it.id == id }
    fun shape(id: String?): ShapeItem? = if (id == null) null else shapes.firstOrNull { it.id == id }

    /** A copy that is safe to hand to a background thread (strokes are immutable). */
    fun snapshotCopy() = NoteDocument(
        id, title, createdAt, updatedAt, background, layout,
        strokes.toMutableList(),
        images.mapTo(mutableListOf()) { it.copy() },
        texts.mapTo(mutableListOf()) { it.copy() },
        shapes.mapTo(mutableListOf()) { it.copy() },
        paperColor,
    )

    val isEmpty: Boolean get() = strokes.isEmpty() && images.isEmpty() && texts.isEmpty() && shapes.isEmpty()

    companion object {
        fun create(
            id: String = newId(),
            title: String = "",
            layout: PageLayout = PageLayout.INFINITE,
            paperColor: Int = PaperColors.DEFAULT,
        ): NoteDocument {
            val now = System.currentTimeMillis()
            return NoteDocument(id, title, now, now, layout = layout, paperColor = PaperColors.sanitize(paperColor))
        }
    }
}

data class NoteSummary(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val thumbnailPath: String?,
)
