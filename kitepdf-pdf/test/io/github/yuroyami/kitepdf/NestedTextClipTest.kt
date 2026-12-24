package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.font.FontSpec
import kotlin.test.Test

/** A stream inside a text object has text objects of its own, and leaves the clip of the outer one alone (ISO 32000-1, 9.3.6, #1085). */
class NestedTextClipTest {

    private val fonts = "/Font << /F << /Type /Font /Subtype /Type1 /BaseFont /HostSans >> /T 5 0 R >>"

    // Every letter of the host font is a square of 0.7 em, so an O at 80 points spans 10 to 66.
    private val square = { _: String, _: FontSpec -> KitePath.Builder().apply { rectangle(0.0, 0.0, 700.0, 700.0) }.build() }

    @Test
    fun a_glyph_with_a_text_object_keeps_the_clip_of_the_text_around_it() {
        val page = RasterPage(smallPage(
            "q 5 Tr BT /F 80 Tf 10 10 Td (O) Tj /T 30 Tf (a) Tj ET 1 0 0 rg 0 0 100 100 re f Q", fonts,
            listOf(type3Font(6), TestPdf.stream("1000 0 0 0 1000 1000 d1 BT ET 200 200 500 500 re f")),
        ), hostOutlines = square)
        page.expect(0xFF0000, 40, 40, "inside the letter")
        page.expect(0xFFFFFF, 90, 90, "outside the letter")
    }

    @Test
    fun a_pattern_cell_or_a_form_with_a_text_object_keeps_the_clip_too() {
        val cell = tilingPattern("0 0 1 rg 0 0 20 20 re f BT ET", 20)
        val page = RasterPage(
            smallPage(
                "q 6 Tr /Pattern cs /P scn BT /F 60 Tf 10 10 Td (O) Tj /F 1 Tf (.) Tj ET 1 0 0 rg 0 0 100 100 re f Q", "$fonts /Pattern << /P 6 0 R >>",
                listOf(type3Font(6), cell),
            ),
            hostOutlines = square,
        )
        page.expect(0xFF0000, 30, 30, "pattern: inside the letter")
        page.expect(0xFFFFFF, 90, 90, "pattern: outside the letter")

        val drawn = RasterPage(smallPage(
            "q 7 Tr BT /F 80 Tf 10 10 Td (O) Tj /X Do ET 1 0 0 rg 0 0 100 100 re f Q", "$fonts /XObject << /X 6 0 R >>",
            listOf("null", form("BT ET")),
        ), hostOutlines = square)
        drawn.expect(0xFF0000, 40, 40, "form: inside the letter")
        drawn.expect(0xFFFFFF, 90, 90, "form: outside the letter")
    }
}
