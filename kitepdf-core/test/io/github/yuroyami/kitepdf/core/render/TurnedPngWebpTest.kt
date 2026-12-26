package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.imagekodec.PngEncodeOptions
import io.github.yuroyami.kitepdf.core.KiteImageInfo
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A PNG and a WebP draw upright by their EXIF orientation, as a JPEG does (CSS Images 3, `image-orientation`, #1456). */
class TurnedPngWebpTest {

    /** The stored place of the upright pixel ([x], [y]) of a picture stored [w] by [h] (TIFF 6.0, tag 274). */
    private fun stored(orientation: Int, x: Int, y: Int, w: Int, h: Int): Pair<Int, Int> = when (orientation) {
        2 -> w - 1 - x to y
        3 -> w - 1 - x to h - 1 - y
        4 -> x to h - 1 - y
        5 -> y to x
        6 -> y to h - 1 - x
        7 -> w - 1 - y to h - 1 - x
        8 -> w - 1 - y to x
        else -> x to y
    }

    private fun check(picture: KiteBitmap, large: Boolean) {
        val (w, h) = picture.width to picture.height
        for (orientation in 1..8) for ((format, file) in listOf(
            "PNG" to ImageKodec.encodePng(picture, PngEncodeOptions(), turnedBy(orientation)),
            "WebP" to ImageKodec.encodeWebpLossless(picture, turnedBy(orientation)),
        )) {
            val what = "$format of ${file.size} bytes, orientation $orientation"
            assertEquals(large, file.size > HEAD, what)
            val quarter = orientation >= 5
            val (uw, uh) = if (quarter) h to w else w to h
            val image = assertNotNull(KiteImageData.fromEncodedImage(file), what)
            assertEquals(uw to uh, image.width to image.height, what)
            val expected = ByteArray(uw * uh * 4) { i ->
                val (sx, sy) = stored(orientation, i / 4 % uw, i / 4 / uw, w, h)
                (picture.argb[sy * w + sx] ushr intArrayOf(16, 8, 0, 24)[i % 4]).toByte()
            }
            assertContentEquals(expected, image.toRgbaBytes(), what)

            val whole = assertNotNull(KiteImageInfo.of(file), what)
            assertEquals(uw to uh, whole.width to whole.height, what)
            assertFalse(KiteImageInfo.orientationFollows(file), "$what: a whole file")
            if (!large) continue
            // The start of the file gives the upright size, or says that it cannot.
            val start = file.copyOf(HEAD)
            val follows = KiteImageInfo.orientationFollows(start)
            assertEquals(format == "WebP", follows, what)
            if (!follows) assertEquals(uw to uh, KiteImageInfo.of(start)?.let { it.width to it.height }, what)
        }
    }

    @Test
    fun a_small_picture_draws_upright(): Unit = check(lopsidedPicture(23, 14), large = false)

    @Test
    fun a_picture_over_128_kib_draws_upright() {
        // Noise does not compress, so three bytes a pixel stay.
        val random = Random(1456)
        check(KiteBitmap(260, 190, IntArray(260 * 190) { random.nextInt() or (0xFF shl 24) }), large = true)
    }

    @Test
    fun a_webp_without_the_flag_needs_no_more_than_its_start() {
        val random = Random(1457)
        val file = ImageKodec.encodeWebpLossless(KiteBitmap(260, 190, IntArray(260 * 190) { random.nextInt() or (0xFF shl 24) }))
        assertTrue(file.size > HEAD)
        assertFalse(KiteImageInfo.orientationFollows(file.copyOf(HEAD)))
        assertFalse(KiteImageInfo.orientationFollows(ByteArray(0)))
    }

    private companion object {
        /** What a comic reads of a page for its size. */
        const val HEAD = 128 * 1024
    }
}
