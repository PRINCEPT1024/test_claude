package com.inknotes.app.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.inknotes.app.canvas.PdfPages
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors

/**
 * Renders pages of a PDF file for display. Pages are made in the background at a few fixed
 * widths and kept in a memory cache; until a sharp copy is ready, the best one already made
 * is shown and [onPageReady] is called when there is something better to draw.
 */
class PdfPageCache(file: File, private val onPageReady: () -> Unit = {}) : PdfPages, Closeable {

    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(fd)
    private val lock = Any()
    @Volatile private var closed = false
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "pdf-render").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val main = Handler(Looper.getMainLooper())
    private val pending = HashSet<String>()

    private val cache = object : LruCache<String, Bitmap>(cacheBytes()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    val pageCount: Int get() = synchronized(lock) { if (closed) 0 else renderer.pageCount }

    private fun key(index: Int, w: Int) = "$index@$w"

    override fun page(index: Int, widthPx: Int): Bitmap? {
        if (closed) return null
        val w = bucket(widthPx)
        cache.get(key(index, w))?.let { return it }
        schedule(index, w)
        // Something to show meanwhile: the sharpest smaller copy, else any copy.
        for (b in BUCKETS.reversed()) if (b != w) cache.get(key(index, b))?.let { return it }
        return null
    }

    override fun pageNow(index: Int, widthPx: Int): Bitmap? {
        val w = bucket(widthPx)
        cache.get(key(index, w))?.let { return it }
        return render(index, w)
    }

    private fun schedule(index: Int, w: Int) {
        val k = key(index, w)
        synchronized(pending) { if (!pending.add(k)) return }
        executor.execute {
            try {
                if (!closed && cache.get(k) == null && render(index, w) != null) main.post { if (!closed) onPageReady() }
            } finally {
                synchronized(pending) { pending.remove(k) }
            }
        }
    }

    private fun render(index: Int, w: Int): Bitmap? = synchronized(lock) {
        if (closed || index < 0 || index >= renderer.pageCount) return null
        runCatching {
            renderer.openPage(index).use { p ->
                val h = (w.toLong() * p.height / p.width.coerceAtLeast(1)).toInt().coerceIn(1, w * 4)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                cache.put(key(index, w), bmp)
                bmp
            }
        }.getOrNull()
    }

    override fun close() {
        if (closed) return
        closed = true
        executor.shutdownNow()
        synchronized(lock) {
            runCatching { renderer.close() }
            runCatching { fd.close() }
        }
        cache.evictAll()
    }

    companion object {
        private val BUCKETS = intArrayOf(256, 512, 1024, 1536, 2048)

        /** The smallest fixed width at least [px] wide (so zooming reuses a few sizes). */
        fun bucket(px: Int): Int = BUCKETS.firstOrNull { it >= px } ?: BUCKETS.last()

        private fun cacheBytes(): Int = (Runtime.getRuntime().maxMemory() / 6).coerceAtMost(160L * 1024 * 1024).toInt()

        /** Page sizes (PDF points) of [file]; throws for files that aren't readable PDFs. */
        fun pageSizes(file: File): List<Pair<Float, Float>> {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { r ->
                    return (0 until r.pageCount).map { i -> r.openPage(i).use { it.width.toFloat() to it.height.toFloat() } }
                }
            }
        }

        /** First page as a small picture (for the library). */
        fun thumbnail(file: File, widthPx: Int): Bitmap? = runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { r ->
                    if (r.pageCount == 0) return null
                    r.openPage(0).use { p ->
                        val h = (widthPx.toLong() * p.height / p.width.coerceAtLeast(1)).toInt().coerceIn(1, widthPx * 4)
                        val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        }.getOrNull()
    }
}
