package com.inknotes.app.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Groups handwriting into lines (top to bottom, each left to right) so it can be recognised
 * a line at a time. Highlighter strokes are skipped. Strokes must be in page coordinates.
 */
object InkLines {

    class Line(val strokes: List<Stroke>) {
        val left: Float = strokes.minOf { it.bounds[0] }
        val top: Float = strokes.minOf { it.bounds[1] }
        val right: Float = strokes.maxOf { it.bounds[2] }
        val bottom: Float = strokes.maxOf { it.bounds[3] }
        val height: Float get() = bottom - top
    }

    fun group(strokes: List<Stroke>): List<Line> {
        val ink = strokes.filter { !it.tool.isHighlighter && it.pointCount > 0 }
        if (ink.isEmpty()) return emptyList()
        val heights = ink.map { it.bounds[3] - it.bounds[1] }.sorted()
        // Typical letter height; dots and dashes are far smaller, so use the upper half.
        val typical = max(heights[heights.size * 3 / 4], 8f)

        class Building(var top: Float, var bottom: Float, var centre: Float, val items: MutableList<Stroke>)
        val lines = ArrayList<Building>()
        // Tall strokes first, so lines form around letters before dots and accents join them.
        val order = ink.sortedByDescending { it.bounds[3] - it.bounds[1] }
        for (s in order) {
            val b = s.bounds
            val cy = (b[1] + b[3]) / 2f
            val h = b[3] - b[1]
            var best: Building? = null
            var bestDist = Float.MAX_VALUE
            for (l in lines) {
                val lineH = max(l.bottom - l.top, typical * 0.5f)
                val overlap = min(b[3], l.bottom) - max(b[1], l.top)
                val dist = abs(cy - l.centre)
                val fits = if (h < typical * 0.4f) {
                    // A dot, comma or accent belongs to the line just below or above it.
                    cy >= l.top - typical * 0.8f && cy <= l.bottom + typical * 0.5f
                } else dist < lineH * 0.6f || (h > 0f && overlap > min(h, lineH) * 0.5f)
                if (fits && dist < bestDist) { best = l; bestDist = dist }
            }
            if (best == null) {
                lines += Building(b[1], b[3], cy, mutableListOf(s))
            } else {
                best.items += s
                // A small mark (dot, comma) doesn't stretch the line.
                if (h >= typical * 0.4f) {
                    best.top = min(best.top, b[1])
                    best.bottom = max(best.bottom, b[3])
                    best.centre = (best.top + best.bottom) / 2f
                }
            }
        }
        return lines
            .map { l -> Line(l.items.sortedBy { it.bounds[0] }) }
            .sortedBy { it.top }
    }

    /**
     * A key that changes when the handwriting changes (strokes added, removed or rewritten), to
     * know when recognised text needs refreshing.
     */
    fun key(doc: NoteDocument): String {
        var h = 1125899906842597L
        var n = 0
        for (s in doc.strokes) {
            if (s.tool.isHighlighter) continue
            h = 31 * h + s.id.hashCode()
            h = 31 * h + s.pointCount
            n++
        }
        return "$n:${h.toString(36)}"
    }

    /** A text size for typed text replacing handwriting whose lines are [lineHeight] tall. */
    fun textSizeFor(lineHeight: Float, sizes: List<Float>): Float {
        val target = (lineHeight * 0.72f).coerceIn(12f, 72f)
        return sizes.minByOrNull { abs(it - target) } ?: target
    }
}
