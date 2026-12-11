package com.inknotes.app.model

/**
 * A note's typed text as Markdown: text boxes in reading order (top to bottom, then left to
 * right), with bold / italic, headings (large bold text), bullet lists and checklists.
 * Handwriting can be added as recognised text with [extra].
 */
object MarkdownExport {

    fun note(doc: NoteDocument, extra: String = "", includeTitle: Boolean = true, pictureLabel: String = "Picture"): String {
        val out = StringBuilder()
        if (includeTitle && doc.title.isNotBlank()) out.append("# ").append(escapeLine(doc.title.trim())).append("\n\n")
        // Reading order; boxes whose tops are within a line of each other count as one row.
        val items = ArrayList<Pair<PageObject, Float>>()
        doc.texts.forEach { items += it to it.y }
        doc.images.forEach { items += it to it.y }
        val sorted = items.sortedWith(compareBy<Pair<PageObject, Float>>({ (it.second / ROW).toInt() }, { it.first.x }))
        for ((o, _) in sorted) {
            when (o) {
                is TextItem -> {
                    val md = text(o.text, o.spans, o.size)
                    if (md.isNotBlank()) out.append(md.trimEnd()).append("\n\n")
                }
                is ImageItem -> out.append("_(").append(pictureLabel).append(")_\n\n")
            }
        }
        if (extra.isNotBlank()) out.append(extra.trim()).append("\n\n")
        return out.toString().trimEnd() + "\n"
    }

    /** One text box: paragraphs, lists and inline bold / italic. */
    fun text(text: String, spans: List<TextSpan>, baseSize: Float = 18f): String {
        val out = StringBuilder()
        var start = 0
        while (start <= text.length) {
            var end = text.indexOf('\n', start)
            if (end < 0) end = text.length
            out.append(paragraph(text, start, end, spans, baseSize)).append('\n')
            if (end >= text.length) break
            start = end + 1
        }
        return out.toString().trimEnd('\n')
    }

    private fun paragraph(text: String, start: Int, end: Int, spans: List<TextSpan>, baseSize: Float): String {
        var s = start
        var prefix = ""
        TextLists.kindAt(text, start)?.let { k ->
            prefix = when (k) {
                TextLists.Kind.BULLET -> "- "
                TextLists.Kind.CHECKBOX -> "- [ ] "
                TextLists.Kind.CHECKED -> "- [x] "
            }
            s = minOf(end, start + k.prefix.length)
        }
        if (s >= end) return prefix.trimEnd()
        // A paragraph that is all large bold text reads as a heading.
        if (prefix.isEmpty()) {
            val size = minSize(spans, s, end, baseSize)
            val bold = covers(spans, SpanKind.BOLD, s, end)
            val level = when {
                bold && size >= 30f -> 1
                bold && size >= 24f -> 2
                bold && size >= 20f -> 3
                else -> 0
            }
            if (level > 0) return "#".repeat(level) + " " + escapeLine(text.substring(s, end).trim())
        }
        return prefix + inline(text, s, end, spans)
    }

    /** Text [s, e) with **bold** and *italic* markers around runs. */
    private fun inline(text: String, s: Int, e: Int, spans: List<TextSpan>): String {
        val out = StringBuilder()
        var i = s
        while (i < e) {
            val b = has(spans, SpanKind.BOLD, i)
            val it = has(spans, SpanKind.ITALIC, i)
            var j = i + 1
            while (j < e && has(spans, SpanKind.BOLD, j) == b && has(spans, SpanKind.ITALIC, j) == it) j++
            val run = escapeInline(text.substring(i, j))
            val marker = (if (b) "**" else "") + (if (it) "*" else "")
            if (marker.isEmpty() || run.isBlank()) {
                out.append(run)
            } else {
                // Markers must touch the words: keep surrounding spaces outside.
                val lead = run.length - run.trimStart().length
                val trail = run.length - run.trimEnd().length
                out.append(run, 0, lead).append(marker).append(run.trim()).append(marker.reversed())
                    .append(run, run.length - trail, run.length)
            }
            i = j
        }
        return out.toString()
    }

    private fun has(spans: List<TextSpan>, kind: SpanKind, at: Int) = spans.any { it.kind == kind && at >= it.start && at < it.end }

    private fun covers(spans: List<TextSpan>, kind: SpanKind, s: Int, e: Int): Boolean {
        for (i in s until e) if (!has(spans, kind, i)) return false
        return true
    }

    /** The smallest text size in [s, e) (ignoring spaces). */
    private fun minSize(spans: List<TextSpan>, s: Int, e: Int, base: Float): Float {
        var m = Float.MAX_VALUE
        for (i in s until e) {
            val sz = spans.lastOrNull { it.kind == SpanKind.SIZE && i >= it.start && i < it.end }?.value?.toFloatOrNull() ?: base
            m = minOf(m, sz)
        }
        return if (m == Float.MAX_VALUE) base else m
    }

    private fun escapeInline(s: String) = s.replace("\\", "\\\\").replace("*", "\\*").replace("_", "\\_")
        .replace("`", "\\`")

    private fun escapeLine(s: String) = escapeInline(s).replace("\n", " ")

    private const val ROW = 24f
}
