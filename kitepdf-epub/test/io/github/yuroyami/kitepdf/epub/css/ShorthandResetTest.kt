package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A shorthand sets each longhand it leaves out to its initial value (CSS Cascade 4, 4; #1224). */
class ShorthandResetTest {

    private val red = RgbColor(1.0, 0.0, 0.0)

    private fun mark(css: String) = StyleFixtures.byId("""<p><mark id="m">x</mark></p>""", css).getValue("m")

    @Test
    fun background_without_a_colour_is_transparent() {
        assertNotNull(mark("").backgroundColor, "the user-agent sheet colours mark")
        for (value in listOf("none", "url(a.png)", "transparent", "no-repeat")) {
            assertNull(mark("mark{background:$value}").backgroundColor, value)
        }
        assertEquals(red, mark("mark{background:#f00 url(a.png) no-repeat}").backgroundColor?.color)
    }

    @Test
    fun a_background_that_is_not_valid_changes_nothing() {
        assertNotNull(mark("mark{background:nonsense}").backgroundColor)
        assertNotNull(mark("mark{background:-moz-linear-gradient(top, red, blue)}").backgroundColor)
        assertNotNull(mark("mark{background-color:nonsense}").backgroundColor)
        assertEquals(red, mark("mark{background:#f00;background:-moz-linear-gradient(top, blue, green)}").backgroundColor?.color, "the fallback before it stays")
    }

    @Test
    fun font_resets_what_it_leaves_out() {
        val s = StyleFixtures.ofP("font-weight:bold;font-style:italic;font-variant:small-caps;line-height:40pt;font:12pt serif")
        assertFalse(s.bold)
        assertFalse(s.italic)
        assertFalse(s.smallCaps)
        assertNull(s.lineHeightPt)
        val h = StyleFixtures.byId("""<h1 id="h">x</h1>""", "h1{font:12pt serif}").getValue("h")
        assertFalse(h.bold, "the weight of the user-agent sheet goes too")
        assertTrue(StyleFixtures.ofP("font:italic bold 12pt/20pt serif").let { it.bold && it.italic && it.lineHeightPt == 20.0 })
        assertEquals(20.0, StyleFixtures.ofP("font:12pt / 20pt serif").lineHeightPt)
    }

    @Test
    fun a_font_that_is_not_valid_changes_nothing() {
        for (value in listOf("bold", "bold serif", "12pt", "nonsense 12pt serif")) {
            val s = StyleFixtures.ofP("font-weight:bold;font-style:italic;font-size:30pt;font:$value")
            assertTrue(s.bold && s.italic && s.fontSizePt == 30.0, value)
        }
    }

    @Test
    fun border_resets_its_width_style_and_colour() {
        val solid = StyleFixtures.ofP("color:#00f;border-color:#f00;border:2px solid").borderTop
        assertEquals(RgbColor(0.0, 0.0, 1.0), solid.color, "an omitted colour is currentcolor")
        assertEquals(1.5, solid.effective)
        assertFalse(StyleFixtures.ofP("border-style:solid;border:1px red").borderLeft.visible, "an omitted style is none")
        assertEquals(2.25, StyleFixtures.ofP("border-width:9pt;border-left:solid").borderLeft.effective, "an omitted width is medium")
        val left = StyleFixtures.ofP("border:3pt solid red;border-left:none")
        assertEquals(0.0, left.borderLeft.effective)
        assertEquals(3.0, left.borderRight.effective)
    }

    @Test
    fun a_border_that_is_not_valid_changes_nothing() {
        val s = StyleFixtures.ofP("border:3pt solid red;border:1px dashd blue").borderTop
        assertEquals(3.0, s.effective)
        assertEquals(red, s.color)
    }

    @Test
    fun a_border_colour_takes_currentcolor() {
        assertEquals(RgbColor(0.0, 0.0, 1.0), StyleFixtures.ofP("color:#00f;border:1px solid red;border-color:currentColor").borderTop.color)
    }

    @Test
    fun list_style_and_text_decoration_reset_too() {
        assertEquals(ListType.DISC, StyleFixtures.ofP("list-style-type:square;list-style:inside").listType)
        assertEquals(ListType.NONE, StyleFixtures.ofP("list-style-type:square;list-style:none").listType)
        assertEquals(ListType.SQUARE, StyleFixtures.ofP("list-style-type:square;list-style:inside outside").listType, "not valid")
        assertNull(StyleFixtures.ofP("text-decoration:underline;text-decoration:none").underline)
        val s = StyleFixtures.ofP("text-decoration-color:red;text-decoration:underline")
        assertEquals(RgbColor(0.0, 0.0, 0.0), s.underline?.color)
        assertNotNull(StyleFixtures.ofP("text-decoration:underline;text-decoration:nonsense").underline)
    }

    @Test
    fun a_zero_needs_no_unit_however_it_is_written() {
        for (zero in listOf("0", "0.0", "00", "-0", "+0", ".0", "0e3")) {
            val s = StyleFixtures.ofP("margin:9pt;margin:$zero 4pt;border:$zero solid #f00")
            assertEquals(0.0, s.marginTopPt, zero)
            assertEquals(4.0, s.marginLeftPt, zero)
            assertEquals(red, s.borderTop.color, zero)
            assertEquals(0.0, s.borderTop.effective, zero)
        }
        assertEquals(9.0, StyleFixtures.ofP("margin:9pt;margin:5 4pt").marginTopPt, "another number does")
    }

    @Test
    fun a_colour_this_reader_cannot_resolve_keeps_the_border() {
        for (color in listOf("GrayText", "ButtonFace", "color-mix(in srgb, red 50%, blue)", "light-dark(#000, #fff)", "rgb(from red r g b)")) {
            assertEquals(3.0, StyleFixtures.ofP("border:3pt solid $color").borderTop.effective, color)
            assertEquals(3.0, StyleFixtures.ofP("border:solid;border-width:3pt;border-color:$color #f00").borderTop.effective, color)
        }
        assertEquals(red, StyleFixtures.ofP("border:3pt solid #f00;border:3pt solid color-mix(in srgb, red, blue)").borderTop.color, "the fallback before it stays")
        assertEquals(0.0, StyleFixtures.ofP("border:3pt solid nonsense").borderTop.effective)
    }

    @Test
    fun gray_text_is_a_grey_of_its_own() {
        val grey = RgbColor(128 / 255.0, 128 / 255.0, 128 / 255.0)
        assertEquals(grey, StyleFixtures.ofP("background:GrayText").backgroundColor?.color)
        assertEquals(grey, StyleFixtures.ofP("color:graytext").color)
        assertEquals(grey, StyleFixtures.ofP("border:1pt solid GrayText").borderTop.color)
        assertNull(StyleFixtures.ofP("background:ButtonBorder").backgroundColor)
    }
}
