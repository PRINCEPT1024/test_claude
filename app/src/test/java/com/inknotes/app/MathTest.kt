package com.inknotes.app

import com.inknotes.app.model.InkLines
import com.inknotes.app.model.MathEngine
import com.inknotes.app.model.Stroke
import com.inknotes.app.model.StrokeTool
import com.inknotes.app.model.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MathTest {

    private fun value(s: String, degrees: Boolean = true) = MathEngine.eval(MathEngine.parse(MathEngine.normalize(s)), emptyMap(), degrees)

    @Test
    fun evaluatesHandwrittenArithmetic() {
        assertEquals(14.0, value("2+3×4"), 1e-12)
        assertEquals(20.0, value("(2+3)4"), 1e-12)
        assertEquals(-4.0, value("-2^2"), 1e-12)
        assertEquals(2.5, value("10 ÷ 4"), 1e-12)
        assertEquals(12.0, value("3x4"), 1e-12)
        assertEquals(2.5, value("2,5"), 1e-12)
        assertEquals(3.0, value("√9"), 1e-12)
        assertEquals(9.0, value("3²"), 1e-12)
        assertEquals(120.0, value("5!"), 1e-12)
        assertEquals(0.5, value("sin(30)"), 1e-12)
        assertEquals(0.5, value("sin 30"), 1e-12)
        assertEquals(Math.PI * 2, value("2π"), 1e-12)
        assertEquals(1.0, value("sin(pi/2)", degrees = false), 1e-12)
        assertEquals(5.0, value("|-5|"), 1e-12)
        assertEquals(2.0, value("log 100"), 1e-12)
    }

    @Test
    fun showsArithmeticStepByStep() {
        val r = MathEngine.solve("2 + 3 × (4 − 1) =")
        assertEquals("= 11", r.answer)
        assertEquals(listOf("2 + 3 × (4 − 1)", "= 2 + 3 × 3", "= 2 + 9", "= 11"), r.steps)
        assertEquals("= 1/3 ≈ 0.333333", MathEngine.solve("1/3").answer)
    }

    @Test
    fun solvesLinearEquations() {
        val r = MathEngine.solve("2x + 3 = 11")
        assertEquals("x = 4", r.answer)
        assertTrue(r.steps.any { it.startsWith("Subtract 3") })
        assertTrue(r.steps.any { it.startsWith("Divide both sides by 2") })
        assertEquals("x = 2", MathEngine.solve("3(x - 1) = x + 1").answer)
        assertEquals("x = −5/2 ≈ −2.5", MathEngine.solve("2x + 5 = 0").answer)
        assertEquals("No solution", MathEngine.solve("x + 1 = x + 2").answer)
    }

    @Test
    fun solvesQuadratics() {
        val r = MathEngine.solve("x^2 - 5x + 6 = 0")
        assertEquals("x = 2 or x = 3", r.answer)
        assertTrue(r.steps.any { it.startsWith("Discriminant") })
        assertEquals("x = 3", MathEngine.solve("x² - 6x + 9 = 0").answer)
        assertTrue(MathEngine.solve("x^2 + 1 = 0").answer.startsWith("No real solution"))
        assertEquals("x = −2 or x = 2", MathEngine.solve("X² = 4").answer)
    }

    @Test
    fun solvesOtherEquationsNumerically() {
        assertEquals("x ≈ 1 or x ≈ 2 or x ≈ 3", MathEngine.solve("x^3 - 6x^2 + 11x - 6 = 0").answer)
        val trig = MathEngine.solve("sin(x) = 0.5")
        assertTrue(trig.answer, trig.answer.contains("x ≈ 30"))
        assertTrue(trig.answer.contains("x ≈ 150"))
    }

    @Test
    fun functionsGraph() {
        val r = MathEngine.solve("y = 2x + 1")
        assertNotNull(r.graph)
        assertEquals("y = 2x + 1", r.answer)
        val g = MathEngine.solve("f(x) = (x+1)^2")
        assertEquals("f(x) = x² + 2x + 1", g.answer)
        val segs = MathEngine.sample(MathEngine.parse("1/x"), -2.0, 2.0, 400)
        assertEquals(2, segs.size) // broken at the pole
        val (lo, hi) = MathEngine.yRange(MathEngine.sample(MathEngine.parse("x^2"), -3.0, 3.0))
        assertTrue(lo <= 0.0 && hi >= 8.0)
        assertEquals(2.0, MathEngine.niceStep(17.0), 1e-12)
    }

    @Test
    fun rejectsNonsense() {
        assertTrue(runCatching { MathEngine.solve("2 + * 3") }.isFailure)
        assertTrue(runCatching { MathEngine.solve("x + y = 3") }.isFailure)
        assertTrue(runCatching { MathEngine.solve("(2 + 3") }.isFailure)
    }

    @Test
    fun convertsUnits() {
        assertEquals(3.10686, Units.parse("5 km to miles")!!.result, 1e-5)
        assertEquals(30.48, Units.parse("12 in to cm")!!.result, 1e-9)
        assertEquals(22.2222, Units.parse("72 °F in C")!!.result, 1e-4)
        assertEquals(7.71618, Units.parse("3.5 kg = ? lb")!!.result, 1e-5)
        assertEquals(300.0, Units.parse("5 min to s")!!.result, 1e-9)
        assertEquals(100.0, Units.parse("27.7778 m/s in km/h")!!.result, 1e-3)
        assertEquals("5 km = 3.106856 mi", Units.parse("5 km to mi")!!.answer)
        assertNull(Units.parse("5 kg to km"))
        assertNull(Units.parse("2x + 3 = 11"))
    }

    @Test
    fun groupsHandwritingIntoLines() {
        fun s(id: String, x: Float, y: Float, h: Float = 20f) =
            Stroke(id, StrokeTool.PEN, 0, 2f, floatArrayOf(x, y, 0.5f, x + 10f, y + h, 0.5f))
        val strokes = listOf(
            s("b2", 60f, 100f), s("a1", 10f, 0f), s("b1", 10f, 102f), s("a2", 40f, 4f),
            s("dot", 25f, -8f, 2f), // the dot of an i, above line one
            Stroke("hl", StrokeTool.HIGHLIGHTER, 0, 20f, floatArrayOf(0f, 50f, 1f, 100f, 50f, 1f)),
        )
        val lines = InkLines.group(strokes)
        assertEquals(2, lines.size)
        assertEquals(listOf("a1", "dot", "a2"), lines[0].strokes.map { it.id })
        assertEquals(listOf("b1", "b2"), lines[1].strokes.map { it.id })
        assertEquals(24f, InkLines.textSizeFor(32f, listOf(14f, 18f, 24f, 32f)))
    }

    @Test
    fun handwritingTextIsSavedAndSearchable() {
        val d = com.inknotes.app.model.NoteDocument.create("n")
        d.strokes += Stroke("s", StrokeTool.PEN, 0, 2f, floatArrayOf(0f, 0f, 0.5f, 10f, 10f, 0.5f))
        val key = InkLines.key(d)
        d.inkText = "photosynthesis"
        d.inkTextKey = key
        val back = com.inknotes.app.model.NoteSerializer.fromJson(com.inknotes.app.model.NoteSerializer.toJson(d))
        assertEquals("photosynthesis", back.inkText)
        assertEquals(key, InkLines.key(back))
        assertTrue(com.inknotes.app.model.NoteSerializer.metaJson(d).contains("photosynthesis"))
        d.strokes += Stroke("t", StrokeTool.PEN, 0, 2f, floatArrayOf(0f, 0f, 0.5f))
        assertTrue(InkLines.key(d) != key) // more ink: read it again
    }
}
