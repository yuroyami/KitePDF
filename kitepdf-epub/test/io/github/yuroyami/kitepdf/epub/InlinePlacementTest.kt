package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Where the text of an inline element stands on its line, and how high the line is (CSS 2.1, 9.4.3 and 10.8; #1204, #1213). */
class InlinePlacementTest {

    private fun run(html: String, text: String): PlacedRun =
        layoutOf(html).textLines().flatMap { it.runs }.first { run -> run.glyphs.joinToString("") { it.text }.trim() == text }

    private fun height(html: String, css: String = ""): Double = layoutOf(html, css).textLines().first().height

    @Test
    fun a_relative_note_number() {
        val sup = """<p>word<sup style="font-size:75%;line-height:0;position:relative;vertical-align:baseline;top:-0.5em">1</sup> next</p>"""
        assertEquals(4.5, run(sup, "1").baselineShift, 0.01)
        assertEquals(0.0, run(sup, "word").baselineShift)
        assertEquals(16.8, height(sup), 0.01)
    }

    @Test
    fun a_relative_offset_moves_the_element_and_not_what_follows() {
        fun line(style: String) = """<p>word<span style="background:#ff0;$style">up</span>next</p>"""
        val still = layoutOf(line("")).textLines().single()
        val moved = layoutOf(line("position:relative;left:5pt;top:2pt")).textLines().single()
        fun PositionedLine.at(text: String) = runs.first { run -> run.glyphs.joinToString("") { it.text } == text }
        assertEquals(still.at("up").x + 5.0, moved.at("up").x, 0.01)
        assertEquals(-2.0, moved.at("up").baselineShift, 0.01)
        assertEquals(still.at("up").paintWidth, moved.at("up").paintWidth, 0.01)
        assertEquals(still.at("next").x, moved.at("next").x, 0.01)
        assertEquals(5.0, layoutOf("""<p>a<b style="position:relative;right:-5pt"><i>b</i></b></p>""").textLines().single().at("b").x - layoutOf("<p>a<b><i>b</i></b></p>").textLines().single().at("b").x, 0.01)
    }

    @Test
    fun a_length_and_a_share_of_the_line_height() {
        val html = """<p>word<span style="vertical-align:4pt">up</span> next<span style="vertical-align:-20%">dn</span></p>"""
        assertEquals(4.0, run(html, "up").baselineShift, 0.01)
        assertEquals(-3.36, run(html, "dn").baselineShift, 0.01)
        assertEquals(20.8, height("""<p>word<span style="vertical-align:4pt">up</span></p>"""), 0.01)
    }

    @Test
    fun a_child_of_a_raised_element_is_raised_with_it() {
        assertEquals(run("<p>a<sup>1</sup></p>", "1").baselineShift, run("""<p>a<sup><a href="#n">1</a></sup></p>""", "1").baselineShift, 0.001)
        assertTrue(run("<p>a<sup>1</sup></p>", "1").baselineShift > 3.0)
    }

    @Test
    fun the_letters_of_the_parent() {
        // The top of a small box of one em stands at the ascent of 9.6 points, and its bottom at the descent of 2.4.
        val top = run("""<p>word<span style="font-size:6pt;line-height:1;vertical-align:text-top">up</span></p>""", "up")
        assertEquals(9.6 - 4.8, top.baselineShift, 0.01)
        val bottom = run("""<p>word<span style="font-size:6pt;line-height:1;vertical-align:text-bottom">dn</span></p>""", "dn")
        assertEquals(1.2 - 2.4, bottom.baselineShift, 0.01)
        val middle = run("""<p>word<span style="font-size:6pt;line-height:1;vertical-align:middle">m</span></p>""", "m")
        assertEquals(3.0 - 1.8, middle.baselineShift, 0.01)
    }

    @Test
    fun the_top_and_the_bottom_of_the_line() {
        fun html(align: String) = """<p>a<span style="font-size:30pt;line-height:1">B</span><span style="font-size:6pt;line-height:1;vertical-align:$align">x</span></p>"""
        for (align in listOf("top", "bottom")) {
            val line = layoutOf(html(align)).textLines().single()
            val x = line.runs.first { run -> run.glyphs.first().text == "x" }
            val baseline = line.ascent - x.baselineShift
            assertEquals(if (align == "top") 4.8 else line.height - 1.2, baseline, 0.01, align)
        }
    }

    // ---- #1213 ----

    @Test
    fun a_larger_element_makes_its_line_higher() {
        assertEquals(36.0, height("""<p style="line-height:1.2">a <span style="font-size:30pt">BIG</span> b</p>"""), 0.01)
        assertEquals(42.0, height("""<p>a <span style="font-size:30pt">BIG</span> b</p>"""), 0.01)
        assertEquals(40.0, height("""<p style="line-height:14pt">a <span style="line-height:40pt">b</span></p>"""), 0.01)
        // A box 14 points high around 30-point letters reaches 16 over the baseline, and the strut 3.4 under it.
        assertEquals(19.4, height("""<p style="line-height:14pt">a <span style="font-size:30pt">BIG</span></p>"""), 0.01)
        assertEquals(36.0, height("""<div style="line-height:1.2">a <span style="display:inline-block"><span style="font-size:30pt">BIG</span></span></div>"""), 0.01)
    }

    @Test
    fun a_smaller_element_keeps_the_pitch() {
        for (lineHeight in listOf("normal", "1.2", "14pt", "20pt")) {
            val plain = height("""<p style="line-height:$lineHeight">a b</p>""")
            for (inner in listOf("<sup>1</sup>", "<sub>1</sub>", "<small>b</small>", "<sup><a href=\"#x\">1</a></sup>", "<b>c</b>")) {
                assertEquals(plain, height("""<p style="line-height:$lineHeight">a $inner b</p>"""), 0.001, "$lineHeight $inner")
            }
        }
    }

    @Test
    fun the_strut_holds_a_line_of_small_text() {
        assertEquals(16.8, height("""<p><span style="font-size:6pt">small</span></p>"""), 0.01)
    }
}
