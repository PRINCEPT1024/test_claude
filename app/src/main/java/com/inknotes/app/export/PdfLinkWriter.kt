package com.inknotes.app.export

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Makes areas of a finished PDF clickable, jumping to another page (Android's PDF writer can't).
 *
 * The file is not rewritten: the links are added as an incremental update (new annotation
 * objects, new versions of the pages that hold them, a new cross-reference section pointing
 * back to the old one), which every PDF reader understands. A file this can't follow (no
 * classic cross-reference table, a page that already has annotations) is returned unchanged
 * where it matters, so the worst case is a link that isn't clickable.
 */
object PdfLinkWriter {

    /**
     * A clickable area on page [page] (0-based), in PDF units with the origin at the bottom
     * left ([left], [bottom], [right], [top]), going to page [destPage] scrolled so that
     * [destTop] (from the bottom) is at the top of the window.
     */
    data class Link(
        val page: Int,
        val left: Float,
        val bottom: Float,
        val right: Float,
        val top: Float,
        val destPage: Int,
        val destTop: Float,
    )

    private data class Ref(val num: Int, val gen: Int)

    fun addLinks(pdf: ByteArray, links: List<Link>): ByteArray {
        if (links.isEmpty()) return pdf
        return runCatching { write(pdf, links) }.getOrNull() ?: pdf
    }

    private fun write(pdf: ByteArray, links: List<Link>): ByteArray? {
        // ISO-8859-1 maps every byte to one char and back, so offsets stay byte offsets.
        val s = String(pdf, StandardCharsets.ISO_8859_1)
        val sx = s.lastIndexOf("startxref")
        if (sx < 0) return null
        val prev = Regex("""startxref\s+(\d+)""").find(s, sx)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        if (!s.startsWith("xref", prev)) return null // a cross-reference stream: not handled
        val tr = s.lastIndexOf("trailer", sx)
        if (tr < 0) return null
        val trailer = s.substring(tr, sx)
        val size = Regex("""/Size\s+(\d+)""").find(trailer)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val root = ref(Regex("""/Root\s+(\d+)\s+(\d+)\s+R""").find(trailer)) ?: return null
        val info = ref(Regex("""/Info\s+(\d+)\s+(\d+)\s+R""").find(trailer))
        val offsets = xrefTable(s, prev)

        fun body(r: Ref): String? {
            val off = offsets[r.num] ?: return null
            val head = Regex("""\G\s*${r.num}\s+${r.gen}\s+obj""").find(s, off) ?: return null
            val end = s.indexOf("endobj", head.range.last)
            if (end < 0) return null
            return s.substring(head.range.last + 1, end).trim()
        }

        // Pages in reading order (the page tree may be nested).
        val catalog = body(root) ?: return null
        val pagesRoot = ref(Regex("""/Pages\s+(\d+)\s+(\d+)\s+R""").find(catalog)) ?: return null
        val pages = ArrayList<Ref>()
        fun walk(r: Ref, depth: Int) {
            if (depth > 32) return
            val b = body(r) ?: return
            if (Regex("""/Type\s*/Pages\b""").containsMatchIn(b)) {
                val kids = Regex("""/Kids\s*\[([^\]]*)]""").find(b)?.groupValues?.get(1) ?: return
                for (m in Regex("""(\d+)\s+(\d+)\s+R""").findAll(kids)) walk(Ref(m.groupValues[1].toInt(), m.groupValues[2].toInt()), depth + 1)
            } else {
                pages += r
            }
        }
        walk(pagesRoot, 0)
        if (pages.isEmpty()) return null

        val out = ByteArrayOutputStream()
        out.write(pdf)
        var pos = pdf.size
        fun emit(text: String) {
            val b = text.toByteArray(StandardCharsets.ISO_8859_1)
            out.write(b)
            pos += b.size
        }
        if (!s.endsWith("\n")) emit("\n")
        val written = LinkedHashMap<Int, Pair<Int, Int>>() // object -> (offset, gen)
        var next = size
        for ((pageIndex, group) in links.groupBy { it.page }.toSortedMap()) {
            val page = pages.getOrNull(pageIndex) ?: continue
            val dict = body(page) ?: continue
            if ("/Annots" in dict || !dict.startsWith("<<")) continue
            val annots = ArrayList<Int>()
            for (l in group) {
                val dest = pages.getOrNull(l.destPage) ?: continue
                val num = next++
                written[num] = pos to 0
                emit(
                    "$num 0 obj\n<< /Type /Annot /Subtype /Link /F 4 /Border [0 0 0] " +
                        "/Rect [${n(l.left)} ${n(l.bottom)} ${n(l.right)} ${n(l.top)}] " +
                        "/Dest [${dest.num} ${dest.gen} R /XYZ null ${n(l.destTop)} null] >>\nendobj\n",
                )
                annots += num
            }
            if (annots.isEmpty()) continue
            written[page.num] = pos to page.gen
            emit("${page.num} ${page.gen} obj\n<< /Annots [${annots.joinToString(" ") { "$it 0 R" }}] ${dict.substring(2).trimStart()}\nendobj\n")
        }
        if (written.isEmpty()) return null

        val xref = pos
        // Object 0 heads the free list in every section, as readers expect.
        val sb = StringBuilder("xref\n0 1\n0000000000 65535 f \n")
        // One subsection per run of consecutive object numbers.
        val nums = written.keys.sorted()
        var i = 0
        while (i < nums.size) {
            var j = i
            while (j + 1 < nums.size && nums[j + 1] == nums[j] + 1) j++
            sb.append(nums[i]).append(' ').append(j - i + 1).append('\n')
            for (k in i..j) {
                val (off, gen) = written.getValue(nums[k])
                sb.append(String.format(java.util.Locale.ROOT, "%010d %05d n \n", off, gen))
            }
            i = j + 1
        }
        sb.append("trailer\n<< /Size ").append(maxOf(size, next))
            .append(" /Root ").append(root.num).append(' ').append(root.gen).append(" R")
        if (info != null) sb.append(" /Info ").append(info.num).append(' ').append(info.gen).append(" R")
        sb.append(" /Prev ").append(prev).append(" >>\nstartxref\n").append(xref).append("\n%%EOF\n")
        emit(sb.toString())
        return out.toByteArray()
    }

