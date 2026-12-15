package com.inknotes.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.inknotes.app.R
import com.inknotes.app.model.Authors
import com.inknotes.app.model.Folder
import com.inknotes.app.model.NoteSummary
import com.inknotes.app.model.Shelf
import com.inknotes.app.model.SortOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** A notebook standing on the shelf: its folder, the notes inside it and its sections. */
data class ShelfNotebook(val folder: Folder, val notes: Int, val sections: Int)

/** A loose note standing on the shelf. */
/** A loose note on the shelf: [author] is already the shelf form; [locked] hides its first page. */
data class ShelfNote(val note: NoteSummary, val favorite: Boolean, val author: String = "", val locked: Boolean = false)

/** What the bookshelf asks the screen to do. */
interface ShelfActions {
    fun openNotebook(f: Folder)
    fun notebookMenu(f: Folder, anchor: View)
    fun openNote(n: NoteSummary)
    fun noteMenu(n: NoteSummary, anchor: View)
    fun newNotebook()
    fun newNote()
    fun toggleSection(section: Shelf.Section)
    /** Choose how [section] is ordered (the tag under its nameplate). */
    fun sortSection(section: Shelf.Section, order: SortOrder, anchor: View)
}

// ====================================================================== materials

/** Wood, leather and brass, painted once and shared by every shelf. */
internal object ShelfArt {

    // Back wall (walnut), shelves (honey oak), posts and plinth (darker oak).
    const val WALL = 0xFF4A2E1B.toInt()
    const val PLANK = 0xFFB9814B.toInt()
    const val POST = 0xFF7B4D2A.toInt()
    const val BRASS_LIGHT = 0xFFE9CD7E.toInt()
    const val BRASS = 0xFFC69C3F.toInt()
    const val BRASS_DARK = 0xFF7E5E1C.toInt()
    const val GILT = 0xFFD9B44A.toInt()
    const val LABEL = 0xFFF3EAD3.toInt()
    const val INK = 0xFF2E2317.toInt()
    const val PAPER = 0xFFFBF8F1.toInt()
    const val PAPER_EDGE = 0xFFE7DECB.toInt()
    const val PAGES = 0xFFEFE5CF.toInt()
    const val RIBBON = 0xFFB3261E.toInt()
    const val ENGRAVE = 0xFF3B2A0E.toInt()

    private var density = 0f
    private var wallShader: Shader? = null
    private var plankShader: Shader? = null
    private var postShader: Shader? = null
    private var leatherShader: Shader? = null

    /** Paint the textures once per screen density. */
    private fun ensure(d: Float) {
        if (d == density && wallShader != null) return
        density = d
        // Wood is tiled with MIRROR, so the grain runs on without visible seams.
        val mirror = Shader.TileMode.MIRROR
        wallShader = BitmapShader(grain(WALL, 420, 260, seed = 11, lines = 70, d = d, vertical = true), mirror, mirror)
        plankShader = BitmapShader(grain(PLANK, 640, 120, seed = 23, lines = 34, d = d, vertical = false, knots = 2), mirror, mirror)
        postShader = BitmapShader(grain(POST, 300, 90, seed = 37, lines = 24, d = d, vertical = true), mirror, mirror)
        leatherShader = BitmapShader(leatherGrain(96, seed = 5), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    fun wall(d: Float): Shader { ensure(d); return wallShader!! }
    fun plank(d: Float): Shader { ensure(d); return plankShader!! }
    fun post(d: Float): Shader { ensure(d); return postShader!! }
    fun leather(d: Float): Shader { ensure(d); return leatherShader!! }

    /** Wood grain: wavy streaks of lighter and darker tone, with the odd knot. */
    private fun grain(base: Int, w: Int, h: Int, seed: Int, lines: Int, d: Float, vertical: Boolean, knots: Int = 0): Bitmap {
        val rnd = Random(seed)
        val bw = (w * d / 2f).toInt().coerceIn(64, 1400)
        val bh = (h * d / 2f).toInt().coerceIn(32, 700)
        // Paint along x, then turn it if the grain should run up and down.
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(base)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val path = Path()
        repeat(lines) {
            val y0 = rnd.nextFloat() * bh
            val amp = (0.5f + rnd.nextFloat() * 2.2f) * d
            val f1 = (0.004f + rnd.nextFloat() * 0.01f) / d * 2f
            val ph = rnd.nextFloat() * 6.28f
            val dark = rnd.nextFloat() < 0.65f
            val tone = if (dark) ColorUtils.blendARGB(base, Color.BLACK, 0.25f + rnd.nextFloat() * 0.25f)
            else ColorUtils.blendARGB(base, Color.WHITE, 0.10f + rnd.nextFloat() * 0.12f)
            p.color = ColorUtils.setAlphaComponent(tone, 40 + rnd.nextInt(80))
            p.strokeWidth = (0.4f + rnd.nextFloat() * 1.4f) * d
            path.reset()
            var x = 0f
            path.moveTo(0f, y0)
            while (x <= bw) {
                val y = y0 + amp * sin(x * f1 + ph) + amp * 0.4f * sin(x * f1 * 2.7f + ph * 1.3f)
                path.lineTo(x, y)
                x += 6f
            }
            c.drawPath(path, p)
        }
        repeat(knots) {
            val cx = bw * (0.2f + rnd.nextFloat() * 0.6f)
            val cy = bh * (0.3f + rnd.nextFloat() * 0.4f)
            val rx = (6f + rnd.nextFloat() * 6f) * d
            for (k in 0 until 5) {
                p.color = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(base, Color.BLACK, 0.45f), 90 - k * 14)
                p.strokeWidth = 0.9f * d
                val s = 1f + k * 0.55f
                c.drawOval(cx - rx * s * 1.8f, cy - rx * s * 0.45f, cx + rx * s * 1.8f, cy + rx * s * 0.45f, p)
            }
            p.style = Paint.Style.FILL
            p.color = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(base, Color.BLACK, 0.55f), 150)
            c.drawOval(cx - rx * 0.9f, cy - rx * 0.3f, cx + rx * 0.9f, cy + rx * 0.3f, p)
            p.style = Paint.Style.STROKE
        }
        if (!vertical) return bmp
        val m = Matrix().apply { postRotate(90f) }
        return Bitmap.createBitmap(bmp, 0, 0, bw, bh, m, true).also { bmp.recycle() }
    }

    /** Grain for leather covers: fine light and dark speckles, laid over the cover colour. */
    private fun leatherGrain(size: Int, seed: Int): Bitmap {
        val rnd = Random(seed)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val px = IntArray(size * size)
        for (i in px.indices) {
            val v = rnd.nextInt(100)
            px[i] = when {
                v < 18 -> Color.argb(18 + rnd.nextInt(22), 0, 0, 0)
                v < 26 -> Color.argb(10 + rnd.nextInt(16), 255, 255, 255)
                else -> Color.TRANSPARENT
            }
        }
        bmp.setPixels(px, 0, size, 0, 0, size, size)
        return bmp
    }
}

// ====================================================================== cabinet rows

/**
 * Every row of the bookcase shares the back wall and the two side posts, and rows sit edge to
 * edge, so together they read as one cabinet.
 */
abstract class CabinetRow(context: Context) : FrameLayout(context) {
    protected val d = resources.displayMetrics.density
    protected val postW = Shelf.POST_DP * d
    private val wallPaint = Paint()
    private val postPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint()
    private val rect = RectF()

    init {
        setWillNotDraw(false)
    }

    protected fun drawWall(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        wallPaint.shader = ShelfArt.wall(d)
        c.drawRect(0f, 0f, w, h, wallPaint)
        // Board seams in the back wall, about every 110dp.
        val seam = 110f * d
        shade.shader = null
        var x = postW + seam * 0.62f
        while (x < w - postW) {
            shade.color = 0x55000000
            c.drawRect(x, 0f, x + 1.2f * d, h, shade)
            shade.color = 0x18FFFFFF
            c.drawRect(x + 1.2f * d, 0f, x + 2f * d, h, shade)
            x += seam
        }
        // Dim the wall a little overall; the inside of a cabinet is darker than its front.
        shade.color = 0x22000000
        c.drawRect(0f, 0f, w, h, shade)
    }

