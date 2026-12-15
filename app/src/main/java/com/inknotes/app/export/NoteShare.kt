package com.inknotes.app.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.util.Base64
import androidx.core.content.FileProvider
import com.inknotes.app.canvas.BitmapProvider
import com.inknotes.app.canvas.NoteRenderer
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.data.PdfPageCache
import com.inknotes.app.model.MarkdownExport
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.WebExport
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Turns notes into files to share: a PDF, one picture per page, Markdown text, or a web page
 * that opens in any browser. Files are written to the app's cache and handed to other apps
 * through the share sheet. Build on a background thread; [intent] on the main thread.
 */
class NoteShare(private val context: Context, private val repo: NoteRepository) {

    /**
     * How to print a PDF as a book: its cover ([title], [author], cover [color]) and the
     * order of its sections and notes ([outline]; a null note id is a section).
     */
    class BookInfo(val title: String, val author: String, val color: Int, val outline: List<OutlineItem>)

    class OutlineItem(val title: String, val level: Int, val noteId: String?)

    enum class Format(val mime: String, val ext: String) {
        PDF("application/pdf", "pdf"),
        IMAGES("image/png", "png"),
        MARKDOWN("text/markdown", "md"),
        WEB("text/html", "html"),
    }

    private val shareDir = File(context.cacheDir, "share")