    private fun ref(m: MatchResult?): Ref? = m?.let { Ref(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }

    /** Object offsets from the classic cross-reference table at [at] (and the ones it updates). */
    private fun xrefTable(s: String, at: Int): Map<Int, Int> {
        val out = HashMap<Int, Int>()
        var start = at
        val seen = HashSet<Int>()
        while (start >= 0 && seen.add(start) && s.startsWith("xref", start)) {
            val p = start + 4
            val tr = s.indexOf("trailer", p)
            if (tr < 0) break
            val section = s.substring(p, tr)
            val lines = section.split('\n', '\r').map { it.trim() }.filter { it.isNotEmpty() }
            var li = 0
            while (li < lines.size) {
                val head = lines[li].split(Regex("\\s+"))
                if (head.size != 2) { li++; continue }
                val first = head[0].toIntOrNull() ?: break
                val count = head[1].toIntOrNull() ?: break
                for (k in 0 until count) {
                    val e = lines.getOrNull(li + 1 + k)?.split(Regex("\\s+")) ?: break
                    if (e.size >= 3 && e[2] == "n") out.putIfAbsent(first + k, e[0].toInt())
                }
                li += 1 + count
            }
            // Older sections (an already-updated file) fill in what newer ones didn't list.
            val prev = Regex("""/Prev\s+(\d+)""").find(s.substring(tr, minOf(s.length, tr + 400)))?.groupValues?.get(1)?.toIntOrNull()
            start = prev ?: -1
        }
        return out
    }

    private fun n(f: Float): String =
        if (f == f.toLong().toFloat()) f.toLong().toString() else String.format(java.util.Locale.ROOT, "%.2f", f)
}
