package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertEquals

/** The advance of a glyph in a simple font uses the width as the file has it, decimals included (ISO 32000-1, 9.7.3; #1282). */
class FractionalWidthTest {

    private fun startOfX(width: String, missing: String = "500"): Double {
        val font = "<< /Font << /F1 << /Type /Font /Subtype /TrueType /BaseFont /Foo /Encoding /WinAnsiEncoding /FirstChar 108 /LastChar 108 " +
            "/Widths [$width] /FontDescriptor << /Type /FontDescriptor /FontName /Foo /Flags 32 /MissingWidth $missing >> >> >> >>"
        val content = "BT /F1 12 Tf 20 700 Td (${"l".repeat(100)}X) Tj ET"
        val span = KitePDF.open(RawPdf.page(content.encodeToByteArray(), resources = font)).pages[0].structuredText.spans.single()
        return span.charEdgePoints!![100].first
    }

    @Test
    fun the_decimals_of_a_width_add_up_along_a_string() {
        assertEquals(287.48, startOfX("222.9"), 0.001)
        assertEquals(286.4, startOfX("222"), 0.001)
        // The glyph l has no width of its own here, so it takes /MissingWidth.
        assertEquals(287.48, startOfX("null", missing = "222.9"), 0.001)
    }
}
