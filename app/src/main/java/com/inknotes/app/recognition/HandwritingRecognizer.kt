package com.inknotes.app.recognition

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizer
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.recognition.Ink
import com.google.mlkit.vision.digitalink.recognition.RecognitionContext
import com.google.mlkit.vision.digitalink.recognition.WritingArea
import com.inknotes.app.model.Geometry
import com.inknotes.app.model.InkLines
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.Stroke
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Handwriting recognition on the device (Google ML Kit). The recognition model for the
 * device language (about 20 MB) is downloaded once; after that everything works offline.
 */
object HandwritingRecognizer {

    private val modelManager by lazy { RemoteModelManager.getInstance() }

    private val model: DigitalInkRecognitionModel by lazy {
        DigitalInkRecognitionModel.builder(identifierFor(Locale.getDefault())).build()
    }

    @Volatile private var recognizer: DigitalInkRecognizer? = null

    private fun identifierFor(locale: Locale): DigitalInkRecognitionModelIdentifier {
        val tags = listOf(locale.toLanguageTag(), locale.language, "en-US")
        for (t in tags) {
            val id = runCatching { DigitalInkRecognitionModelIdentifier.fromLanguageTag(t) }.getOrNull()
            if (id != null) return id
        }
        return DigitalInkRecognitionModelIdentifier.EN_US
    }

    suspend fun isReady(): Boolean = runCatching { modelManager.isModelDownloaded(model).await() }.getOrDefault(false)

    /** Download the model if needed; true once it is there. */
    suspend fun download(wifiOnly: Boolean): Boolean {
        if (isReady()) return true
        val conditions = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
        return runCatching { modelManager.download(model, conditions).await(); true }.getOrDefault(false)
    }

    private fun client(): DigitalInkRecognizer =
        recognizer ?: synchronized(this) {
            recognizer ?: DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model).build())
                .also { recognizer = it }
        }

    /** Recognise one line of writing; null if nothing could be read. */
    suspend fun recognizeLine(line: InkLines.Line, preContext: String = ""): String? {
        val ink = Ink.builder()
        for (s in line.strokes) {
            val b = Ink.Stroke.builder()
            val p = s.points
            var i = 0
            while (i + 1 < p.size) {
                b.addPoint(Ink.Point.create(p[i], p[i + 1]))
                i += 3
            }
            ink.addStroke(b.build())
        }
        if (ink.isEmpty) return null
        val context = RecognitionContext.builder()
            .setPreContext(preContext.takeLast(20))
            .setWritingArea(WritingArea(maxOf(line.right - line.left, 1f) * 1.2f, maxOf(line.height, 1f) * 1.5f))
            .build()
        val result = runCatching { client().recognize(ink.build(), context).await() }.getOrNull() ?: return null
        return result.candidates.firstOrNull()?.text?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Recognise [strokes] (page coordinates) line by line, top to bottom. */
    suspend fun recognize(strokes: List<Stroke>): String {
        val out = ArrayList<String>()
        for (line in InkLines.group(strokes)) {
            recognizeLine(line, out.lastOrNull().orEmpty())?.let { out += it }
        }
        return out.joinToString("\n")
    }

    /** Every stroke of a note in page coordinates (ink on pictures included). */
    fun pageStrokes(doc: NoteDocument): List<Stroke> = doc.strokes.mapNotNull { s ->
        val anchor = s.anchorId ?: return@mapNotNull s
        val img = doc.image(anchor) ?: return@mapNotNull null
        Geometry.anchoredToPage(s, img)
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { cont.resume(it) }
        addOnFailureListener { cont.resumeWithException(it) }
        addOnCanceledListener { cont.cancel() }
    }
}