    /** Darkness along the top of a row: the shadow of the shelf above. */
    protected fun drawTopShadow(c: Canvas, depth: Float) {
        shade.shader = LinearGradient(0f, 0f, 0f, depth, 0x99000000.toInt(), 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, width.toFloat(), depth, shade)
        shade.shader = null
    }

    protected fun drawPosts(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        for (left in listOf(0f, w - postW)) {
            rect.set(left, 0f, left + postW, h)
            postPaint.shader = ShelfArt.post(d)
            c.drawRect(rect, postPaint)
            // Rounded edges catch the light in the middle.
            postPaint.shader = LinearGradient(
                left, 0f, left + postW, 0f,
                intArrayOf(0x66000000, 0x10FFFFFF, 0x30FFFFFF, 0x66000000),
                floatArrayOf(0f, 0.35f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawRect(rect, postPaint)
            postPaint.shader = null
        }
        // Shadow the posts cast onto the back wall.
        val s = 14f * d
        shade.shader = LinearGradient(postW, 0f, postW + s, 0f, 0x77000000, 0, Shader.TileMode.CLAMP)
        c.drawRect(postW, 0f, postW + s, h, shade)
        shade.shader = LinearGradient(w - postW, 0f, w - postW - s, 0f, 0x77000000, 0, Shader.TileMode.CLAMP)
        c.drawRect(w - postW - s, 0f, w - postW, h, shade)
        shade.shader = null
    }
}

/** One shelf: the plank, the books standing on it, and a brass bookend after the last one. */
@SuppressLint("ViewConstructor")
class ShelfRowView(context: Context, private val actions: ShelfActions, private val thumbs: ThumbCache) : CabinetRow(context) {

    private var columns = 3
    private var items: List<Any> = emptyList()
    private var last = false
    private var emptySection: Shelf.Section? = null
    private var emptyHidden = false

    private val gap = Shelf.GAP_DP * d
    private val side = Shelf.SIDE_DP * d
    private val topGap = 22f * d
    private val surface = 8f * d
    private val front = 15f * d
    private val emptyHeight = 120f * d

    private val plankPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        textSize = 15f * d
        color = 0xCCEFE2C8.toInt()
        textAlign = Paint.Align.CENTER
    }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * d
        color = 0x99EFE2C8.toInt()
        textAlign = Paint.Align.CENTER
    }

    fun bindBooks(items: List<Any>, columns: Int, last: Boolean) {
        this.items = items
        this.columns = columns
        this.last = last
        emptySection = null
        isClickable = false
        setOnClickListener(null)
        contentDescription = null
        // Reuse book views where we can.
        while (childCount > items.size) removeViewAt(childCount - 1)
        while (childCount < items.size) addView(BookView(context))
        items.forEachIndexed { i, item ->
            val book = getChildAt(i) as BookView
            when (item) {
                is ShelfNotebook -> {
                    book.showNotebook(item)
                    book.setOnClickListener { actions.openNotebook(item.folder) }
                    book.setOnLongClickListener { actions.notebookMenu(item.folder, it); true }
                }
                is ShelfNote -> {
                    book.showNote(item, if (item.locked) null else thumbs.get(item.note))
                    book.setOnClickListener { actions.openNote(item.note) }
                    book.setOnLongClickListener { actions.noteMenu(item.note, it); true }
                }
            }
        }
        requestLayout()
        invalidate()
    }

    fun bindEmpty(section: Shelf.Section, hidden: Boolean = false) {
        items = emptyList()
        removeAllViews()
        emptySection = section
        emptyHidden = hidden
        isClickable = true
        val text = context.getString(
            if (section == Shelf.Section.NOTEBOOKS) R.string.shelf_no_notebooks else R.string.shelf_no_notes,
        )
        contentDescription = text
        setOnClickListener { if (section == Shelf.Section.NOTEBOOKS) actions.newNotebook() else actions.newNote() }
        requestLayout()
        invalidate()
    }

    private fun bookWidth(w: Int): Float {
        val inner = w - 2 * (postW + side)
        return ((inner - (columns - 1) * gap) / columns).coerceAtLeast(40f * d)
    }

