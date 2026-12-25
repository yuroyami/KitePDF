package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import kotlin.test.Test

/**
 * A theme with dark paper turns light into dark, so a blend that darkens has to lighten there and
 * the reverse, or a highlight takes the text under it away (#1065).
 */
class BlendThemeTest {

    private val themes = listOf(ReaderTheme.Light, ReaderTheme.Dark, ReaderTheme.Sepia)
    private val letter = "0 g 40 40 20 20 re f"

    private fun gs(mode: String) = "/ExtGState << /B << /BM /$mode >> >>"

    /** Yellow over the letter and the paper round it, as a /Highlight annotation; [appearance] is its /AP or nothing. */
    private fun highlight(appearance: String = "", extra: List<Any> = emptyList()) = smallPage(
        letter, pageEntries = "/Annots [<< /Type /Annot /Subtype /Highlight /Rect [20 20 80 80] /C [1 1 0] /F 4 " +
            "/QuadPoints [20 80 80 80 20 20 80 20] $appearance >>]",
        extra = extra,
    )

    private fun expectReadable(pdf: ByteArray, what: String) {
        for (theme in themes) RasterPage(pdf, theme = theme).expectReadable(50, 50, 30, 50, "$theme, $what")
    }

    @Test
    fun a_highlight_without_an_appearance_keeps_the_text_readable() = expectReadable(highlight(), "highlight")

    @Test
    fun a_highlight_with_an_appearance_keeps_the_text_readable() {
        val plain = form("/B gs 1 1 0 rg 20 20 60 60 re f", "/Resources << ${gs("Multiply")} >>", "20 20 80 80")
        expectReadable(highlight("/AP << /N 5 0 R >>", listOf(plain)), "appearance")
        // Acrobat blends a transparency group of the yellow box.
        val outer = form("/B gs /Fm Do", "/Resources << ${gs("Multiply")} /XObject << /Fm 6 0 R >> >>", "20 20 80 80")
        for (isolated in listOf(true, false)) {
            val inner = form("1 1 0 rg 20 20 60 60 re f", "/Group << /S /Transparency /I $isolated >>", "20 20 80 80")
            expectReadable(highlight("/AP << /N 5 0 R >>", listOf(outer, inner)), "group, isolated $isolated")
        }
    }

    @Test
    fun a_highlight_on_bare_paper_has_the_colour_of_a_box() {
        val dark = RasterPage(highlight(), theme = ReaderTheme.Dark)
        val box = RasterPage(smallPage("1 1 0 rg 20 20 60 60 re f"), theme = ReaderTheme.Dark)
        // The blend only adds light, so the paper keeps the little blue that it has and the box has not.
        dark.expect(box.at(30, 50) or (box.at(5, 5) and 0xFF), 30, 50, "highlight on dark paper")
    }

    @Test
    fun a_paint_that_changes_nothing_on_white_paper_keeps_the_text() {
        for ((mode, colour) in listOf("Multiply" to 1, "Darken" to 1, "ColorBurn" to 1, "Screen" to 0, "Lighten" to 0, "ColorDodge" to 0)) {
            // The page paints its white itself: black in Screen shows on bare paper (#1064).
            val pdf = smallPage("1 g 0 0 100 100 re f $letter /B gs $colour g 0 0 100 100 re f", gs(mode))
            // The black of Sepia is a brown, so Screen of it lightens the brown text a little. Sepia keeps its modes, as its paper is light.
            for (theme in if (colour == 1) themes else themes - ReaderTheme.Sepia) {
                RasterPage(pdf, theme = theme).expectReadable(50, 50, 30, 50, "$theme, $mode of $colour")
            }
            val plain = RasterPage(smallPage(letter), theme = ReaderTheme.Dark)
            if (colour == 1) RasterPage(pdf, theme = ReaderTheme.Dark).expect(plain.at(30, 50), 30, 50, "paper under $mode")
        }
    }

    @Test
    fun a_group_that_changes_nothing_on_white_paper_keeps_the_paper() {
        val group = form("1 g 0 0 100 100 re f", "/Group << /S /Transparency /I true >>")
        val pdf = smallPage("$letter /B gs /Fm Do", "${gs("Multiply")} /XObject << /Fm 5 0 R >>", listOf(group))
        val page = RasterPage(pdf, theme = ReaderTheme.Dark)
        val plain = RasterPage(smallPage(letter), theme = ReaderTheme.Dark)
        page.expect(plain.at(30, 50), 30, 50, "paper")
        page.expect(plain.at(50, 50), 50, 50, "letter")
    }

    @Test
    fun a_shading_and_a_stencil_blend_like_a_fill() {
        val shading = "<< /ShadingType 2 /ColorSpace /DeviceRGB /Coords [0 0 100 0] " +
            "/Function << /FunctionType 2 /Domain [0 1] /C0 [1 1 0] /C1 [1 1 0.5] /N 1 >> >>"
        expectReadable(smallPage("$letter /B gs /S sh", "${gs("Multiply")} /Shading << /S 5 0 R >>", listOf(shading)), "shading")
        val mask = "q 100 0 0 100 0 0 cm BI /W 8 /H 8 /IM true /BPC 1 /F /AHx ID 0000000000000000> EI Q"
        expectReadable(smallPage("$letter /B gs 1 1 0 rg $mask", gs("Multiply")), "stencil")
    }
}
