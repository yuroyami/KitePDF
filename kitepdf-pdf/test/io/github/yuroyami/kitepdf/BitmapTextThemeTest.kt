package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A stencil mask paints with the current colour (ISO 32000-1, 8.9.6.2), so a reading theme maps
 * that colour as it maps the colour of text and of a path (#1066).
 */
class BitmapTextThemeTest {

    private val themes = listOf(ReaderTheme.Dark, ReaderTheme.Sepia)

    /** A black glyph of a Type 3 font over (20, 20) to (80, 80), drawn by [glyph] in a unit square. */
    private fun type3Page(glyph: String) = smallPage(
        "BT /F 60 Tf 20 20 Td (a) Tj ET", "/Font << /F 5 0 R >>",
        listOf(type3Font(proc = 6), TestPdf.stream("1000 0 0 0 1000 1000 d1 q 1000 0 0 1000 0 0 cm $glyph Q")),
    )

    @Test
    fun a_bitmap_glyph_gets_the_colour_of_an_outline_glyph() {
        for (theme in themes) {
            val bitmap = RasterPage(type3Page("BI /W 8 /H 8 /IM true /BPC 1 /F /AHx ID 0000000000000000> EI"), theme = theme)
            val outline = RasterPage(type3Page("0 0 1 1 re f"), theme = theme)
            assertEquals(outline.at(50, 50), bitmap.at(50, 50), "$theme")
            bitmap.expectReadable(50, 50, 5, 5, "$theme")
        }
    }

    @Test
    fun an_image_mask_gets_the_colour_of_a_rectangle() {
        val mask = TestPdf.stream("0000000000000000>", "/Type /XObject /Subtype /Image /Width 8 /Height 8 /ImageMask true /BitsPerComponent 1 /Filter /ASCIIHexDecode")
        for (theme in themes) {
            val page = RasterPage(smallPage("1 0 0 rg 10 10 30 30 re f q 30 0 0 30 60 60 cm /M Do Q", "/XObject << /M 5 0 R >>", listOf(mask)), theme = theme)
            assertEquals(page.at(25, 25), page.at(75, 75), "$theme")
        }
    }

    @Test
    fun a_photo_keeps_its_pixels() {
        val photo = TestPdf.Stream("/Type /XObject /Subtype /Image /Width 8 /Height 8 /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode", RED_JPEG)
        val page = smallPage("q 60 0 0 60 20 20 cm /P Do Q", "/XObject << /P 5 0 R >>", listOf(photo))
        val light = RasterPage(page).at(50, 50)
        for (theme in themes) assertEquals(light, RasterPage(page, theme = theme).at(50, 50), "$theme")
    }
}
