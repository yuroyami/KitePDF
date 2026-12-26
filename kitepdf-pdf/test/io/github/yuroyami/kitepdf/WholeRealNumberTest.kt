package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Some writers store every number with a decimal point. Each entry that takes an integer reads such a
 * value as the integer (ISO 32000-1, 7.3.3; #1154). Every case compares a file with the same file
 * written with plain integers.
 */
class WholeRealNumberTest {

    /** The pixels of the page of [pdf]. */
    private fun drawn(pdf: ByteArray): List<Int> =
        KiteRasterCanvas(200, 200).also { PdfDocument.open(pdf).pages[0].renderTo(it, KiteMatrix.IDENTITY) }.toRaster().pixels.toList()

    private fun assertSame(what: String, file: (n: String) -> ByteArray) {
        val whole = drawn(file(""))
        assertTrue(whole.distinct().size > 1, "$what draws nothing")
        assertEquals(whole, drawn(file(".0")), what)
    }

    @Test
    fun a_gradient_a_pattern_and_an_image_draw() {
        assertSame("gradient") { r ->
            TestPdf.onePage("/S sh", "/Shading << /S << /ShadingType 2$r /ColorSpace /DeviceRGB /Coords [0 0 200 0] /Function << /FunctionType 2$r /Domain [0 1] /C0 [1 0 0] /C1 [0 0 1] /N 1 >> >> >>")
        }
        assertSame("sampled function") { r ->
            TestPdf.onePage(
                "/S sh", "/Shading << /S << /ShadingType 2 /ColorSpace /DeviceRGB /Coords [0 0 200 0] /Function 5 0 R >> >>",
                extra = listOf(TestPdf.Stream("/FunctionType 0$r /Domain [0 1] /Range [0 1 0 1 0 1] /Size [2$r] /BitsPerSample 8$r", byteArrayOf(-1, 0, 0, 0, 0, -1))),
            )
        }
        assertSame("tiling pattern") { r ->
            TestPdf.onePage(
                "/Pattern cs /P scn 0 0 100 100 re f", "/Pattern << /P 5 0 R >>",
                extra = listOf(TestPdf.stream("1 0 0 rg 0 0 5 5 re f", "/PatternType 1$r /PaintType 1$r /TilingType 1$r /BBox [0 0 10 10] /XStep 10 /YStep 10 /Resources << >>")),
            )
        }
        assertSame("image") { r ->
            TestPdf.onePage(
                "50 0 0 50 0 0 cm /Im Do", "/XObject << /Im 5 0 R >>",
                extra = listOf(TestPdf.Stream("/Subtype /Image /Width 2$r /Height 2$r /BitsPerComponent 8$r /ColorSpace /DeviceGray /Filter /FlateDecode /DecodeParms << /Predictor 15$r /Columns 2$r /Colors 1$r >>", Zlib.encode(byteArrayOf(0, 10, 20, 2, 5, 5)))),
            )
        }
        assertSame("inline image") { r -> TestPdf.onePage("BI /W 2$r /H 1$r /BPC 8$r /CS /G ID ab EI 0 0 5 5 re f") }
        assertSame("fax image") { r ->
            TestPdf.onePage(
                "50 0 0 50 0 0 cm /Im Do", "/XObject << /Im 5 0 R >>",
                // A white T.6 row of 16 pixels is one vertical mode bit, then the end of the block.
                extra = listOf(TestPdf.Stream("/Subtype /Image /Width 16$r /Height 1$r /BitsPerComponent 1$r /ColorSpace /DeviceGray /Filter /CCITTFaxDecode /DecodeParms << /K -1$r /Columns 16$r /Rows 1$r >>", byteArrayOf(-128, 8, 0, -128))),
            )
        }
    }

    @Test
    fun text_keeps_its_widths_and_its_encoding() {
        fun font(r: String) = "/Font << /F1 << /Type /Font /Subtype /TrueType /BaseFont /Foo /FirstChar 65$r /LastChar 66$r /Widths [900$r 300$r] /Encoding << /Differences [65$r /W /M] >> >> >>"
        fun doc(r: String) = PdfDocument.open(TestPdf.onePage("BT /F1 10 Tf 10 100 Td (AB) Tj ET", font(r)))
        assertEquals("WM", doc(".0").pages[0].extractText().trim())
        assertEquals(widths(doc("")), widths(doc(".0")))

        fun cid(r: String) = PdfDocument.open(
            TestPdf.onePage(
                "BT /F1 10 Tf 10 100 Td <000100020003> Tj ET",
                "/Font << /F1 << /Type /Font /Subtype /Type0 /BaseFont /Foo /Encoding /Identity-H /DescendantFonts [<< /Type /Font /Subtype /CIDFontType2 /BaseFont /Foo " +
                    "/CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0$r >> /W [1$r [400 700] 3$r 3$r 100] >>] >> >>",
            ),
        )
        assertEquals(widths(cid("")), widths(cid(".0")))
    }

    private fun widths(doc: PdfDocument): List<Double> = doc.pages[0].structuredText.blocks.flatMap { b -> b.lines.map { it.bounds.right } }

    @Test
    fun the_page_and_its_form_and_labels_read_the_same() {
        val doc = PdfDocument.open(
            TestPdf.onePage(
                "", pageEntries = "/Rotate 90.0",
                catalogEntries = "/PageLabels << /Nums [0.0 << /S /D /St 3.0 >>] >> /AcroForm << /Fields [5 0 R] >>",
                extra = listOf("<< /FT /Tx /T (a) /Ff 2.0 /MaxLen 5.0 /Subtype /Widget /F 2.0 /Rect [0 0 9 9] >>"),
            ),
        )
        assertEquals(90, doc.pages[0].rotation)
        assertEquals("3", doc.pages[0].label)
        val field = doc.formFields.single()
        assertEquals(2, field.flags)
        assertEquals(5, field.maxLength)
        assertTrue(PdfFormState(doc).isHidden("a"))
        val inherited = PdfDocument.open(
            TestPdf.build(listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1.0 /Rotate 270.0 >>", "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 9 9] >>")),
        )
        assertEquals(270, inherited.pages[0].rotation)
        assertEquals(0, PdfDocument.open(TestPdf.onePage("", pageEntries = "/Rotate 90.5")).pages[0].rotation)
    }

    @Test
    fun an_object_stream_and_a_cross_reference_stream_open_without_a_repair() {
        val members = "<< /Type /Catalog /Pages 3 0 R >> << /Type /Pages /Kids [4 0 R] /Count 1 >>"
        val header = "2 0 3 ${members.indexOf("<< /Type /Pages")} "
        val sb = StringBuilder("%PDF-1.5\n")
        val stream = sb.length
        sb.append("1 0 obj << /Type /ObjStm /N 2.0 /First ${header.length}.0 /Length ${header.length + members.length}.0 >> stream\n$header$members\nendstream endobj\n")
        val page = sb.length
        sb.append("4 0 obj << /Type /Page /Parent 3 0 R /MediaBox [0 0 9 9] >> endobj\n")
        val xref = sb.length
        val rows = listOf(listOf(0, 0, 0), listOf(1, stream, 0), listOf(2, 1, 0), listOf(2, 1, 1), listOf(1, page, 0), listOf(1, xref, 0))
        val table = rows.joinToString("") { (a, b, c) -> a.toString(16).padStart(2, '0') + b.toString(16).padStart(8, '0') + c.toString(16).padStart(4, '0') }
        sb.append("5 0 obj << /Type /XRef /Size 6.0 /Index [0.0 6.0] /W [1.0 4.0 2.0] /Root 2 0 R /Filter /ASCIIHexDecode /Length ${table.length} >> stream\n$table\nendstream endobj\nstartxref\n$xref\n%%EOF\n")
        val doc = PdfDocument.open(sb.toString().encodeToByteArray())
        assertEquals(1, doc.pages.size)
        assertEquals(false, doc.isRepaired)
    }

    @Test
    fun an_edit_keeps_the_value_as_it_was_written() {
        val doc = PdfDocument.open(TestPdf.onePage("", pageEntries = "/Rotate 90.0"))
        val saved = doc.edit().apply { rotatePage(doc.pages[0], 180) }.saveRewritten()
        assertContentEquals(listOf(180), PdfDocument.open(saved).pages.map { it.rotation })
        val titled = doc.edit().apply { setInfo(title = "t") }.saveRewritten().decodeToString()
        assertTrue(Regex("/Rotate 90(\\.0)?\\b") in titled, titled)
    }
}
