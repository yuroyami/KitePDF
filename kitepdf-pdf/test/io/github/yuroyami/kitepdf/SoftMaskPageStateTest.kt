package io.github.yuroyami.kitepdf

import kotlin.test.Test

/** A soft mask group is a form of the page: it has the resources, the layers and the box of the page (ISO 32000-1, 11.6.5.2, #1084). */
class SoftMaskPageStateTest {

    private fun masked(group: TestPdf.Stream, vararg extra: Any, resources: String = "", catalog: String = "") =
        RasterPage(
            smallPage(
                "/G gs 1 0 0 rg 0 0 100 100 re f",
                "/ExtGState << /G << /SMask << /S /Luminosity /G 5 0 R >> >> >> $resources",
                listOf(group) + extra, catalogEntries = catalog,
            ),
        )

    private val gray = "/Group << /S /Transparency /CS /DeviceGray >>"

    @Test
    fun a_mask_inside_a_mask_shows_its_backdrop_past_its_box() {
        val page = masked(
            form("/H gs 1 g 0 0 100 100 re f", "$gray /Resources << /ExtGState << /H << /SMask << /S /Luminosity /BC [1] /G 6 0 R >> >> >> >>"),
            form("0 g 30 30 20 20 re f", gray, bbox = "20 20 60 60"),
        )
        page.expect(0xFF0000, 10, 10, "outside the inner box")
        page.expect(0xFFFFFF, 40, 40, "the black square of the inner mask")
    }

    @Test
    fun a_mask_without_resources_reads_those_of_the_page() {
        val page = masked(
            form("1 g BT /F 60 Tf 10 30 Td (OK) Tj ET", gray),
            resources = "/Font << /F << /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >> >>",
        )
        page.expect(0xFF0000, 20, 50, "the stem of the O, which is thinner in the fallback face")
    }

    @Test
    fun a_layer_that_is_off_paints_nothing_inside_a_mask() {
        val page = masked(
            form("1 g /OC /L BDC 0 0 50 100 re f EMC 50 0 50 100 re f", gray), "<< /Type /OCG /Name (Off) >>",
            resources = "/Properties << /L 6 0 R >>",
            catalog = "/OCProperties << /OCGs [6 0 R] /D << /OFF [6 0 R] >> >>",
        )
        page.expect(0xFFFFFF, 25, 50, "the hidden half")
        page.expect(0xFF0000, 75, 50, "the shown half")
    }

    @Test
    fun a_wide_tiling_inside_a_mask_counts_only_the_cells_on_the_page() {
        val page = masked(
            form("/Pattern cs /P scn -2000 -2000 4000 4000 re f", "$gray /Resources << /Pattern << /P 6 0 R >> >>", bbox = "-2000 -2000 2000 2000"),
            tilingPattern("1 g 0 0 5 5 re f", 5),
        )
        page.expect(0xFF0000, 52, 52, "the pattern")
    }
}
