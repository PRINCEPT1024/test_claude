package com.inknotes.app.model

/**
 * A note or a whole notebook as one self-contained web page (pictures embedded), which opens
 * in any browser on any device: pages are shown as pictures (handwriting, drawings and all),
 * followed by the note's typed text so it can be searched and copied.
 */
object WebExport {

    /** One note: its title, its pages as base64 JPEG data, and its typed text (Markdown). */
    class Note(val title: String, val pagesJpegBase64: List<String>, val text: String)

    fun page(title: String, notes: List<Note>, subtitle: String = "", textLabel: String = "Text"): String {
        val sb = StringBuilder()
        sb.append("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
        sb.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
        sb.append("<title>").append(escape(title)).append("</title>\n")
        sb.append("<style>\n").append(CSS).append("</style>\n</head>\n<body>\n")
        sb.append("<header><h1>").append(escape(title)).append("</h1>")
        if (subtitle.isNotBlank()) sb.append("<p class=\"sub\">").append(escape(subtitle)).append("</p>")
        sb.append("</header>\n")
        if (notes.size > 1) {
            sb.append("<nav><ol>")
            notes.forEachIndexed { i, n -> sb.append("<li><a href=\"#n").append(i + 1).append("\">").append(escape(n.title)).append("</a></li>") }
            sb.append("</ol></nav>\n")
        }
        notes.forEachIndexed { i, n ->
            sb.append("<article id=\"n").append(i + 1).append("\">\n")
            if (notes.size > 1) sb.append("<h2>").append(escape(n.title)).append("</h2>\n")
            n.pagesJpegBase64.forEachIndexed { p, data ->
                sb.append("<img class=\"page\" loading=\"lazy\" alt=\"")
                    .append(escape("${n.title} – ${p + 1}")).append("\" src=\"data:image/jpeg;base64,")
                    .append(data).append("\">\n")
            }
            if (n.text.isNotBlank()) {
                sb.append("<details><summary>").append(escape(textLabel)).append("</summary><pre>")
                    .append(escape(n.text.trim())).append("</pre></details>\n")
            }
            sb.append("</article>\n")
        }
        sb.append("</body>\n</html>\n")
        return sb.toString()
    }

    fun escape(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) when (c) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&#39;")
            else -> sb.append(c)
        }
        return sb.toString()
    }

    /** A file name made from a title (no characters that file systems reject). */
    fun fileName(title: String, fallback: String, ext: String): String {
        val base = title.trim().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").take(80).trim().ifEmpty { fallback }
        return "$base.$ext"
    }

    private val CSS = """
        :root { color-scheme: light dark; --bg: #eceef2; --fg: #1c1d21; --muted: #5d6270; --card: #fff; }
        @media (prefers-color-scheme: dark) { :root { --bg: #16171a; --fg: #e8e9ec; --muted: #a0a4ae; --card: #23252a; } }
        * { box-sizing: border-box; }
        body { margin: 0; padding: 16px; background: var(--bg); color: var(--fg);
               font: 16px/1.5 system-ui, -apple-system, "Segoe UI", Roboto, sans-serif; }
        header, nav, article { max-width: 900px; margin: 0 auto 24px; }
        h1 { font-size: 1.6rem; margin: 8px 0 4px; }
        h2 { font-size: 1.25rem; margin: 32px 0 12px; }
        .sub { color: var(--muted); margin: 0; }
        nav ol { background: var(--card); border-radius: 12px; padding: 12px 12px 12px 36px; margin: 0; }
        nav a { color: inherit; }
        img.page { display: block; width: 100%; height: auto; margin: 0 0 16px; border-radius: 6px;
                   background: #fff; box-shadow: 0 1px 4px rgba(0,0,0,.18); }
        details { background: var(--card); border-radius: 12px; padding: 12px 16px; }
        summary { cursor: pointer; color: var(--muted); }
        pre { white-space: pre-wrap; word-wrap: break-word; font: inherit; margin: 12px 0 0; }
    """.trimIndent() + "\n"
}