    private fun bookMaxHeight(w: Int) = bookWidth(w) * 1.45f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = if (emptySection != null) emptyHeight + surface + front
        else topGap + bookMaxHeight(w) + surface * 0.35f + front
        setMeasuredDimension(w, h.toInt())
        val bw = bookWidth(w)
        for (i in 0 until childCount) {
            val book = getChildAt(i) as BookView
            val bh = bookMaxHeight(w) * book.heightFactor
            book.measure(
                MeasureSpec.makeMeasureSpec(bw.toInt(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(bh.toInt(), MeasureSpec.EXACTLY),
            )
        }
    }

    /** Where books stand: a little way back from the front edge of the shelf. */
    private fun standLine(): Float = height - front - surface * 0.35f

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val bw = bookWidth(width)
        var x = postW + side
        val bottom = standLine()
        for (i in 0 until childCount) {
            val book = getChildAt(i)
            val left = x.toInt()
            book.layout(left, (bottom - book.measuredHeight).toInt(), left + book.measuredWidth, bottom.toInt())
            x += bw + gap
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        drawWall(c)
        drawTopShadow(c, 26f * d)
        val surfTop = h - front - surface

        // Soft shadows the books cast on the wall behind them (up and to the right of the light).
        for (i in 0 until childCount) {
            val b = getChildAt(i)
            for (k in 0 until 4) {
                val grow = k * 2.2f * d
                paint.color = Color.argb(26, 0, 0, 0)
                c.drawRect(b.left + 5f * d - grow * 0.3f, b.top + 6f * d - grow * 0.4f, b.right + 3f * d + grow, surfTop + surface * 0.4f, paint)
            }
        }

        // The top of the plank, lit from above and darker towards the wall.
        plankPaint.shader = ShelfArt.plank(d)
        c.drawRect(postW, surfTop, w - postW, surfTop + surface, plankPaint)
        plankPaint.shader = LinearGradient(0f, surfTop, 0f, surfTop + surface, 0x88000000.toInt(), 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(postW, surfTop, w - postW, surfTop + surface, plankPaint)

        // Contact shadows where each book meets the shelf.
        for (i in 0 until childCount) {
            val b = getChildAt(i)
            val cx = (b.left + b.right) / 2f + 2f * d
            val cy = standLine()
            val rx = (b.right - b.left) * 0.62f
            plankPaint.shader = RadialGradient(cx, cy, rx, 0x77000000, 0x00000000, Shader.TileMode.CLAMP)
            c.save()
            c.scale(1f, 0.16f, cx, cy)
            c.drawCircle(cx, cy, rx, plankPaint)
            c.restore()
        }

        // The front edge of the plank.
        val frontTop = surfTop + surface
        plankPaint.shader = ShelfArt.plank(d)
        c.drawRect(postW, frontTop, w - postW, h, plankPaint)
        plankPaint.shader = LinearGradient(
            0f, frontTop, 0f, h,
            intArrayOf(0x55FFFFFF, 0x10FFFFFF, 0x00000000, 0x66000000),
            floatArrayOf(0f, 0.12f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(postW, frontTop, w - postW, h, plankPaint)
        plankPaint.shader = null
        paint.color = 0x66FFFFFF
        c.drawRect(postW, frontTop, w - postW, frontTop + 1.2f * d, paint)
        paint.color = 0xAA000000.toInt()
        c.drawRect(postW, h - 1.2f * d, w - postW, h, paint)

        // A bookend after the last book of a section, when there's room for it.
        if (last && childCount in 1 until columns) {
            val lastBook = getChildAt(childCount - 1)
            drawBookend(c, lastBook.right + 3f * d, standLine(), bookMaxHeight(width) * 0.5f)
        }

        emptySection?.let { s ->
            val label = context.getString(
                when {
                    emptyHidden -> R.string.shelf_hidden_empty
                    s == Shelf.Section.NOTEBOOKS -> R.string.shelf_empty_notebooks
                    else -> R.string.shelf_empty_notes
                },
            )
            val hint = context.getString(
                when {
                    emptyHidden -> R.string.shelf_hidden_empty_hint
                    s == Shelf.Section.NOTEBOOKS -> R.string.shelf_empty_notebooks_hint
                    else -> R.string.shelf_empty_notes_hint
                },
            )
            val mid = surfTop / 2f
            c.drawText(label, w / 2f, mid, textPaint)
            c.drawText(hint, w / 2f, mid + 20f * d, hintPaint)
        }
        drawPosts(c)
    }

    /** A brass L-shaped bookend: a base plate on the shelf and an upright with a rounded top. */
    private fun drawBookend(c: Canvas, x: Float, base: Float, height: Float) {
        val t = 4f * d
        val foot = 18f * d
        paint.shader = LinearGradient(x, 0f, x + foot, 0f, ShelfArt.BRASS_DARK, ShelfArt.BRASS, Shader.TileMode.CLAMP)
        c.drawRect(x, base - 2f * d, x + foot, base, paint)
        val up = RectF(x, base - height, x + t, base)
        paint.shader = LinearGradient(x, 0f, x + t, 0f, intArrayOf(ShelfArt.BRASS_DARK, ShelfArt.BRASS_LIGHT, ShelfArt.BRASS), null, Shader.TileMode.CLAMP)
        c.drawRoundRect(up, t, t, paint)
        paint.shader = null
        paint.color = 0x55000000
        c.drawRect(x + t, base - height + 6f * d, x + t + 4f * d, base - 2f * d, paint)
    }
}

/** The brass plate naming a section; the first one also carries the top of the cabinet. */
@SuppressLint("ViewConstructor")
class ShelfHeaderView(context: Context) : CabinetRow(context) {
    private var title = ""
    private var detail = ""
    private var sortLabel = ""
    private var top = false
    /** Where the sort tag was last drawn (it lights up while pressed). */
    private val tag = RectF()
    private val tagPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        textSize = 12f * d
        color = 0xFFF3E5C4.toInt()
    }
    private val crown = 16f * d
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        textSize = 13.5f * d
        letterSpacing = 0.18f
        color = ShelfArt.ENGRAVE
        textAlign = Paint.Align.CENTER
    }
    private val detailPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        textSize = 12f * d
        color = 0xCCEFE2C8.toInt()
        textAlign = Paint.Align.CENTER
    }

    /**
     * [detail] is how many books there are; [sortLabel] their order, shown on a brass-edged
     * tag; [onSort] runs when the header is tapped.
     */
    fun bind(title: String, detail: String, sortLabel: String, top: Boolean, sortHint: String, onSort: (View) -> Unit) {
        this.title = title.uppercase()
        this.detail = detail
        this.sortLabel = sortLabel
        this.top = top
        contentDescription = "$title, $detail, $sortLabel. $sortHint"
        setOnClickListener { onSort(this) }
        requestLayout()
        invalidate()
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (if (top) crown else 0f) + 78f * d
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h.toInt())
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        drawWall(c)
        val y0 = if (top) crown else 0f
        if (top) {
            // The cabinet's top board, with a moulded lip.
            paint.shader = ShelfArt.post(d)
            c.drawRect(0f, 0f, w, crown, paint)
            paint.shader = LinearGradient(0f, 0f, 0f, crown, intArrayOf(0x40FFFFFF, 0x00000000, 0x80000000.toInt()), null, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, crown, paint)
            paint.shader = LinearGradient(0f, crown, 0f, crown + 22f * d, 0xAA000000.toInt(), 0, Shader.TileMode.CLAMP)
            c.drawRect(0f, crown, w, crown + 22f * d, paint)
            paint.shader = null
        } else {
            paint.shader = LinearGradient(0f, 0f, 0f, 22f * d, 0x99000000.toInt(), 0, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, 22f * d, paint)
            paint.shader = null
        }
        // The plate, sized to its words, screwed to the wall.
        val textW = titlePaint.measureText(title)
        val plateW = max(textW + 44f * d, 130f * d).coerceAtMost(w - 2 * postW - 24f * d)
        val plate = RectF(w / 2f - plateW / 2f, y0 + 12f * d, w / 2f + plateW / 2f, y0 + 40f * d)
        paint.color = 0x66000000
        c.drawRoundRect(RectF(plate).apply { offset(1.5f * d, 2.5f * d) }, 4f * d, 4f * d, paint)
        paint.shader = LinearGradient(
            0f, plate.top, 0f, plate.bottom,
            intArrayOf(ShelfArt.BRASS_LIGHT, ShelfArt.BRASS, ShelfArt.BRASS_DARK), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRoundRect(plate, 4f * d, 4f * d, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 0.8f * d
        paint.color = 0x66FFFFFF
        c.drawRoundRect(RectF(plate).apply { inset(2.5f * d, 2.5f * d) }, 2.5f * d, 2.5f * d, paint)
        paint.style = Paint.Style.FILL
        for (sx in listOf(plate.left + 8f * d, plate.right - 8f * d)) {
            paint.color = ShelfArt.BRASS_DARK
            c.drawCircle(sx, plate.centerY(), 2.2f * d, paint)
            paint.color = 0x99FFFFFF.toInt()
            c.drawCircle(sx - 0.6f * d, plate.centerY() - 0.6f * d, 0.8f * d, paint)
        }
        val ty = plate.centerY() - (titlePaint.descent() + titlePaint.ascent()) / 2f
        // Engraved: a light line under dark letters.
        titlePaint.color = 0x66FFFFFF
        c.drawText(title, w / 2f, ty + 0.8f * d, titlePaint)
        titlePaint.color = ShelfArt.ENGRAVE
        c.drawText(title, w / 2f, ty, titlePaint)
        drawCaption(c, w, plate.bottom + 8f * d)
        drawPosts(c)
    }

    /** "9 notebooks" and, beside it, the sort tag: a leather tab edged in brass. */
    private fun drawCaption(c: Canvas, w: Float, top: Float) {
        val iconW = 12f * d
        val padX = 10f * d
        val gap = 10f * d
        val avail = w - 2 * postW - 24f * d
        tagPaint.textSize = 12f * d
        detailPaint.textAlign = Paint.Align.LEFT
        fun total() = detailPaint.measureText(detail) + gap + padX * 2 + iconW + 5f * d + tagPaint.measureText(sortLabel)
        // Narrow screens: smaller letters rather than a clipped tag.
        while (total() > avail && tagPaint.textSize > 9.5f * d) {
            tagPaint.textSize -= 0.5f * d
            detailPaint.textSize = tagPaint.textSize
        }
        val tagW = padX * 2 + iconW + 5f * d + tagPaint.measureText(sortLabel)
        var x = w / 2f - total() / 2f
        val tagH = 24f * d
        tag.set(0f, top, 0f, top + tagH)
        val baseline = tag.centerY() - (detailPaint.descent() + detailPaint.ascent()) / 2f
        c.drawText(detail, x, baseline, detailPaint)
        x += detailPaint.measureText(detail) + gap
        tag.left = x
        tag.right = x + tagW
        val r = tagH / 2f
        // Leather under the tag, brighter while pressed.
        paint.color = if (isPressed) 0x55FFE7A8 else 0x66000000
        c.drawRoundRect(tag, r, r, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f * d
        paint.shader = LinearGradient(0f, tag.top, 0f, tag.bottom, ShelfArt.BRASS_LIGHT, ShelfArt.BRASS_DARK, Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(tag).apply { inset(0.5f * d, 0.5f * d) }, r, r, paint)
        paint.shader = null
        // Sort mark: an arrow up and an arrow down, in brass.
        paint.strokeWidth = 1.4f * d
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = ShelfArt.BRASS_LIGHT
        val ix = tag.left + padX
        val iy = tag.centerY()
        val ah = 5.5f * d
        val ax1 = ix + iconW * 0.28f
        val ax2 = ix + iconW * 0.72f
        c.drawLine(ax1, iy - ah, ax1, iy + ah, paint)
        c.drawLine(ax1, iy - ah, ax1 - 2.6f * d, iy - ah + 2.8f * d, paint)
        c.drawLine(ax1, iy - ah, ax1 + 2.6f * d, iy - ah + 2.8f * d, paint)
        c.drawLine(ax2, iy - ah, ax2, iy + ah, paint)
        c.drawLine(ax2, iy + ah, ax2 - 2.6f * d, iy + ah - 2.8f * d, paint)
        c.drawLine(ax2, iy + ah, ax2 + 2.6f * d, iy + ah - 2.8f * d, paint)
        paint.style = Paint.Style.FILL
        val lb = tag.centerY() - (tagPaint.descent() + tagPaint.ascent()) / 2f
        c.drawText(sortLabel, ix + iconW + 5f * d, lb, tagPaint)
        detailPaint.textAlign = Paint.Align.CENTER
        detailPaint.textSize = 12f * d
    }
}

/** "Show all 57" under a long section. */
@SuppressLint("ViewConstructor")
class ShelfMoreView(context: Context) : CabinetRow(context) {
    val button = TextView(context).apply {
        setTextColor(0xFFF3E5C4.toInt())
        textSize = 14f
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        gravity = Gravity.CENTER
        val pad = (12 * resources.displayMetrics.density).toInt()
        setPadding(pad * 2, pad, pad * 2, pad)
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x40FFFFFF),
            android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 20f * resources.displayMetrics.density
                setColor(0x55000000)
                setStroke((1 * resources.displayMetrics.density).toInt(), ShelfArt.BRASS)
            },
            null,
        )
    }

