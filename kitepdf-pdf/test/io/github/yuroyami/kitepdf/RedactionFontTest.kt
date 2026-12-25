package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/** A font only the redacted text used goes, glyph procedures and all (ISO 32000-1, 9.6.5; #1013). */
class RedactionFontTest {

    @OptIn(io.github.yuroyami.kitepdf.core.KiteRawApi::class)
    private fun everything(bytes: ByteArray): String {
        val doc = PdfDocument.open(bytes)
        return bytes.decodeToString() + doc.xref.keys.mapNotNull { n ->
            (runCatching { doc.resolve(io.github.yuroyami.kitepdf.core.parser.PdfReference(n, 0)) }.getOrNull() as? PdfStream)
                ?.let { runCatching { FilterChain.decode(it).decodeToString() }.getOrNull() }
        }.joinToString("\n")
    }

    @Test
    fun the_type3_font_of_the_removed_text_goes_and_the_footers_stays() {
        val pdf = TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 5 0 R /Resources << /Font << /F1 4 0 R /T3 6 0 R >> >> >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
                TestPdf.stream("BT /T3 24 Tf 72 700 Td (a) Tj ET BT /F1 24 Tf 72 100 Td (Footer stays) Tj ET"),
                "<< /Type /Font /Subtype /Type3 /FontBBox [0 0 1000 1000] /FontMatrix [0.001 0 0 0.001 0 0] " +
                    "/CharProcs << /a 7 0 R >> /Encoding << /Type /Encoding /Differences [97 /a] >> /FirstChar 97 /LastChar 97 /Widths [1000] /Resources << >> >>",
                TestPdf.stream("1000 0 0 0 1000 1000 d1 % GLYPH-PICTURE-OF-A\n0 0 1000 1000 re f"),
            ),
        )
        val doc = PdfDocument.open(pdf)
        val out = doc.edit().apply { redactRegion(doc.pages[0], KiteRectangle(60.0, 690.0, 200.0, 740.0)) }.saveRewritten()
        val all = everything(out)
        assertFalse("GLYPH-PICTURE-OF-A" in all, "the Type 3 glyph procedure is gone")
        assertTrue("Footer stays" in PdfDocument.open(out).pages[0].extractText())
    }

    /** The names that `Tf` selects in [content]. */
    private fun fontsOf(content: String): List<String> = Regex("/(\\S+) \\S+ Tf").findAll(content).map { it.groupValues[1] }.toList()

    private fun redacted(content: String, region: KiteRectangle): PdfDocument {
        val font = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
        val doc = PdfDocument.open(
            TestPdf.build(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R >>",
                    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 5 0 R /Resources << /Font << /F1 4 0 R /F2 6 0 R >> /XObject << /Fm 7 0 R >> >> >>",
                    font,
                    TestPdf.stream(content),
                    font,
                    TestPdf.stream("BT /G1 24 Tf 72 500 Td (SECRETFORM) Tj ET", "/Type /XObject /Subtype /Form /BBox [0 0 612 792] /Resources << /Font << /G1 4 0 R >> >>"),
                ),
            ),
        )
        return PdfDocument.open(doc.edit().apply { redactRegion(doc.pages[0], region) }.saveRewritten())
    }

    private val line = KiteRectangle(60.0, 690.0, 400.0, 740.0)

    @Test
    fun the_content_selects_no_font_that_went() {
        val out = redacted("BT /F1 24 Tf 72 700 Td (SECRET) Tj ET BT /F2 12 Tf 72 100 Td (Footer) Tj ET", line)
        val content = out.pages[0].contentBytes.decodeToString()
        assertEquals(listOf("F2"), fontsOf(content), content)
        assertFalse("TJ" in content, content)
        assertEquals(setOf("F2"), out.pages[0].resources!!.getDict("Font", out)!!.map.keys)
    }

    @Test
    fun a_font_that_another_line_uses_stays_with_its_tf() {
        val out = redacted("BT /F1 24 Tf 72 700 Td (SECRET) Tj 0 -600 Td (Footer) Tj ET", line)
        val content = out.pages[0].contentBytes.decodeToString()
        assertEquals(listOf("F1"), fontsOf(content), content)
        assertTrue("Footer" in out.pages[0].extractText())
    }

    @Test
    fun text_after_the_removed_text_keeps_its_place() {
        // The advance of the removed word counts in the size of its font.
        val content = "BT /F1 24 Tf 72 700 Td (SECRET) Tj /F2 12 Tf ( after) Tj ET"
        fun leftOf(doc: PdfDocument) = doc.pages[0].structuredText.spans.first { "after" in it.text }.bounds.right
        val whole = redacted(content, KiteRectangle(0.0, 0.0, 10.0, 10.0))
        val out = redacted(content, KiteRectangle(60.0, 690.0, 150.0, 740.0))
        assertFalse("SECRET" in out.pages[0].extractText())
        assertEquals(leftOf(whole), leftOf(out), 0.01)
        val names = out.pages[0].resources!!.getDict("Font", out)!!.map.keys
        assertTrue(names.containsAll(fontsOf(out.pages[0].contentBytes.decodeToString())), "$names")
    }

    @Test
    fun a_font_that_q_brings_back_counts_as_used() {
        val out = redacted("/F1 12 Tf q /F2 24 Tf BT 72 700 Td (SECRET) Tj ET Q BT 72 100 Td (Footer) Tj ET", line)
        assertEquals(setOf("F1"), out.pages[0].resources!!.getDict("Font", out)!!.map.keys)
        assertEquals(listOf("F1"), fontsOf(out.pages[0].contentBytes.decodeToString()))
    }

    @Test
    fun the_same_holds_in_a_form() {
        val out = redacted("/Fm Do", KiteRectangle(60.0, 490.0, 400.0, 540.0))
        val form = out.pages[0].resources!!.getDict("XObject", out)!!.map.values.first().resolve(out) as PdfStream
        val content = FilterChain.decode(form).decodeToString()
        assertFalse("Tf" in content || "TJ" in content, content)
    }

    private val vertical = "<< /Type /Font /Subtype /Type0 /BaseFont /Down /Encoding /Identity-V /DescendantFonts [<< /Type /Font /Subtype /CIDFontType0 " +
        "/BaseFont /Down /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> /FontDescriptor << /Type /FontDescriptor /FontName /Down /Flags 4 " +
        "/FontBBox [0 -200 1000 800] /ItalicAngle 0 /Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 >> >>] >>"

    /** A page of [content] with the fonts [fonts], and the page after the redaction of [region]. */
    private fun withFonts(fonts: Map<String, String>, content: String, region: KiteRectangle): Pair<PdfDocument, PdfDocument> {
        val doc = PdfDocument.open(
            TestPdf.build(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R >>",
                    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << ${fonts.entries.joinToString(" ") { "/${it.key} ${it.value}" }} >> >> >>",
                    TestPdf.stream(content),
                ),
            ),
        )
        return doc to PdfDocument.open(doc.edit().apply { redactRegion(doc.pages[0], region) }.saveRewritten())
    }

    private fun boundsOf(doc: PdfDocument, text: String): KiteRectangle {
        val spans = doc.pages[0].structuredText.spans
        return spans.firstOrNull { text in it.text }?.bounds ?: fail("no \"$text\" in ${spans.map { it.text }}")
    }

    private val helvetica = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
    // With widths, so that the word is as long in every place and the redacted region ends before the next one.
    private val times = "<< /Type /Font /Subtype /Type1 /BaseFont /SecretTimes /FirstChar 32 /LastChar 126 /Widths [${"600 ".repeat(95)}] >>"

    @Test
    fun the_move_of_a_removed_word_keeps_its_writing_mode() {
        val fonts = linkedMapOf("V1" to vertical, "F1" to helvetica, "F2" to times)
        val content = "BT /V1 12 Tf 500 700 Td <00410042> Tj ET BT /F2 24 Tf 72 700 Td (SECRET) Tj /F1 12 Tf ( after) Tj ET"
        for (left in listOf(fonts, linkedMapOf("V1" to vertical, "F2" to times))) {
            val (whole, out) = withFonts(left, content, KiteRectangle(60.0, 690.0, 150.0, 740.0))
            assertFalse("SECRET" in out.pages[0].extractText())
            // Without /F1 the word after it draws in a font that the reader picks, at the same place.
            val (a, b) = listOf(whole, out).map { boundsOf(it, "after") }
            assertEquals(a.right, b.right, 0.01)
            assertEquals(a.bottom, b.bottom, 0.01)
            assertFalse("SecretTimes" in out.pages[0].resources!!.getDict("Font", out)!!.map.values.joinToString { it.resolve(out).toString() })
        }
    }

    @Test
    fun a_word_after_one_of_a_font_that_went_and_with_no_other_font_left_keeps_its_place() {
        val (whole, out) = withFonts(mapOf("F1" to times), "BT /F1 24 Tf 72 700 Td (SECRET) Tj /F9 12 Tf ( after) Tj ET", KiteRectangle(60.0, 690.0, 150.0, 740.0))
        assertFalse("SECRET" in out.pages[0].extractText())
        assertEquals(boundsOf(whole, "after").right, boundsOf(out, "after").right, 0.01)
        val font = out.pages[0].resources!!.getDict("Font", out)!!.getDict("F1", out)!!
        assertEquals("Helvetica", font.getName("BaseFont"), "an empty font has the name")
    }

    @Test
    fun a_vertical_word_that_went_moves_down_the_page() {
        val fonts = linkedMapOf("V1" to vertical, "F1" to helvetica)
        val (whole, out) = withFonts(fonts, "BT /V1 24 Tf 300 700 Td <00410042> Tj /F1 12 Tf (after) Tj ET", KiteRectangle(280.0, 670.0, 320.0, 700.0))
        val (a, b) = listOf(whole, out).map { boundsOf(it, "after") }
        assertEquals(a.left, b.left, 0.01)
        assertEquals(a.bottom, b.bottom, 0.01)
        assertTrue("Tf" in out.pages[0].contentBytes.decodeToString())
    }
}