    /**
     * Write [docs] (snapshot copies) as [format]. [title] names the files (the note, or the
     * notebook when several notes are shared). Returns the files, or empty if nothing came out.
     */
    fun build(
        docs: List<NoteDocument>, title: String, format: Format, untitled: String, textLabel: String, pictureLabel: String,
        book: BookInfo? = null, labels: PdfExporter.Labels? = null,
    ): List<File> {
        shareDir.deleteRecursively()
        shareDir.mkdirs()
        val name = { ext: String -> WebExport.fileName(title, untitled, ext) }
        return when (format) {
            Format.PDF -> {
                val f = File(shareDir, name("pdf"))
                withSources(docs) { sources ->
                    FileOutputStream(f).use { out ->
                        if (book != null && labels != null) {
                            val byId = sources.associateBy { it.doc.id }
                            val parts = book.outline.mapNotNull { item ->
                                if (item.noteId == null) PdfExporter.Part.Section(item.title, item.level)
                                else byId[item.noteId]?.let { PdfExporter.Part.Note(item.title.ifBlank { untitled }, item.level, it.doc) }
                            }
                            PdfExporter.exportBook(PdfExporter.Book(book.title.ifBlank { untitled }, book.author, book.color, parts, labels), byId, out)
                        } else {
                            PdfExporter.exportAll(sources, out)
                        }
                    }
                }
                listOf(f)
            }
            Format.MARKDOWN -> {
                val f = File(shareDir, name("md"))
                val md = if (docs.size == 1) MarkdownExport.note(docs[0], extra = docs[0].inkText, pictureLabel = pictureLabel)
                else buildString {
                    append("# ").append(title.trim()).append("\n\n")
                    for (d in docs) {
                        val body = MarkdownExport.note(d, extra = d.inkText, includeTitle = false, pictureLabel = pictureLabel).trim()
                        append("## ").append(d.title.ifBlank { untitled }.trim()).append("\n\n")
                        if (body.isNotEmpty()) append(body).append("\n\n")
                    }
                }
                f.writeText(md)
                listOf(f)
            }
            Format.IMAGES -> {
                val out = ArrayList<File>()
                withSources(docs) { sources ->
                    for (src in sources) {
                        val base = WebExport.fileName(src.doc.title, untitled, "").removeSuffix(".")
                        renderPages(src, IMAGE_WIDTH) { index, count, bmp ->
                            val suffix = if (count > 1 || sources.size > 1) " ${index + 1}" else ""
                            val f = uniqueFile("$base$suffix.png")
                            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            out += f
                        }
                    }
                }
                out
            }
            Format.WEB -> {
                val notes = ArrayList<WebExport.Note>()
                withSources(docs) { sources ->
                    for (src in sources) {
                        val pages = ArrayList<String>()
                        renderPages(src, WEB_WIDTH) { _, _, bmp ->
                            val bytes = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, 82, bytes)
                            pages += Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
                        }
                        val text = MarkdownExport.note(src.doc, extra = src.doc.inkText, includeTitle = false, pictureLabel = pictureLabel)
                        notes += WebExport.Note(src.doc.title.ifBlank { untitled }, pages, text)
                    }
                }
                val f = File(shareDir, name("html"))
                f.writeText(WebExport.page(title.ifBlank { untitled }, notes, textLabel = textLabel))
                listOf(f)
            }
        }
    }

    /**
     * Pictures of [doc] for Claude to read, as JPEGs about [width] pixels wide: its sheets, or on
     * an infinite canvas the content cut into A4-shaped slices, top to bottom (at most [maxImages]).
     */
    fun studyImages(doc: NoteDocument, maxImages: Int, width: Int = STUDY_WIDTH): List<ByteArray> =
        withSources(listOf(doc)) { sources ->
            val src = sources[0]
            val r = NoteRenderer().apply { pdfPages = src.pdfPages; pdfSync = true }
            studyRects(r, doc).take(maxImages).map { jpeg(renderRect(r, src, it, width)) }
        }

    /** Pictures of the given areas of [doc] (page units), e.g. single Cornell sheets. */
    fun regionImages(doc: NoteDocument, rects: List<RectF>, width: Int = STUDY_WIDTH): List<ByteArray> =
        withSources(listOf(doc)) { sources ->
            val src = sources[0]
            val r = NoteRenderer().apply { pdfPages = src.pdfPages; pdfSync = true }
            rects.map { jpeg(renderRect(r, src, it, width)) }
        }

    private fun studyRects(r: NoteRenderer, doc: NoteDocument): List<RectF> {
        val layout = doc.layout
        if (layout.isPaged) {
            return (0 until r.contentPageCount(doc)).map { i ->
                val top = layout.pageTop(i)
                RectF(0f, top, layout.width, top + layout.height)
            }
        }
        val area = r.contentBounds(doc) ?: return emptyList()
        area.inset(-MARGIN, -MARGIN)
        val sliceH = max(400f, area.width() * 1.414f)
        val out = ArrayList<RectF>()
        var top = area.top
        while (top < area.bottom) {
            out += RectF(area.left, top, area.right, min(area.bottom, top + sliceH))
            top += sliceH
        }
        return out
    }

    private fun renderRect(r: NoteRenderer, src: PdfExporter.Source, rect: RectF, width: Int): Bitmap {
        val doc = src.doc
        val s = min(width / rect.width(), MAX_SCALE)
        r.pdfScale = s
        val bmp = Bitmap.createBitmap((rect.width() * s).toInt().coerceAtLeast(1), (rect.height() * s).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(s, s)
        c.translate(-rect.left, -rect.top)
        c.clipRect(rect)
        val layout = doc.layout
        if (layout.isPaged) {
            val i = layout.pageIndexAt(rect.top)
            val top = layout.pageTop(i)
            val sheet = RectF(0f, top, layout.width, top + layout.height)
            r.drawPaper(c, doc.background, rect, doc.paperColor, sheet, doc, i)
            r.drawPdfPage(c, doc, i, sheet)
        } else {
            r.drawPaper(c, doc.background, rect, doc.paperColor, doc = doc)
        }
        r.drawContent(c, doc, src.bitmaps)
        r.drawFloatingLayer(c, doc, src.bitmaps)
        return bmp
    }

    private fun jpeg(bmp: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
        bmp.recycle()
        return out.toByteArray()
    }

    /** A share-sheet intent for [files] (from [build]). */
    fun intent(files: List<File>, format: Format, subject: String): Intent {
        val uris = files.map { FileProvider.getUriForFile(context, "${context.packageName}.files", it) }
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        send.type = format.mime
        send.putExtra(Intent.EXTRA_SUBJECT, subject)
        if (format == Format.MARKDOWN && files.size == 1) send.putExtra(Intent.EXTRA_TEXT, files[0].readText())
        // Lets the receiving app read every file (and shows a preview of the first).
        val clip = ClipData.newRawUri(subject, uris[0])
        for (u in uris.drop(1)) clip.addItem(ClipData.Item(u))
        send.clipData = clip
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, subject)
    }

    private fun uniqueFile(name: String): File {
        var f = File(shareDir, name)
        var n = 2
        while (f.exists()) {
            f = File(shareDir, name.substringBeforeLast('.') + " ($n)." + name.substringAfterLast('.'))
            n++
        }
        return f
    }

    /** Opens each note's pictures and PDF pages for the duration of [block]. */
    private fun <T> withSources(docs: List<NoteDocument>, block: (List<PdfExporter.Source>) -> T): T {
        val opened = ArrayList<PdfPageCache>()
        try {
            val sources = docs.map { d ->
                val pdf = d.pdf?.let { p ->
                    val file = repo.pdfFile(d.id, p.fileName)
                    if (file.exists()) runCatching { PdfPageCache(file) }.getOrNull()?.also { opened += it } else null
                }
                PdfExporter.Source(d, docBitmaps(d), pdf)
            }
            return block(sources)
        } finally {
            opened.forEach { it.close() }
        }
    }

    private fun docBitmaps(d: NoteDocument): BitmapProvider {
        val cache = HashMap<String, Bitmap?>()
        return BitmapProvider { name -> cache.getOrPut(name) { repo.decodeImage(d.id, name) } }
    }

    /**
     * Draw each page of a note as a picture about [targetW] pixels wide (the whole content for
     * an infinite canvas) and hand it to [onPage]; the bitmap is recycled afterwards.
     */
    private fun renderPages(src: PdfExporter.Source, targetW: Int, onPage: (Int, Int, Bitmap) -> Unit) {
        val doc = src.doc
        val r = NoteRenderer().apply {
            pdfPages = src.pdfPages
            pdfSync = true
        }
        if (doc.layout.isPaged) {
            val layout = doc.layout
            val count = r.contentPageCount(doc)
            val s = targetW / layout.width
            r.pdfScale = s
            for (i in 0 until count) {
                val bmp = Bitmap.createBitmap(targetW, (layout.height * s).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                val top = layout.pageTop(i)
                val sheet = RectF(0f, top, layout.width, top + layout.height)
                c.scale(s, s)
                c.translate(0f, -top)
                c.clipRect(sheet)
                r.drawPaper(c, doc.background, sheet, doc.paperColor, sheet, doc, i)
                r.drawPdfPage(c, doc, i, sheet)
                r.drawContent(c, doc, src.bitmaps)
                r.drawFloatingLayer(c, doc, src.bitmaps)
                onPage(i, count, bmp)
                bmp.recycle()
            }
        } else {
            val area = r.contentBounds(doc) ?: RectF(0f, 0f, PageLayout.A4_PORTRAIT.width, PageLayout.A4_PORTRAIT.height)
            area.inset(-MARGIN, -MARGIN)
            val longest = max(area.width(), area.height())
            val s = min(min(targetW * 1.5f / area.width(), MAX_SCALE), MAX_SIDE / longest)
            val w = (area.width() * s).toInt().coerceAtLeast(1)
            val h = (area.height() * s).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.scale(s, s)
            c.translate(-area.left, -area.top)
            r.drawPaper(c, doc.background, area, doc.paperColor, doc = doc)
            r.drawContent(c, doc, src.bitmaps)
            r.drawFloatingLayer(c, doc, src.bitmaps)
            onPage(0, 1, bmp)
            bmp.recycle()
        }
    }

    companion object {
        /** About 150 dpi on an A4 / Letter sheet. */
        private const val IMAGE_WIDTH = 1240
        private const val WEB_WIDTH = 1100
        /** Wide enough for Claude to read handwriting, small enough to send quickly. */
        private const val STUDY_WIDTH = 1000
        private const val MARGIN = 32f
        private const val MAX_SCALE = 2f
        private const val MAX_SIDE = 4096f
    }
}
