package io.github.yuroyami.kitepdf

import kotlin.test.Test

/** The `/Background` of a shading pattern is part of the one colour the pattern gives each point, inside its `/BBox` (ISO 32000-1, Table 78, #1074, #1083). */
class ShadingBackgroundTest {

    private val orange = "1 0.6 0.2 rg 0 0 100 100 re f"

    private fun gradient(entries: String, coords: String) =
        "/Pattern << /S << /PatternType 2 /Shading << /ShadingType 2 /ColorSpace /DeviceRGB /Coords [$coords] $entries " +
            "/Function << /FunctionType 2 /Domain [0 1] /C0 [1 0 0] /C1 [0 0 1] /N 1 >> >> >> >>"

    @Test
    fun the_background_stays_inside_the_box_of_the_gradient() {
        val page = RasterPage(smallPage(
            "$orange /Pattern cs /S scn 10 10 80 80 re f",
            gradient("/Background [0.8 0.8 0.8] /BBox [30 30 70 70]", "40 0 60 0"),
        ))
        page.expect(0x800080, 50, 50, "gradient", tolerance = 8)
        page.expect(0xCCCCCC, 35, 35, "background in the box")
        page.expect(0xFF9933, 15, 15, "outside the box")
    }

    private fun backgroundUnder(state: String) = RasterPage(smallPage(
        "$orange /A gs /Pattern cs /S scn 10 10 80 80 re f",
        "/ExtGState << /A << $state >> >> " + gradient("/Background [0 0.7 0]", "30 0 70 0"),
    ))

    @Test
    fun a_gradient_with_a_background_composites_once_with_the_page() {
        backgroundUnder("/BM /Multiply").let {
            it.expect(0xBF000D, 40, 50, "gradient, Multiply", tolerance = 5)
            it.expect(0x006B00, 15, 50, "background, Multiply")
        }
        backgroundUnder("/ca 0.5").let {
            it.expect(0xDF4C39, 40, 50, "gradient, half alpha", tolerance = 5)
            it.expect(0x80A619, 15, 50, "background, half alpha")
        }
        backgroundUnder("").let {
            it.expect(0xBF0040, 40, 50, "gradient, opaque", tolerance = 5)
            it.expect(0x00B300, 15, 50, "background, opaque")
        }
    }

    /** Table 78: `/Background` counts for a shading pattern only, never for `sh` (#155). */
    @Test
    fun the_sh_operator_paints_no_background() {
        val page = RasterPage(smallPage(
            "1 0.6 0.2 rg 0 0 100 100 re f /S sh",
            "/Shading << /S << /ShadingType 2 /ColorSpace /DeviceRGB /Coords [50 0 100 0] /Background [0 0.7 0] " +
                "/Function << /FunctionType 2 /Domain [0 1] /C0 [1 0 0] /C1 [1 0 0] /N 1 >> >> >>",
        ))
        page.expect(0xFF9933, 25, 50, "before the axis, the page")
        page.expect(0xFF0000, 75, 50, "on the axis, the shading")
    }
}
