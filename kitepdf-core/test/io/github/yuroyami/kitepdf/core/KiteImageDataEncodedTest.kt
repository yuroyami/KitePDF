package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.kitepdf.core.render.toRgbaBytes
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * [KiteImageData.fromEncodedImage]: the public entry other handlers (EPUB, CBZ)
 * use to build an image from a self-contained encoded file.
 */
class KiteImageDataEncodedTest {

    // SOI + SOF0 declaring 48x32 + EOI. Dimensions live in the SOF0 segment.
    private val jpeg48x32 = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(),
        0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11, 0x08,
        0x00, 0x20, 0x00, 0x30,
        0x03, 0x01, 0x22, 0x00, 0x02, 0x11, 0x01, 0x03, 0x11, 0x01,
        0xFF.toByte(), 0xD9.toByte(),
    )

    @Test
    fun jpeg_dimensions_are_sniffed_and_bytes_kept() {
        val img = KiteImageData.fromEncodedImage(jpeg48x32)
        assertTrue(img != null)
        assertEquals(48, img!!.width)
        assertEquals(32, img.height)
        // The file stays encoded and decodes at the size it draws (#839); its data, if damaged, fails then.
        assertSame(jpeg48x32, img.encodedBytes, "the file is kept")
    }

    @Test
    fun jpeg_dimensions_survive_a_leading_app0_segment() {
        // Real JFIF files put an APP0 segment before SOF0; the sniffer must skip it.
        val app0 = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, // APP0, len=16
            0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
            0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11, 0x08, 0x01, 0x00, 0x02, 0x00, // SOF0 h=256 w=512
            0x03, 0x01, 0x22, 0x00, 0x02, 0x11, 0x01, 0x03, 0x11, 0x01,
            0xFF.toByte(), 0xD9.toByte(),
        )
        val img = KiteImageData.fromEncodedImage(app0)
        assertEquals(512, img?.width)
        assertEquals(256, img?.height)
    }

    @Test
    fun header_only_png_returns_null() {
        // Valid signature but no IHDR/IDAT: nothing to decode. (Real PNG decoding
        // is covered by PngDecoderTest.)
        val pngSig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13)
        assertNull(KiteImageData.fromEncodedImage(pngSig))
    }

    @Test
    fun garbage_returns_null() {
        assertNull(KiteImageData.fromEncodedImage(byteArrayOf(1, 2, 3, 4)))
        assertNull(KiteImageData.fromEncodedImage(ByteArray(0)))
    }

    @Test
    fun lossless_webp_and_tiff_decode() {
        // One 6x4 image: through `cwebp -lossless`, and as an uncompressed RGB TIFF.
        val webp = KiteImageData.fromEncodedImage(hex(WEBP_LOSSLESS_6X4))
        assertEquals(6, webp?.width)
        assertEquals(4, webp?.height)
        val tiff = KiteImageData.fromEncodedImage(hex(TIFF_6X4))
        assertEquals(6, tiff?.width)
        assertEquals(4, tiff?.height)
    }

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private companion object {
        const val WEBP_LOSSLESS_6X4 =
            "5249464634000000574542505650384c280000002f05c0000017201048da1f7a8df9171014f93fdafc075f0a14b46dc3a6fa46267c16d1ff4008fd01"
        const val TIFF_6X4 =
            "49492a00080000000a0000010300010000000600000001010300010000000400000002010300030000008600000003010300010000000100" +
                "000006010300010000000200000011010400010000008c0000001501030001000000030000001601030001000000040000001701040001" +
                "000000480000001c010300010000000100000000000000080008000800ff0000ff0000ff00000000ff0000ff0000ffff0000ff0000ff00" +
                "000000ff0000ff0000ffff0000ff0000ff00000000ff0000ff0000ff00ff0000ff0000ff0000ff0000ff0000ff00"
    }

    /** #1291: every format that ImageKodec decodes, and null for HEIC, which has no decoder without its module. */
    @Test
    fun a_jpeg_xr_decodes_and_a_heic_without_its_module_is_null() {
        val red = io.github.yuroyami.imagekodec.KiteBitmap(20, 12, IntArray(240) { 0xFFC80000.toInt() })
        val image = kotlin.test.assertNotNull(KiteImageData.fromEncodedImage(io.github.yuroyami.imagekodec.ImageKodec.encodeJxr(red, 100)))
        assertEquals(20 to 12, image.width to image.height)
        val rgba = image.toRgbaBytes()!!
        assertTrue(kotlin.math.abs((rgba[0].toInt() and 0xFF) - 0xC8) <= 3 && (rgba[1].toInt() and 0xFF) <= 3, "red, got ${rgba[0]} ${rgba[1]}")
        assertNull(KiteImageData.fromEncodedImage(byteArrayOf(0, 0, 0, 24) + "ftypheic".encodeToByteArray() + ByteArray(4) + "mif1heic".encodeToByteArray() + ByteArray(40)))
    }
}
