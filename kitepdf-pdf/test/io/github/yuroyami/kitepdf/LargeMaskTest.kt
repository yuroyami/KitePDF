package io.github.yuroyami.kitepdf

import io.github.yuroyami.imagekodec.CcittEncodeOptions
import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.toRgbaBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An image and a mask of another size cover the same square, and each keeps its detail (ISO 32000-1, 8.9.6.3 and 11.6.5.3). */
class LargeMaskTest {

    private fun image(w: Int, h: Int, bytes: ByteArray, space: String?, bits: Int = 8, vararg more: Pair<String, PdfObject>) = PdfStream(
        PdfDictionary(
            buildMap {
                put("Subtype", PdfName("Image"))
                put("Width", PdfInt(w.toLong()))
                put("Height", PdfInt(h.toLong()))
                put("BitsPerComponent", PdfInt(bits.toLong()))
                if (space != null) put("ColorSpace", PdfName(space))
                putAll(more)
            },
        ),
        bytes,
    )

    private fun red(w: Int, h: Int, vararg more: Pair<String, PdfObject>) =
        image(w, h, ByteArray(w * h * 3) { if (it % 3 == 0) -1 else 0 }, "DeviceRGB", 8, *more)

    private fun read(stream: PdfStream) = KiteImageData.from(stream, refs = { null })

    private fun alphas(image: KiteImageData): List<Int> = image.toRgbaBytes()!!.let { rgba -> (3 until rgba.size step 4).map { rgba[it].toInt() and 0xFF } }

    /** A mask of 49 million pixels, over the limit of what is kept, hides the top left quarter of the image (#1294). */
    @Test
    fun a_mask_of_49_million_pixels_applies() {
        val n = 7000
        val rowBytes = n / 8
        val rows = ByteArray(rowBytes * n) { i -> if (i / rowBytes < n / 2 && i % rowBytes < rowBytes / 2) -1 else 0 }
        // Fax rows that end on a byte repeat as bytes, so the test never holds the mask as a picture. White is a sample of 1.
        val byRow = CcittEncodeOptions(k = 0, encodedByteAlign = true, endOfLine = false, endOfBlock = false)
        fun faxRow(white: Int) = ImageKodec.encodeCcitt(KiteBitmap(n, 1, IntArray(n) { if (it < white) -1 else 0xFF000000.toInt() }), byRow)
        fun ByteArray.times(count: Int) = ByteArray(size * count) { this[it % size] }
        val parms = mapOf("K" to PdfInt(0), "Columns" to PdfInt(n.toLong()), "Rows" to PdfInt(n.toLong()), "EncodedByteAlign" to PdfBoolean(true))
        val stencil = image(
            n, n, faxRow(n / 2).times(n / 2) + faxRow(0).times(n / 2), null, 1,
            "ImageMask" to PdfBoolean(true), "Filter" to PdfName("CCITTFaxDecode"), "DecodeParms" to PdfDictionary(parms),
        )
        // A soft mask paints where its samples are 1.
        val soft = image(n, n, Zlib.encode(ByteArray(rows.size) { rows[it].toInt().inv().toByte() }), "DeviceGray", 1, "Filter" to PdfName("FlateDecode"))
        for ((name, mask) in listOf("Mask" to stencil, "SMask" to soft)) {
            val image = read(red(8, 8, name to mask))
            val canvas = KiteRasterCanvas(100, 100)
            canvas.clear(RgbColor(0.0, 1.0, 0.0))
            canvas.drawImage(image, KiteMatrix(100.0, 0.0, 0.0, -100.0, 0.0, 100.0), 1.0)
            val r = canvas.toRaster()
            assertEquals(listOf(0x00FF00, 0xFF0000, 0xFF0000), listOf(r[20, 20], r[80, 20], r[20, 80]).map { it and 0xFFFFFF }, name)
            assertTrue(image.retainedBytes() <= 16_100_000, "$name keeps ${image.retainedBytes()} bytes")
        }
    }

    /** The mask of a fax scan, which is what a scanner writes. */
    @Test
    fun a_fax_mask_applies() {
        val fax = ImageKodec.encodeCcitt(KiteBitmap(64, 64, IntArray(4096) { if (it % 64 < 32) 0xFF000000.toInt() else -1 }), CcittEncodeOptions())
        val parms = PdfDictionary(mapOf("K" to PdfInt(-1), "Columns" to PdfInt(64), "Rows" to PdfInt(64)))
        val mask = image(64, 64, fax, null, 1, "ImageMask" to PdfBoolean(true), "Filter" to PdfName("CCITTFaxDecode"), "DecodeParms" to parms)
        val alphas = alphas(read(red(8, 8, "Mask" to mask)))
        assertEquals(listOf(255, 0), listOf(alphas[0], alphas[63]), "a 0 sample, black, paints")
    }

    @Test
    fun a_mask_too_large_to_read_leaves_a_placeholder_and_no_solid_block() {
        val mask = image(100_000, 100_000, ByteArray(8), null, 1, "ImageMask" to PdfBoolean(true))
        assertEquals(KiteImageData.Kind.UNKNOWN, read(red(8, 8, "Mask" to mask)).kind)
    }

    /** A mask that is finer in one direction only keeps its detail there (#1332). */
    @Test
    fun a_mask_with_more_pixels_in_one_direction_keeps_them() {
        val fade = ByteArray(256) { it.toByte() }
        for ((w, h) in listOf(256 to 1, 1 to 256)) {
            assertEquals(List(256) { it }, alphas(read(red(1, 1, "SMask" to image(w, h, fade, "DeviceGray")))), "$w by $h")
        }
        val stencil = image(16, 1, byteArrayOf(0x55, 0x55), null, 1, "ImageMask" to PdfBoolean(true))
        assertEquals(List(16) { if (it % 2 == 0) 255 else 0 }, alphas(read(red(1, 1, "Mask" to stencil))))
    }

    @Test
    fun an_image_and_a_mask_that_are_each_finer_in_one_direction_keep_both() {
        val rows = image(
            10, 100, ByteArray(3000) { i -> if (i / 30 % 2 == 0 && i % 3 == 0) -1 else 0 }, "DeviceRGB", 8,
            "SMask" to image(100, 10, ByteArray(1000) { (it % 100).toByte() }, "DeviceGray"),
        )
        val image = read(rows)
        assertEquals(100 to 100, image.width to image.height)
        val rgba = image.toRgbaBytes()!!
        for (y in 0 until 100) for (x in 1 until 100) {
            val i = (y * 100 + x) * 4
            assertEquals(x, rgba[i + 3].toInt(), "the alpha at ($x, $y)")
            assertEquals(if (y % 2 == 0) 255 else 0, rgba[i].toInt() and 0xFF, "the red at ($x, $y)")
        }
    }

    @Test
    fun a_mask_of_the_same_size_keeps_the_image_as_it_is() {
        val image = read(red(2, 2, "SMask" to image(2, 2, byteArrayOf(0, 50, 100, -1), "DeviceGray")))
        assertEquals(2 to 2, image.width to image.height)
        assertEquals(listOf(0, 50, 100, 255), alphas(image))
    }
}
