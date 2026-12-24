package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.codec.CcittFax
import io.github.yuroyami.imagekodec.codec.CcittOptions
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An image whose data stops early draws the rows that are there, as in MuPDF, PDFium and Poppler (#1296). */
class ShortImageDataTest {

    private val size = 100

    private val rgb = ByteArray(size * size * 3) { (it * 7 + it / 300 * 31).toByte() }

    /** One bit a pixel with other bits in each row, 1 for white. */
    private val bits = ByteArray(13 * size) { i -> if (i % 13 == 12) 0xF0.toByte() else (i * 37 + i / 13 * 11).toByte() }

    private fun stream(data: ByteArray, space: String?, bpc: Int, vararg more: Pair<String, PdfObject>, height: Int = size): PdfStream {
        val dict = linkedMapOf<String, PdfObject>(
            "Subtype" to PdfName("Image"), "Width" to PdfInt(size.toLong()), "Height" to PdfInt(height.toLong()), "BitsPerComponent" to PdfInt(bpc.toLong()),
        )
        space?.let { dict["ColorSpace"] = PdfName(it) }
        dict.putAll(more)
        return PdfStream(PdfDictionary(dict), data)
    }

    private fun rgba(stream: PdfStream): ByteArray = assertNotNull(KiteImageData.from(stream).toRgbaBytes())

    private fun pixel(rgba: ByteArray, x: Int, y: Int): List<Int> = List(4) { rgba[(y * size + x) * 4 + it].toInt() and 0xFF }

    /** The first [rows] rows of [part] are those of [whole], and every pixel from row [from] on is [rest]. */
    private fun assertRows(whole: ByteArray, part: ByteArray, rows: Int, from: Int, rest: List<Int>, what: String) {
        assertEquals(whole.size, part.size, what)
        assertContentEquals(whole.copyOf(rows * size * 4), part.copyOf(rows * size * 4), what)
        for (y in from until size) for (x in 0 until size step 9) assertEquals(rest, pixel(part, x, y), "$what at $x, $y")
    }

    private val black = listOf(0, 0, 0, 255)
    private val white = listOf(255, 255, 255, 255)

    @Test
    fun raw_samples_keep_the_rows_that_are_there() {
        val whole = rgba(stream(rgb, "DeviceRGB", 8))
        val oneShort = rgba(stream(rgb.copyOf(rgb.size - 1), "DeviceRGB", 8))
        assertContentEquals(whole.copyOf(whole.size - 4), oneShort.copyOf(whole.size - 4))
        assertRows(whole, rgba(stream(rgb.copyOf(rgb.size / 2), "DeviceRGB", 8)), 50, 50, black, "half")
        for ((space, bpc, rest) in listOf(Triple("DeviceGray", 8, black), Triple("DeviceCMYK", 8, white), Triple("DeviceGray", 1, black), Triple("DeviceRGB", 16, black), Triple("DeviceGray", 4, black))) {
            val components = when (space) { "DeviceGray" -> 1; "DeviceRGB" -> 3; else -> 4 }
            val row = (size * components * bpc + 7) / 8
            val data = ByteArray(row * size) { (it * 13 + it / row).toByte() }
            // Half of row 30 is there too.
            assertRows(rgba(stream(data, space, bpc)), rgba(stream(data.copyOf(row * 30 + row / 2), space, bpc)), 30, 31, rest, "$space $bpc")
        }
        assertNull(KiteImageData.from(stream(ByteArray(0), "DeviceRGB", 8)).toRgbaBytes(), "no data is no image")
    }

    @Test
    fun a_cut_flate_stream_keeps_its_rows() {
        val packed = Zlib.encode(rgb)
        val whole = rgba(stream(rgb, "DeviceRGB", 8))
        val part = rgba(stream(packed.copyOf(packed.size / 2), "DeviceRGB", 8, "Filter" to PdfName("FlateDecode")))
        val rows = (0 until size).takeWhile { y -> (0 until size).all { pixel(whole, it, y) == pixel(part, it, y) } }.size
        assertTrue(rows in 1 until size, "$rows rows")
        assertRows(whole, part, rows, rows + 1, black, "flate")
    }

    @Test
    fun a_fax_keeps_its_rows_and_the_rest_is_white_paper() {
        for (blackIs1 in listOf(false, true)) for (k in listOf(-1, 0, 4)) {
            val packed = CcittFax.encode(bits, k, CcittOptions(size, size, true, blackIs1, false, false))
            fun fax(data: ByteArray, rows: Int, height: Int = size) = stream(
                data, "DeviceGray", 1, height = height, more = arrayOf(
                    "Filter" to PdfName("CCITTFaxDecode"),
                    "DecodeParms" to PdfDictionary(linkedMapOf("K" to PdfInt(k.toLong()), "Columns" to PdfInt(size.toLong()), "Rows" to PdfInt(rows.toLong()), "BlackIs1" to PdfBoolean(blackIs1))),
                ),
            )
            val what = "K $k, BlackIs1 $blackIs1"
            val whole = rgba(fax(packed, size))
            assertEquals(setOf<Byte>(0, -1), whole.toSet(), what)
            val paper = if (blackIs1) black else white
            val cut = rgba(fax(packed.copyOf(packed.size / 2), size))
            val rows = (0 until size).takeWhile { y -> (0 until size).all { pixel(whole, it, y) == pixel(cut, it, y) } }.size
            assertTrue(rows in 30..70, "$what: $rows rows")
            assertRows(whole, cut, rows, rows + 2, paper, what)
            assertContentEquals(whole, rgba(fax(packed, 50)), "$what: /Rows is less than /Height")
            val taller = rgba(fax(packed, size, height = 130))
            assertContentEquals(whole, taller.copyOf(whole.size), "$what: more rows than the data")
            assertEquals(paper, pixel(taller, 50, 129), what)
        }
    }

    @Test
    fun a_stencil_does_not_paint_where_its_data_is_missing() {
        for (inverted in listOf(false, true)) {
            val decode = "Decode" to io.github.yuroyami.kitepdf.core.parser.PdfArray(if (inverted) listOf(PdfInt(1), PdfInt(0)) else listOf(PdfInt(0), PdfInt(1)))
            val mask = "ImageMask" to PdfBoolean(true)
            assertRows(rgba(stream(bits, null, 1, mask, decode)), rgba(stream(bits.copyOf(13 * 40), null, 1, mask, decode)), 40, 40, listOf(0, 0, 0, 0), "stencil")
            val masked = rgba(stream(rgb, "DeviceRGB", 8, "Mask" to stream(bits.copyOf(13 * 40), null, 1, mask, decode)))
            assertRows(rgba(stream(rgb, "DeviceRGB", 8, "Mask" to stream(bits, null, 1, mask, decode))), masked, 40, size, black, "explicit mask")
            for (y in 40 until size) assertEquals(0, pixel(masked, 7, y)[3])
        }
    }

    @Test
    fun a_short_soft_mask_hides_the_rows_it_does_not_hold() {
        for (bpc in listOf(1, 2, 4, 8, 16)) {
            val row = (size * bpc + 7) / 8
            val opaque = ByteArray(row * size) { -1 }
            val masked = rgba(stream(rgb, "DeviceRGB", 8, "SMask" to stream(opaque.copyOf(row * 60), "DeviceGray", bpc)))
            assertEquals(255, pixel(masked, 50, 59)[3], "$bpc bits")
            assertEquals(0, pixel(masked, 50, 60)[3], "$bpc bits")
        }
        val image = KiteImageData.from(stream(rgb, "DeviceRGB", 8, "SMask" to stream(ByteArray(size * 60) { -1 }, "DeviceGray", 8)))
        val canvas = KiteRasterCanvas(size, size)
        canvas.drawImage(image, KiteMatrix(size.toDouble(), 0.0, 0.0, size.toDouble(), 0.0, 0.0), 1.0)
        val drawn = canvas.toRaster().pixels.map { it ushr 24 }
        assertEquals(setOf(0, 255), setOf(drawn.first(), drawn.last()))
        assertEquals(40 * size, drawn.count { it == 0 })
    }

    @Test
    fun the_colour_key_still_applies() {
        val gray = ByteArray(size * size) { (it % 2 * 200).toByte() }
        val key = "Mask" to io.github.yuroyami.kitepdf.core.parser.PdfArray(listOf(PdfInt(200), PdfInt(200)))
        val part = rgba(stream(gray.copyOf(size * 20), "DeviceGray", 8, key))
        assertRows(rgba(stream(gray, "DeviceGray", 8, key)), part, 20, 20, black, "colour key")
    }

    @Test
    fun a_smaller_draw_averages_the_same_pixels() {
        for ((what, image) in listOf(
            "rgb" to stream(rgb.copyOf(size * 3 * 33 + 7), "DeviceRGB", 8),
            "bits" to stream(bits.copyOf(13 * 33 + 5), "DeviceGray", 1),
            "stencil" to stream(bits.copyOf(13 * 33 + 5), null, 1, "ImageMask" to PdfBoolean(true)),
            "masked" to stream(rgb.copyOf(size * 3 * 33), "DeviceRGB", 8, "SMask" to stream(ByteArray(size * 70) { it.toByte() }, "DeviceGray", 8)),
        )) {
            val data = KiteImageData.from(image)
            val expected = shrinkRgba(data.toRgbaBytes()!!, size, size, 4, 4, true)
            for (band in listOf(1L, 5_000L, 1L shl 30)) assertContentEquals(expected, data.toShrunkRgbaBytes(4, 4, band), "$what, bands of $band")
        }
    }
}
