package com.inknotes.app.model

import org.json.JSONObject

/**
 * Words read from a note's pictures and PDF pages by on-device text recognition (ocr.json in
 * the note's folder), so search finds what is printed or written in them. Keyed by picture
 * file ("img:<file>") and PDF page ("pdf:<index>"); an empty text means "read, nothing found".
 */
class OcrIndex(
    val texts: MutableMap<String, String> = linkedMapOf(),
    /** Pages of the note's PDF, once known (to tell when all are read). */
    var pdfPages: Int = -1,
) {
    fun has(key: String) = key in texts

    /** What is still to read, given the picture files in the note's folder and its PDF's pages. */
    fun pending(imageFiles: Collection<String>, pdfPageCount: Int): List<String> {
        val out = ArrayList<String>()
        for (f in imageFiles.sorted()) if (!has(img(f))) out += img(f)
        for (i in 0 until pdfPageCount) if (!has(pdf(i))) out += pdf(i)
        return out
    }

    /** Search words for a note with [images] (file names still in it) and, if [withPdf], its PDF. */
    fun searchText(images: Collection<String>, withPdf: Boolean, max: Int = MAX_CHARS): String {
        val sb = StringBuilder()
        fun add(t: String?) {
            if (t.isNullOrBlank() || sb.length >= max) return
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(t.trim().take(max - sb.length))
        }
        for (f in images) add(texts[img(f)])
        if (withPdf) {
            texts.keys.filter { it.startsWith(PDF) }.sortedBy { it.removePrefix(PDF).toIntOrNull() ?: 0 }.forEach { add(texts[it]) }
        }
        return sb.toString()
    }

    fun toJson(): String = JSONObject()
        .put("v", 1)
        .put("pdfPages", pdfPages)
        .put("texts", JSONObject().apply { texts.forEach { (k, v) -> put(k, v) } })
        .toString()

    companion object {
        const val FILE = "ocr.json"
        /** Most words kept for search per note (a long book stays quick to list). */
        const val MAX_CHARS = 200_000
        private const val IMG = "img:"
        private const val PDF = "pdf:"

        fun img(fileName: String) = IMG + fileName
        fun pdf(page: Int) = PDF + page
        fun isPdf(key: String) = key.startsWith(PDF)
        fun pdfPage(key: String): Int = key.removePrefix(PDF).toIntOrNull() ?: -1
        fun imageFile(key: String): String = key.removePrefix(IMG)

        fun fromJson(json: String?): OcrIndex {
            val o = runCatching { JSONObject(json ?: return OcrIndex()) }.getOrNull() ?: return OcrIndex()
            val idx = OcrIndex(pdfPages = o.optInt("pdfPages", -1))
            o.optJSONObject("texts")?.let { t -> for (k in t.keys()) idx.texts[k] = t.optString(k) }
            return idx
        }

        /** Recognised text tidied for search: lines joined, runs of spaces squeezed. */
        fun clean(text: String): String =
            text.lineSequence().map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }.joinToString("\n")
    }
}
