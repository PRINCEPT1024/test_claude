package com.inknotes.app.ai

import android.content.Context
import com.inknotes.app.R
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.export.NoteShare
import com.inknotes.app.model.AskRank
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.StudyAi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The study tools' side of the app: what of a note is sent to Claude (pictures of its pages, the
 * text the app knows, an imported PDF) and the student's API key. Calls run on the IO pool.
 */
class StudyTools(private val context: Context, private val repo: NoteRepository) {

    /** A note's pages and words, ready to send. */
    suspend fun noteParts(doc: NoteDocument, maxPages: Int = MAX_PAGES): List<ClaudeClient.Part> = withContext(Dispatchers.IO) {
        val parts = ArrayList<ClaudeClient.Part>()
        val title = doc.title.ifBlank { context.getString(R.string.untitled) }
        parts += ClaudeClient.Part.Text("Note: \"$title\". Pictures of its pages follow, top to bottom.")
        val images = NoteShare(context, repo).studyImages(doc, maxPages)
        images.forEach { parts += ClaudeClient.Part.Jpeg(it) }
        doc.pdf?.let { p ->
            val f = repo.pdfFile(doc.id, p.fileName)
            val bytes = if (f.isFile && f.length() in 1..MAX_PDF_BYTES && p.pageCount <= MAX_PDF_PAGES) repo.readNoteFile(doc.id, f) else null
            if (bytes != null && bytes.size in 1..MAX_PDF_BYTES) {
                parts += ClaudeClient.Part.Text("The note is written on this PDF (its full text and pages):")
                parts += ClaudeClient.Part.Pdf(bytes, title)
            }
        }
        val text = StudyAi.noteText(doc)
        if (text.isNotBlank()) parts += ClaudeClient.Part.Text("Text the app already has for this note:\n$text")
        parts
    }

    /** Is there anything in the note to study? */
    fun hasContent(doc: NoteDocument): Boolean =
        doc.strokes.isNotEmpty() || doc.texts.any { it.text.isNotBlank() } || doc.images.isNotEmpty() ||
            doc.shapes.isNotEmpty() || doc.pdf != null || doc.recordings.any { it.transcript.isNotEmpty() }

    /** Run one Claude request with the saved key; throws [ClaudeClient.AiException]. */
    suspend fun request(parts: List<ClaudeClient.Part>, schema: Map<String, Any>): String = withContext(Dispatchers.IO) {
        val key = apiKey(context) ?: throw ClaudeClient.AiException(ClaudeClient.AiException.Kind.BAD_KEY)
        ClaudeClient(key).use { it.json(StudyAi.SYSTEM, parts, schema) }
    }

    /** Make flashcards from [doc] and add them to the deck; returns how many were new. */
    suspend fun makeCards(doc: NoteDocument): Int {
        val parts = noteParts(doc)
        val pages = parts.count { it is ClaudeClient.Part.Jpeg }
        val count = StudyAi.suggestedCount(StudyAi.noteText(doc).length, pages)
        val json = request(parts + ClaudeClient.Part.Text(StudyAi.cardsPrompt(title(doc), count)), StudyAi.cardsSchema)
        val pairs = StudyAi.parseCards(json)
        var added = 0
        withContext(repo.dispatcher) { repo.updateDeck { added = it.addNew(doc.id, pairs, System.currentTimeMillis()) } }
        return added
    }

    suspend fun quiz(doc: NoteDocument): List<StudyAi.Question> {
        val parts = noteParts(doc)
        val pages = parts.count { it is ClaudeClient.Part.Jpeg }
        val count = (StudyAi.suggestedCount(StudyAi.noteText(doc).length, pages) / 2).coerceIn(5, 12)
        val json = request(parts + ClaudeClient.Part.Text(StudyAi.quizPrompt(title(doc), count)), StudyAi.quizSchema)
        return StudyAi.parseQuiz(json)
    }

    /** Answer [question] from all notes; also returns the notes that were sent. */
    suspend fun ask(question: String): Pair<StudyAi.Answer, List<AskRank.Note>> {
        val notes = withContext(repo.dispatcher) {
            // Hidden and password-protected notes are never sent.
            repo.openNotes().map { AskRank.Note(it.id, it.title, it.text, it.updatedAt) }
        }
        val picked = AskRank.pick(question, notes, ASK_BUDGET_CHARS)
        if (picked.isEmpty()) return StudyAi.Answer(context.getString(R.string.ai_ask_no_notes), emptyList()) to emptyList<AskRank.Note>()
        val parts = listOf(
            ClaudeClient.Part.Text(AskRank.context(picked, context.getString(R.string.untitled))),
            ClaudeClient.Part.Text(StudyAi.askPrompt(question)),
        )
        val answer = StudyAi.parseAnswer(request(parts, StudyAi.askSchema))
        val ids = picked.map { it.id }.toSet()
        return answer.copy(sources = answer.sources.filter { it in ids }) to picked
    }

    suspend fun lecture(doc: NoteDocument): StudyAi.Lecture {
        val parts = noteParts(doc)
        val hasTranscript = doc.recordings.any { it.transcript.isNotEmpty() }
        val json = request(parts + ClaudeClient.Part.Text(StudyAi.lecturePrompt(title(doc), hasTranscript)), StudyAi.lectureSchema)
        return StudyAi.parseLecture(json)
    }

    private fun title(doc: NoteDocument) = doc.title.ifBlank { context.getString(R.string.untitled) }

    companion object {
        private const val PREFS = "ai"
        private const val KEY_API = "api_key"
        /** Pages sent per request: enough for a lecture's notes without making requests huge. */
        const val MAX_PAGES = 24
        private const val MAX_PDF_BYTES = 15L * 1024 * 1024
        private const val MAX_PDF_PAGES = 300
        private const val ASK_BUDGET_CHARS = 200_000

        fun apiKey(context: Context): String? =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_API, null)?.trim()?.takeIf { it.isNotEmpty() }

        fun setApiKey(context: Context, key: String?) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
                if (key.isNullOrBlank()) remove(KEY_API) else putString(KEY_API, key.trim())
            }.apply()
        }

        /** What to tell the student when a request fails. */
        fun message(context: Context, e: Throwable): String = when ((e as? ClaudeClient.AiException)?.kind) {
            ClaudeClient.AiException.Kind.BAD_KEY -> context.getString(R.string.ai_err_key)
            ClaudeClient.AiException.Kind.NO_ACCESS -> context.getString(R.string.ai_err_access)
            ClaudeClient.AiException.Kind.RATE_LIMIT -> context.getString(R.string.ai_err_rate)
            ClaudeClient.AiException.Kind.BUSY -> context.getString(R.string.ai_err_busy)
            ClaudeClient.AiException.Kind.NETWORK -> context.getString(R.string.ai_err_network)
            ClaudeClient.AiException.Kind.TOO_LARGE -> context.getString(R.string.ai_err_large)
            ClaudeClient.AiException.Kind.REFUSED -> context.getString(R.string.ai_err_refused)
            ClaudeClient.AiException.Kind.CUT_OFF -> context.getString(R.string.ai_err_cut)
            ClaudeClient.AiException.Kind.OTHER -> context.getString(R.string.ai_err_other, e.message.orEmpty().take(200))
            null -> context.getString(R.string.ai_err_other, e.message.orEmpty().take(200))
        }
    }
}
