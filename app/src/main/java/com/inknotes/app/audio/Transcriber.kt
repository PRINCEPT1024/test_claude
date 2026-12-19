package com.inknotes.app.audio

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import com.inknotes.app.model.TranscriptPart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Turns a recording into text with the phone's own on-device speech recognition (Android 13+):
 * the audio file is decoded to 16 kHz mono PCM and streamed to the recogniser, which answers in
 * segments. Nothing leaves the phone. Times are approximate (where the audio had got to when each
 * segment came back).
 */
object Transcriber {

    class TranscribeException(val reason: Reason) : Exception(reason.name)

    enum class Reason {
        /** Older Android, or no on-device recogniser (e.g. Google speech services missing). */
        UNSUPPORTED,
        /** The language pack was missing; a download has been started. */
        LANGUAGE_DOWNLOADING,
        /** The language can't be recognised on this phone. */
        LANGUAGE_MISSING,
        /** Microphone permission is needed by the recogniser. */
        NO_PERMISSION,
        FAILED,
    }

    private const val RATE = 16_000
    /** About how much audio sits in the pipe ahead of the recogniser. */
    private const val PIPE_LAG_MS = 64 * 1024 * 1000L / (RATE * 2)

    fun isSupported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    /** Transcribe [file]; [onProgress] gets 0..1 on the main thread. Call from the main thread. */
    suspend fun transcribe(context: Context, file: File, durationMs: Long, locale: Locale, onProgress: (Float) -> Unit): List<TranscriptPart> {
        if (Build.VERSION.SDK_INT < 33 || !isSupported(context)) throw TranscribeException(Reason.UNSUPPORTED)
        return run33(context, file, durationMs, locale, onProgress)
    }

    @RequiresApi(33)
    private suspend fun run33(context: Context, file: File, durationMs: Long, locale: Locale, onProgress: (Float) -> Unit): List<TranscriptPart> {
        val pipe = ParcelFileDescriptor.createPipe()
        val readSide = pipe[0]
        val writeSide = pipe[1]
        val writtenMs = AtomicLong(0)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
        }
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        var feeder: Thread? = null
        try {
            return suspendCancellableCoroutine { cont ->
                val parts = ArrayList<TranscriptPart>()
                var segmentStart = 0L
                var done = false
                fun finish(error: Throwable?) {
                    if (done) return
                    done = true
                    if (error == null) cont.resume(parts) else cont.resumeWithException(error)
                }
                fun addSegment(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                    if (!text.isNullOrEmpty()) parts += TranscriptPart(segmentStart, text)
                    segmentStart = maxOf(segmentStart, writtenMs.get() - PIPE_LAG_MS)
                    if (durationMs > 0) onProgress((writtenMs.get().toFloat() / durationMs).coerceIn(0f, 1f))
                }
                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit
                    override fun onPartialResults(partialResults: Bundle?) = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                    override fun onSegmentResults(segmentResults: Bundle) = addSegment(segmentResults)
                    override fun onEndOfSegmentedSession() = finish(null)
                    override fun onResults(results: Bundle?) { addSegment(results); finish(null) }
                    override fun onError(error: Int) {
                        when (error) {
                            // Silence at the end, or nothing more to hear: keep what we have.
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> finish(null)
                            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> {
                                val downloading = runCatching { recognizer.triggerModelDownload(intent); true }.getOrDefault(false)
                                finish(TranscribeException(if (downloading && error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) Reason.LANGUAGE_DOWNLOADING else Reason.LANGUAGE_MISSING))
                            }
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> finish(TranscribeException(Reason.NO_PERMISSION))
                            else -> finish(TranscribeException(Reason.FAILED))
                        }
                    }
                })
                recognizer.startListening(intent)
                feeder = Thread({
                    try {
                        ParcelFileDescriptor.AutoCloseOutputStream(writeSide).use { out -> decodeTo(file, out, writtenMs) }
                    } catch (_: IOException) {
                        // The recogniser stopped reading (finished, failed or cancelled).
                    } catch (_: Exception) {
                    }
                }, "transcribe-feed").also { it.start() }
                cont.invokeOnCancellation { /* cleanup below */ }
            }
        } finally {
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
            runCatching { readSide.close() }
            feeder?.let { t -> withContext(Dispatchers.IO) { runCatching { t.join(2_000) } } }
        }
    }

    /** Decode the audio track of [file] to 16 kHz mono 16-bit PCM and write it to [out]. */
    private fun decodeTo(file: File, out: OutputStream, writtenMs: AtomicLong) {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: run { extractor.release(); return }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()
        var inRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val resampler = Resampler(RATE)
        var totalOut = 0L
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        try {
            while (true) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buf = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        inRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    outIndex >= 0 -> {
                        val buf = codec.getOutputBuffer(outIndex)
                        if (buf != null && info.size > 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val shorts = ShortArray(info.size / 2)
                            buf.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().get(shorts)
                            val pcm = resampler.push(shorts, channels.coerceAtLeast(1), inRate)
                            if (pcm.isNotEmpty()) {
                                out.write(pcm)
                                totalOut += pcm.size / 2
                                writtenMs.set(totalOut * 1000L / RATE)
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            extractor.release()
        }
    }

    /** Down-mix to mono and resample by linear interpolation, keeping position across calls. */
    private class Resampler(private val outRate: Int) {
        private var pos = 0.0
        private var last: Short = 0

        fun push(interleaved: ShortArray, channels: Int, inRate: Int): ByteArray {
            val frames = interleaved.size / channels
            if (frames == 0) return ByteArray(0)
            val mono = ShortArray(frames) { f ->
                var sum = 0
                for (c in 0 until channels) sum += interleaved[f * channels + c]
                (sum / channels).toShort()
            }
            val step = inRate.toDouble() / outRate
            val out = java.io.ByteArrayOutputStream(((frames / step) * 2 + 4).toInt())
            // pos counts input samples from the last sample of the previous block (at 0), so
            // block sample j sits at j + 1; interpolate between the two samples around pos.
            while (pos < frames) {
                val i = pos.toInt()
                val frac = pos - i
                val a = if (i == 0) last.toInt() else mono[i - 1].toInt()
                val b = mono[i].toInt()
                val v = (a + (b - a) * frac).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out.write(v and 0xFF)
                out.write((v shr 8) and 0xFF)
                pos += step
            }
            pos -= frames
            last = mono[frames - 1]
            return out.toByteArray()
        }
    }
}
