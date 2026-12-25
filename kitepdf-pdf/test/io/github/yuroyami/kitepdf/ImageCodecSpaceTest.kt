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
}
