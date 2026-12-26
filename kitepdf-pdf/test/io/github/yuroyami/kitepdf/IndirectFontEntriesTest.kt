package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertEquals

/** Any entry of a font may be an indirect reference (ISO 32000-1, 7.3.10; #1124). */
class IndirectFontEntriesTest {

    private fun open(content: String, objects: List<String>): PdfDocument = KitePDF.open(
        RawPdf.page(
            content.encodeToByteArray(), resources = "<< /Font << /F1 6 0 R >> >>",
            extra = objects.mapIndexed { i, body -> RawPdf.obj(6 + i, body) },
        ),
    )

    private fun glyphs(doc: PdfDocument) = doc.pages[0].structuredText.let { text ->
        text.plainText.trim() to text.blocks.flatMap { it.lines }.flatMap { it.spans }.map { it.bounds.left to it.bounds.right }
    }

    @Test
    fun differences_of_a_reference_name_the_glyphs() {
        val doc = open(
            "BT /F1 12 Tf 72 700 Td (ABC) Tj ET",
            listOf("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding << /Type /Encoding /Differences 7 0 R >> >>", "[65 /B /C /D]"),
        )
        assertEquals("BCD", doc.pages[0].extractText().trim())
    }

    @Test
    fun every_entry_of_a_simple_font_reads_the_same_as_a_reference() {
        val content = "BT /F1 12 Tf 72 700 Td (AAA) Tj 0 -20 Td (\\351) Tj ET"
        val direct = open(
            content,
            listOf(
                "<< /Type /Font /Subtype /TrueType /BaseFont /Foo /Encoding << /BaseEncoding /WinAnsiEncoding /Differences [1 /space] >> " +
                    "/FirstChar 65 /LastChar 65 /Widths [1500] /FontDescriptor << /Type /FontDescriptor /FontName /Foo /Flags 32 /MissingWidth 700 >> >>",
            ),
        )
        val indirect = open(
            content,
            listOf(
                "<< /Type /Font /Subtype 7 0 R /BaseFont 8 0 R /Encoding 9 0 R /FirstChar 13 0 R /LastChar 13 0 R /Widths 14 0 R /FontDescriptor 16 0 R >>",
                "/TrueType", "/Foo", "<< /BaseEncoding 10 0 R /Differences 11 0 R >>", "/WinAnsiEncoding", "[12 0 R /space]", "1",
                "65", "[15 0 R]", "1500", "<< /Type /FontDescriptor /FontName 8 0 R /Flags 17 0 R /MissingWidth 18 0 R >>", "32", "700",
            ),
        )
        val (text, places) = glyphs(direct)
        assertEquals("AAA\n\u00E9", text)
        assertEquals(72.0 to 126.0, places.first())
        assertEquals(text to places, glyphs(indirect))
    }

    @Test
    fun every_entry_of_a_composite_font_reads_the_same_as_a_reference() {
        val content = "BT /F1 10 Tf 72 700 Td <000100020003> Tj ET"
        val direct = open(
            content,
            listOf(
                "<< /Type /Font /Subtype /Type0 /BaseFont /Foo /Encoding /UniGB-UCS2-H /DescendantFonts [7 0 R] >>",
                "<< /Type /Font /Subtype /CIDFontType0 /BaseFont /Foo /CIDSystemInfo << /Registry (Adobe) /Ordering (GB1) /Supplement 0 >> /DW 400 /W [0 [300] 5 6 800] >>",
            ),
        )
        val indirect = open(
            content,
            listOf(
                "<< /Type /Font /Subtype 8 0 R /BaseFont 9 0 R /Encoding 10 0 R /DescendantFonts [7 0 R] >>",
                "<< /Type /Font /Subtype 11 0 R /BaseFont 9 0 R /CIDSystemInfo << /Registry 12 0 R /Ordering 13 0 R /Supplement 0 >> /DW 14 0 R /W [15 0 R [16 0 R] 5 6 17 0 R] >>",
                "/Type0", "/Foo", "/UniGB-UCS2-H", "/CIDFontType0", "(Adobe)", "(GB1)", "400", "0", "300", "800",
            ),
        )
        assertEquals(glyphs(direct), glyphs(indirect))
    }
}
