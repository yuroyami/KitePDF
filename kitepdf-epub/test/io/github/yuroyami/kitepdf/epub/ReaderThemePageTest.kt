package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertTrue

/** What a book paints behind or over its text stays apart from it under every reading theme (#1065, #1068). */
class ReaderThemePageTest {

    /** The contrast of the black box at the top left of the page with what is right and below of it. */
    private fun contrast(body: String, theme: ReaderTheme): Double {
        val page = EpubDocument.open(EpubFixtures.epub(body)).pages[0]
        val canvas = KiteRasterCanvas(400, 640)
        canvas.clear(theme.background)
        page.renderTo(theme.wrap(canvas), KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 640.0))
        val raster = canvas.toRaster()
        fun luminance(c: Int): Double {
            fun channel(shift: Int) = ((c shr shift and 0xFF) / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
            return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        }
        val (a, b) = luminance(raster[60, 60]) to luminance(raster[140, 140])
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    private fun expectReadable(body: String) {
        for (theme in listOf(ReaderTheme.Light, ReaderTheme.Dark, ReaderTheme.Sepia)) {
            val ratio = contrast(body, theme)
            assertTrue(ratio >= 4.5, "$theme: contrast $ratio")
        }
    }

    @Test
    fun text_on_a_light_gradient_stays_readable() = expectReadable(
        """<div style="width:200px;height:200px;background:linear-gradient(#fff,#e6e6e6)"><div style="width:60px;height:60px;background:#000"></div></div>""",
    )

    @Test
    fun a_multiply_highlight_keeps_the_text_readable() = expectReadable(
        """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="200" style="display:block"><rect width="60" height="60"/>""" +
            """<rect width="200" height="200" fill="#ff0" style="mix-blend-mode:multiply"/></svg>""",
    )
}
