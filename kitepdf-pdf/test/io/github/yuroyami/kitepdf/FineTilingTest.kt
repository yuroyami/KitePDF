package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.KiteRasterScope
import io.github.yuroyami.kitepdf.core.render.KiteRasterStep
import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A pattern of very many small cells draws its cell once and repeats the pixels (ISO 32000-1, 8.7.3.1, #1073). */
class FineTilingTest {

    /** Counts the paints and the clips that reach the canvas. */
    private class CountingCanvas(private val inner: KiteCanvas) : KiteCanvas by inner {
        var calls = 0

        override fun fillPath(path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean, alpha: Double, blendMode: KiteBlendMode) {
            calls++
            inner.fillPath(path, ctm, color, evenOdd, alpha, blendMode)
        }

        override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
            calls++
            inner.drawImage(image, ctm, alpha, blendMode)
        }

        override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double) {
            calls++
            inner.drawImage(image, ctm, alpha)
        }

        override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
            calls++
            inner.pushClip(path, ctm, evenOdd)
        }
    }

    /** One diagonal of an 8 by 8 cell, as a printer driver writes a hatch. */
    private val hatch = "q 8 0 0 8 0 0 cm BI /W 8 /H 8 /IM true /BPC 1 /D [1 0] /F /AHx ID 8040201008040201> EI Q"

    private fun page(
        cell: String, step: Int, matrix: String, fill: String = "/Pattern cs /P scn 0 0 612 792 re f", paintType: Int = 1, resources: String = "",
    ) = TestPdf.onePage(
        fill, "/Pattern << /P 5 0 R >> $resources", "", "",
        listOf(
            TestPdf.stream(
                cell,
                "/Type /Pattern /PatternType 1 /PaintType $paintType /TilingType 1 /BBox [0 0 $step $step] /XStep $step /YStep $step " +
                    "/Resources << >> /Matrix [$matrix]",
            ),
        ),
        mediaBox = "0 0 612 792",
    )

    /** [pdf] at 108 dpi on white paper, and the count of calls it took. */
    private fun render(pdf: ByteArray, theme: ReaderTheme = ReaderTheme.Light): Pair<KiteRaster, Int> {
        val raster = KiteRasterCanvas(918, 1188)
        raster.clear(theme.background)
        val counting = CountingCanvas(raster)
        PdfDocument.open(pdf).pages[0].renderTo(theme.wrap(counting), KiteMatrix(1.5, 0.0, 0.0, -1.5, 0.0, 1188.0))
        return raster.toRaster() to counting.calls
    }

    private fun mean(raster: KiteRaster): Double = raster.pixels.sumOf { it and 0xFF }.toDouble() / raster.pixels.size

    private fun hatchAt(dpi: Int) = (72.0 / dpi).let { page(hatch, 8, "$it 0 0 $it 0 0") }

    @Test
    fun a_600_dpi_hatch_has_the_grey_of_its_dots() {
        // MuPDF gives 198.8 and PDFium 223.8, both at 108 dpi. One dot of eight is black, so 223.1 is exact.
        val grey = mean(render(hatchAt(600)).first)
        assertTrue(grey in 198.8..223.8, "mean grey $grey")
    }

    @Test
    fun the_calls_do_not_grow_with_the_cells() {
        val (coarse, calls) = render(hatchAt(300))
        assertTrue(abs(mean(coarse) - 223.1) < 2.0, "mean grey ${mean(coarse)}")
        assertTrue(calls < 100, "$calls calls for the 300 dpi hatch")
        assertEquals(calls, render(hatchAt(600)).second, "four times the cells")
    }

    @Test
    fun a_turned_hatch_has_the_same_grey() {
        val k = 72.0 / 300
        val grey = mean(render(page(hatch, 8, "${k * 0.8} ${k * 0.6} ${-k * 0.6} ${k * 0.8} 0 0")).first)
        assertTrue(abs(grey - 223.1) < 2.0, "mean grey $grey")
    }

    @Test
    fun each_cell_lands_where_its_step_puts_it() {
        // 121,176 cells of 3 pixels: 1.5 of ink, then 1.5 of paper.
        val raster = render(page("0 0 1 1 re f", 2, "1 0 0 1 0 0")).first
        // The first ink covers x 0 to 1.5 and y 0 to 1.5 from the bottom of the page.
        for (n in listOf(0, 100, 300)) {
            assertEquals(0, raster[3 * n, 1187 - 3 * n] and 0xFF, "ink of cell $n")
            assertEquals(255, raster[3 * n + 2, 1187 - 3 * n] and 0xFF, "paper of cell $n")
            assertTrue(abs((raster[3 * n + 1, 1187 - 3 * n] and 0xFF) - 128) < 8, "half a pixel of ink in cell $n")
        }
    }

    @Test
    fun an_uncoloured_cell_paints_in_the_colour_of_the_fill() {
        val fill = "/PC cs 1 0 0 /P scn 0 0 612 792 re f"
        val pdf = page("0 1 0 rg 0 0 1 2 re f", 2, "1 0 0 1 0 0", fill, paintType = 2, resources = "/ColorSpace << /PC [/Pattern /DeviceRGB] >>")
        assertEquals(0xFF0000, render(pdf).first[300, 300] and 0xFFFFFF)
    }

    @Test
    fun a_cell_is_cut_to_its_box() {
        val pdf = TestPdf.onePage(
            "/Pattern cs /P scn 0 0 612 792 re f", "/Pattern << /P 5 0 R >>", "", "",
            listOf(TestPdf.stream("-50 -50 100 100 re f", "/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 1 2] /XStep 2 /YStep 2 /Resources << >>")),
            mediaBox = "0 0 612 792",
        )
        assertTrue(abs(mean(render(pdf).first) - 127.5) < 2.0, "half of each cell is paper")
    }

    @Test
    fun the_alpha_and_the_blend_mode_of_the_fill_apply_once() {
        val fill = "1 0 0 rg 0 0 612 792 re f /G gs /Pattern cs /P scn 0 0 612 792 re f"
        fun at(state: String) = render(page("0 1 1 rg 0 0 2 2 re f 0 0 2 2 re f", 2, "1 0 0 1 0 0", fill, resources = "/ExtGState << /G << $state >> >>")).first[300, 300]
        assertTrue(abs((at("/ca 0.5") and 0xFF) - 128) < 3, "half of the cyan over the red")
        assertEquals(0, at("/BM /Multiply") and 0xFFFFFF, "red times cyan")
    }

    /** Half of the blue over the paper, with nothing of the red that the group painted before it. */
    @Test
    fun a_hatch_replaces_the_earlier_paint_of_a_knockout_group() {
        val pattern = TestPdf.stream("0 0 1 rg 0 0 2 2 re f", "/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 2 2] /XStep 2 /YStep 2 /Resources << >>")
        val states = "/ExtGState << /G << /ca 0.5 /CA 0.5 >> >> /Pattern << /P 5 0 R >>"
        val hatched = "/G gs /Pattern cs /P scn 0 0 612 792 re f"
        val group = form("1 0 0 rg 0 0 612 792 re f $hatched", "/Group << /S /Transparency /I true /K true >> /Resources << $states >>", "0 0 612 792")
        val pages = mapOf(
            "a form" to TestPdf.onePage("/Fm Do", "/XObject << /Fm 6 0 R >>", "", "", listOf(pattern, group), mediaBox = "0 0 612 792"),
            "a stroke over its fill" to TestPdf.onePage(
                "/G gs 1 0 0 rg /Pattern CS /P SCN 600 w 0 0 612 792 re B", states, "", "", listOf(pattern), mediaBox = "0 0 612 792",
            ),
        )
        for ((name, pdf) in pages) {
            val at = render(pdf).first[300, 300] and 0xFFFFFF
            for ((shift, level) in listOf(16 to 0x80, 8 to 0x80, 0 to 0xFF)) {
                assertTrue(abs((at ushr shift and 0xFF) - level) <= 2, "$name: ${at.toString(16)}")
            }
        }
    }

    /** A canvas that gives a step fewer pixels than the page has would show a soft hatch, so it gets the cells. */
    @Test
    fun a_canvas_with_too_few_pixels_draws_the_cells() {
        fun calls(pdf: ByteArray): Int {
            val raster = KiteRasterCanvas(918, 1188)
            val counting = CountingCanvas(object : KiteCanvas by raster {
                override fun rasterStep(region: KiteRectangle, ctm: KiteMatrix, step: KiteRasterStep): Boolean =
                    raster.rasterStep(region, ctm) { scope ->
                        step.run(object : KiteRasterScope by scope {
                            override val toPixels = KiteMatrix.scaling(0.5, 0.5).concat(scope.toPixels)
                        })
                    }
            })
            PdfDocument.open(pdf).pages[0].renderTo(counting, KiteMatrix(1.5, 0.0, 0.0, -1.5, 0.0, 1188.0))
            return counting.calls
        }
        assertTrue(calls(hatchAt(300)) > 100_000, "the cells of a 300 dpi hatch")
        assertTrue(calls(hatchAt(600)) in 1..100, "too many cells to draw each of them")
    }

    @Test
    fun the_fill_keeps_its_shape() {
        val raster = render(page("0 0 2 2 re f", 2, "1 0 0 1 0 0", "/Pattern cs /P scn 0 0 m 612 0 l 0 792 l f")).first
        assertEquals(0, raster[200, 800] and 0xFF, "in the triangle")
        assertEquals(255, raster[800, 200] and 0xFF, "past its edge")
    }

    @Test
    fun a_theme_maps_the_colours_of_the_cell() {
        val raster = render(page("0 0 2 2 re f", 2, "1 0 0 1 0 0"), ReaderTheme.Dark).first
        assertTrue(raster[300, 300] and 0xFF > 200, "black turns light on dark paper")
    }
}
