package io.github.yuroyami.kitepdf

import kotlin.test.Test

/**
 * A group nested in a knockout group composites with the backdrop that the outer group started from
 * and replaces the earlier paints of that group (ISO 32000-1, 11.4.6, #1386).
 */
class KnockoutElementTest {

    private fun page(outer: String, inner: String, state: String, content: String, extra: List<Any> = emptyList()): RasterPage {
        val group = "/Group << /S /Transparency"
        return RasterPage(smallPage(
            "1 0.6 0.2 rg 0 0 100 100 re f /Out Do", "/XObject << /Out 5 0 R >>",
            listOf(
                form(
                    "0 0 1 rg 20 20 60 60 re f /G gs /In Do",
                    "$group $outer /K true >> /Resources << /ExtGState << /G << $state >> >> /XObject << /In 6 0 R >> >>",
                ),
                form(content, "$group $inner >> /Resources << /ExtGState << /H << /ca 0.5 >> >> >>", bbox = "0 0 50 100"),
            ) + extra,
        ))
    }

    @Test
    fun a_transparent_group_replaces_the_earlier_paints_of_a_knockout_group() {
        for (outer in listOf("/I true", "/I false")) for (inner in listOf("/I true", "/I false")) {
            val page = page(outer, inner, "/ca 0.5", "1 0 0 rg 0 0 100 100 re f")
            page.expect(0xFF4C19, 30, 50, "outer $outer, inner $inner, overlap")
            page.expect(0xFF4C19, 10, 50, "outer $outer, inner $inner, page")
            page.expect(0x0000FF, 70, 50, "outer $outer, inner $inner, square")
        }
    }

    @Test
    fun paints_inside_the_nested_group_do_not_replace_each_other() {
        val page = page("/I true", "/I true", "/ca 1", "1 0 0 rg 0 0 100 100 re f /H gs 0 1 0 rg 0 0 100 100 re f")
        page.expect(0x7F8000, 30, 50, "overlap")
    }

    @Test
    fun a_nested_group_multiplies_with_the_backdrop_of_the_outer_group() {
        val page = page("/I false", "/I true", "/BM /Multiply", "0 1 1 rg 0 0 100 100 re f")
        page.expect(0x009933, 30, 50, "overlap")
    }

    @Test
    fun a_nested_group_under_a_soft_mask_replaces_the_earlier_paints() {
        val mask = form("0.5 g 0 0 100 100 re f", "/Group << /S /Transparency /CS /DeviceGray >>")
        val page = page("/I true", "/I true", "/SMask << /Type /Mask /S /Luminosity /G 7 0 R >>", "1 0 0 rg 0 0 100 100 re f", listOf(mask))
        page.expect(0xFF4C19, 30, 50, "overlap")
        page.expect(0x0000FF, 70, 50, "square")
    }
}
