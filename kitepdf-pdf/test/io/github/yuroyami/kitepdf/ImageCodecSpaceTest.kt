package io.github.yuroyami.kitepdf

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.Jbig2EncodeOptions
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.toRgbaBytes
import io.github.yuroyami.kitepdf.core.render.toShrunkRgbaBytes
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An image reads its samples in the space and with the parameters of its dictionary, whatever codec holds them (ISO 32000-1, 8.9.5.2). */
class ImageCodecSpaceTest {

    private fun hexBytes(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // 8 by 8 lossless raw codestreams by opj_compress 2.5.0. The first ink is 32 x, the second 32 y.
    private val jpxTwoInks = hexBytes(
        "ff4fff51002c000000000008000000080000000000000000000000080000000800000000000000000002070101070101ff52000c000000" +
            "01000204040001ff5c000a4040484850484850ff640025000143726561746564206279204f70656e4a5045472076657273696f6e20322e" +
            "352e30ff90000a0000000000380001ff93df80200956efbbdf802006a6fc71c7da06000d0209a3ed03000b3d86c3ea0300221a15a1f501" +
            "80037febffd9"
    )

    /** The inks 32 x, 32 y, 0, 64, and 255 in the right half. */
    private val jpxFiveInks = hexBytes(
        "ff4fff51003500000000000800000008000000000000000000000008000000080000000000000000000507010107010107010107010107" +
            "0101ff52000c00000001010204040001ff5c000a4040484850484850ff640025000143726561746564206279204f70656e4a5045472076" +
            "657273696f6e20322e352e30ff90000a0000000000860001ff93df803007aaec59889fdf80200c17c68fdf80200baf59edcfb4080890df" +
            "803008f07b4f4a3fc1f38487d4060d01ff7f0b3d85a3ed04000c17c77fc7da071f68200d02090c17c77f80cfc0140940b33ae7c0f901c1" +
            "f38300221a0f037feba1f5018000cfe3c3ea0387d406221a1500cfe380c7da0600172bbcffd9"
    )

    /** The index (x + y) mod 16. */
    private val jpxFourBits = hexBytes(
        "ff4fff510029000000000008000000080000000000000000000000080000000800000000000000000001030101ff52000c000000010002" +
            "04040001ff5c000a4020282830282830ff640025000143726561746564206279204f70656e4a5045472076657273696f6e20322e352e30" +
            "ff90000a0000000000260001ff93df203007cf91c3a1c3a1000cff7f0b3bc11411002217037fffd9"
    )

    /** The index (x + y) mod 4. */
    private val jpxTwoBits = hexBytes(
        "ff4fff510029000000000008000000080000000000000000000000080000000800000000000000000001010101ff52000c000000010002" +
            "04040001ff5c000a4010181820181820ff640025000143726561746564206279204f70656e4a5045472076657273696f6e20322e352e30" +
            "ff90000a0000000000300001ff93c8800b7fa7429f086004d30614fbc49124f8470dcdc7fd0ec8d85100d6b61b376c13ffd9"
    )

    /**
     * An RGB JPEG of 16 by 8 pixels, (200, 60, 20) on the left and (20, 90, 220) on the right, by Pillow with keep_rgb,
     * without its Adobe marker and with the component ids 1, 2 and 3: nothing in it says that it holds RGB.
     */
    private val rgbJpeg = hexBytes(
        "ffd8ffdb004300010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101" +
            "01010101010101010101010101010101ffc00011080008001003011100021100031100ffc4001600010101000000000000000000000000" +
            "000a0b08ffc40014100100000000000000000000000000000000ffda000c03010002000300003f004803be13e92fb782c80fffd9"
    )

    private fun image(w: Int, h: Int, bits: Int, bytes: ByteArray, space: PdfObject?, vararg more: Pair<String, PdfObject>) = PdfStream(
        PdfDictionary(
            buildMap {
                put("Subtype", PdfName("Image"))
                put("Width", PdfInt(w.toLong()))
                put("Height", PdfInt(h.toLong()))
                put("BitsPerComponent", PdfInt(bits.toLong()))
                if (space != null) put("ColorSpace", space)
                putAll(more)
            },
        ),
        bytes,
    )

    private fun rgba(stream: PdfStream) = KiteImageData.from(stream, refs = { null }).toRgbaBytes()!!
    private fun filter(name: String) = "Filter" to PdfName(name)
    private fun ints(vararg v: Int) = PdfArray(v.map { PdfInt(it.toLong()) })
    private fun ByteArray.rgb(pixel: Int) = (0..2).fold(0) { v, c -> (v shl 8) or (this[pixel * 4 + c].toInt() and 0xFF) }
    private fun ByteArray.alpha(pixel: Int) = this[pixel * 4 + 3].toInt() and 0xFF

    private fun palette(size: Int) = PdfArray(
        listOf(PdfName("Indexed"), PdfName("DeviceRGB"), PdfInt(size - 1L), PdfString(ByteArray(size * 3) { ((it * 73) and 0xFF).toByte() })),
    )

    /** A DeviceN space of [n] inks whose colour is the PostScript [program] of them. */
    private fun inks(n: Int, program: String): PdfArray {
        val function = PdfStream(
            PdfDictionary(
                mapOf(
                    "FunctionType" to PdfInt(4), "Domain" to PdfArray(List(2 * n) { PdfInt(it % 2L) }),
                    "Range" to ints(0, 1, 0, 1, 0, 1),
                ),
            ),
            program.encodeToByteArray(),
        )
        return PdfArray(listOf(PdfName("DeviceN"), PdfArray(List(n) { PdfName("Ink$it") }), PdfName("DeviceRGB"), function))
    }

    // JPEG 2000

    @Test
    fun a_jpx_image_of_two_or_five_inks_draws_as_its_raw_samples() {
        fun raw(n: Int, ink: (c: Int, x: Int, y: Int) -> Int) = ByteArray(64 * n) { i -> ink(i % n, i / n % 8, i / n / 8).toByte() }
        val two = inks(2, "{ dup 3 1 roll 0.5 mul }")
        val five = inks(5, "{ 5 1 roll pop pop }")
        val cases = listOf(
            Triple(two, jpxTwoInks, raw(2) { c, x, y -> if (c == 0) x * 32 else y * 32 }),
            Triple(five, jpxFiveInks, raw(5) { c, x, y -> listOf(x * 32, y * 32, 0, 64, if (x > 3) 255 else 0)[c] }),
        )
        for ((space, jpx, samples) in cases) {
            val expected = rgba(image(8, 8, 8, samples, space))
            assertTrue((0 until 64).map { expected.rgb(it) }.distinct().size > 3, "the raw image has colours")
            assertContentEquals(expected, rgba(image(8, 8, 8, jpx, space, filter("JPXDecode"))))
        }
        // Two components that the dictionary calls gray stay gray and opacity.
        val gray = rgba(image(8, 8, 8, jpxTwoInks, PdfName("DeviceGray"), filter("JPXDecode")))
        assertEquals(0x404040, gray.rgb(2))
    }

    @Test
    fun a_jpx_palette_image_of_two_or_four_bits_reads_its_indices() {
        for ((bits, jpx) in listOf(4 to jpxFourBits, 2 to jpxTwoBits)) {
            val top = (1 shl bits) - 1
            // The samples as 8-bit indices, which a colour key compares as they are.
            val indices = ByteArray(64) { ((it % 8 + it / 8) and top).toByte() }
            for (key in listOf(emptyArray(), arrayOf<Pair<String, PdfObject>>("Mask" to ints(1, 2)))) {
                val expected = rgba(image(8, 8, 8, indices, palette(top + 1), *key))
                assertContentEquals(expected, rgba(image(8, 8, bits, jpx, palette(top + 1), filter("JPXDecode"), *key)), "$bits bits, a key: ${key.isNotEmpty()}")
            }
        }
    }

    // JBIG2

    /** 16 by 8 pixels, black (a sample of 0) in the left half. */
    private val jbig2 = ImageKodec.encodeJbig2(KiteBitmap(16, 8, IntArray(128) { if (it % 16 < 8) 0xFF000000.toInt() else -1 }), Jbig2EncodeOptions(standalone = false))

    @Test
    fun a_jbig2_image_reads_its_bits_in_its_own_space() {
        val two = PdfArray(listOf(PdfName("Indexed"), PdfName("DeviceRGB"), PdfInt(1), PdfString(hexBytes("ff00000000ff"))))
        val plain = rgba(image(16, 8, 1, jbig2, two, filter("JBIG2Decode")))
        assertEquals(listOf(0xFF0000, 0x0000FF), listOf(plain.rgb(0), plain.rgb(15)))
        val turned = rgba(image(16, 8, 1, jbig2, two, filter("JBIG2Decode"), "Decode" to ints(1, 0)))
        assertEquals(listOf(0x0000FF, 0xFF0000), listOf(turned.rgb(0), turned.rgb(15)))
        val tint = PdfDictionary(mapOf("FunctionType" to PdfInt(2), "Domain" to ints(0, 1), "C0" to ints(1, 1, 1), "C1" to ints(1, 0, 0), "N" to PdfInt(1)))
        val spot = rgba(image(16, 8, 1, jbig2, PdfArray(listOf(PdfName("Separation"), PdfName("Spot"), PdfName("DeviceRGB"), tint)), filter("JBIG2Decode")))
        assertEquals(listOf(0xFFFFFF, 0xFF0000), listOf(spot.rgb(0), spot.rgb(15)))
        val gray = rgba(image(16, 8, 1, jbig2, PdfName("DeviceGray"), filter("JBIG2Decode")))
        assertEquals(listOf(0x000000, 0xFFFFFF), listOf(gray.rgb(0), gray.rgb(15)))
    }

    @Test
    fun a_jbig2_soft_mask_gives_the_opacity() {
        fun masked(vararg more: Pair<String, PdfObject>, data: ByteArray = jbig2): ByteArray {
            val mask = image(16, 8, 1, data, PdfName("DeviceGray"), filter("JBIG2Decode"), *more)
            return rgba(image(16, 8, 8, ByteArray(128 * 3) { -1 }, PdfName("DeviceRGB"), "SMask" to mask))
        }
        val plain = masked()
        assertEquals(listOf(0, 255), listOf(plain.alpha(0), plain.alpha(15)))
        val turned = masked("Decode" to ints(1, 0))
        assertEquals(listOf(255, 0), listOf(turned.alpha(0), turned.alpha(15)))
        // The page information, the first segment, moves to the globals: 11 bytes of header and 19 of data.
        val globals = PdfStream(PdfDictionary(emptyMap()), jbig2.copyOf(30))
        val shared = masked("DecodeParms" to PdfDictionary(mapOf("JBIG2Globals" to globals)), data = jbig2.copyOfRange(30, jbig2.size))
        assertEquals(listOf(0, 255), listOf(shared.alpha(0), shared.alpha(15)))
    }

    // JPEG

    private val photo = ImageKodec.encodeJpeg(KiteBitmap(16, 8, IntArray(128) { 0xFF000000.toInt() or (it * 0x010203) }), 95)

    @Test
    fun bytes_before_a_jpeg_are_skipped() {
        val clean = rgba(image(16, 8, 8, photo, PdfName("DeviceRGB"), filter("DCTDecode")))
        val base = ByteArray(128 * 3) { -1 }
        fun masked(jpeg: ByteArray) = rgba(image(16, 8, 8, base, PdfName("DeviceRGB"), "SMask" to image(16, 8, 8, jpeg, PdfName("DeviceGray"), filter("DCTDecode"))))
        for (lead in listOf("0a", "0d0a", "0000")) {
            val late = hexBytes(lead) + photo
            assertContentEquals(clean, rgba(image(16, 8, 8, late, PdfName("DeviceRGB"), filter("DCTDecode"))), "after $lead")
            assertContentEquals(masked(photo), masked(late), "a soft mask after $lead")
        }
        assertTrue(masked(photo).alpha(0) < 40, "the mask applies")
    }

    @Test
    fun a_color_transform_of_0_keeps_the_rgb_of_a_jpeg() {
        val none = PdfDictionary(mapOf("ColorTransform" to PdfInt(0)))
        val mask = image(1, 1, 8, byteArrayOf(-1), PdfName("DeviceGray"))
        fun close(rgba: ByteArray, pixel: Int, rgb: Int) = listOf(16, 8, 0).all { abs((rgba.rgb(pixel) shr it and 255) - (rgb shr it and 255)) <= 3 }
        val cases = listOf(
            image(16, 8, 8, rgbJpeg, PdfName("DeviceRGB"), filter("DCTDecode"), "DecodeParms" to none),
            image(16, 8, 8, rgbJpeg, PdfName("DeviceRGB"), "Filter" to PdfArray(listOf(PdfName("DCTDecode"))), "DecodeParms" to PdfArray(listOf(none))),
            image(16, 8, 8, rgbJpeg, PdfName("DeviceRGB"), filter("DCTDecode"), "DecodeParms" to none, "SMask" to mask),
        )
        for ((i, stream) in cases.withIndex()) {
            val got = rgba(stream)
            assertTrue(close(got, 1, 0xC83C14) && close(got, 14, 0x145ADC), "case $i: ${got.rgb(1).toString(16)} and ${got.rgb(14).toString(16)}")
        }
        // The decode at a smaller size takes the same path.
        val small = KiteImageData.from(cases[0], refs = { null }).toShrunkRgbaBytes(8, 8)!!
        assertTrue(close(small, 0, 0xC83C14) && close(small, 1, 0x145ADC), "shrunk: ${small.rgb(0).toString(16)}")
        // Without the entry, three components are YCbCr, and an Adobe marker of the file overrides the entry.
        assertTrue(!close(rgba(image(16, 8, 8, rgbJpeg, PdfName("DeviceRGB"), filter("DCTDecode"))), 1, 0xC83C14))
        val marked = photo.copyOf(2) + hexBytes("ffee000e41646f626500640000000001") + photo.copyOfRange(2, photo.size)
        assertContentEquals(
            rgba(image(16, 8, 8, photo, PdfName("DeviceRGB"), filter("DCTDecode"))),
            rgba(image(16, 8, 8, marked, PdfName("DeviceRGB"), filter("DCTDecode"), "DecodeParms" to none)),
        )
    }

    /** Every factor gives the size that the documentation names, whatever reductions the codec has (#1297). */
    @Test
    fun a_shrunk_jpeg_has_the_size_of_a_shrunk_png() {
        val picture = KiteBitmap(100, 60, IntArray(6000) { 0xFF000000.toInt() or it })
        for ((name, file) in listOf("PNG" to ImageKodec.encodePng(picture), "JPEG" to ImageKodec.encodeJpeg(picture, 90), "JPEG 2000" to ImageKodec.encodeJp2(picture, 90))) {
            val image = KiteImageData.fromEncodedImage(file)!!
            for (fx in 1..12) for (fy in 1..12) {
                val size = ((100 + fx - 1) / fx) * ((60 + fy - 1) / fy) * 4
                assertEquals(size, image.toShrunkRgbaBytes(fx, fy)!!.size, "$name, $fx by $fy")
            }
        }
    }
}
