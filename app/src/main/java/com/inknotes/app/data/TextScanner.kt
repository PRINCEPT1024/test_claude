package com.inknotes.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.inknotes.app.model.OcrIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Reads the words in notes' pictures and PDF pages with ML Kit's on-device text recognition
 * (through Google Play services; nothing leaves the phone), so search finds them. Runs in the
 * background after an import or a picture is added, a page at a time, and picks up where it
 * left off. Notes kept encrypted are skipped.
 */
class TextScanner(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val repo = NoteRepository.get(applicationContext)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val ids = withContext(repo.dispatcher) { repo.allNoteIds().sorted() }
            for (id in ids) {
                val pending = withContext(repo.dispatcher) { runCatching { repo.ocrPending(id) }.getOrDefault(emptyList()) }
                if (pending.isEmpty()) continue
                val read = LinkedHashMap<String, String>()
                var pdf: PdfReader? = null
                try {
                    for (key in pending) {
                        if (isStopped) return Result.success()
                        val bitmap = withContext(Dispatchers.IO) {
                            if (OcrIndex.isPdf(key)) {
                                if (pdf == null) pdf = repo.ocrPdf(id)?.let { runCatching { PdfReader(it) }.getOrNull() }
                                pdf?.page(OcrIndex.pdfPage(key))
                            } else {
                                repo.decodeImage(id, OcrIndex.imageFile(key), MAX_SIDE)
                            }
                        }
                        val text = if (bitmap == null) "" else try {
                            withContext(Dispatchers.Default) {
                                OcrIndex.clean(Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), 60, TimeUnit.SECONDS).text)
                            }
                        } catch (e: Exception) {
                            // The recognition model is still downloading (or Play services is
                            // busy): keep what was read and try again later.
                            if (isUnavailable(e)) {
                                withContext(repo.dispatcher) { repo.saveOcr(id, read) }
                                return Result.retry()
                            }
                            ""
                        } finally {
                            bitmap.recycle()
                        }
                        read[key] = text
                        if (read.size >= FLUSH_EVERY) {
                            withContext(repo.dispatcher) { repo.saveOcr(id, read) }
                            read.clear()
                        }
                    }
                } finally {
                    pdf?.close()
                    withContext(repo.dispatcher) { repo.saveOcr(id, read) }
                }
            }
            return Result.success()
        } finally {
            recognizer.close()
        }
    }

    private fun Bitmap?.recycle() { if (this != null && !isRecycled) recycle() }

    private fun isUnavailable(e: Throwable): Boolean {
        var c: Throwable? = e
        while (c != null) {
            if (c is MlKitException && c.errorCode == MlKitException.UNAVAILABLE) return true
            c = c.cause
        }
        return false
    }

    /** A PDF's pages as pictures big enough to read. */
    private class PdfReader(file: File) : AutoCloseable {
        private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        private val renderer = PdfRenderer(fd)

        fun page(index: Int): Bitmap? {
            if (index !in 0 until renderer.pageCount) return null
            return runCatching {
                renderer.openPage(index).use { p ->
                    // About 200 dpi for a printed page, the size text recognition reads best.
                    val s = min(PDF_SCALE, MAX_SIDE.toFloat() / max(p.width, p.height).coerceAtLeast(1))
                    val w = (p.width * s).toInt().coerceAtLeast(1)
                    val h = (p.height * s).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    bmp
                }
            }.getOrNull()
        }

        override fun close() {
            runCatching { renderer.close() }
            runCatching { fd.close() }
        }
    }

    companion object {
        private const val WORK = "read-words"
        private const val MAX_SIDE = 2400
        private const val PDF_SCALE = 200f / 72f
        private const val FLUSH_EVERY = 6

        /** Read whatever hasn't been read yet, soon (once the battery isn't low). */
        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<TextScanner>()
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