    /** A drawn chevron (fonts render ▾ inconsistently), pointing down to unfold and up to fold. */
    private val chevron = object : android.graphics.drawable.Drawable() {
        var up = false
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * d
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xFFF3E5C4.toInt()
        }
        override fun draw(c: Canvas) {
            val b = bounds
            val cx = b.exactCenterX(); val cy = b.exactCenterY()
            val hw = b.width() * 0.32f; val hh = b.height() * 0.18f
            val dir = if (up) -1 else 1
            val path = android.graphics.Path().apply {
                moveTo(cx - hw, cy - hh * dir); lineTo(cx, cy + hh * dir); lineTo(cx + hw, cy - hh * dir)
            }
            c.drawPath(path, p)
        }
        override fun setAlpha(alpha: Int) { p.alpha = alpha }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { p.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        override fun getIntrinsicWidth() = (16 * d).toInt()
        override fun getIntrinsicHeight() = (16 * d).toInt()
    }

    init {
        addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, chevron, null)
        button.compoundDrawablePadding = (6 * d).toInt()
    }

    fun setExpanded(expanded: Boolean) {
        chevron.up = expanded
        chevron.invalidateSelf()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec((64 * d).toInt(), MeasureSpec.EXACTLY))
    }

    override fun onDraw(c: Canvas) {
        drawWall(c)
        drawTopShadow(c, 20f * d)
        drawPosts(c)
    }
}

/** The plinth the bookcase stands on. */
class ShelfBaseView(context: Context) : CabinetRow(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (110 * d).toInt())
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val plinth = 30f * d
        drawWall(c)
        drawTopShadow(c, 20f * d)
        drawPosts(c)
        paint.shader = ShelfArt.post(d)
        c.drawRect(0f, 0f, w, plinth, paint)
        paint.shader = LinearGradient(0f, 0f, 0f, plinth, intArrayOf(0x50FFFFFF, 0x00000000, 0x90000000.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, plinth, paint)
        // The floor below the bookcase (room for the "New note" button).
        paint.shader = LinearGradient(0f, plinth, 0f, height.toFloat(), 0xFF2A1A0F.toInt(), 0xFF1E130B.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, plinth, w, height.toFloat(), paint)
        paint.shader = null
    }
}

// ====================================================================== books

/** Note thumbnails, decoded once and kept while they are current. */
class ThumbCache {
    private val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun get(n: NoteSummary): Bitmap? {
        val path = n.thumbnailPath ?: return null
        val key = "$path@${n.updatedAt}"
        cache.get(key)?.let { return it }
        val bmp = runCatching { BitmapFactory.decodeFile(path) }.getOrNull() ?: return null
        cache.put(key, bmp)
        return bmp
    }
}

/**
 * A book seen slightly from above and to the left: the cover facing out, with the top edge
 * and the fore-edge of the pages showing. Notebooks are leather hardcovers with a gilt frame
 * and a paper title label; loose notes are paper booklets with their first page on the cover,
 * a turned-down corner, and a red ribbon when they are favourites.
 */
