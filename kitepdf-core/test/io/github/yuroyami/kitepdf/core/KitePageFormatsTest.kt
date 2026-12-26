package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.imagekodec.ImageFormat
import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.encodeAvif
import io.github.yuroyami.kitepdf.core.render.encodeJxl
import io.github.yuroyami.kitepdf.core.render.encodeWebp
import io.github.yuroyami.kitepdf.core.render.encodeWebpLossless
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A page as WebP, AVIF and JPEG XL (#1454). */
class KitePageFormatsTest {

    /** A page of 60 by 40 points with a red box and a word. */
    private val page = object : KitePage {
        override val displayWidth = 60.0
        override val displayHeight = 40.0
        override fun displayToDeviceBase() = KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, displayHeight)
        override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) {
            canvas.fillPath(KitePath.Builder().apply { rectangle(5.0, 4.0, 30.0, 12.0) }.build(), deviceCtm, RgbColor(1.0, 0.0, 0.0), evenOdd = false)
            canvas.drawGlyphs(
                "Kite".map { TextGlyph(0, 1, -1, it.toString(), 600.0, null, false) }, 14.0, 1000, false, FontSpec.SansSerif,
                deviceCtm.concat(KiteMatrix.translation(8.0, 22.0)), RgbColor.BLACK, 1.0, KiteBlendMode.Normal,
            )
        }
    }

    /** The mean difference of the colour channels, over white. */
    private fun difference(a: IntArray, b: IntArray): Double {
        fun over(p: Int, shift: Int) = ((p ushr shift and 255) * (p ushr 24) + 255 * (255 - (p ushr 24))) / 255
        return a.indices.sumOf { i -> listOf(0, 8, 16).sumOf { abs(over(a[i], it) - over(b[i], it)) } } / (a.size * 3.0)
    }

    private fun decoded(file: ByteArray, format: ImageFormat): KiteBitmap {
        assertEquals(format, ImageKodec.probe(file).format)
        return ImageKodec.decode(file)
    }

    @Test
    fun a_page_reads_back_from_each_format() {
        val raster = page.toRaster(scale = 2.0)
        val files = mapOf(
            ImageFormat.WEBP to page.toWebp(scale = 2.0), ImageFormat.AVIF to page.toAvif(scale = 2.0), ImageFormat.JXL to page.toJxl(scale = 2.0),
        )
        for ((format, file) in files) {
            val back = decoded(file, format)
            assertEquals(120 to 80, back.width to back.height, "$format")
            val difference = difference(raster.pixels, back.argb)
            assertTrue(difference < 6.0, "$format differs by $difference")
        }
        assertContentEquals(raster.pixels, decoded(page.toWebp(scale = 2.0, lossless = true), ImageFormat.WEBP).argb)
        assertTrue(page.toWebp(quality = 5).size < page.toWebp(quality = 95).size)
        assertTrue(page.toAvif(quality = 5).size < page.toAvif(quality = 95).size)
        assertTrue(page.toJxl(quality = 5).size < page.toJxl(quality = 95).size)
    }

    @Test
    fun a_transparent_page_stays_transparent() {
        val raster = page.toRaster(background = null)
        assertContentEquals(raster.pixels.map { it ushr 24 }, decoded(page.toWebp(background = null), ImageFormat.WEBP).argb.map { it ushr 24 })
        assertContentEquals(raster.pixels.map { it ushr 24 == 0 }, decoded(raster.encodeWebpLossless(), ImageFormat.WEBP).argb.map { it ushr 24 == 0 })
        assertEquals(0, decoded(page.toAvif(background = null), ImageFormat.AVIF).argb[0] ushr 24)
        assertEquals(0, decoded(page.toJxl(background = null), ImageFormat.JXL).argb[0] ushr 24)
    }

    @Test
    fun a_cancelled_encode_throws() {
        val raster = page.toRaster()
        val calls = listOf<(KiteCancellation) -> ByteArray>(
            { raster.encodeWebp(80, it) }, { raster.encodeWebpLossless(it) }, { raster.encodeAvif(cancellation = it) }, { raster.encodeJxl(cancellation = it) },
            { page.toWebp(cancellation = it) }, { page.toAvif(cancellation = it) }, { page.toJxl(cancellation = it) },
        )
        for ((i, call) in calls.withIndex()) {
            assertFailsWith<CancellationException>("call $i") { call { true } }
            assertTrue(call { false }.isNotEmpty())
        }
        for (quality in listOf(-1, 101)) {
            assertFailsWith<IllegalArgumentException> { page.toWebp(quality = quality) }
            assertFailsWith<IllegalArgumentException> { page.toAvif(quality = quality) }
            assertFailsWith<IllegalArgumentException> { page.toJxl(quality = quality) }
        }
    }

    private fun assertContentEquals(expected: List<Any>, actual: List<Any>) = assertEquals(expected, actual)
}
