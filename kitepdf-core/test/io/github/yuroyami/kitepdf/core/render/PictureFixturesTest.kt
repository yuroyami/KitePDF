package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Picture data that few programs write draws the pixels that another decoder reads (#1457). */
class PictureFixturesTest {

    /** The gray values that the image XObject of [data] draws, row by row. */
    private fun grays(width: Int, height: Int, data: ByteArray, filter: String, bits: Int, params: Map<String, PdfObject>? = null): List<Int> {
        val entries = mutableMapOf(
            "Width" to PdfInt(width.toLong()), "Height" to PdfInt(height.toLong()), "ColorSpace" to PdfName("DeviceGray"),
            "BitsPerComponent" to PdfInt(bits.toLong()), "Filter" to PdfName(filter),
        )
        if (params != null) entries["DecodeParms"] = PdfDictionary(params)
        val rgba = assertNotNull(KiteImageData.from(PdfStream(PdfDictionary(entries), data)).toRgbaBytes(), filter)
        return List(width * height) { rgba[4 * it].toInt() and 0xFF }
    }

    /** One bit a pixel, 1 for black, as gray values. */
    private fun unpacked(width: Int, height: Int, bits: ByteArray): List<Int> {
        val stride = (width + 7) / 8
        return List(width * height) { if ((bits[it / width * stride + it % width / 8].toInt() shr (7 - it % width % 8)) and 1 == 1) 0 else 255 }
    }

    @Test
    fun jbig2_with_twelve_adaptive_pixels() {
        val f = PictureFixtures
        val drawn = grays(f.EXTENDED_WIDTH, f.EXTENDED_HEIGHT, f.jbig2ExtendedTemplate, "JBIG2Decode", 1)
        assertEquals(unpacked(f.EXTENDED_WIDTH, f.EXTENDED_HEIGHT, f.jbig2ExtendedTemplatePixels), drawn)
    }

    @Test
    fun jbig2_with_a_refined_dictionary_in_huffman_coding() {
        val f = PictureFixtures
        val drawn = grays(f.REFINED_WIDTH, f.REFINED_HEIGHT, f.jbig2RefinedDictionary, "JBIG2Decode", 1)
        assertEquals(unpacked(f.REFINED_WIDTH, f.REFINED_HEIGHT, f.jbig2RefinedDictionaryPixels), drawn)
    }

    @Test
    fun a_fax_keeps_the_rows_around_a_damaged_one() {
        val f = PictureFixtures
        val params = mapOf(
            "K" to PdfInt(0), "EndOfLine" to PdfBoolean(true), "Columns" to PdfInt(f.FAX_WIDTH.toLong()), "Rows" to PdfInt(f.FAX_HEIGHT.toLong()),
        )
        val drawn = grays(f.FAX_WIDTH, f.FAX_HEIGHT, f.damagedFax, "CCITTFaxDecode", 1, params).chunked(f.FAX_WIDTH)
        val expected = unpacked(f.FAX_WIDTH, f.FAX_HEIGHT, f.damagedFaxPixels).chunked(f.FAX_WIDTH)
        for (y in 0 until f.FAX_HEIGHT) if (y != f.FAX_DAMAGED_ROW) assertEquals(expected[y], drawn[y], "row $y")
    }

    @Test
    fun jpeg_2000_with_the_settings_of_a_component_before_the_defaults() {
        val f = PictureFixtures
        val drawn = grays(f.JPX_WIDTH, f.JPX_HEIGHT, f.jpxComponentStyleFirst, "JPXDecode", 8)
        assertEquals(f.jpxPixels.map { it.toInt() and 0xFF }, drawn)
    }
}