class BookView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private var notebook: ShelfNotebook? = null
    private var note: ShelfNote? = null
    private var thumb: Bitmap? = null

    /** 0.86–1 of the shelf's height, varied per book like a real shelf. */
    var heightFactor = 1f
        private set

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val smallPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var titleLayout: StaticLayout? = null
    private var layoutKey = ""

    init {
        isClickable = true
        isFocusable = true
        isLongClickable = true
    }

    fun showNotebook(b: ShelfNotebook) {
        notebook = b
        note = null
        thumb = null
        heightFactor = 0.88f + (abs(b.folder.id.hashCode()) % 13) / 100f
        val res = context.resources
        val notes = res.getQuantityString(R.plurals.note_count, b.notes, b.notes)
        val author = Authors.shelfName(b.folder.author, b.folder.authorShort)
        contentDescription = buildString {
            append(context.getString(R.string.shelf_notebook_desc, b.folder.name, notes))
            if (author.isNotEmpty()) append(", ").append(context.getString(R.string.shelf_by, author))
            if (b.folder.favorite) append(", ").append(context.getString(R.string.favorite))
            if (b.folder.lock != null) append(", ").append(context.getString(R.string.shelf_protected))
        }
        layoutKey = ""
        invalidate()
    }

    fun showNote(n: ShelfNote, bmp: Bitmap?) {
        note = n
        notebook = null
        thumb = bmp
        heightFactor = 0.80f + (abs(n.note.id.hashCode()) % 9) / 100f
        contentDescription = buildString {
            append(
                context.getString(
                    if (n.favorite) R.string.shelf_note_fav_desc else R.string.shelf_note_desc,
                    n.note.title.ifBlank { context.getString(R.string.untitled) },
                ),
            )
            if (n.author.isNotEmpty()) append(", ").append(context.getString(R.string.shelf_by, n.author))
            if (n.locked) append(", ").append(context.getString(R.string.shelf_protected))
        }
        layoutKey = ""
        invalidate()
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        // Pressing a book lifts it a little off the shelf, as if taking it down.
        animate().translationY(if (pressed) -6f * d else 0f).setDuration(110).start()
    }

    override fun onDraw(c: Canvas) {
        notebook?.let { drawNotebook(c, it) }
        note?.let { drawNote(c, it) }
    }

    // ------------------------------------------------------------------ shared 3D block

    /** The top edge and fore-edge of the book (pages, between the boards). */
    private fun drawBlock(c: Canvas, top: Float, depth: Float, board: Int, pages: Int, pageLines: Int) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cr = w - depth
        // Fore-edge (right side).
        path.reset()
        path.moveTo(cr, top + depth); path.lineTo(w, top); path.lineTo(w, h - depth); path.lineTo(cr, h); path.close()
        paint.shader = LinearGradient(cr, 0f, w, 0f, ColorUtils.blendARGB(pages, Color.BLACK, 0.08f), ColorUtils.blendARGB(pages, Color.BLACK, 0.3f), Shader.TileMode.CLAMP)
        c.drawPath(path, paint)
        paint.shader = null
        line.strokeWidth = 0.5f * d
        line.color = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(pages, Color.BLACK, 0.4f), 110)
        for (k in 1..pageLines) {
            val t = depth * k / (pageLines + 1)
            c.drawLine(cr + t, top + depth - t, cr + t, h - t, line)
        }
        // Top edge.
        path.reset()
        path.moveTo(0f, top + depth); path.lineTo(depth, top); path.lineTo(w, top); path.lineTo(cr, top + depth); path.close()
        paint.color = ColorUtils.blendARGB(pages, Color.WHITE, 0.25f)
        c.drawPath(path, paint)
        for (k in 1..pageLines) {
            val t = depth * k / (pageLines + 1)
            c.drawLine(depth - t, top + t, w - t, top + t, line)
        }
        // The back board, just visible along the far edges.
        line.color = board
        line.strokeWidth = 1.3f * d
        c.drawLine(depth, top + 0.6f * d, w - 0.6f * d, top + 0.6f * d, line)
        c.drawLine(w - 0.6f * d, top, w - 0.6f * d, h - depth, line)
    }

    // ------------------------------------------------------------------ notebook

    private fun drawNotebook(c: Canvas, b: ShelfNotebook) {
        val w = width.toFloat()
        val h = height.toFloat()
        val depth = 6f * d
        val color = b.folder.color
        val dark = ColorUtils.blendARGB(color, Color.BLACK, 0.35f)
        // Room above the book for a ribbon marker; every notebook keeps it so their tops still vary naturally.
        val top = 8f * d
        drawBlock(c, top, depth, dark, ShelfArt.PAGES, 4)

        val cover = RectF(0f, top + depth, w - depth, h)
        val hinge = cover.width() * 0.11f
        // The spine wraps over the top edge at the left.
        path.reset()
        path.moveTo(0f, top + depth); path.lineTo(depth, top); path.lineTo(depth + hinge, top); path.lineTo(hinge, top + depth); path.close()
        paint.color = dark
        c.drawPath(path, paint)

        // Leather: colour, grain, and light falling from the top left.
        paint.color = color
        c.drawRoundRect(cover, 2f * d, 2f * d, paint)
        paint.shader = ShelfArt.leather(d)
        c.drawRect(cover, paint)
        paint.shader = LinearGradient(
            cover.left, cover.top, cover.right, cover.bottom,
            intArrayOf(0x38FFFFFF, 0x00FFFFFF, 0x00000000, 0x55000000), floatArrayOf(0f, 0.35f, 0.6f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(cover, paint)
        // Hinge: a darker band with a pressed groove.
        paint.shader = LinearGradient(0f, 0f, hinge, 0f, ColorUtils.setAlphaComponent(Color.BLACK, 110), ColorUtils.setAlphaComponent(Color.BLACK, 40), Shader.TileMode.CLAMP)
        c.drawRect(cover.left, cover.top, cover.left + hinge, cover.bottom, paint)
        paint.shader = null
        line.strokeWidth = 1f * d
        line.color = 0x66000000
        c.drawLine(hinge, cover.top, hinge, cover.bottom, line)
        line.color = 0x30FFFFFF
        c.drawLine(hinge + 1.2f * d, cover.top, hinge + 1.2f * d, cover.bottom, line)

        // Gilt frame, two fine lines.
        line.color = ShelfArt.GILT
        line.strokeWidth = 1f * d
        val frame = RectF(hinge + 6f * d, cover.top + 6f * d, cover.right - 6f * d, cover.bottom - 6f * d)
        c.drawRect(frame, line)
        line.strokeWidth = 0.6f * d
        line.color = ColorUtils.setAlphaComponent(ShelfArt.GILT, 170)
        frame.inset(3f * d, 3f * d)
        c.drawRect(frame, line)

        // Paper title label.
        val labelL = hinge + 13f * d
        val labelR = cover.right - 11f * d
        val labelW = (labelR - labelL).coerceAtLeast(20f * d)
        val title = b.folder.name.ifBlank { context.getString(R.string.untitled_notebook) }
        val layout = titleLayout(title, labelW - 8f * d, serif = true, maxLines = 3, maxSp = 14f, minSp = 8f, color = ShelfArt.INK, centre = true)
        val labelH = max(layout.height + 14f * d, cover.height() * 0.22f)
        val labelT = cover.top + cover.height() * 0.2f
        val label = RectF(labelL, labelT, labelR, labelT + labelH)
        paint.color = 0x55000000
        c.drawRect(RectF(label).apply { offset(0.8f * d, 1.2f * d) }, paint)
        paint.color = ShelfArt.LABEL
        c.drawRect(label, paint)
        paint.shader = LinearGradient(0f, label.top, 0f, label.bottom, 0x00000000, 0x22000000, Shader.TileMode.CLAMP)
        c.drawRect(label, paint)
        paint.shader = null
        line.color = 0xAA5A4630.toInt()
        line.strokeWidth = 0.7f * d
        c.drawRect(RectF(label).apply { inset(2.5f * d, 2.5f * d) }, line)
        c.save()
        c.translate(label.left + 4f * d, label.centerY() - layout.height / 2f)
        layout.draw(c)
        c.restore()

        // How many notes, in gilt small capitals.
        smallPaint.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        smallPaint.textSize = 9f * d
        smallPaint.letterSpacing = 0.12f
        smallPaint.color = ShelfArt.GILT
        smallPaint.textAlign = Paint.Align.CENTER
        val res = context.resources
        val cx = (hinge + cover.right) / 2f
        var y = label.bottom + 18f * d
        val author = Authors.shelfName(b.folder.author, b.folder.authorShort)
        if (author.isNotEmpty()) {
            // The author in gilt italic, as stamped on a cover.
            val ap = TextPaint(smallPaint).apply {
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
                textSize = 10f * d
                letterSpacing = 0.02f
            }
            c.drawText(TextUtils.ellipsize(author, ap, labelW, TextUtils.TruncateAt.END).toString(), cx, y, ap)
            y += 15f * d
        }
        val lines = buildList {
            add(res.getQuantityString(R.plurals.note_count, b.notes, b.notes).uppercase())
            if (b.sections > 0) add(res.getQuantityString(R.plurals.section_count, b.sections, b.sections).uppercase())
        }
        val locked = b.folder.lock != null
        val bottomLimit = if (locked) cover.bottom - cover.height() * 0.24f else cover.bottom - 12f * d
        for (t in lines) {
            if (y > bottomLimit) break
            c.drawText(TextUtils.ellipsize(t, smallPaint, labelW, TextUtils.TruncateAt.END).toString(), cx, y, smallPaint)
            y += 12f * d
        }

        // A protected notebook is held shut by a strap and a brass padlock across the fore-edge.
        if (locked) {
            val sy = cover.bottom - cover.height() * 0.15f
            val sh = 11f * d
            val sl = cover.right - cover.width() * 0.3f
            paint.color = 0x66000000
            c.drawRect(sl, sy - sh / 2f + 1.2f * d, w, sy + sh / 2f + 1.2f * d, paint)
            // Tan leather, so the strap shows on any cover colour.
            val strap = 0xFF6B4423.toInt()
            paint.color = Color.BLACK // opaque: the paint's alpha also dims a shader
            paint.shader = LinearGradient(0f, sy - sh / 2f, 0f, sy + sh / 2f, ColorUtils.blendARGB(strap, Color.WHITE, 0.15f), ColorUtils.blendARGB(strap, Color.BLACK, 0.35f), Shader.TileMode.CLAMP)
            c.drawRect(sl, sy - sh / 2f, w, sy + sh / 2f, paint)
            paint.shader = null
            line.color = 0x55FFFFFF
            line.strokeWidth = 0.6f * d
            line.pathEffect = android.graphics.DashPathEffect(floatArrayOf(2f * d, 1.6f * d), 0f)
            c.drawLine(sl + 2f * d, sy - sh / 2f + 1.6f * d, w, sy - sh / 2f + 1.6f * d, line)
            c.drawLine(sl + 2f * d, sy + sh / 2f - 1.6f * d, w, sy + sh / 2f - 1.6f * d, line)
            line.pathEffect = null
            drawPadlock(c, cover.right - cover.width() * 0.17f, sy, min(20f * d, cover.width() * 0.24f))
        }

        if (b.folder.favorite) drawRibbon(c, cover.right - 10.5f * d, top + depth * 0.6f, cover.top, cover.top + cover.height() * 0.42f)
    }

    /**
     * The favourite mark: a red ribbon bookmark tucked into the top of the pages at [x] (from
     * [pagesTop]) that falls over the front of the cover from [coverTop] to a notched end at [end].
     */
    private fun drawRibbon(c: Canvas, x: Float, pagesTop: Float, coverTop: Float, end: Float) {
        val rw = 9f * d
        val dark = ColorUtils.blendARGB(ShelfArt.RIBBON, Color.BLACK, 0.4f)
        // The part tucked between the pages, seen above the cover.
        path.reset()
        path.moveTo(x, pagesTop)
        path.lineTo(x, 1f * d)
        path.lineTo(x + rw, 1f * d)
        path.lineTo(x + rw, coverTop)
        path.close()
        paint.color = dark
        c.drawPath(path, paint)
        // Its shadow on the cover.
        path.reset()
        path.moveTo(x + 1.5f * d, coverTop)
        path.lineTo(x + rw + 1.5f * d, coverTop)
        path.lineTo(x + rw + 1.5f * d, end + 2f * d)
        path.lineTo(x + rw / 2f + 1.5f * d, end - rw * 0.55f + 2f * d)
        path.lineTo(x + 1.5f * d, end + 2f * d)
        path.close()
        paint.color = 0x55000000
        c.drawPath(path, paint)
        // The ribbon down the cover, satin-lit, with a swallowtail end.
        path.reset()
        path.moveTo(x, coverTop)
        path.lineTo(x + rw, coverTop)
        path.lineTo(x + rw, end)
        path.lineTo(x + rw / 2f, end - rw * 0.55f)
        path.lineTo(x, end)
        path.close()
        paint.color = Color.BLACK // opaque: the paint's alpha also dims a shader
        paint.shader = LinearGradient(
            x, 0f, x + rw, 0f,
            intArrayOf(ColorUtils.blendARGB(ShelfArt.RIBBON, Color.WHITE, 0.18f), ShelfArt.RIBBON, dark), floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        c.drawPath(path, paint)
        paint.shader = null
        // A small gilt star stamped near the end.
        drawStar(c, x + rw / 2f, end - rw * 1.5f, rw * 0.36f)
    }

    private fun drawStar(c: Canvas, cx: Float, cy: Float, r: Float) {
        path.reset()
        for (i in 0 until 10) {
            val rr = if (i % 2 == 0) r else r * 0.45f
            val a = Math.toRadians(-90.0 + i * 36.0)
            val px = cx + (rr * kotlin.math.cos(a)).toFloat()
            val py = cy + (rr * kotlin.math.sin(a)).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        paint.color = ShelfArt.GILT
        c.drawPath(path, paint)
    }

    /** A small brass padlock [size] wide, its body centred on ([cx], [cy]). */
    private fun drawPadlock(c: Canvas, cx: Float, cy: Float, size: Float) {
        val bw = size
        val bh = size * 0.82f
        val body = RectF(cx - bw / 2f, cy - bh * 0.35f, cx + bw / 2f, cy + bh * 0.65f)
        // Shackle.
        line.strokeWidth = size * 0.16f
        line.strokeCap = Paint.Cap.ROUND
        line.color = ShelfArt.BRASS_DARK
        val sr = bw * 0.3f
        val arc = RectF(cx - sr, body.top - sr * 1.55f, cx + sr, body.top + sr * 0.45f)
        c.drawArc(arc, 180f, 180f, false, line)
        c.drawLine(cx - sr, arc.centerY(), cx - sr, body.top + 1f, line)
        c.drawLine(cx + sr, arc.centerY(), cx + sr, body.top + 1f, line)
        line.color = ShelfArt.BRASS_LIGHT
        line.strokeWidth = size * 0.06f
        c.drawArc(RectF(arc).apply { inset(-size * 0.02f, -size * 0.02f) }, 200f, 60f, false, line)
        line.strokeCap = Paint.Cap.BUTT
        // Body.
        paint.color = 0x66000000
        c.drawRoundRect(RectF(body).apply { offset(0.8f * d, 1.2f * d) }, size * 0.14f, size * 0.14f, paint)
        paint.color = Color.BLACK // opaque: the paint's alpha also dims a shader
        paint.shader = LinearGradient(
            body.left, body.top, body.right, body.bottom,
            intArrayOf(ShelfArt.BRASS_LIGHT, ShelfArt.BRASS, ShelfArt.BRASS_DARK), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRoundRect(body, size * 0.14f, size * 0.14f, paint)
        paint.shader = null
        line.color = ShelfArt.BRASS_DARK
        line.strokeWidth = 0.6f * d
        c.drawRoundRect(body, size * 0.14f, size * 0.14f, line)
        // Keyhole.
        paint.color = 0xFF3A2A0C.toInt()
        val ky = body.top + body.height() * 0.42f
        c.drawCircle(cx, ky, size * 0.09f, paint)
        path.reset()
        path.moveTo(cx - size * 0.05f, ky)
        path.lineTo(cx + size * 0.05f, ky)
        path.lineTo(cx + size * 0.08f, ky + size * 0.3f)
        path.lineTo(cx - size * 0.08f, ky + size * 0.3f)
        path.close()
        c.drawPath(path, paint)
    }

    // ------------------------------------------------------------------ loose note

    private fun drawNote(c: Canvas, n: ShelfNote) {
        val w = width.toFloat()
        val h = height.toFloat()
        val ribbon = 10f * d
        val top = ribbon
        val depth = 3.5f * d
        drawBlock(c, top, depth, ShelfArt.PAPER_EDGE, ShelfArt.PAPER, 2)

        val cover = RectF(0f, top + depth, w - depth, h)
        val fold = min(16f * d, cover.width() * 0.2f)
        // Paper cover with the top-right corner turned down.
        path.reset()
        path.moveTo(cover.left, cover.top)
        path.lineTo(cover.right - fold, cover.top)
        path.lineTo(cover.right, cover.top + fold)
        path.lineTo(cover.right, cover.bottom)
        path.lineTo(cover.left, cover.bottom)
        path.close()
        paint.color = ShelfArt.PAPER
        c.drawPath(path, paint)
        paint.shader = LinearGradient(cover.left, cover.top, cover.right, cover.bottom, 0x00000000, 0x26000000, Shader.TileMode.CLAMP)
        c.drawPath(path, paint)
        paint.shader = null

        // The first page, as a picture on the cover.
        val pic = RectF(cover.left + 6f * d, cover.top + 6f * d, cover.right - 6f * d, cover.top + cover.height() * 0.62f)
        c.save()
        c.clipRect(pic)
        val bmp = thumb
        if (n.locked) {
            // A protected note keeps its first page to itself: plain card with a padlock.
            paint.color = Color.BLACK // opaque: the paint's alpha also dims a shader
            paint.shader = LinearGradient(0f, pic.top, 0f, pic.bottom, 0xFFF1EADB.toInt(), 0xFFE2D7C0.toInt(), Shader.TileMode.CLAMP)
            c.drawRect(pic, paint)
            paint.shader = null
            drawPadlock(c, pic.centerX(), pic.centerY() + pic.height() * 0.06f, min(pic.width() * 0.34f, 22f * d))
        } else if (bmp != null && !bmp.isRecycled) {
            val scale = max(pic.width() / bmp.width, pic.height() / bmp.height)
            val sw = bmp.width * scale
            c.drawBitmap(bmp, null, RectF(pic.left + (pic.width() - sw) / 2f, pic.top, pic.left + (pic.width() + sw) / 2f, pic.top + bmp.height * scale), bmpPaint)
        } else {
            paint.color = Color.WHITE
            c.drawRect(pic, paint)
            line.color = 0x332F6FD6
            line.strokeWidth = 0.7f * d
            var ly = pic.top + 10f * d
            while (ly < pic.bottom) { c.drawLine(pic.left, ly, pic.right, ly, line); ly += 8f * d }
            line.color = 0x55D32F2F
            c.drawLine(pic.left + 10f * d, pic.top, pic.left + 10f * d, pic.bottom, line)
        }
        c.restore()
        line.color = 0x33000000
        line.strokeWidth = 0.7f * d
        c.drawRect(pic, line)

        // The turned-down corner, with its shadow.
        path.reset()
        path.moveTo(cover.right - fold, cover.top)
        path.lineTo(cover.right - fold, cover.top + fold)
        path.lineTo(cover.right, cover.top + fold)
        path.close()
        paint.color = 0x33000000
        c.save()
        c.translate(-1f * d, 1.2f * d)
        c.drawPath(path, paint)
        c.restore()
        paint.shader = LinearGradient(cover.right - fold, cover.top, cover.right, cover.top + fold, ShelfArt.PAPER_EDGE, 0xFFD5CBB5.toInt(), Shader.TileMode.CLAMP)
        c.drawPath(path, paint)
        paint.shader = null

        // Title and date below the picture.
        val textW = cover.width() - 12f * d
        val title = n.note.title.ifBlank { context.getString(R.string.untitled) }
        val layout = titleLayout(title, textW, serif = false, maxLines = 2, maxSp = 12f, minSp = 10f, color = 0xFF2B2B2B.toInt(), centre = false)
        val ty = pic.bottom + 6f * d
        c.save()
        c.clipRect(cover.left, ty, cover.right, cover.bottom - 2f * d)
        c.translate(cover.left + 6f * d, ty)
        layout.draw(c)
        c.restore()
        var dateY = ty + layout.height + 12f * d
        if (n.author.isNotEmpty() && dateY < cover.bottom - 4f * d) {
            smallPaint.typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
            smallPaint.textSize = 9.5f * d
            smallPaint.letterSpacing = 0f
            smallPaint.color = 0xFF5A4630.toInt()
            smallPaint.textAlign = Paint.Align.LEFT
            c.drawText(TextUtils.ellipsize(n.author, smallPaint, textW, TextUtils.TruncateAt.END).toString(), cover.left + 6f * d, dateY, smallPaint)
            dateY += 12f * d
        }
        if (dateY < cover.bottom - 4f * d) {
            smallPaint.typeface = Typeface.DEFAULT
            smallPaint.textSize = 9f * d
            smallPaint.letterSpacing = 0f
            smallPaint.color = 0xFF7A7468.toInt()
            smallPaint.textAlign = Paint.Align.LEFT
            val date = android.text.format.DateUtils.formatDateTime(context, n.note.updatedAt, android.text.format.DateUtils.FORMAT_ABBREV_MONTH)
            c.drawText(date, cover.left + 6f * d, dateY, smallPaint)
        }

        // A red ribbon bookmark for favourites, coming out of the top of the pages.
        if (n.favorite) drawRibbon(c, cover.left + 12f * d, top + depth * 0.6f, cover.top, cover.top + cover.height() * 0.4f)
    }

    /** The title, wrapped and shrunk to fit [maxLines] lines. */
    private fun titleLayout(
        text: String, width: Float, serif: Boolean, maxLines: Int, maxSp: Float, minSp: Float, color: Int, centre: Boolean,
    ): StaticLayout {
        val w = width.toInt().coerceAtLeast(1)
        val key = "$text|$w|$serif"
        titleLayout?.let { if (key == layoutKey) return it }
        titlePaint.typeface = if (serif) Typeface.create(Typeface.SERIF, Typeface.BOLD) else Typeface.create("sans-serif-medium", Typeface.NORMAL)
        titlePaint.color = color
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        var sp = maxSp
        var layout: StaticLayout
        while (true) {
            titlePaint.textSize = sp * d
            val smallest = sp <= minSp
            // Words are never split across lines unless even the smallest size can't hold one;
            // then it is hyphenated like a printed spine label.
            val wordsFit = words.all { titlePaint.measureText(it) <= w }
            layout = StaticLayout.Builder.obtain(text, 0, text.length, titlePaint, w)
                .setAlignment(if (centre) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setHyphenationFrequency(if (smallest) Layout.HYPHENATION_FREQUENCY_FULL else Layout.HYPHENATION_FREQUENCY_NONE)
                .build()
            val fits = wordsFit && layout.lineCount <= maxLines && (0 until layout.lineCount).none { layout.getEllipsisCount(it) > 0 }
            if (fits || smallest) break
            sp -= 0.5f
        }
        titleLayout = layout
        layoutKey = key
        return layout
    }
}

// ====================================================================== adapter

/** The bookcase as a list of rows, so any number of books scroll smoothly. */
class ShelfAdapter(
    private val actions: ShelfActions,
    private val columns: () -> Int,
) : ListAdapter<Shelf.Row, RecyclerView.ViewHolder>(DIFF) {

    private val thumbs = ThumbCache()

    /** True while the hidden shelf is shown: its own section names and empty-shelf words. */
    var hiddenShelf = false
        @android.annotation.SuppressLint("NotifyDataSetChanged")
        set(value) {
            if (field == value) return
            field = value
            notifyDataSetChanged()
        }

    private class Holder(v: View) : RecyclerView.ViewHolder(v)

    override fun getItemViewType(position: Int) = when (getItem(position)) {
        is Shelf.Row.Header -> 0
        is Shelf.Row.Books, is Shelf.Row.Empty -> 1
        is Shelf.Row.More -> 2
        Shelf.Row.Base -> 3
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val v: View = when (viewType) {
            0 -> ShelfHeaderView(parent.context)
            1 -> ShelfRowView(parent.context, actions, thumbs)
            2 -> ShelfMoreView(parent.context)
            else -> ShelfBaseView(parent.context)
        }
        v.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        return Holder(v)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val ctx = holder.itemView.context
        when (val row = getItem(position)) {
            is Shelf.Row.Header -> {
                val title = ctx.getString(
                    when {
                        hiddenShelf && row.section == Shelf.Section.NOTEBOOKS -> R.string.shelf_hidden_notebooks
                        hiddenShelf -> R.string.shelf_hidden_notes
                        row.section == Shelf.Section.NOTEBOOKS -> R.string.shelf_notebooks
                        else -> R.string.shelf_notes
                    },
                )
                val count = ctx.resources.getQuantityString(
                    if (row.section == Shelf.Section.NOTEBOOKS) R.plurals.shelf_notebook_count else R.plurals.note_count,
                    row.count, row.count,
                )
                (holder.itemView as ShelfHeaderView).bind(
                    title, count, sortLabel(ctx, row.order), row.top, ctx.getString(R.string.sort_hint),
                ) { anchor -> actions.sortSection(row.section, row.order, anchor) }
            }
            is Shelf.Row.Books -> (holder.itemView as ShelfRowView).bindBooks(row.items, columns(), row.last)
            is Shelf.Row.Empty -> (holder.itemView as ShelfRowView).bindEmpty(row.section, hiddenShelf)
            is Shelf.Row.More -> {
                val more = holder.itemView as ShelfMoreView
                more.setExpanded(row.expanded)
                val b = more.button
                b.text = if (row.expanded) ctx.getString(R.string.shelf_show_fewer)
                else ctx.getString(R.string.shelf_show_all, row.total)
                b.setOnClickListener { actions.toggleSection(row.section) }
            }
            Shelf.Row.Base -> Unit
        }
    }

    companion object {
        /** "Title: A–Z", "Modified: newest first" and so on. */
        fun sortLabel(ctx: Context, order: SortOrder): String = ctx.getString(
            when (order) {
                SortOrder.NAME_AZ -> R.string.sort_label_name_az
                SortOrder.NAME_ZA -> R.string.sort_label_name_za
                SortOrder.MODIFIED_NEWEST -> R.string.sort_label_modified_newest
                SortOrder.MODIFIED_OLDEST -> R.string.sort_label_modified_oldest
                SortOrder.CREATED_NEWEST -> R.string.sort_label_created_newest
                SortOrder.CREATED_OLDEST -> R.string.sort_label_created_oldest
            },
        )

        private val DIFF = object : DiffUtil.ItemCallback<Shelf.Row>() {
            override fun areItemsTheSame(a: Shelf.Row, b: Shelf.Row) = a.key == b.key
            override fun areContentsTheSame(a: Shelf.Row, b: Shelf.Row) = a == b
        }
    }
}

// ====================================================================== sort panel

/**
 * The card-catalogue drawer that picks a section's order: an oak panel edged in brass, a
 * nameplate, and for each way of ordering (title, last modified, date created) a pair of
 * brass plates for the two directions. The chosen plate is polished brass; the others are
 * outlined, like the tag that opened the panel.
 */
object ShelfSortPanel {

    private data class Choice(val label: Int, val first: Pair<Int, SortOrder>, val second: Pair<Int, SortOrder>)

    private val CHOICES = listOf(
        Choice(R.string.sort_by_title, R.string.sort_a_z to SortOrder.NAME_AZ, R.string.sort_z_a to SortOrder.NAME_ZA),
        Choice(R.string.sort_by_modified, R.string.sort_newest to SortOrder.MODIFIED_NEWEST, R.string.sort_oldest to SortOrder.MODIFIED_OLDEST),
        Choice(R.string.sort_by_created, R.string.sort_newest to SortOrder.CREATED_NEWEST, R.string.sort_oldest to SortOrder.CREATED_OLDEST),
    )

    /** Show the panel under [anchor]; [onPick] gets the new order. */
    fun show(anchor: View, title: String, current: SortOrder, footnote: String?, onPick: (SortOrder) -> Unit) {
        val ctx = anchor.context
        val d = ctx.resources.displayMetrics.density
        val panel = PanelView(ctx)
        val column = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val p = (18 * d).toInt()
            setPadding(p, (14 * d).toInt(), p, (16 * d).toInt())
        }
        panel.addView(column)
        column.addView(PlateView(ctx, title.uppercase()), android.widget.LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, (34 * d).toInt(),
        ).apply { bottomMargin = (10 * d).toInt() })

        val popup = android.widget.PopupWindow(panel, (312 * d).toInt().coerceAtMost(anchor.rootView.width - (24 * d).toInt()),
            ViewGroup.LayoutParams.WRAP_CONTENT, true)
        for (choice in CHOICES) {
            val row = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(ctx).apply {
                setText(choice.label)
                setTextColor(0xFFF3E5C4.toInt())
                textSize = 14f
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
            }, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            for ((i, opt) in listOf(choice.first, choice.second).withIndex()) {
                val (label, order) = opt
                row.addView(brassButton(ctx, ctx.getString(label), selected = order == current) {
                    popup.dismiss()
                    if (order != current) onPick(order)
                }, android.widget.LinearLayout.LayoutParams(
                    (82 * d).toInt(), (34 * d).toInt(),
                ).apply { if (i == 1) marginStart = (8 * d).toInt() })
            }
            column.addView(row, android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (8 * d).toInt() })
        }
        if (footnote != null) {
            column.addView(TextView(ctx).apply {
                text = footnote
                setTextColor(0xB3EFE2C8.toInt())
                textSize = 11.5f
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                gravity = Gravity.CENTER
            }, android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (12 * d).toInt() })
        }
        popup.elevation = 16 * d
        popup.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        popup.isOutsideTouchable = true
        val xoff = (anchor.width - popup.width) / 2
        popup.showAsDropDown(anchor, xoff, -(8 * d).toInt())
    }

    /** A brass plate: polished when [selected], otherwise an outline on the dark oak. */
    private fun brassButton(ctx: Context, label: String, selected: Boolean, onClick: () -> Unit): View {
        val d = ctx.resources.displayMetrics.density
        val shape = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 6f * d
            if (selected) {
                orientation = android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM
                colors = intArrayOf(ShelfArt.BRASS_LIGHT, ShelfArt.BRASS, ShelfArt.BRASS_DARK)
                setStroke((1 * d).toInt(), 0x99FFF1C4.toInt())
            } else {
                setColor(0x40000000)
                setStroke((1 * d).toInt(), ShelfArt.BRASS)
            }
        }
        return TextView(ctx).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 12.5f
            maxLines = 1
            typeface = Typeface.create(Typeface.SERIF, if (selected) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (selected) ShelfArt.ENGRAVE else 0xFFF3E5C4.toInt())
            if (selected) setShadowLayer(0.01f, 0f, 0.8f * d, 0x66FFFFFF)
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x40FFFFFF), shape, null,
            )
            isSelected = selected
            contentDescription = label
            setOnClickListener { onClick() }
        }
    }

    /** The oak panel: grain, a bevelled edge and a thin brass inlay. */
    private class PanelView(context: Context) : FrameLayout(context) {
        private val d = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()

        init {
            setWillNotDraw(false)
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, 10f * d)
            }
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            r.set(0f, 0f, w, h)
            paint.shader = ShelfArt.wall(d)
            c.drawRoundRect(r, 10f * d, 10f * d, paint)
            paint.shader = LinearGradient(0f, 0f, 0f, h, 0x22FFFFFF, 0x55000000, Shader.TileMode.CLAMP)
            c.drawRoundRect(r, 10f * d, 10f * d, paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            // Bevel: light on top, dark below.
            paint.strokeWidth = 3f * d
            paint.shader = LinearGradient(0f, 0f, 0f, h, 0x66FFE2B0, 0x99000000.toInt(), Shader.TileMode.CLAMP)
            r.inset(1.5f * d, 1.5f * d)
            c.drawRoundRect(r, 9f * d, 9f * d, paint)
            // Brass inlay.
            paint.strokeWidth = 1f * d
            paint.shader = LinearGradient(0f, 0f, 0f, h, ShelfArt.BRASS_LIGHT, ShelfArt.BRASS_DARK, Shader.TileMode.CLAMP)
            r.inset(5f * d, 5f * d)
            c.drawRoundRect(r, 6f * d, 6f * d, paint)
            paint.shader = null
            paint.style = Paint.Style.FILL
        }
    }

    /** An engraved brass nameplate with two screws, like the shelf's section plates. */
    private class PlateView(context: Context, private val text: String) : View(context) {
        private val d = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            textSize = 12.5f * d
            letterSpacing = 0.16f
            textAlign = Paint.Align.CENTER
        }

        init {
            contentDescription = text
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            while (textPaint.measureText(text) > w - 40f * d && textPaint.textSize > 9f * d) textPaint.textSize -= 0.5f * d
            val plateW = min(w, textPaint.measureText(text) + 48f * d)
            val plate = RectF(w / 2f - plateW / 2f, 2f * d, w / 2f + plateW / 2f, h - 4f * d)
            paint.color = 0x66000000
            c.drawRoundRect(RectF(plate).apply { offset(1.5f * d, 2.5f * d) }, 4f * d, 4f * d, paint)
            paint.shader = LinearGradient(
                0f, plate.top, 0f, plate.bottom,
                intArrayOf(ShelfArt.BRASS_LIGHT, ShelfArt.BRASS, ShelfArt.BRASS_DARK), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawRoundRect(plate, 4f * d, 4f * d, paint)
            paint.shader = null
            for (sx in listOf(plate.left + 8f * d, plate.right - 8f * d)) {
                paint.color = ShelfArt.BRASS_DARK
                c.drawCircle(sx, plate.centerY(), 2.2f * d, paint)
                paint.color = 0x99FFFFFF.toInt()
                c.drawCircle(sx - 0.6f * d, plate.centerY() - 0.6f * d, 0.8f * d, paint)
            }
            val ty = plate.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            textPaint.color = 0x66FFFFFF
            c.drawText(text, w / 2f, ty + 0.8f * d, textPaint)
            textPaint.color = ShelfArt.ENGRAVE
            c.drawText(text, w / 2f, ty, textPaint)
        }
    }
}
