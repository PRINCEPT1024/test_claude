package com.inknotes.app

import com.inknotes.app.model.AutoText
import com.inknotes.app.model.CropMask
import com.inknotes.app.model.CropMath
import com.inknotes.app.model.CropShape
import com.inknotes.app.model.DarkInk
import com.inknotes.app.model.Geometry
import com.inknotes.app.model.InkEdit
import com.inknotes.app.model.ImageItem
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.NoteSerializer
import com.inknotes.app.model.PageBackground
import com.inknotes.app.model.PageHeader
import com.inknotes.app.model.PageLayout
import com.inknotes.app.model.PaperColors
import com.inknotes.app.model.LineStyle
import com.inknotes.app.model.ShapeGeometry
import com.inknotes.app.model.ShapeItem
import com.inknotes.app.model.ShapeKind
import com.inknotes.app.model.ShapeStyle
import com.inknotes.app.model.SpanKind
import com.inknotes.app.model.TextSpan
import com.inknotes.app.model.Stroke
import com.inknotes.app.model.StrokeTool
import com.inknotes.app.model.TextItem
import com.inknotes.app.model.TextRanges
import com.inknotes.app.model.TextLists
import com.inknotes.app.model.InkStyle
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
    fun strokeOnPinnedImageIsAnchoredInUnitSquare() {
        val img = ImageItem("img", "a.jpg", x = 100f, y = 200f, width = 400f, height = 300f, pinned = true)
        val s = Geometry.anchorIfOnPinnedImage(stroke(150f, 250f, 300f, 400f), listOf(img))
        assertEquals("img", s.anchorId)
        assertEquals(0.125f, s.points[0], 1e-6f)            // (150-100)/400
        assertEquals(50f / 300f, s.points[1], 1e-6f)         // (250-200)/300
        assertEquals(4f / kotlin.math.sqrt(400f * 300f), s.width, 1e-6f)
        val back = Geometry.anchoredToPage(s, img)
        assertEquals(300f, back.points[3], 1e-3f)
        assertEquals(400f, back.points[4], 1e-3f)
        assertEquals(4f, back.width, 1e-4f)
    }

    @Test
    fun anchoredInkStretchesAndRotatesWithPicture() {
        val img = ImageItem("img", "a.jpg", 0f, 0f, 100f, 100f, pinned = true)
        val s = Geometry.anchorIfOnPinnedImage(stroke(50f, 50f, 100f, 50f), listOf(img))
        // Stretch horizontally: the end of the stroke follows the right edge.
        img.width = 200f
        assertEquals(200f, Geometry.anchoredToPage(s, img).points[3], 1e-3f)
        // Rotate 90° clockwise about the centre (100, 50): right-middle -> bottom-middle.
        img.rotation = 90f
        val p = Geometry.anchoredToPage(s, img).points
        assertEquals(100f, p[3], 1e-3f)
        assertEquals(150f, p[4], 1e-3f)
    }

    @Test
    fun strokeOnRotatedPinnedImageIsDetected() {
        // A tall thin picture rotated 90° covers a wide area instead.
        val img = ImageItem("img", "a.jpg", 90f, 0f, 20f, 200f, pinned = true, rotation = 90f)
        // Centre (100, 100); after rotation it spans x 0..200, y 90..110.
        assertTrue(Geometry.isOnImage(floatArrayOf(10f, 100f, 1f, 190f, 100f, 1f), img))
        assertFalse(Geometry.isOnImage(floatArrayOf(100f, 10f, 1f), img))
    }

    @Test
    fun resizeKeepsAnchorFixedOnRotatedBox() {
        val x = 0f; val y = 0f; val w = 100f; val h = 50f; val rot = 30f
        val before = Geometry.localToPage(0f, 0f, x, y, w, h, rot)
        val tl = Geometry.resizeKeepingAnchor(x, y, w, h, rot, 160f, 90f, 0f, 0f)
        val after = Geometry.localToPage(0f, 0f, tl[0], tl[1], 160f, 90f, rot)
        assertEquals(before[0], after[0], 1e-3f)
        assertEquals(before[1], after[1], 1e-3f)
    }

    @Test
    fun rotationSnapsToRightAngles() {
        assertEquals(90f, Geometry.snapRotation(87f), 0f)
        assertEquals(0f, Geometry.snapRotation(-3f), 0f)
        assertEquals(45f, Geometry.snapRotation(45f), 0f)
        assertEquals(270f, Geometry.normalizeDegrees(-90f), 0f)
    }

    @Test
    fun version1AnchoredInkIsMigrated() {
        val doc = NoteDocument.create(id = "n")
        doc.images += ImageItem("img", "a.jpg", 0f, 0f, 400f, 200f, pinned = true)
        // v1: point (200, 100) on a 400x200 picture stored as (200/400, 100/400), width 4/400.
        doc.strokes += Stroke("s", StrokeTool.PEN, 0, 4f / 400f, floatArrayOf(0.5f, 0.25f, 1f), anchorId = "img")
        val json = NoteSerializer.toJson(doc).replace("\"version\":2", "\"version\":1")
        val page = Geometry.anchoredToPage(NoteSerializer.fromJson(json).strokes.single(), doc.images.single())
        assertEquals(200f, page.points[0], 1e-3f)
        assertEquals(100f, page.points[1], 1e-3f)
        assertEquals(4f, page.width, 1e-3f)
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
        Geometry.scaleBoxAbout(img, 2f, 100f, 50f, 40f, 6000f)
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
        doc.images += ImageItem("img", "a.jpg", 1f, 2f, 300f, 150f, pinned = true, rotation = 30f)
        doc.texts += TextItem("t", 5f, 6f, 200f, "Hello\nworld", 0xFF112233.toInt(), 24f, pinned = false, rotation = 270f)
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

    @Test
    fun wordAtCursorOnlyInsideAWord() {
        val t = "Hello big world, don't"
        assertEquals(6 to 9, TextRanges.wordAt(t, 7))      // bi|g
        assertNull(TextRanges.wordAt(t, 9))               // big| (word edge)
        assertNull(TextRanges.wordAt(t, 6))               // |big
        assertNull(TextRanges.wordAt(t, 0))
        assertNull(TextRanges.wordAt(t, t.length))
        assertEquals(17 to 22, TextRanges.wordAt(t, 19))  // do|n't keeps the apostrophe
    }

    @Test
    fun fitsContentToleratesRounding() {
        assertTrue(TextRanges.fitsContent(101f, 99.6f))
        assertFalse(TextRanges.fitsContent(200f, 99.6f))  // room to spare
        assertFalse(TextRanges.fitsContent(60f, 99.6f))   // wraps
    }

    @Test
    fun polygonShapesFillTheUnitBox() {
        for (kind in ShapeKind.entries) {
            val pts = ShapeGeometry.polygon(kind) ?: continue
            assertTrue(kind.name, pts.size >= 6 && pts.size % 2 == 0)
            val xs = pts.filterIndexed { i, _ -> i % 2 == 0 }
            val ys = pts.filterIndexed { i, _ -> i % 2 == 1 }
            assertEquals(kind.name, 0f, xs.min(), 1e-4f)
            assertEquals(kind.name, 1f, xs.max(), 1e-4f)
            assertEquals(kind.name, 0f, ys.min(), 1e-4f)
            assertEquals(kind.name, 1f, ys.max(), 1e-4f)
        }
        assertEquals(20, ShapeGeometry.polygon(ShapeKind.STAR)!!.size)
        assertNull(ShapeGeometry.polygon(ShapeKind.ELLIPSE))
    }

    @Test
    fun shapeStyleNeverInvisible() {
        val none = ShapeStyle(outline = false, fillColor = ShapeStyle.NO_FILL)
        assertTrue(none.effectiveFor(ShapeKind.ELLIPSE).outline)
        val filledLine = ShapeStyle(outline = false, fillColor = 0xFFFF0000.toInt())
        val line = filledLine.effectiveFor(ShapeKind.ARROW)
        assertTrue(line.outline)
        assertFalse(line.hasFill)
        val filled = filledLine.effectiveFor(ShapeKind.STAR)
        assertFalse(filled.outline)
        assertTrue(filled.hasFill)
    }

    @Test
    fun shapesRoundTripAndMove() {
        val doc = NoteDocument.create(id = "n")
        val style = ShapeStyle(false, 0xFF1E60D6.toInt(), 7f, LineStyle.DOTTED, 0xFFFFF59D.toInt())
        doc.shapes += ShapeItem("s1", ShapeKind.HEXAGON, 10f, 20f, 100f, 60f, style, pinned = true, rotation = 30f)
        doc.shapes += ShapeItem("s2", ShapeKind.ARROW, 0f, 0f, 200f, 40f)
        val back = NoteSerializer.fromJson(NoteSerializer.toJson(doc))
        assertEquals(doc.shapes, back.shapes)
        assertFalse(back.isEmpty)

        Geometry.translateContent(back, 5f, -5f)
        assertEquals(15f, back.shapes[0].x)
        assertEquals(15f, back.shapes[0].y)

        val sh = back.shapes[1]
        Geometry.scaleBoxAbout(sh, 0.5f, 0f, 0f, 1f, 1000f)
        assertEquals(100f, sh.width)
        assertEquals(20f, sh.height)
    }

    @Test
    fun unknownShapeKindsAreSkipped() {
        val doc = NoteDocument.create(id = "n")
        doc.shapes += ShapeItem("s1", ShapeKind.STAR, 0f, 0f, 50f, 50f)
        val json = NoteSerializer.toJson(doc).replace("\"STAR\"", "\"CLOUD\"")
        assertTrue(NoteSerializer.fromJson(json).shapes.isEmpty())
    }

    // ------------------------------------------------------------------ cropping

    private fun assertBounds(expected: FloatArray, actual: FloatArray) =
        assertArrayEquals(expected, actual, 1e-4f)

    @Test
    fun cropMasksContainOnlyTheirInside() {
        val rect = CropMask.rect(0.6f, 0.5f, 0.2f, 0.1f) // corners in any order
        assertBounds(floatArrayOf(0.2f, 0.1f, 0.6f, 0.5f), rect.bounds)
        assertTrue(rect.contains(0.4f, 0.3f))
        assertFalse(rect.contains(0.7f, 0.3f))

        val oval = CropMask.oval(0f, 0f, 1f, 0.5f)
        assertTrue(oval.contains(0.5f, 0.25f))
        assertTrue(oval.contains(0.95f, 0.25f))
        assertFalse(oval.contains(0.05f, 0.05f)) // corner of its box

        // An L-shaped outline: the notch is outside.
        val l = CropMask.freeform(floatArrayOf(0f, 0f, 0.5f, 0f, 0.5f, 0.5f, 1f, 0.5f, 1f, 1f, 0f, 1f))!!
        assertEquals(CropShape.FREEFORM, l.shape)
        assertTrue(l.contains(0.25f, 0.25f))
        assertTrue(l.contains(0.75f, 0.75f))
        assertFalse(l.contains(0.75f, 0.25f))
        assertBounds(floatArrayOf(0f, 0f, 1f, 1f), l.bounds)
    }

    @Test
    fun wholePictureRectIsNoCrop() {
        assertTrue(CropMask.rect(0f, 0f, 1f, 1f).coversWholePicture)
        assertTrue(CropMask.rect(-0.2f, -1f, 1.5f, 2f).coversWholePicture) // clamped
        assertFalse(CropMask.rect(0f, 0f, 1f, 0.9f).coversWholePicture)
        assertFalse(CropMask.oval(0f, 0f, 1f, 1f).coversWholePicture)
    }

    @Test
    fun freehandOutlineIsSimplifiedClampedAndValidated() {
        // A square traced with many points along each side, partly outside the picture.
        val pts = ArrayList<Float>()
        for (i in 0..20) { pts += -0.1f + i * 0.06f; pts += 0.1f }
        for (i in 0..20) { pts += 1.1f; pts += 0.1f + i * 0.04f }
        for (i in 0..20) { pts += 1.1f - i * 0.06f; pts += 0.9f }
        val mask = CropMask.freeform(pts.toFloatArray())!!
        assertTrue(mask.points.size < pts.size / 4)
        assertTrue(mask.points.all { it in 0f..1f })
        assertTrue(mask.contains(0.5f, 0.5f))

        assertNull(CropMask.freeform(floatArrayOf(0.1f, 0.1f, 0.2f, 0.2f))) // too few points
        assertNull(CropMask.freeform(floatArrayOf(0f, 0f, 0.5f, 0.5f, 1f, 1f))) // a line: no area
        assertNull(CropMask.freeform(floatArrayOf(0f, 0f, 0.1f, 0f, 0f, 0.1f), minArea = 0.05f))
    }

    @Test
    fun cropRectangleEditing() {
        val min = 0.05f
        // Dragging past the anchor flips the rectangle instead of inverting it.
        assertBounds(floatArrayOf(0.2f, 0.3f, 0.5f, 0.5f), CropMath.fromAnchor(0.5f, 0.5f, 0.2f, 0.3f, min, min))
        // Kept inside the picture and at least the minimum size.
        assertBounds(floatArrayOf(0.5f, 0.5f, 1f, 0.55f), CropMath.fromAnchor(0.5f, 0.5f, 1.4f, 0.51f, min, min))
        // Edges keep the opposite edge and the minimum size.
        val b = floatArrayOf(0.2f, 0.2f, 0.8f, 0.8f)
        assertBounds(floatArrayOf(0.2f, 0.2f, 0.25f, 0.8f), CropMath.withEdge(b, 2, 0.1f, min, min))
        assertBounds(floatArrayOf(0.2f, 0f, 0.8f, 0.8f), CropMath.withEdge(b, 1, -0.3f, min, min))
        // Moving stops at the picture's edge.
        assertBounds(floatArrayOf(0.4f, 0f, 1f, 0.6f), CropMath.moved(b, 0.5f, -0.5f))
    }

    @Test
    fun circleCropIsSquareInPageUnits() {
        // A 400 x 200 picture: a circle is half as wide as it is tall in the unit square.
        val sq = CropMath.squareFromAnchor(0f, 0f, 0.9f, 0.3f, 400f, 200f, 10f)
        assertEquals((sq[2] - sq[0]) * 400f, (sq[3] - sq[1]) * 200f, 1e-3f)
        assertTrue(sq[3] <= 1f)
        // Limited by the room left below the anchor.
        val limited = CropMath.squareFromAnchor(0f, 0.5f, 1f, 1f, 400f, 200f, 10f)
        assertEquals(100f, (limited[2] - limited[0]) * 400f, 1e-3f)
        assertEquals(1f, limited[3], 1e-4f)
        val inside = CropMath.squareIn(floatArrayOf(0f, 0f, 1f, 1f), 400f, 200f)
        assertBounds(floatArrayOf(0.25f, 0f, 0.75f, 1f), inside)
    }

    @Test
    fun cropRoundTripsAndBadDataIsDropped() {
        val doc = NoteDocument.create(id = "n")
        val free = CropMask.freeform(floatArrayOf(0.1f, 0.1f, 0.9f, 0.2f, 0.5f, 0.9f), simplify = false)!!
        doc.images += ImageItem("a", "a.jpg", 0f, 0f, 100f, 100f, pinned = true, crop = free)
        doc.images += ImageItem("b", "b.jpg", 0f, 0f, 100f, 100f, crop = CropMask.oval(0.1f, 0.2f, 0.7f, 0.8f))
        doc.images += ImageItem("c", "c.jpg", 0f, 0f, 100f, 100f)
        val json = NoteSerializer.toJson(doc)
        assertEquals(doc.images, NoteSerializer.fromJson(json).images)

        val broken = json.replace("\"OVAL\"", "\"HEART\"")
        val back = NoteSerializer.fromJson(broken)
        assertEquals(3, back.images.size)
        assertNull(back.image("b")!!.crop) // unknown crop: the whole picture shows
    }

    @Test
    fun inkOutsideTheCropIsNotAttachedToThePicture() {
        val img = ImageItem("img", "a.jpg", 0f, 0f, 100f, 100f, pinned = true, crop = CropMask.oval(0f, 0f, 1f, 1f))
        val inCircle = stroke(40f, 40f, 60f, 60f)
        val inCorner = stroke(2f, 2f, 8f, 8f) // on the picture's box but cut away
        assertEquals("img", Geometry.anchorIfOnPinnedImage(inCircle, listOf(img)).anchorId)
        assertNull(Geometry.anchorIfOnPinnedImage(inCorner, listOf(img)).anchorId)
    }

    // ------------------------------------------------------------------ page colour & dates

    @Test
    fun paperColourRoundTripsAndOldNotesGetTheDefault() {
        val doc = NoteDocument.create(id = "n", paperColor = PaperColors.ALL[7])
        doc.updatedAt = doc.createdAt + 90_000
        val back = NoteSerializer.fromJson(NoteSerializer.toJson(doc))
        assertEquals(PaperColors.ALL[7], back.paperColor)
        assertEquals(doc.createdAt, back.createdAt)
        assertEquals(doc.updatedAt, back.updatedAt)
        assertEquals(PaperColors.ALL[7], doc.snapshotCopy().paperColor)

        val old = NoteSerializer.toJson(doc).replace(Regex("\"paperColor\":-?\\d+,?"), "")
        assertEquals(PaperColors.DEFAULT, NoteSerializer.fromJson(old).paperColor)
    }

    @Test
    fun paperColoursAreOpaque() {
        assertEquals(0xFF123456.toInt(), PaperColors.sanitize(0x00123456))
        assertTrue(PaperColors.ALL.all { (it ushr 24) == 0xFF })
        assertTrue(PaperColors.DEFAULT in PaperColors.ALL)
        assertEquals(0xFF112233.toInt(), NoteDocument.create(paperColor = 0x40112233).paperColor)
    }

    // ------------------------------------------------------------------ partial eraser

    /** Packed points along y = 0 from x = 0 to [to], every [step] units. */
    private fun line(to: Float, step: Float = 10f): FloatArray {
        val n = (to / step).toInt() + 1
        return FloatArray(n * 3) { i -> when (i % 3) { 0 -> (i / 3) * step; 1 -> 0f; else -> 0.5f } }
    }

    @Test
    fun partialEraseCutsTheMiddleOutExactly() {
        val pieces = InkEdit.erase(line(100f), 50f, 0f, 15f)!!
        assertEquals(2, pieces.size)
        // Left piece ends where the stroke enters the circle; right piece starts where it leaves.
        assertEquals(35f, pieces[0][pieces[0].size - 3], 1e-3f)
        assertEquals(65f, pieces[1][0], 1e-3f)
        assertEquals(0f, pieces[0][0], 1e-3f)
        assertEquals(100f, pieces[1][pieces[1].size - 3], 1e-3f)
    }

    @Test
    fun partialEraseBetweenTwoPointsAndAtTheEnds() {
        // Circle between two far-apart points still cuts the segment.
        val two = floatArrayOf(0f, 0f, 1f, 100f, 0f, 1f)
        val cut = InkEdit.erase(two, 50f, 0f, 5f)!!
        assertEquals(2, cut.size)
        assertEquals(45f, cut[0][3], 1e-3f)
        assertEquals(55f, cut[1][0], 1e-3f)
        // Rubbing the end shortens the stroke.
        val end = InkEdit.erase(line(100f), 100f, 0f, 20f)!!
        assertEquals(1, end.size)
        assertEquals(80f, end[0][end[0].size - 3], 1e-3f)
        // All of it inside: nothing left. Nowhere near: untouched.
        assertTrue(InkEdit.erase(line(20f), 10f, 0f, 50f)!!.isEmpty())
        assertNull(InkEdit.erase(line(100f), 50f, 40f, 15f))
        // Pressure is interpolated at the cut.
        val pressured = floatArrayOf(0f, 0f, 0f, 100f, 0f, 1f)
        assertEquals(0.45f, InkEdit.erase(pressured, 50f, 0f, 5f)!![0][5], 1e-3f)
    }

    // ------------------------------------------------------------------ lasso

    @Test
    fun lassoNeedsMostOfTheStrokeInside() {
        val square = floatArrayOf(0f, -10f, 60f, -10f, 60f, 10f, 0f, 10f)
        assertTrue(InkEdit.inLasso(square, line(100f)))      // 7 of 11 points inside
        assertFalse(InkEdit.inLasso(square, line(200f)))     // 7 of 21
        assertFalse(InkEdit.inLasso(floatArrayOf(0f, 0f, 1f, 1f), line(10f))) // not a polygon
    }

    @Test
    fun transformMovesScalesAndRotatesInk() {
        val s = Stroke("s", StrokeTool.PEN, 0, 4f, floatArrayOf(10f, 0f, 0.5f, 20f, 0f, 0.5f))
        // Scale ×2 about the origin, then move by (5, 7).
        val t = InkEdit.transform(s, 2f, 0f, 0f, 2f, 5f, 7f)
        assertArrayEquals(floatArrayOf(25f, 7f, 0.5f, 45f, 7f, 0.5f), t.points, 1e-4f)
        assertEquals(8f, t.width, 1e-4f)
        assertEquals("s", t.id)
        // Rotate 90° clockwise: (x, y) -> (-y, x); width unchanged.
        val r = InkEdit.transform(s, 0f, 1f, -1f, 0f, 0f, 0f)
        assertArrayEquals(floatArrayOf(0f, 10f, 0.5f, 0f, 20f, 0.5f), r.points, 1e-4f)
        assertEquals(4f, r.width, 1e-4f)
    }

    @Test
    fun recolourKeepsTransparency() {
        val hl = Stroke("h", StrokeTool.HIGHLIGHTER, 0x66FFEB3B, 20f, floatArrayOf(0f, 0f, 1f), anchorId = "img")
        val red = InkEdit.recolored(hl, 0xFFE53935.toInt())
        assertEquals(0x66E53935, red.color)
        assertEquals("img", red.anchorId)
        val pen = Stroke("p", StrokeTool.PEN, 0xFF212121.toInt(), 3f, floatArrayOf(0f, 0f, 1f))
        assertEquals(0xFF1E60D6.toInt(), InkEdit.recolored(pen, 0xFF1E60D6.toInt()).color)
    }

    @Test
    fun anchoringAndUnanchoringAreInverse() {
        val img = ImageItem("img", "a.jpg", 50f, 20f, 200f, 100f, pinned = true, rotation = 30f)
        val s = Stroke("s", StrokeTool.PEN, 0, 3f, floatArrayOf(120f, 60f, 0.5f, 140f, 80f, 0.5f))
        val back = Geometry.anchoredToPage(Geometry.anchorTo(s, img), img)
        assertArrayEquals(s.points, back.points, 1e-3f)
        assertEquals(3f, back.width, 1e-4f)
    }

    // ------------------------------------------------------------------ dark pages

    @Test
    fun darkInkInvertsBrightnessButKeepsHue() {
        assertEquals(0xFFFFFFFF.toInt(), DarkInk.map(0xFF000000.toInt()))
        assertEquals(0xFF000000.toInt(), DarkInk.map(0xFFFFFFFF.toInt()))
        assertEquals(0x80, DarkInk.map(0x80000000.toInt()) ushr 24) // alpha kept
        // Dark blue ink becomes a light blue (blue stays the strongest channel).
        val blue = DarkInk.map(0xFF1E60D6.toInt())
        val r = (blue shr 16) and 0xFF; val g = (blue shr 8) and 0xFF; val b = blue and 0xFF
        assertTrue(b > g && g > r && r > 60)
        // Every paper colour turns dark but not black.
        for (c in PaperColors.ALL) {
            val p = DarkInk.paper(c)
            val lum = ((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)
            assertTrue("paper $c -> $p", lum in 45..200)
        }
    }

    @Test
    fun textAlignmentRoundTripsAndOldNotesLoadLeftAligned() {
        val doc = NoteDocument.create(id = "n")
        doc.texts += com.inknotes.app.model.TextItem("a", 0f, 0f, 100f, "hi", 0, 20f, align = com.inknotes.app.model.TextAlign.JUSTIFY)
        doc.texts += com.inknotes.app.model.TextItem("b", 0f, 50f, 100f, "yo", 0, 20f, align = com.inknotes.app.model.TextAlign.CENTER)
        val json = NoteSerializer.toJson(doc)
        val back = NoteSerializer.fromJson(json)
        assertEquals(com.inknotes.app.model.TextAlign.JUSTIFY, back.texts[0].align)
        assertEquals(com.inknotes.app.model.TextAlign.CENTER, back.texts[1].align)
        // Notes saved before alignment existed (or with an unknown value) are left-aligned.
        val root = org.json.JSONObject(json)
        val texts = root.getJSONArray("texts")
        texts.getJSONObject(0).remove("align")
        texts.getJSONObject(1).put("align", "SIDEWAYS")
        val old = NoteSerializer.fromJson(root.toString())
        assertEquals(com.inknotes.app.model.TextAlign.LEFT, old.texts[0].align)
        assertEquals(com.inknotes.app.model.TextAlign.LEFT, old.texts[1].align)
    }

    // ---------------------------------------------------------------- pens & smoothing

    @Test
    fun smoothingKeepsEndsAndRemovesJitter() {
        // A horizontal line with zig-zag noise.
        val n = 21
        val pts = FloatArray(n * 3) { 0f }
        for (i in 0 until n) { pts[i * 3] = i * 5f; pts[i * 3 + 1] = if (i % 2 == 0) 2f else -2f; pts[i * 3 + 2] = 0.5f }
        val out = InkStyle.smooth(pts)
        assertEquals(pts[0], out[0], 0f); assertEquals(pts[1], out[1], 0f)
        assertEquals(pts[(n - 1) * 3], out[(n - 1) * 3], 0f); assertEquals(pts[(n - 1) * 3 + 1], out[(n - 1) * 3 + 1], 0f)
        for (i in 2 until n - 2) assertTrue("jitter at $i", kotlin.math.abs(out[i * 3 + 1]) < 0.6f)
        // Short strokes are left alone.
        assertArrayEquals(floatArrayOf(1f, 2f, 0.5f, 3f, 4f, 0.5f), InkStyle.smooth(floatArrayOf(1f, 2f, 0.5f, 3f, 4f, 0.5f)), 0f)
    }

    @Test
    fun fountainNibIsThinAlongTheNibAndBroadAcrossIt() {
        val along = InkStyle.nibFactor(1f, -1f) // up-right, the nib's own direction
        val across = InkStyle.nibFactor(1f, 1f) // down-right
        assertTrue(along < 0.3f)
        assertTrue(across > 0.95f)
        // Ballpoint ignores direction; pressure still matters a little.
        val pts = floatArrayOf(0f, 0f, 0.2f, 10f, -10f, 0.2f, 20f, -20f, 1f)
        val h = InkStyle.halfWidths(StrokeTool.PEN, 4f, pts, 3)
        assertTrue(h[2] > h[0])
        assertEquals(2f, InkStyle.halfWidths(StrokeTool.HIGHLIGHTER, 4f, pts, 3)[0], 1e-6f)
    }

    @Test
    fun newPenKindsRoundTrip() {
        val doc = NoteDocument.create(id = "n")
        doc.strokes += Stroke("a", StrokeTool.FOUNTAIN, 0, 3f, floatArrayOf(0f, 0f, 0.5f))
        doc.strokes += Stroke("b", StrokeTool.PENCIL, 0, 3f, floatArrayOf(0f, 0f, 0.5f))
        val back = NoteSerializer.fromJson(NoteSerializer.toJson(doc))
        assertEquals(listOf(StrokeTool.FOUNTAIN, StrokeTool.PENCIL), back.strokes.map { it.tool })
    }

    // ---------------------------------------------------------------- stacking order

    @Test
    fun stackKeepsOldOrderAndFollowsBringToFrontAndSendToBack() {
        val doc = NoteDocument.create(id = "n")
        val img = ImageItem("i", "f.jpg", 0f, 0f, 10f, 10f)
        val sh = ShapeItem("s", ShapeKind.RECTANGLE, 0f, 0f, 10f, 10f)
        val t = TextItem("t", 0f, 0f, 10f, "x", 0, 18f, pinned = false)
        doc.images += img; doc.shapes += sh; doc.texts += t
        // Older notes (all z = 0): pictures, then shapes, then text.
        assertEquals(listOf("i", "s", "t"), doc.stack(pinned = false).map { it.id })
        assertTrue(doc.bringToFront(img))
        assertEquals(listOf("s", "t", "i"), doc.stack(pinned = false).map { it.id })
        assertFalse(doc.bringToFront(img))
        assertTrue(doc.sendToBack(t))
        assertEquals(listOf("t", "s", "i"), doc.stack(pinned = false).map { it.id })
        assertFalse(doc.sendToBack(t))
        val back = NoteSerializer.fromJson(NoteSerializer.toJson(doc))
        assertEquals(listOf("t", "s", "i"), back.stack(pinned = false).map { it.id })
    }

    // ---------------------------------------------------------------- lists & highlight

    @Test
    fun listsToggleOnAndOff() {
        val text = "milk\neggs\nbread"
        val on = TextLists.applyTo(text, TextLists.toggle(text, 0, text.length, checklist = false))
        assertEquals("• milk\n• eggs\n• bread", on)
        val off = TextLists.applyTo(on, TextLists.toggle(on, 0, on.length, checklist = false))
        assertEquals(text, off)
        // Switching bullets to a checklist replaces the markers.
        val check = TextLists.applyTo(on, TextLists.toggle(on, 0, on.length, checklist = true))
        assertEquals("☐ milk\n☐ eggs\n☐ bread", check)
        // Only the paragraph with the cursor.
        val one = TextLists.applyTo(text, TextLists.toggle(text, 6, 6, checklist = true))
        assertEquals("milk\n☐ eggs\nbread", one)
    }

    @Test
    fun enterContinuesAListAndEndsItOnAnEmptyItem() {
        // Typed Enter after "☑ milk": the next item gets an open box.
        val t1 = "☑ milk\n"
        assertEquals("☑ milk\n☐ ", TextLists.applyTo(t1, listOfNotNull(TextLists.afterNewline(t1, 6))))
        // Enter on an empty item removes it (and the line break).
        val t2 = "• a\n• \n"
        assertEquals("• a\n", TextLists.applyTo(t2, listOfNotNull(TextLists.afterNewline(t2, 6))))
        // Not a list: nothing happens.
        assertNull(TextLists.afterNewline("plain\n", 5))
    }

    @Test
    fun checkboxesTick() {
        val t = "☐ call mum\n• note"
        val ticked = TextLists.applyTo(t, listOfNotNull(TextLists.toggleCheck(t, 0)))
        assertEquals("☑ call mum\n• note", ticked)
        assertEquals(t, TextLists.applyTo(ticked, listOfNotNull(TextLists.toggleCheck(ticked, 0))))
        assertNull(TextLists.toggleCheck(t, 11))
        assertTrue(TextLists.hasAny(t))
        assertFalse(TextLists.hasAny("a • b"))
    }

    @Test
    fun highlightSpansRoundTrip() {
        val doc = NoteDocument.create(id = "n")
        doc.texts += TextItem("t", 0f, 0f, 100f, "hello", 0, 18f, listOf(TextSpan(0, 5, SpanKind.HIGHLIGHT, "-3584")))
        val back = NoteSerializer.fromJson(NoteSerializer.toJson(doc))
        assertEquals(listOf(TextSpan(0, 5, SpanKind.HIGHLIGHT, "-3584")), back.texts.single().spans)
    }

    @Test
    fun templatesRoundTrip() {
        for (bg in listOf(PageBackground.TODO, PageBackground.CORNELL, PageBackground.PLANNER, PageBackground.MUSIC)) {
            val doc = NoteDocument.create(id = "n").also { it.background = bg }
            assertEquals(bg, NoteSerializer.fromJson(NoteSerializer.toJson(doc)).background)
            assertTrue(bg.isTemplate)
        }
        assertFalse(PageBackground.DOTS.isTemplate)
    }

    @Test
    fun pageHeaderRoundTrip() {
        val plain = NoteDocument.create(id = "n")
        // Defaults aren't written, and older notes load with the defaults.
        assertFalse(NoteSerializer.toJson(plain).contains("pageHeader"))
        assertTrue(NoteSerializer.fromJson(NoteSerializer.toJson(plain)).pageHeader.isDefault)

        val h = PageHeader(
            topic = "Photosynthesis", dateMillis = 1_700_000_000_000L, showDate = false,
            showHeader = true, showFooter = true, footerText = "Biology", pageNumbers = false,
        )
        val doc = NoteDocument.create(id = "n", title = "Bio").also { it.pageHeader = h }
        assertEquals(h, NoteSerializer.fromJson(NoteSerializer.toJson(doc)).pageHeader)
        assertEquals(h, doc.snapshotCopy().pageHeader)
    }

    @Test
    fun pageHeaderFallbacks() {
        val h = PageHeader()
        assertEquals("My title", h.topicOr("My title"))
        assertEquals("Topic", h.copy(topic = "Topic").topicOr("My title"))
        assertEquals(42L, h.dateOr(42L))
        assertEquals(7L, h.copy(dateMillis = 7L).dateOr(42L))
        assertEquals("3", h.pageLabel(2))
        assertEquals("", h.copy(pageNumbers = false).pageLabel(2))
    }

    @Test
    fun autoTextWords() {
        assertEquals(6, AutoText.wordStart("hello teh", 9))
        assertEquals(0, AutoText.wordStart("don't", 5))
        assertEquals(1, AutoText.wordStart("'quote", 6))
        assertEquals(-1, AutoText.wordStart("abc123", 6))
        assertEquals(-1, AutoText.wordStart("a@bcd", 5))
        assertEquals(-1, AutoText.wordStart("hi ", 3))
        assertTrue(AutoText.isBoundary(' '))
        assertTrue(AutoText.isBoundary('.'))
        assertFalse(AutoText.isBoundary('a'))
        assertEquals("The", AutoText.matchCase("Teh", "the"))
        assertEquals("THE", AutoText.matchCase("TEH", "the"))
        assertEquals("the", AutoText.matchCase("teh", "the"))
    }

    @Test
    fun autoTextSentenceStarts() {
        assertTrue(AutoText.isSentenceStart("a", 0))
        assertTrue(AutoText.isSentenceStart("Done. n", 6))
        assertTrue(AutoText.isSentenceStart("Why?  n", 6))
        assertFalse(AutoText.isSentenceStart("one, n", 5))
        assertFalse(AutoText.isSentenceStart("word", 2))
        assertTrue(AutoText.isSentenceStart("x\nn", 2))
        assertTrue(AutoText.isSentenceStart("• n", 2))
        assertTrue(AutoText.isSentenceStart("☐ n", 2))
    }

    @Test
    fun autoTextQuickFixes() {
        assertEquals("I", AutoText.quickFix("i", sentenceStart = false))
        assertEquals("I'm", AutoText.quickFix("i'm", sentenceStart = false))
        assertEquals("the", AutoText.quickFix("teh", sentenceStart = false))
        assertEquals("The", AutoText.quickFix("teh", sentenceStart = true))
        assertEquals("The", AutoText.quickFix("Teh", sentenceStart = false))
        assertEquals("don't", AutoText.quickFix("dont", sentenceStart = false))
        assertEquals("Hello", AutoText.quickFix("hello", sentenceStart = true))
        assertEquals("hello", AutoText.quickFix("hello", sentenceStart = false))
        // Real words are never in the typo list.
        for (w in listOf("lets", "form", "whit", "fro", "the", "meeting")) assertFalse(w, w in AutoText.COMMON_TYPOS)
        for ((k, v) in AutoText.COMMON_TYPOS) assertTrue(k, k != v.lowercase())
    }

    @Test
    fun autoTextSafeFixes() {
        assertEquals(1, AutoText.editDistance("recieve", "receive"))
        assertEquals(1, AutoText.editDistance("helo", "hello"))
        assertEquals(3, AutoText.editDistance("kitten", "sitting"))
        assertTrue(AutoText.isSafeFix("helo", "hello"))
        assertTrue(AutoText.isSafeFix("acommodate", "accommodate"))
        assertFalse(AutoText.isSafeFix("xyzzy", "fizzy"))
        assertFalse(AutoText.isSafeFix("ok", "of"))
        assertFalse(AutoText.isSafeFix("alot", "a lot"))
        assertTrue(AutoText.isNameOrAcronym("Selina", sentenceStart = false))
        assertFalse(AutoText.isNameOrAcronym("Selina", sentenceStart = true))
        assertTrue(AutoText.isNameOrAcronym("NASA", sentenceStart = true))
        assertFalse(AutoText.isNameOrAcronym("helo", sentenceStart = false))
    }
}
