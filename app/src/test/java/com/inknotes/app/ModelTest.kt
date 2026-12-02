package com.inknotes.app

import com.inknotes.app.model.Geometry
import com.inknotes.app.model.ImageItem
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NoteSerializer
import com.inknotes.app.model.PageBackground
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.SpanKind
import com.inknotes.app.model.TextSpan
import com.inknotes.app.model.Stroke
import com.inknotes.app.model.StrokeTool
import com.inknotes.app.model.TextItem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTest {

    private fun stroke(vararg xy: Float, width: Float = 4f): Stroke {
        val pts = FloatArray(xy.size / 2 * 3)
        for (i in 0 until xy.size / 2) {
            pts[i * 3] = xy[i * 2]; pts[i * 3 + 1] = xy[i * 2 + 1]; pts[i * 3 + 2] = 0.5f
        }
        return Stroke("s", StrokeTool.PEN, 0, width, pts)
    }

    @Test
    fun strokeOnPinnedImageIsAnchoredInLocalSpace() {
        val img = ImageItem("img", "a.jpg", x = 100f, y = 200f, width = 400f, height = 300f, pinned = true)
        val s = Geometry.anchorIfOnPinnedImage(stroke(150f, 250f, 300f, 400f), listOf(img))
        assertEquals("img", s.anchorId)
        assertEquals(4f / 400f, s.width, 1e-6f)
        assertEquals(0.125f, s.points[0], 1e-6f) // (150-100)/400
        assertEquals(0.125f, s.points[1], 1e-6f) // (250-200)/400
        // Round trip back to page space.
        val back = Geometry.toPage(s.points, img)
        assertEquals(300f, back[3], 1e-4f)
        assertEquals(400f, back[4], 1e-4f)
    }

    @Test
    fun strokeOnUnpinnedImageOrCrossingEdgeStaysOnPage() {
        val unpinned = ImageItem("u", "a.jpg", 0f, 0f, 100f, 100f, pinned = false)
        assertNull(Geometry.anchorIfOnPinnedImage(stroke(10f, 10f, 20f, 20f), listOf(unpinned)).anchorId)

        val pinned = ImageItem("p", "a.jpg", 0f, 0f, 100f, 100f, pinned = true)
        assertNull(Geometry.anchorIfOnPinnedImage(stroke(10f, 10f, 150f, 20f), listOf(pinned)).anchorId)
    }

    @Test
    fun topmostPinnedImageWins() {
        val below = ImageItem("below", "a.jpg", 0f, 0f, 500f, 500f, pinned = true)
        val above = ImageItem("above", "b.jpg", 50f, 50f, 100f, 100f, pinned = true)
        val s = Geometry.anchorIfOnPinnedImage(stroke(60f, 60f, 90f, 90f), listOf(below, above))
        assertEquals("above", s.anchorId)
    }

    @Test
    fun eraserHitTest() {
        val s = stroke(0f, 0f, 100f, 0f, width = 4f)
        assertTrue(Geometry.strokeHit(s, 50f, 5f, 4f))   // 5 <= 4 + 2
        assertFalse(Geometry.strokeHit(s, 50f, 10f, 4f))
        assertTrue(Geometry.strokeHit(s, 103f, 0f, 2f))  // near the end cap
    }

    @Test
    fun scalingImageKeepsAspectAndFocus() {
        val img = ImageItem("i", "a.jpg", 0f, 0f, 200f, 100f)
        Geometry.scaleImageAbout(img, 2f, 100f, 50f, 40f, 6000f)
        assertEquals(400f, img.width, 1e-4f)
        assertEquals(200f, img.height, 1e-4f)
        assertEquals(-100f, img.x, 1e-4f)
        assertEquals(-50f, img.y, 1e-4f)
    }

    @Test
    fun serializationRoundTrip() {
        val doc = NoteDocument.create(id = "note-1", title = "Biology")
        doc.background = PageBackground.GRID
        doc.layout = PageLayout.A4_LANDSCAPE
        doc.images += ImageItem("img", "a.jpg", 1f, 2f, 300f, 150f, pinned = true)
        doc.texts += TextItem("t", 5f, 6f, 200f, "Hello\nworld", 0xFF112233.toInt(), 24f)
        doc.strokes += Stroke("s1", StrokeTool.HIGHLIGHTER, 0x66FFEB3B, 22f, floatArrayOf(1f, 2f, 0.5f, 3f, 4f, 0.7f))
        doc.strokes += Stroke("s2", StrokeTool.PEN, -16777216, 0.01f, floatArrayOf(0.1f, 0.2f, 1f), anchorId = "img")
        doc.strokes += Stroke("orphan", StrokeTool.PEN, 0, 1f, floatArrayOf(0f, 0f, 1f), anchorId = "gone")

        val back = NoteSerializer.fromJson(NoteSerializer.toJson(doc))
        assertEquals("note-1", back.id)
        assertEquals("Biology", back.title)
        assertEquals(PageBackground.GRID, back.background)
        assertEquals(PageLayout.A4_LANDSCAPE, back.layout)
        assertEquals(doc.images, back.images)
        assertEquals(doc.texts, back.texts)
        assertEquals(2, back.strokes.size) // orphan dropped
        assertEquals(StrokeTool.HIGHLIGHTER, back.strokes[0].tool)
        assertArrayEquals(doc.strokes[0].points, back.strokes[0].points, 0f)
        assertEquals("img", back.strokes[1].anchorId)
    }

    @Test
    fun oldNotesWithoutLayoutLoadAsInfinite() {
        val json = NoteSerializer.toJson(NoteDocument.create(id = "n")).replace("\"layout\":\"INFINITE\",", "")
        assertFalse(json.contains("layout"))
        assertEquals(PageLayout.INFINITE, NoteSerializer.fromJson(json).layout)
    }

    @Test
    fun pageGeometry() {
        val a4 = PageLayout.A4_PORTRAIT
        assertEquals(0, a4.pageIndexAt(10f))
        assertEquals(0, a4.pageIndexAt(a4.height + 5f))           // in the gap under page 1
        assertEquals(1, a4.pageIndexAt(a4.pitch + 1f))
        assertTrue(a4.isOnPage(100f, 100f))
        assertFalse(a4.isOnPage(100f, a4.height + 5f))            // gap
        assertFalse(a4.isOnPage(-1f, 100f))                       // left of the sheet
        assertFalse(a4.isOnPage(a4.width + 1f, 100f))             // right of the sheet
        assertTrue(a4.isOnPage(100f, a4.pageTop(2) + 10f))
        assertTrue(PageLayout.INFINITE.isOnPage(-5000f, -5000f))
        // A4 at 96 units/inch -> 595 x 842 PDF points.
        assertEquals(595f, a4.width * PageLayout.PT_PER_UNIT, 1f)
        assertEquals(842f, a4.height * PageLayout.PT_PER_UNIT, 1f)
    }

    @Test
    fun translateContentMovesFreeInkButNotAnchoredInk() {
        val doc = NoteDocument.create(id = "n")
        doc.images += ImageItem("img", "a.jpg", 0f, 0f, 100f, 100f, pinned = true)
        doc.texts += TextItem("t", 1f, 1f, 50f, "x", 0, 12f)
        doc.strokes += stroke(10f, 10f, 20f, 20f)
        val anchored = Stroke("a", StrokeTool.PEN, 0, 0.1f, floatArrayOf(0.5f, 0.5f, 1f), anchorId = "img")
        doc.strokes += anchored

        Geometry.translateContent(doc, 100f, -50f)

        assertEquals(110f, doc.strokes[0].points[0], 1e-4f)
        assertEquals(-40f, doc.strokes[0].points[1], 1e-4f)
        assertTrue(doc.strokes[1] === anchored)                   // local coords unchanged
        assertEquals(100f, doc.images[0].x, 0f)
        assertEquals(-49f, doc.texts[0].y, 0f)
    }

    @Test
    fun richTextSpansRoundTripAndAreClipped() {
        val doc = NoteDocument.create(id = "n")
        val spans = listOf(
            TextSpan(0, 5, SpanKind.BOLD),
            TextSpan(0, 11, SpanKind.SIZE, "32"),
            TextSpan(6, 11, SpanKind.FONT, "serif"),
            TextSpan(6, 11, SpanKind.COLOR, (-16776961).toString()),
            TextSpan(2, 99, SpanKind.UNDERLINE),   // past the end: clipped on load
        )
        doc.texts += TextItem("t", 0f, 0f, 300f, "Hello world", 0, 18f, spans)
        val back = NoteSerializer.fromJson(NoteSerializer.toJson(doc)).texts.single()
        assertEquals(spans.dropLast(1), back.spans.dropLast(1))
        assertEquals(TextSpan(2, 11, SpanKind.UNDERLINE), back.spans.last())
    }
}
