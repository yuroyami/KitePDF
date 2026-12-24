package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/** What a canvas that writes a PDF reads an image from (#1380). */
class KiteImageSourceTest {

    private val picture = KiteBitmap(16, 8, IntArray(128) { (0xFF shl 24) or ((it % 16 * 16) shl 16) or ((it / 16 * 32) shl 8) or 0x40 })
    private val jpeg = ImageKodec.encodeJpeg(picture, 90)

    private fun image(data: ByteArray, w: Int, h: Int, vararg entries: Pair<String, PdfObject>, refs: IndirectResolver? = null): KiteImageData =
        KiteImageData.from(PdfStream(PdfDictionary(mapOf("Width" to PdfInt(w.toLong()), "Height" to PdfInt(h.toLong())) + entries), data), refs)

    /** A soft mask of [w] by [h] pixels behind every reference. */
    private fun mask(w: Int, h: Int) = object : IndirectResolver {
        override fun resolve(ref: PdfReference): PdfObject = PdfStream(
            PdfDictionary(mapOf("Width" to PdfInt(w.toLong()), "Height" to PdfInt(h.toLong()), "ColorSpace" to PdfName("DeviceGray"), "BitsPerComponent" to PdfInt(8))),
            ByteArray(w * h) { it.toByte() },
        )
    }

    @Test
    fun a_jpeg_gives_its_file() {
        val file = KiteImageData.fromEncodedImage(jpeg)!!.toImageSource()!!.file!!
        assertContentEquals(jpeg, file.bytes)
        assertEquals(3, file.componentCount)
        assertNull(file.profile)
    }

    @Test
    fun a_jpeg_with_a_soft_mask_still_gives_its_file() {
        for ((w, h) in listOf(16 to 8, 40 to 20)) {
            val masked = image(
                jpeg, 16, 8, "ColorSpace" to PdfName("DeviceRGB"), "BitsPerComponent" to PdfInt(8), "Filter" to PdfName("DCTDecode"),
                "SMask" to PdfReference(1, 0), refs = mask(w, h),
            )
            assertNotNull(masked.softMaskAlpha)
            val source = masked.toImageSource()!!
            assertContentEquals(jpeg, source.file!!.bytes)
            // A finer mask sets the size of the image, and the samples keep theirs.
            assertEquals(w to h, masked.width to masked.height)
            assertEquals(16 to 8, source.width to source.height)
            assertEquals(16 * 8 * 3, source.readSamples()!!.size)
        }
    }

    @Test
    fun samples_and_stencils_come_as_they_are() {
        val bits = byteArrayOf(0x55, 0x2A)
        val scan = image(bits, 7, 2, "ColorSpace" to PdfName("DeviceGray"), "BitsPerComponent" to PdfInt(1)).toImageSource()!!
        assertEquals(listOf(7, 2, 1, 1), listOf(scan.width, scan.height, scan.bitsPerComponent, scan.componentCount))
        assertContentEquals(bits, scan.readSamples())
        assertNull(scan.file)
        val stencil = image(bits, 7, 2, "ImageMask" to PdfBoolean(true)).toImageSource()!!
        assertEquals(1, stencil.componentCount)
        assertContentEquals(bits, stencil.readSamples())
    }

    @Test
    fun a_jpeg_under_a_colour_space_that_does_not_fit_is_the_rgb_it_reads_as() {
        val image = image(jpeg, 16, 8, "ColorSpace" to PdfName("DeviceGray"), "BitsPerComponent" to PdfInt(8), "Filter" to PdfName("DCTDecode"))
        assertSame(KiteColorSpace.DeviceRGB, image.resolvedColorSpace)
        assertEquals(3, image.toImageSource()!!.file!!.componentCount)
    }

    @Test
    fun an_image_that_did_not_decode_has_no_source() {
        assertNull(KiteImageData.from(PdfStream(PdfDictionary(emptyMap()), ByteArray(0))).toImageSource())
    }
}
