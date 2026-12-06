package io.github.yuroyami.kitepdf.compose

import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toPixelMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ImageDecoderTest {

    @Test
    fun decodeRaw_preserves_straight_alpha() {
        // 1×2 RGBA: pixel0 opaque red, pixel1 fully transparent. The decoder must keep the
        // alpha (UNPREMUL), not force it opaque, otherwise transparent image regions (e.g. a
        // logo's /SMask background) render as their opaque base RGB (the grey-box bug).
        val rgba = byteArrayOf(
            255.toByte(), 0, 0, 255.toByte(), // opaque red
            0, 0, 0, 0,                        // fully transparent
        )
        val bmp = ImageDecoder.decodeRaw(rgba, 1, 2) ?: error("decodeRaw returned null")
        val px = bmp.toPixelMap()
        assertTrue(px[0, 0].alpha > 0.9f, "opaque pixel lost its alpha: ${px[0, 0]}")
        assertTrue(px[0, 1].alpha < 0.1f, "transparent pixel forced opaque: ${px[0, 1]}")
    }

    /**
     * The pixels land in one immutable bitmap, premultiplied once, with no second bitmap drawn from a first (#393).
     * Premultiplied storage can move a half-transparent channel by one step.
     */
    @Test
    fun decodeRaw_keeps_the_pixels_it_was_given() {
        val rgba = byteArrayOf(10, 20, 30, 128.toByte(), 40, 50, 60, 255.toByte())
        val image = ImageDecoder.decodeRaw(rgba, 2, 1) ?: error("decodeRaw returned null")
        val bitmap = image.asSkiaBitmap()
        assertEquals(org.jetbrains.skia.ColorAlphaType.PREMUL, bitmap.imageInfo.colorAlphaType)
        assertTrue(bitmap.isImmutable, "the bitmap cannot change under a cache that keeps it")
        val px = image.toPixelMap()
        for (x in 0..1) {
            val c = px[x, 0]
            val got = listOf(c.red, c.green, c.blue, c.alpha).map { (it * 255f + 0.5f).toInt() }
            val expected = (0..3).map { rgba[x * 4 + it].toInt() and 0xFF }
            // The opaque pixel comes back exactly, the half-transparent one within one step.
            val slack = if (x == 1) 0 else 1
            for (i in 0..3) assertTrue(kotlin.math.abs(got[i] - expected[i]) <= slack, "pixel $x: $got, expected $expected")
        }
    }

    @Test
    fun a_short_or_empty_pixel_array_gives_no_bitmap() {
        // A short array read past its end in Skia: other memory of the process, or a crash (#892).
        kotlin.test.assertNull(ImageDecoder.decodeRaw(ByteArray(4), 1024, 1024))
        kotlin.test.assertNull(ImageDecoder.decodeRaw(ByteArray(1023), 16, 16))
        kotlin.test.assertNull(ImageDecoder.decodeRaw(ByteArray(0), 0, 16))
        kotlin.test.assertNull(ImageDecoder.decodeRaw(ByteArray(64), -4, -4))
        kotlin.test.assertNotNull(ImageDecoder.decodeRaw(ByteArray(1024), 16, 16))
    }
}
