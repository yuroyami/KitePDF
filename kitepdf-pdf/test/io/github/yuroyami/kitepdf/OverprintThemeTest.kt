package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** Under a reading theme, a paint that overprints shows in the colour the theme gives it (#1067). */
class OverprintThemeTest {

    private val themes = listOf(ReaderTheme.Dark, ReaderTheme.Sepia)
    private val space = "/ColorSpace << /K [/Separation /Black /DeviceCMYK << /FunctionType 2 /Domain [0 1] /C0 [0 0 0 0] /C1 [0 0 0 1] /N 1 >>] >>"

    private fun page(paint: String, under: String = "", state: String = "/O gs") = smallPage(
        "$under $state $paint 40 40 20 20 re f",
        "/ExtGState << /O << /Type /ExtGState /OP true /op true /OPM 1 >> >> $space",
    )

    private val paints = mapOf("CMYK" to "0 0 0 1 k", "Separation" to "/K cs 1 scn")

    @Test
    fun overprinted_black_stays_readable() {
        for (theme in themes) for ((name, paint) in paints) for (under in listOf("", "0 0 0.3 0 k 0 0 100 100 re f")) {
            RasterPage(page(paint, under), theme = theme).expectReadable(50, 50, 20, 50, "$theme, $name")
        }
    }

    @Test
    fun an_overprint_paints_as_the_same_paint_without_it() {
        for (theme in themes) for ((name, paint) in paints) {
            val plain = RasterPage(page(paint, state = ""), theme = theme).at(50, 50)
            assertEquals(plain, RasterPage(page(paint), theme = theme).at(50, 50), "$theme, $name")
        }
    }
}
