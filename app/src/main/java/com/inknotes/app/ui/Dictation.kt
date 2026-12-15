package com.inknotes.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.widget.EditText
import com.inknotes.app.text.DictationText
import java.util.Locale

/**
 * Speech typing into a text box: words appear at the cursor as they are spoken (greyed-out
 * guesses are replaced by the final words), and listening carries on through pauses until
 * [stop] is called. Uses the phone's own speech service (Google's on most phones).
 */
class Dictation(
    private val context: Context,
    /** Called when listening starts or stops. */
    private val onListening: (Boolean) -> Unit,
    /** A message for the user (a string resource), when dictation can't go on. */
    private val onProblem: (Int) -> Unit,
) {
    private var recognizer: SpeechRecognizer? = null
    private var target: EditText? = null
    /** Where the words of the current phrase start, and how long the guess shown so far is. */
    private var phraseStart = -1
    private var phraseLen = 0
    private var silentRounds = 0

    var listening = false
        private set

    val available: Boolean get() = SpeechRecognizer.isRecognitionAvailable(context)

    fun start(editor: EditText) {
        if (listening) return
        if (!available) {
            onProblem(com.inknotes.app.R.string.dictate_unavailable)
            return
        }
        target = editor
        recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply { setRecognitionListener(listener) }
        listening = true
        silentRounds = 0
        onListening(true)
        listen()
    }

    fun stop() {
        if (!listening && recognizer == null) return
        listening = false
        commitGuess()
        recognizer?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        recognizer = null
        target = null
        onListening(false)
    }

    private fun listen() {
        phraseStart = -1
        phraseLen = 0
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // Let people pause to think without being cut off.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
        }
        runCatching { recognizer?.startListening(intent) }.onFailure {
            onProblem(com.inknotes.app.R.string.dictate_unavailable)
            stop()
        }
    }

    /** Show [text] in place of the current guess; with [final], keep it and start a new phrase. */
    private fun show(text: String, final: Boolean) {
        val e = target ?: return
        val edit: Editable = e.text ?: return
        if (phraseStart < 0 || phraseStart + phraseLen > edit.length) {
            // A new phrase goes at the cursor (replacing any selected text).
            val selA = e.selectionStart.coerceIn(0, edit.length)
            val selB = e.selectionEnd.coerceIn(0, edit.length)
            val a = minOf(selA, selB)
            val b = maxOf(selA, selB)
            if (b > a) edit.delete(a, b)
            phraseStart = a
            phraseLen = 0
        }
        val joined = if (text.isBlank()) "" else DictationText.join(edit.subSequence(0, phraseStart), text)
        edit.replace(phraseStart, phraseStart + phraseLen, joined)
        phraseLen = joined.length
        e.setSelection((phraseStart + phraseLen).coerceAtMost(edit.length))
        if (final) {
            phraseStart = -1
            phraseLen = 0
        }
    }

    private fun commitGuess() {
        phraseStart = -1
        phraseLen = 0
    }

    private fun best(results: Bundle?): String? =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    private val listener: RecognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            val t = best(partialResults) ?: return
            if (t.isNotBlank()) show(t, final = false)
        }

        override fun onResults(results: Bundle?) {
            val t = best(results)
            if (!t.isNullOrBlank()) {
                show(t, final = true)
                silentRounds = 0
            } else {
                commitGuess()
            }
            // Keep listening for the next sentence until the microphone is tapped again.
            if (listening) listen()
        }

        override fun onError(error: Int) {
            if (!listening) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    commitGuess()
                    // Quiet for a long while: stop rather than keep the microphone open forever.
                    if (++silentRounds >= 4) stop() else listen()
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    onProblem(com.inknotes.app.R.string.dictate_no_permission)
                    stop()
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    // Restart on a fresh recognizer once.
                    recognizer?.let { runCatching { it.destroy() } }
                    recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply { setRecognitionListener(this@Dictation.listener) }
                    listen()
                }
                else -> {
                    onProblem(com.inknotes.app.R.string.dictate_failed)
                    stop()
                }
            }
        }
    }
}
