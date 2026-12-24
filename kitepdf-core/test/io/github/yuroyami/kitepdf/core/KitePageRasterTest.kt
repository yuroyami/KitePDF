package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A page as pixels, through [toRaster], [toPng] and [toJpeg] (#1387). */
class KitePageRasterTest {

    /** A page with y up that paints its lower half red, and [text] at (2, 2) in a font it does not carry. */
    private open class HalfPage(
        override val displayWidth: Double = 20.0,
        override val displayHeight: Double = 10.0,
        override val pointsPerUnit: Double = 1.0,
        private val text: String = "",
    ) : KitePage {
        override fun displayToDeviceBase() = KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, displayHeight)
        override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) {
            val half = KitePath.Builder().apply { rectangle(0.0, 0.0, displayWidth, displayHeight / 2) }.build()
            if (text.isEmpty()) canvas.fillPath(half, deviceCtm, RED, evenOdd = false)
            else canvas.drawGlyphs(
                text.map { TextGlyph(0, 1, -1, it.toString(), 800.0, null, false) }, 8.0, 1000, false, FontSpec.SansSerif,
                deviceCtm.concat(KiteMatrix.translation(2.0, 2.0)), RgbColor.BLACK, 1.0, KiteBlendMode.Normal,
            )
        }
    }

    private val halfPage = HalfPage()

    @Test
    fun the_size_and_the_matrix_come_from_the_scale_and_the_unit_of_the_page() {
        val plain = halfPage.rasterGeometry()
        assertEquals(20 to 10, plain.widthPx to plain.heightPx)
        val unit = HalfPage(pointsPerUnit = 2.5).rasterGeometry(scale = 1.5)
        assertEquals(75 to 38, unit.widthPx to unit.heightPx)
        assertEquals(0.0 to 37.5, unit.deviceCtm.at(0.0, 0.0))
        assertEquals(75.0 to 0.0, unit.deviceCtm.at(20.0, 10.0))
    }

    @Test
    fun a_scale_a_size_or_a_limit_that_cannot_be_is_refused() {
        for (scale in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, 1e300)) {
            assertFailsWith<IllegalArgumentException>("scale $scale") { halfPage.toRaster(scale) }
        }
        for (side in listOf(0.0, -5.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFailsWith<IllegalArgumentException>("side $side") { HalfPage(displayWidth = side).rasterGeometry() }
        }
        assertFailsWith<IllegalArgumentException> { halfPage.rasterGeometry(maxPixels = 0) }
        assertFailsWith<IllegalArgumentException> { halfPage.toPng(maxPixels = 199) }
        assertEquals(200, halfPage.toRaster(maxPixels = 200).pixels.size)
        assertFailsWith<IllegalArgumentException> { HalfPage(1e6, 1e6).toPng() }
        for (quality in listOf(0, 101)) assertFailsWith<IllegalArgumentException> { halfPage.toJpeg(quality = quality) }
    }

    @Test
    fun the_background_lies_under_the_page_and_null_leaves_it_transparent() {
        assertEquals(listOf(WHITE_ARGB, RED_ARGB), ends(halfPage.toRaster()))
        assertEquals(listOf(0xFF0000FF.toInt(), RED_ARGB), ends(halfPage.toRaster(background = RgbColor(0.0, 0.0, 1.0))))
        assertEquals(listOf(0, RED_ARGB), ends(halfPage.toRaster(background = null)))
    }

    @Test
    fun a_theme_brings_its_own_paper_and_colours() {
        val theme = ReaderTheme(RgbColor(0.0, 1.0, 0.0)) { RgbColor(0.0, it.r, 1.0) }
        assertEquals(listOf(0xFF00FF00.toInt(), 0xFF00FFFF.toInt()), ends(halfPage.toRaster(background = null, theme = theme)))
    }

    @Test
    fun a_png_reads_back_as_the_raster_and_a_jpeg_close_to_it() {
        val png = checkNotNull(KiteImageData.fromEncodedImage(halfPage.toPng(scale = 2.0)))
        assertEquals(40 to 20, png.width to png.height)
        assertEquals("image/png", KiteMediaType.ofBytes(halfPage.toPng()))
        val jpeg = halfPage.toJpeg(scale = 4.0)
        val info = checkNotNull(KiteImageInfo.of(jpeg))
        assertEquals(listOf(80, 40, "image/jpeg"), listOf(info.width, info.height, info.mediaType))
        assertTrue(halfPage.toJpeg(scale = 4.0, quality = 10).size < jpeg.size)
    }

    @Test
    fun text_without_a_font_takes_the_outlines_of_the_app_and_then_the_bundled_faces() {
        val page = HalfPage(text = "Ha")
        val bundled = page.toRaster(scale = 4.0)
        assertTrue(ink(bundled, 0 until 33) > 20 && ink(bundled, 34 until 80) > 20, "both letters come from the bundled face")
        val asked = ArrayList<String>()
        val box = KitePath.Builder().apply { rectangle(0.0, 0.0, 500.0, 700.0) }.build()
        val own = page.toRaster(scale = 4.0, hostOutlines = { text, _ -> asked += text; if (text == "H") box else null })
        assertEquals(listOf("H", "a"), asked.distinct())
        // The box is 500 of 1000 units wide at 32 pixels to the em, from x = 8, and 700 high from y = 8.
        assertEquals(0xFF000000.toInt(), own[16, 20])
        assertEquals(ink(bundled, 34 until 80), ink(own, 34 until 80))
    }

    @Test
    fun a_cancellation_reaches_the_page() {
        var seen: KiteCancellation? = null
        val page = object : HalfPage() {
            override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation) { seen = cancellation }
        }
        val stop = KiteCancellation { true }
        assertEquals(listOf(WHITE_ARGB, WHITE_ARGB), ends(page.toRaster(cancellation = stop)))
        assertEquals(stop, seen)
    }

    @Test
    fun a_page_without_text_has_an_empty_string() = assertEquals("", halfPage.extractText())

    private fun KiteMatrix.at(x: Double, y: Double): Pair<Double, Double> = transformX(x, y) to transformY(x, y)

    /** The pixels in the middle of the first and of the last row. */
    private fun ends(raster: KiteRaster): List<Int> = listOf(raster[raster.width / 2, 0], raster[raster.width / 2, raster.height - 1])

    private fun ink(raster: KiteRaster, columns: IntRange): Int =
        columns.sumOf { x -> (0 until raster.height).count { y -> raster[x, y] and 255 < 128 } }

    private companion object {
        val RED = RgbColor(1.0, 0.0, 0.0)
        const val RED_ARGB = 0xFFFF0000.toInt()
        const val WHITE_ARGB = 0xFFFFFFFF.toInt()
    }
}
