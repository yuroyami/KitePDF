package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** A reading theme maps the colours of a gradient as it maps flat colours, so text on it stays readable (#1068). */
class GradientThemeTest {

    private val themes = listOf(ReaderTheme.Dark, ReaderTheme.Sepia)

    private fun ramp(from: String, to: String) = "/Function << /FunctionType 2 /Domain [0 1] /C0 [$from] /C1 [$to] /N 1 >>"

    /** One free-form triangle over the page: a flag, two bytes a coordinate and three a colour. */
    private fun mesh(entries: String, vertices: String) = TestPdf.stream(
        "$vertices>",
        "/ShadingType 4 /ColorSpace /DeviceRGB /BitsPerCoordinate 8 /BitsPerComponent 8 /BitsPerFlag 8 /Filter /ASCIIHexDecode $entries",
    )

    private val lightShadings = mapOf(
        "axial" to "<< /ShadingType 2 /ColorSpace /DeviceGray /Coords [0 0 100 0] ${ramp("1", "0.9")} >>",
        "pale blue" to "<< /ShadingType 2 /ColorSpace /DeviceRGB /Coords [0 0 100 0] ${ramp("0.8 0.9 1", "0.9 0.95 1")} >>",
        "radial" to "<< /ShadingType 3 /ColorSpace /DeviceGray /Coords [50 50 0 50 50 80] ${ramp("1", "0.9")} >>",
        "function-based" to "<< /ShadingType 1 /ColorSpace /DeviceGray /Domain [0 1 0 1] /Matrix [100 0 0 100 0 0] /Function 6 0 R >>",
        "mesh" to mesh("/Decode [0 200 0 200 0 1 0 1 0 1]", "000000F0F0F0" + "00FF00FFFFFF" + "0000FFF0F0FF"),
        "mesh with a function" to mesh("/Decode [0 200 0 200 0 1] ${ramp("1 1 1", "0.9 0.9 0.9")}", "00000000" + "00FF00FF" + "0000FF80"),
    )

    @Test
    fun text_on_a_light_gradient_stays_readable() {
        val calculator = TestPdf.stream("{ add 2 div 0.1 mul 0.9 add }", "/FunctionType 4 /Domain [0 1 0 1] /Range [0 1]")
        for (theme in themes) for ((name, shading) in lightShadings) {
            val pdf = smallPage("/S sh 0 g 40 40 20 20 re f", "/Shading << /S 5 0 R >>", listOf(shading, calculator))
            RasterPage(pdf, theme = theme).expectReadable(50, 50, 35, 50, "$theme, $name")
        }
    }

    @Test
    fun a_background_takes_the_theme_too() {
        val pattern = "<< /PatternType 2 /Shading << /ShadingType 2 /ColorSpace /DeviceGray /Background [1] /Coords [90 0 95 0] ${ramp("1", "0.9")} >> >>"
        val pdf = smallPage("/Pattern cs /P scn 0 0 100 100 re f 0 g 40 40 20 20 re f", "/Pattern << /P 5 0 R >>", listOf(pattern))
        for (theme in themes) RasterPage(pdf, theme = theme).expectReadable(50, 50, 35, 50, "$theme")
    }

    @Test
    fun text_filled_with_a_dark_gradient_stays_readable() {
        val pattern = "<< /PatternType 2 /Shading << /ShadingType 2 /ColorSpace /DeviceGray /Coords [0 0 100 0] ${ramp("0", "0.05")} >> >>"
        val pdf = smallPage("/Pattern cs /P scn 40 40 20 20 re f", "/Pattern << /P 5 0 R >>", listOf(pattern))
        for (theme in themes) RasterPage(pdf, theme = theme).expectReadable(50, 50, 20, 50, "$theme")
    }

    @Test
    fun a_flat_gradient_looks_like_a_flat_box() {
        val shading = "<< /ShadingType 2 /ColorSpace /DeviceRGB /Coords [0 0 100 0] ${ramp("0.8 0.9 1", "0.8 0.9 1")} >>"
        val pdf = smallPage("0.8 0.9 1 rg 0 0 50 100 re f q 50 0 50 100 re W n /S sh Q", "/Shading << /S 5 0 R >>", listOf(shading))
        for (theme in themes) {
            val page = RasterPage(pdf, theme = theme)
            val (box, gradient) = page.at(25, 50) to page.at(75, 50)
            assertTrue(listOf(16, 8, 0).all { abs((box shr it and 255) - (gradient shr it and 255)) <= 1 }, "$theme: $box and $gradient")
        }
    }
}
