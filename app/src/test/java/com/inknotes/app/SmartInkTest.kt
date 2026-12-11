package com.inknotes.app

import com.inknotes.app.model.ShapeKind
import com.inknotes.app.model.SmartInk
import com.inknotes.app.model.Stroke
import com.inknotes.app.model.StrokeTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class SmartInkTest {

    /** Points along a polyline with a little hand wobble. */
    private fun poly(vararg xy: Float, wobble: Float = 1.5f, step: Float = 4f): FloatArray {
        val out = ArrayList<Float>()
        var k = 0
        for (i in 0 until xy.size / 2 - 1) {
            val x0 = xy[i * 2]; val y0 = xy[i * 2 + 1]; val x1 = xy[i * 2 + 2]; val y1 = xy[i * 2 + 3]
            val n = maxOf(2, (Math.hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()) / step).toInt())
            for (j in 0 until n) {
                val t = j / n.toFloat()
                val w = wobble * sin(k++ * 0.35).toFloat() // a gentle hand wobble
                out += x0 + (x1 - x0) * t + w; out += y0 + (y1 - y0) * t - w; out += 0.5f
            }
        }
        out += xy[xy.size - 2]; out += xy[xy.size - 1]; out += 0.5f
        return out.toFloatArray()
    }

    private fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float, turns: Float = 1.03f): FloatArray {
        val n = 80
        return FloatArray(n * 3) { i ->
            val a = 2 * Math.PI * turns * (i / 3) / n
            when (i % 3) { 0 -> cx + rx * cos(a).toFloat(); 1 -> cy + ry * sin(a).toFloat(); else -> 0.5f }
        }
    }

    @Test
    fun recognisesLines() {
        val f = SmartInk.recognize(poly(10f, 100f, 210f, 103f))!!
        assertEquals(ShapeKind.LINE, f.kind)
        assertEquals(0f, f.rotation, 0.01f) // snapped level
        assertEquals(200f, f.w, 4f)
        val diag = SmartInk.recognize(poly(0f, 0f, 100f, 98f))!!
        assertEquals(45f, diag.rotation, 0.01f)
    }

    @Test
    fun recognisesClosedShapes() {
        assertEquals(ShapeKind.RECTANGLE, SmartInk.recognize(poly(0f, 0f, 200f, 0f, 200f, 100f, 0f, 100f, 2f, 3f))!!.kind)
        // Started in the middle of an edge.
        assertEquals(ShapeKind.RECTANGLE, SmartInk.recognize(poly(100f, 0f, 200f, 0f, 200f, 100f, 0f, 100f, 0f, 0f, 98f, 2f))!!.kind)
        val e = SmartInk.recognize(ellipse(100f, 100f, 80f, 40f))!!
        assertEquals(ShapeKind.ELLIPSE, e.kind)
        assertEquals(160f, e.w, 12f)
        assertEquals(80f, e.h, 12f)
        assertEquals(ShapeKind.ELLIPSE, SmartInk.recognize(ellipse(0f, 0f, 50f, 50f))!!.kind)
        val tri = SmartInk.recognize(poly(100f, 0f, 200f, 150f, 0f, 150f, 99f, 2f))!!
        assertEquals(ShapeKind.TRIANGLE, tri.kind)
        assertEquals(0f, tri.rotation, 0.01f)
        assertEquals(200f, tri.w, 8f)
        assertEquals(150f, tri.h, 8f)
        val right = SmartInk.recognize(poly(0f, 0f, 0f, 150f, 200f, 150f, 2f, 2f))!!
        assertEquals(ShapeKind.RIGHT_TRIANGLE, right.kind)
        assertEquals(0f, right.rotation, 0.01f)
        assertEquals(ShapeKind.DIAMOND, SmartInk.recognize(poly(100f, 0f, 200f, 60f, 100f, 120f, 0f, 60f, 98f, 2f))!!.kind)
    }

    @Test
    fun leavesScribblesAlone() {
        assertNull(SmartInk.recognize(poly(0f, 0f, 3f, 3f)))
        // A wavy open line (handwriting-like).
        assertNull(SmartInk.recognize(poly(0f, 0f, 20f, 30f, 40f, 0f, 60f, 30f, 80f, 0f, 100f, 30f)))
    }

    @Test
    fun recognisesArrows() {
        val one = SmartInk.recognize(poly(0f, 100f, 200f, 100f, 170f, 80f, 200f, 100f, 170f, 120f))!!
        assertEquals(ShapeKind.ARROW, one.kind)
        val e = one.ends()
        assertTrue(e[2] > e[0]) // points right
        // Shaft plus a separate head stroke.
        val shaft = Stroke("l", StrokeTool.PEN, 0, 3f, poly(0f, 50f, 200f, 50f))
        val head = Stroke("v", StrokeTool.PEN, 0, 3f, poly(180f, 35f, 201f, 50f, 180f, 65f, wobble = 0f))
        val d = SmartInk.tidyDiagram(listOf(shaft, head))
        assertEquals(setOf("l", "v"), d.replaced)
        assertEquals(1, d.shapes.size)
        assertEquals(ShapeKind.ARROW, d.shapes[0].kind)
    }

    @Test
    fun straightensSketchedTables() {
        fun s(id: String, vararg xy: Float) = Stroke(id, StrokeTool.PEN, 0, 2f, poly(*xy))
        val strokes = listOf(
            s("frame", 0f, 0f, 300f, 0f, 300f, 200f, 0f, 200f, 1f, 2f),
            s("h1", 5f, 68f, 290f, 64f),
            s("h2", 10f, 135f, 295f, 138f),
            s("v1", 152f, 6f, 148f, 195f),
        )
        val d = SmartInk.tidyDiagram(strokes)
        assertEquals(4, d.shapes.size)
        val rules = d.shapes.filter { it.kind == ShapeKind.LINE }
        val horizontal = rules.filter { abs(it.rotation) < 1f }.map { it.ends() }.sortedBy { it[1] }
        assertEquals(2, horizontal.size)
        for (h in horizontal) { assertEquals(0f, minOf(h[0], h[2]), 3f); assertEquals(300f, maxOf(h[0], h[2]), 3f) }
        assertEquals(200f / 3, horizontal[0][1], 2f) // evened out into thirds
        assertEquals(400f / 3, horizontal[1][1], 2f)
        val vertical = rules.first { abs(abs(it.rotation) - 90f) < 1f }.ends()
        assertEquals(150f, vertical[0], 2f)
        assertEquals(0f, minOf(vertical[1], vertical[3]), 3f)
        assertEquals(200f, maxOf(vertical[1], vertical[3]), 3f)
    }

    @Test
    fun linesUpBoxes() {
        fun box(id: String, x: Float, y: Float, w: Float, h: Float) =
            Stroke(id, StrokeTool.PEN, 0, 2f, poly(x, y, x + w, y, x + w, y + h, x, y + h, x + 1, y + 2))
        val d = SmartInk.tidyDiagram(listOf(box("a", 0f, 0f, 100f, 60f), box("b", 200f, 8f, 104f, 56f)))
        val (a, b) = d.shapes
        assertEquals(a.cy, b.cy, 0.5f)
        assertEquals(a.h, b.h, 0.5f)
    }

    @Test
    fun tidiesHandwriting() {
        fun letter(id: String, x: Float, base: Float, h: Float) =
            Stroke(id, StrokeTool.PEN, 0, 2f, floatArrayOf(x, base - h, 0.5f, x + 8f, base, 0.5f))
        // A line sloping down by 10 units per 100, starting a little right of the margin.
        val line1 = (0 until 5).map { letter("a$it", 10f + it * 25f, 50f + it * 2.5f, 20f) }
        val line2 = (0 until 5).map { letter("b$it", 0f + it * 25f, 100f, 20f) }
        val tidy = SmartInk.tidyHandwriting(line1 + line2).associateBy { it.id }
        assertTrue(tidy.keys.all { it.startsWith("a") })
        val bottoms = tidy.values.map { it.bounds[3] }
        assertTrue(bottoms.max() - bottoms.min() < 3f) // level now
        assertEquals(0f, tidy.values.minOf { it.bounds[0] }, 1.5f) // moved to the margin
        assertNotNull(tidy["a0"])
    }
}
