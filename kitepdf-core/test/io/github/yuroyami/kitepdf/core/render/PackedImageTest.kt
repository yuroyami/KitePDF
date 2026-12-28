package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitepdf.core.KiteRawApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A picture that keeps its file and drops its samples draws as the one that holds them. */
@OptIn(KiteRawApi::class)
class PackedImageTest {

    private fun file(clear: Boolean, tint: Int = 0) = ImageKodec.encodePng(
        KiteBitmap(300, 200, IntArray(60_000) { i ->
            val x = i % 300 / 30
            val y = i / 300 / 20
            (if (clear && x == y) 0x40 shl 24 else 0xFF shl 24) or (x * 20 shl 16) or (y * 20 shl 8) or tint
        }),
    )

    @Test
    fun its_samples_mask_and_shrunk_pixels_are_those_of_a_full_decode() {
        for (clear in listOf(false, true)) {
            val bytes = file(clear)
            val whole = assertNotNull(KiteImageData.fromEncodedImage(bytes))
            val packed = assertNotNull(KiteImageData.fromEncodedImage(bytes, "p.png", KiteDecodedImages(1L shl 20)))
            assertEquals(bytes.size.toLong(), packed.retainedBytes(), "the file is all it holds")
            assertEquals(whole.width to whole.height, packed.width to packed.height)
            assertEquals(whole.softMaskWidth to whole.softMaskHeight, packed.softMaskWidth to packed.softMaskHeight)
            assertContentEquals(whole.pixelBytes, packed.pixelBytes)
            if (clear) assertContentEquals(whole.softMaskAlpha, packed.softMaskAlpha) else assertNull(packed.softMaskAlpha)
            assertContentEquals(whole.toRgbaBytes(), packed.toRgbaBytes())
            assertContentEquals(whole.toShrunkRgbaBytes(3, 2), packed.toShrunkRgbaBytes(3, 2))
            assertContentEquals(whole.toRgbaBytes(), packed.withInterpolate(false).toRgbaBytes())
            assertContentEquals(assertNotNull(whole.toImageFile()).bytes, assertNotNull(packed.toImageFile()).bytes)
        }
    }

    @Test
    fun the_cache_keeps_the_samples_drawn_last_within_its_limit() {
        val cache = KiteDecodedImages(400_000) // Two pictures of 180,000 bytes, not three.
        val images = List(3) { assertNotNull(KiteImageData.fromEncodedImage(file(false, it), null, cache)) }
        assertEquals(0L, cache.retainedBytes, "nothing was drawn")
        images.forEach { assertNotNull(it.toRgbaBytes()) }
        assertEquals(360_000L, cache.retainedBytes)
        val small = KiteDecodedImages(100_000)
        assertNotNull(KiteImageData.fromEncodedImage(file(false), null, small)?.toRgbaBytes())
        assertEquals(0L, small.retainedBytes, "a picture over the limit is not kept")
    }

    /** A page with more pictures than fit is painted again and again, and the ones that are kept help. */
    @Test
    fun a_page_that_does_not_fit_keeps_a_part_of_its_pictures() {
        val cache = KiteDecodedImages(600_000) // Three pictures of 180,000 bytes.
        fun packed(tint: Int) = KitePackedImage(file(false, tint), null, cache)
        val page = List(5) { packed(it) }
        fun paint(pictures: List<KitePackedImage>): Int = pictures.count { cache.find(it) != null || it.decode() == null }
        assertEquals(0, paint(page), "nothing was drawn before")
        repeat(4) { assertEquals(3, paint(page), "paint $it") }
        // The next page takes the place of this one, and so does this one when the reader comes back.
        val next = List(3) { packed(it + 10) }
        paint(next)
        assertEquals(3, paint(next))
        repeat(2) { paint(page) }
        assertEquals(3, paint(page))
        assertTrue(cache.retainedBytes <= 600_000)
    }

    @Test
    fun a_small_picture_keeps_its_samples_and_a_damaged_one_its_first_rows() {
        val cache = KiteDecodedImages(1L shl 20)
        val icon = ImageKodec.encodePng(KiteBitmap(16, 16, IntArray(256) { -1 }))
        assertTrue(assertNotNull(KiteImageData.fromEncodedImage(icon, null, cache)).retainedBytes() >= 768)
        val cut = file(false).let { it.copyOf(it.size * 3 / 4) }
        assertContentEquals(KiteImageData.fromEncodedImage(cut)?.toRgbaBytes(), KiteImageData.fromEncodedImage(cut, null, cache)?.toRgbaBytes())
        assertNull(KiteImageData.fromEncodedImage(byteArrayOf(1, 2, 3), null, cache))
    }
}
