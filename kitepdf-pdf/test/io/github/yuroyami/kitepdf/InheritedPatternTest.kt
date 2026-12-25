package io.github.yuroyami.kitepdf

import kotlin.test.Test

/** A pattern colour that a form or a glyph inherits keeps the space it was set in (ISO 32000-1, 8.7.3.1, #1077). */
class InheritedPatternTest {

    private val redToBlue = "/PatternType 2 /Shading << /ShadingType 2 /ColorSpace /DeviceRGB /Coords [0 0 100 0] " +
        "/Function << /FunctionType 2 /Domain [0 1] /C0 [1 0 0] /C1 [0 0 1] /N 1 >> >>"

    @Test
    fun a_form_inherits_a_gradient_where_the_page_set_it() {
        val page = RasterPage(smallPage(
            "/Pattern cs /P scn /X Do", "/Pattern << /P << $redToBlue >> >> /XObject << /X 5 0 R >>",
            listOf(form("10 10 80 80 re f", "/Matrix [0.5 0 0 0.5 20 20]")),
        ))
        page.expect(0xBB0044, 27, 27, "gradient")
        page.expect(0x660099, 60, 50, "gradient")
    }

    @Test
    fun a_form_inherits_a_tiling_where_the_page_set_it() {
        val cell = tilingPattern("0 0 1 rg 0 0 20 20 re f 1 0 0 rg 5 5 10 10 re f", 20)
        val page = RasterPage(smallPage(
            "/Pattern cs /P scn /X Do", "/Pattern << /P 6 0 R >> /XObject << /X 5 0 R >>",
            listOf(form("10 10 80 80 re f", "/Matrix [0.5 0 0 0.5 20 20]"), cell),
        ))
        // Under the matrix of the form a cell is 10 points wide, and (31, 31) and (37, 37) change colour.
        page.expect(0xFF0000, 31, 31, "tiling")
        page.expect(0x0000FF, 37, 37, "tiling")
    }

    @Test
    fun a_pattern_the_form_sets_itself_moves_with_the_form() {
        val page = RasterPage(smallPage(
            "/X Do", "/XObject << /X 5 0 R >>",
            listOf(form("/Pattern cs /P scn 10 10 80 80 re f", "/Matrix [0.5 0 0 0.5 20 20] /Resources << /Pattern << /P << $redToBlue >> >> >>")),
        ))
        page.expect(0xDB0024, 27, 27, "own gradient")
    }

    @Test
    fun a_type_3_glyph_fills_with_the_gradient_of_the_page() {
        val page = RasterPage(smallPage(
            "/Pattern cs /P scn BT /T 80 Tf 10 10 Td (a) Tj ET", "/Pattern << /P << $redToBlue >> >> /Font << /T 5 0 R >>",
            listOf(type3Font(6), TestPdf.stream("1000 0 0 0 1000 1000 d1 0 0 1000 1000 re f")),
        ))
        page.expect(0x7F0080, 50, 50, "glyph")
    }
}
