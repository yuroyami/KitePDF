package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The images and the pixels that a canvas embeds when it writes a file (#1373). */
class KiteImageFileTest {

    private val picture = KiteBitmap(16, 8, IntArray(128) { (0xFF shl 24) or ((it % 16 * 16) shl 16) or ((it / 16 * 32) shl 8) or 0x40 })

    private fun jpegStream(jpeg: ByteArray, vararg entries: Pair<String, io.github.yuroyami.kitepdf.core.parser.PdfObject>) = KiteImageData.from(
        PdfStream(
            PdfDictionary(
                mapOf(
                    "Width" to PdfInt(16), "Height" to PdfInt(8), "BitsPerComponent" to PdfInt(8),
                    "ColorSpace" to PdfName("DeviceRGB"), "Filter" to PdfName("DCTDecode"),
                ) + entries,
            ),
            jpeg,
        ),
    )

    private fun assertSamePixels(expected: KiteImageData, file: KiteImageFile, tolerance: Int) {
        val a = expected.toRgbaBytes()!!
        val b = KiteImageData.fromEncodedImage(file.bytes)!!.toRgbaBytes()!!
        assertEquals(a.size, b.size)
        for (i in a.indices) assertTrue(abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)) <= tolerance, "byte $i: ${a[i]} and ${b[i]}")
    }

    @Test
    fun a_jpeg_passes_through_as_it_is() {
        val jpeg = ImageKodec.encodeJpeg(picture, 90)
        val file = KiteImageData.fromEncodedImage(jpeg)!!.toImageFile()!!
        assertEquals("image/jpeg", file.mediaType)
        assertEquals("jpg", file.extension)
        assertContentEquals(jpeg, file.bytes)
        assertContentEquals(jpeg, jpegStream(jpeg).toImageFile()!!.bytes)
    }

    @Test
    fun the_jpeg_of_a_pdf_leaves_its_profile_and_its_orientation_behind() {
        val jpeg = ImageKodec.encodeJpeg(picture, 90)
        fun segment(marker: Int, text: String) = text.encodeToByteArray().let { byteArrayOf(-1, marker.toByte(), 0, (it.size + 2).toByte()) + it }
        val dressed = jpeg.copyOf(2) + segment(0xE1, "Exif\u0000\u0000junk") + segment(0xE2, "ICC_PROFILE\u0000junk") + jpeg.copyOfRange(2, jpeg.size)
        assertContentEquals(jpeg, jpegStream(dressed).toImageFile()!!.bytes)
    }

    @Test
    fun a_jpeg_whose_samples_mean_something_else_is_encoded_again() {
        val jpeg = ImageKodec.encodeJpeg(picture, 95)
        val inverted = jpegStream(jpeg, "Decode" to PdfArray(listOf(1, 0, 1, 0, 1, 0).map { PdfInt(it.toLong()) }))
        val file = inverted.toImageFile()!!
        assertEquals("image/jpeg", file.mediaType)
        assertSamePixels(inverted, file, 12)
        val keyed = jpegStream(jpeg, "Mask" to PdfArray(listOf(0, 40, 0, 40, 0, 255).map { PdfInt(it.toLong()) }))
        assertEquals("image/png", keyed.toImageFile()!!.mediaType)
        assertSamePixels(keyed, keyed.toImageFile()!!, 0)
    }

    @Test
    fun jpeg_2000_passes_only_where_it_is_wanted() {
        val jp2 = ImageKodec.encodeJp2(picture, 100)
        val image = KiteImageData.fromEncodedImage(jp2)!!
        assertContentEquals(jp2, image.toImageFile(jpeg2000 = true)!!.bytes)
        assertEquals("image/jp2", image.toImageFile(jpeg2000 = true)!!.mediaType)
        val file = image.toImageFile()!!
        assertEquals("image/jpeg", file.mediaType)
        assertSamePixels(image, file, 16)
    }

    @Test
    fun transparency_and_stencils_become_a_png() {
        val glass = KiteImageData.fromEncodedImage(ImageKodec.encodePng(KiteBitmap(4, 4, IntArray(16) { (it * 16 shl 24) or 0x336699 })))!!
        assertEquals("image/png", glass.toImageFile()!!.mediaType)
        assertSamePixels(glass, glass.toImageFile()!!, 0)
        val stencil = KiteImageData.from(
            PdfStream(PdfDictionary(mapOf("Width" to PdfInt(8), "Height" to PdfInt(2), "ImageMask" to PdfBoolean(true))), byteArrayOf(0x0F, 0x55)),
            fillColor = RgbColor(1.0, 0.0, 0.0),
        )
        assertSamePixels(stencil, stencil.toImageFile()!!, 0)
    }

    @Test
    fun an_image_without_pixels_has_no_file() {
        assertNull(jpegStream(byteArrayOf(1, 2, 3)).toImageFile())
    }

    @Test
    fun one_picture_is_stored_once_however_it_comes() {
        val jpeg = ImageKodec.encodeJpeg(picture, 90)
        val got = ArrayList<Pair<Int, String>>()
        val files = KiteImageFiles { index, file -> got += index to file.mediaType }
        val image = KiteImageData.fromEncodedImage(jpeg)!!
        assertEquals(0, files.add(image))
        assertEquals(0, files.add(image))
        assertEquals(0, files.add(KiteImageData.fromEncodedImage(jpeg)!!), "decoded again")
        assertEquals(1, files.add(KiteImageData.fromEncodedImage(ImageKodec.encodePng(picture))!!))
        assertEquals(-1, files.add(jpegStream(byteArrayOf(1, 2, 3))))
        assertEquals(listOf(0 to "image/jpeg", 1 to "image/png"), got)
    }

    @Test
    fun what_is_painted_into_a_box_lands_where_it_was() {
        val red = RgbColor(1.0, 0.0, 0.0)
        val triangle = KitePath.Builder().apply { moveTo(0.0, 0.0); lineTo(10.0, 0.0); lineTo(0.0, 10.0); close() }.build()
        // Once with y down, as SVG has it, and once with y up, as PDF does.
        for (ctm in listOf(KiteMatrix(1.0, 0.0, 0.0, 1.0, 20.0, 30.0), KiteMatrix(1.0, 0.0, 0.0, -1.0, 20.0, 45.0))) {
            val painted = assertNotNull(paintBox(KiteRectangle(18.0, 28.0, 35.5, 47.0), 2.0) { canvas, toPixels ->
                canvas.fillPath(triangle, toPixels.concat(ctm), red, evenOdd = false)
            })
            assertEquals(35, painted.raster.width)
            assertEquals(38, painted.raster.height)
            val direct = KiteRasterCanvas(120, 120).apply { fillPath(triangle, KiteMatrix(2.0, 0.0, 0.0, 2.0, 0.0, 0.0).concat(ctm), red, evenOdd = false) }.toRaster()
            val through = KiteRasterCanvas(120, 120).apply { drawImage(painted.raster.toImageData(), KiteMatrix(2.0, 0.0, 0.0, 2.0, 0.0, 0.0).concat(painted.ctm)) }.toRaster()
            val different = direct.pixels.indices.count { abs((direct.pixels[it] ushr 24) - (through.pixels[it] ushr 24)) > 8 }
            assertTrue(different == 0, "$different pixels differ under $ctm")
            assertTrue(direct.pixels.count { it != 0 } > 150)
        }
        assertNull(paintBox(KiteRectangle(1.0, 1.0, 1.0, 5.0), 1.0) { _, _ -> })
        val huge = assertNotNull(paintBox(KiteRectangle(0.0, 0.0, 1e6, 1e6), 1.0, maxPixels = 10_000) { _, _ -> })
        assertTrue(huge.raster.width * huge.raster.height <= 10_000)
    }
}
