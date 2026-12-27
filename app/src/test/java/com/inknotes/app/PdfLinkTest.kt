package com.inknotes.app

import com.inknotes.app.export.PdfLinkWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class PdfLinkTest {

    /** A small PDF shaped like Android's: a nested page tree, a classic cross-reference table. */
    private fun samplePdf(): ByteArray {
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 3 >>",
            "<< /Type /Pages /Parent 2 0 R /Kids [5 0 R 6 0 R] /Count 2 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 600 800] /Resources << /ProcSet [/PDF] >> /Contents 7 0 R >>",
            "<< /Type /Page /Parent 3 0 R /MediaBox [0 0 600 800] /Resources << /ProcSet [/PDF] >> /Contents 7 0 R >>",
            "<< /Type /Page /Parent 3 0 R /MediaBox [0 0 600 800] /Resources << /ProcSet [/PDF] >> /Contents 7 0 R >>",
            "<< /Length 8 >>\nstream\nq Q q Q \nendstream",
        )
        val sb = StringBuilder("%PDF-1.4\n")
        val offsets = ArrayList<Int>()
        objects.forEachIndexed { i, o ->
            offsets += sb.length
            sb.append(i + 1).append(" 0 obj\n").append(o).append("\nendobj\n")
        }
        val xref = sb.length
        sb.append("xref\n0 ").append(objects.size + 1).append("\n0000000000 65535 f \n")
        for (o in offsets) sb.append(String.format("%010d 00000 n \n", o))
        sb.append("trailer\n<< /Size ").append(objects.size + 1).append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n")
        return sb.toString().toByteArray(StandardCharsets.ISO_8859_1)
    }

    private fun text(b: ByteArray) = String(b, StandardCharsets.ISO_8859_1)

    /** Every entry of the newest cross-reference section points at its object. */
    private fun assertXrefValid(s: String) {
        val at = Regex("""startxref\s+(\d+)""").findAll(s).last().groupValues[1].toInt()
        assertTrue(s.startsWith("xref", at))
        val section = s.substring(at + 4, s.indexOf("trailer", at)).trim().lines()
        var i = 0
        assertEquals("0 1", section[0].trim())
        i = 2
        while (i < section.size) {
            val (first, count) = section[i].trim().split(" ").map { it.toInt() }
            for (k in 0 until count) {
                val e = section[i + 1 + k].trim().split(" ")
                assertTrue("object ${first + k}", s.startsWith("${first + k} ${e[1].toInt()} obj", e[0].toInt()))
            }
            i += 1 + count
        }
    }

    @Test
    fun `links are added as an update that points back at the original`() {
        val pdf = samplePdf()
        // Reading order: 5, 6 (inside the nested node), then 4.
        val out = PdfLinkWriter.addLinks(
            pdf,
            listOf(
                PdfLinkWriter.Link(0, 10f, 20f, 110f, 40f, destPage = 2, destTop = 700f),
                PdfLinkWriter.Link(0, 10f, 60f, 110f, 80.5f, destPage = 1, destTop = 800f),
                PdfLinkWriter.Link(2, 1f, 1f, 2f, 2f, destPage = 0, destTop = 800f),
                PdfLinkWriter.Link(9, 1f, 1f, 2f, 2f, destPage = 0, destTop = 800f), // no such page
            ),
        )
        assertArrayEquals(pdf, out.copyOf(pdf.size))
        val s = text(out)
        val tail = s.substring(pdf.size)
        val origXref = Regex("""startxref\s+(\d+)""").find(text(pdf))!!.groupValues[1]
        assertTrue(tail.contains("/Prev $origXref"))
        assertTrue(tail.contains("/Root 1 0 R"))
        assertTrue(tail.contains("/Size 11"))
        assertTrue(tail.contains("5 0 obj\n<< /Annots [8 0 R 9 0 R] /Type /Page /Parent 3 0 R /MediaBox [0 0 600 800]"))
        assertTrue(tail, tail.contains("4 0 obj\n<< /Annots [10 0 R]"))
        assertTrue(tail.contains("/Rect [10 20 110 40] /Dest [4 0 R /XYZ null 700 null]"))
        assertTrue(tail.contains("/Rect [10 60 110 80.50] /Dest [6 0 R /XYZ null 800 null]"))
        assertTrue(tail.contains("/Dest [5 0 R /XYZ null 800 null]"))
        assertTrue(!tail.contains("6 0 obj"))
        assertXrefValid(s)

        // A second update on top of the first still finds every page.
        val again = text(PdfLinkWriter.addLinks(out, listOf(PdfLinkWriter.Link(1, 0f, 0f, 5f, 5f, 2, 100f))))
        assertTrue(again.substring(out.size).contains("6 0 obj\n<< /Annots [11 0 R]"))
        assertTrue(again.substring(out.size).contains("/Dest [4 0 R"))
        assertXrefValid(again)
        // A page that already has links is left alone.
        val third = PdfLinkWriter.addLinks(out.plus(byteArrayOf()), listOf(PdfLinkWriter.Link(0, 0f, 0f, 5f, 5f, 2, 100f)))
        assertEquals(out.size, third.size)
    }

    @Test
    fun `files it can't follow come back unchanged`() {
        val pdf = samplePdf()
        assertArrayEquals(pdf, PdfLinkWriter.addLinks(pdf, emptyList()))
        val streamXref = "%PDF-1.5\n1 0 obj\n<< /Type /XRef >>\nendobj\nstartxref\n9\n%%EOF\n".toByteArray()
        assertArrayEquals(streamXref, PdfLinkWriter.addLinks(streamXref, listOf(PdfLinkWriter.Link(0, 0f, 0f, 1f, 1f, 0, 1f))))
        val junk = "not a pdf".toByteArray()
        assertArrayEquals(junk, PdfLinkWriter.addLinks(junk, listOf(PdfLinkWriter.Link(0, 0f, 0f, 1f, 1f, 0, 1f))))
    }
}
