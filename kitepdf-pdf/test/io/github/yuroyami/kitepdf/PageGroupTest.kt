package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The page is an isolated group, whatever its /Group says (ISO 32000-1, 11.4.7), so the paper takes
 * no part in a blend, and a paint on bare paper shows its own colour (#1064).
 */
class PageGroupTest {

    private val bands = "1 0.6 0.2 rg 0 0 100 40 re f 0.2 0.5 0.9 rg 0 40 100 30 re f"
    private val source = 0x4DB366
    private val modes = listOf(
        "Multiply", "Darken", "Screen", "Lighten", "ColorDodge", "ColorBurn", "Overlay", "SoftLight", "HardLight",
        "Difference", "Exclusion", "Hue", "Saturation", "Color", "Luminosity",
    )

    private fun gs(mode: String) = "/ExtGState << /M << /BM /$mode >> >>"

    private fun page(mode: String, under: String = "", pageEntries: String = "") =
        RasterPage(smallPage("$under $bands /M gs 0.3 0.7 0.4 rg 10 10 40 80 re f", gs(mode), pageEntries = pageEntries))

    @Test
    fun a_blend_on_bare_paper_shows_the_colour_of_the_source() {
        for (group in listOf("", "/Group << /S /Transparency /I true >>", "/Group << /S /Transparency >>")) for (mode in modes) {
            page(mode, pageEntries = group).expect(source, 30, 80, "$mode, group '$group'", tolerance = 1)
        }
    }

    @Test
    fun a_blend_over_paint_is_the_same_with_white_under_the_page() {
        for (mode in modes) {
            val bare = page(mode)
            val white = page(mode, under = "1 g 0 0 100 100 re f")
            for (y in listOf(20, 55)) bare.expect(white.at(30, y), 30, y, "$mode over a band", tolerance = 1)
        }
        page("Screen", under = "1 g 0 0 100 100 re f").expect(0xFFFFFF, 30, 80, "Screen over painted white")
        page("Difference", under = "1 g 0 0 100 100 re f").expect(0xB24C99, 30, 80, "Difference over painted white")
    }

    @Test
    fun a_blend_in_a_form_and_in_an_annotation_counts() {
        val blend = form("/M gs 0.3 0.7 0.4 rg 10 10 40 80 re f", "/Resources << ${gs("Screen")} >>")
        RasterPage(smallPage("$bands /Fm Do", "/XObject << /Fm 5 0 R >>", listOf(blend))).expect(source, 30, 80, "form")
        val annotation = "/Annots [<< /Type /Annot /Subtype /Stamp /Rect [0 0 100 100] /F 4 /AP << /N 5 0 R >> >>]"
        val stamped = RasterPage(smallPage(bands, extra = listOf(blend), pageEntries = annotation))
        stamped.expect(source, 30, 80, "annotation")
        // Over the page's own paint, the appearance blends with it: 1 - (1 - 0.2)(1 - 0.3) and so on.
        stamped.expect(0x70D9F0, 30, 55, "annotation over a band")
    }

    @Test
    fun text_and_pictures_show_on_bare_paper() {
        val picture = "q 40 0 0 40 50 50 cm BI /W 1 /H 1 /BPC 8 /CS /RGB /F /AHx ID 4DB366> EI Q"
        RasterPage(smallPage("/M gs $picture", gs("Screen"))).expect(source, 70, 70, "picture")
    }

    @Test
    fun overprint_and_a_group_that_is_not_isolated_still_see_the_page() {
        val states = "/ExtGState << /M << /BM /Screen >> /O << /OP true /op true /OPM 1 >> /D << /BM /Multiply >> >>"
        // Yellow overprints cyan to green; the Screen elsewhere on the page must not stop that.
        val overprint = "1 0 0 0 k 0 0 50 50 re f /O gs 0 0 1 0 k 0 0 50 50 re f"
        val plain = RasterPage(smallPage(overprint, states)).at(20, 20)
        assertEquals(plain, RasterPage(smallPage("$overprint /M gs 60 60 20 20 re f", states)).at(20, 20))
        val group = form("/D gs 1 1 0 rg 0 0 50 50 re f", "/Group << /S /Transparency /I false >> /Resources << $states >>")
        val nested = "0 1 1 rg 0 0 50 50 re f /Fm Do"
        val resources = "$states /XObject << /Fm 5 0 R >>"
        RasterPage(smallPage("$nested /M gs 60 60 20 20 re f", resources, listOf(group))).expect(0x00FF00, 20, 20, "group")
    }

    /** A crop box that is empty or off the page shows the media box, so the layer covers that. */
    @Test
    fun a_crop_box_of_no_use_does_not_blank_the_page() {
        for (box in listOf("0 0 0 0", "500 500 600 600")) {
            val page = RasterPage(smallPage("$bands /M gs 0.3 0.7 0.4 rg 10 10 40 80 re f", gs("Screen"), pageEntries = "/CropBox [$box]"))
            page.expect(source, 30, 80, "a blend with the crop box $box")
            page.expect(0xFF9933, 80, 20, "a plain paint with the crop box $box")
        }
    }

    @Test
    fun a_page_that_does_not_use_the_blend_opens_no_layer() {
        // Pages often share one resource dictionary, so the entry alone says nothing.
        val calls = TestPdf.calls(smallPage(bands, gs("Screen")))
        assertEquals(0, calls.count { it is io.github.yuroyami.kitepdf.core.render.RecordingCanvas.Call.PushGroup })
        val used = TestPdf.calls(smallPage("/M gs $bands", gs("Screen")))
        assertEquals(1, used.count { it is io.github.yuroyami.kitepdf.core.render.RecordingCanvas.Call.PushGroup })
        // A name can be written with an escape: /#4D is /M (ISO 32000-1, 7.3.5).
        val escaped = TestPdf.calls(smallPage("/#4D gs $bands", gs("Screen")))
        assertEquals(1, escaped.count { it is io.github.yuroyami.kitepdf.core.render.RecordingCanvas.Call.PushGroup })
    }
}
