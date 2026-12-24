package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** Under a reading theme, a paint that overprints shows in the colour the theme gives it (#1067). */
class OverprintThemeTest {

    private val themes = listOf(ReaderTheme.Dark, ReaderTheme.Sepia)
    private val space = "/ColorSpace << /K [/Separation /Black /DeviceCMYK << /FunctionType 2 /Domain [0 1] /C0 [0 0 0 0] /C1 [0 0 0 1] /N 1 >>] " +
        "/V [/Separation /Varnish /DeviceCMYK << /FunctionType 2 /Domain [0 1] /C0 [0 0 0 0] /C1 [0 0 0.1 0] /N 1 >>] >>"

    private fun page(paint: String, under: String = "", state: String = "/O gs") = smallPage(
        "$under $state $paint 40 40 20 20 re f",
        "/ExtGState << /O << /Type /ExtGState /OP true /op true /OPM 1 >> /M << /BM /Multiply >> >> $space",
    )

    private val paints = mapOf("CMYK" to "0 0 0 1 k", "Separation" to "/K cs 1 scn")

    @Test
    fun overprinted_black_stays_readable() {
        for (theme in themes) for ((name, paint) in paints) for (under in listOf("", "0 0 0.3 0 k 0 0 100 100 re f")) {
            RasterPage(page(paint, under), theme = theme).expectReadable(50, 50, 20, 50, "$theme, $name")
        }
    }

    /** An overprint adds its ink to what is there, as a paint in Multiply does. */
    @Test
    fun an_overprint_paints_as_the_same_paint_in_multiply() {
        val under = "0.4 0.7 0.9 rg 45 0 55 100 re f"
        for (theme in themes) for ((name, paint) in paints) for (x in listOf(42, 50)) {
            val multiplied = RasterPage(page(paint, under, state = "/M gs"), theme = theme).at(x, 50)
            assertEquals(multiplied, RasterPage(page(paint, under), theme = theme).at(x, 50), "$theme, $name at $x")
        }
    }

    /** A varnish or a light tint over black text left one flat colour, so the text was gone. */
    @Test
    fun a_light_overprint_leaves_the_text_under_it() {
        val text = "0 g 48 0 4 100 re f"
        for (theme in themes) for (paint in listOf("0 0 0 0.1 k", "/V cs 1 scn")) {
            val page = RasterPage(page(paint, text), theme = theme)
            page.expectReadable(50, 50, 44, 50, "$theme, $paint")
        }
    }
}
