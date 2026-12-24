package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `visibility: hidden` on an inline element keeps its space and paints nothing (CSS 2.1, 11.2; #1197). */
class HiddenInlineTest {

    private fun open(body: String, mode: String = "horizontal-tb") =
        EpubDocument.open(EpubFixtures.epub("<body style='writing-mode:$mode'>$body</body>", extraEntries = listOf("OEBPS/a.bmp" to EpubFixtures.bmp2x1())))

    private fun calls(doc: EpubDocument) = RecordingCanvas().also { doc.pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls
    private fun List<RecordingCanvas.Call>.text() = filterIsInstance<RecordingCanvas.Call.Glyphs>().joinToString("") { it.text }

    private val hidden = "visibility:hidden"

    @Test
    fun hidden_words_leave_their_space() {
        for (mode in listOf("horizontal-tb", "vertical-rl")) {
            val shown = calls(open("<p>a<span>secret</span>b</p>", mode)).filterIsInstance<RecordingCanvas.Call.Glyphs>()
            val c = calls(open("<p>a<span style='$hidden;text-decoration:underline;background:red'>secret</span>b</p>", mode))
            assertEquals("ab", c.text(), mode)
            assertTrue(c.none { it is RecordingCanvas.Call.Fill }, "$mode: no line and no background")
            val b = c.filterIsInstance<RecordingCanvas.Call.Glyphs>().last().textToDevice
            val end = shown.last()
            val along = end.glyphs.dropLast(1).sumOf { it.advanceWidth } * end.fontSize / 1000.0
            if (mode == "horizontal-tb") assertEquals(end.textToDevice.e + along, b.e, 0.5, "b keeps its place")
        }
    }

    @Test
    fun a_hidden_link_has_no_area() {
        assertEquals(1, open("<p>a <a href='http://e.com/'>word</a></p>").pages[0].links.size)
        assertEquals(0, open("<p>a <a style='$hidden' href='http://e.com/'>word</a></p>").pages[0].links.size)
    }

    @Test
    fun a_visible_word_in_a_hidden_paragraph() {
        assertEquals("shown", calls(open("<p style='$hidden'>one <span style='visibility:visible'>shown</span> two</p>")).text())
    }

    @Test
    fun a_picture_and_an_inline_block() {
        assertTrue(calls(open("<p>a <img src='a.bmp'/></p>")).any { it is RecordingCanvas.Call.Image })
        assertFalse(calls(open("<p>a <img style='$hidden' src='a.bmp'/></p>")).any { it is RecordingCanvas.Call.Image })
        val c = calls(open("<p>a<span style='display:inline-block;border:1pt solid;background:red;$hidden'>secret</span>b</p>"))
        assertEquals("ab", c.text())
        assertTrue(c.none { it is RecordingCanvas.Call.Fill })
        val block = calls(open("<div>a<span style='display:inline-block;$hidden'><div style='border:1pt solid'>secret</div></span>b</div>"))
        assertEquals("ab", block.text())
    }

    @Test
    fun a_hidden_marker() {
        assertEquals("word", calls(open("<ul><li style='$hidden'><span style='visibility:visible'>word</span></li></ul>")).text())
    }

    @Test
    fun a_reading_takes_its_own_visibility() {
        for (mode in listOf("horizontal-tb", "vertical-rl")) {
            fun text(body: String) = calls(open("<p>$body</p>", mode)).text()
            assertEquals("漢", text("<ruby>漢<rt style='$hidden'>かん</rt></ruby>"), mode)
            assertEquals("かん", text("<ruby style='$hidden'>漢<rt style='visibility:visible'>かん</rt></ruby>"), mode)
            assertEquals("", text("<ruby style='$hidden'>漢<rt>かん</rt></ruby>"), mode)
        }
    }
}
