package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Where the characters of a `<text>` stand (SVG 2, 11.5). The numbers for what a browser does are from Chromium. */
class SvgTextLayoutTest {

    /** One drawn glyph: its text, where its left side stands on the baseline, and its advance. */
    private class Mark(val text: String, val x: Double, val y: Double, val width: Double)

    private fun image(body: String) =
        checkNotNull(SvgImage.parse("""<svg xmlns="http://www.w3.org/2000/svg" width="300" height="100">$body</svg>""".encodeToByteArray()))

    private fun calls(body: String) = RecordingCanvas().also { image(body).render(it, KiteMatrix.IDENTITY) }.calls

    /** The glyphs of [body] as drawn, from left to right. */
    private fun marks(body: String): List<Mark> = calls(body).filterIsInstance<RecordingCanvas.Call.Glyphs>().flatMap { run ->
        val m = run.textToDevice
        var pen = 0.0
        run.glyphs.map { g ->
            Mark(g.text, m.a * pen + m.e, m.b * pen + m.f, m.a * g.advanceWidth * run.fontSize / 1000).also { pen += g.advanceWidth * run.fontSize / 1000 + g.advanceAdjust }
        }
    }.sortedBy { it.x }

    private fun seen(body: String): String = marks(body).joinToString("") { it.text }
    private fun lines(body: String): List<String> = image(body).textContent(KiteMatrix.IDENTITY).text.blocks.flatMap { b -> b.lines.map { it.text } }

    private fun em(text: String, size: Double = 20.0): Double = SvgImage.textAdvance(text, null, null, null, size)

    private fun assertAt(expected: List<Double>, body: String, what: String = body) {
        val found = marks(body).map { it.x }
        assertEquals(expected.size, found.size, what)
        for ((a, b) in expected.zip(found)) assertEquals(a, b, 1e-6, "$what: $found and not $expected")
    }

    /** [attribute] as a presentation attribute, in a `style`, in a rule, and inherited from a group. */
    private fun ways(name: String, value: String, text: (String) -> String): List<String> = listOf(
        text("$name='$value'"), text("style='$name:$value'"), "<style>text{$name:$value}</style>${text("")}", "<g $name='$value'>${text("")}</g>",
    )

    /* widths (#1353) */

    @Test
    fun each_character_has_the_width_of_its_script() {
        val wide = mapOf("日" to 1000, "한" to 1000, "\u2014" to 1000, "\u0428" to 917, "\u0142" to 222, "\uD83D\uDE00" to 1000, "\u03A9" to 768)
        for ((text, width) in wide) {
            val mark = marks("<text x='5' y='30' font-size='20'>$text</text>").single()
            assertEquals(text, mark.text)
            assertEquals(width * 0.02, mark.width, 1e-9, text)
        }
        assertAt(listOf(5.0, 25.0, 45.0, 65.0), "<text x='5' y='30' font-size='20'>日本語文</text>")
    }

    @Test
    fun a_japanese_label_stands_in_its_middle() {
        assertAt(listOf(20.0, 40.0, 60.0), "<text x='50' y='30' font-size='20' text-anchor='middle'>日本語</text>")
    }

    @Test
    fun a_mark_and_the_parts_of_an_emoji_stay_with_their_base() {
        for (cluster in listOf("e\u0301", "\uD83D\uDC4B\uD83C\uDFFD", "\uD83C\uDDEB\uD83C\uDDF7", "\uD83D\uDC69\u200D\uD83D\uDD2C", "\u2764\uFE0F")) {
            val found = marks("<text x='5' y='30' font-size='20' letter-spacing='3'>${cluster}b</text>")
            assertEquals(listOf(cluster, "b"), found.map { it.text })
            assertEquals(5 + found[0].width + 3, found[1].x, 1e-6)
        }
        // A value of a list goes to a character, and the two surrogates are one.
        assertAt(listOf(5.0, 50.0), "<text x='5 50' y='30' font-size='20'>\uD83D\uDE00b</text>")
        assertEquals(4, marks("<text y='30'>\uD83C\uDDEB\uD83C\uDDF7\uD83C\uDDE9\uD83C\uDDEAab</text>").size, "two flags and two letters")
    }

    /* order (#1341) */

    private val shalom = "\u05E9\u05DC\u05D5\u05DD"

    @Test
    fun a_hebrew_word_draws_from_right_to_left() {
        assertEquals(shalom.reversed(), seen("<text x='5' y='80' font-size='24'>$shalom</text>"))
        assertEquals(listOf(shalom), lines("<text x='5' y='80' font-size='24'>$shalom</text>"))
        assertEquals(5.0, marks("<text x='5' y='80' font-size='24'>$shalom</text>").first().x, 1e-9)
        val run = calls("<text x='5' y='80'>$shalom</text>").filterIsInstance<RecordingCanvas.Call.Glyphs>().single()
        assertEquals(shalom.reversed(), run.glyphs.joinToString("") { it.text }, "one run in the order in which it draws")
    }

    @Test
    fun a_text_of_two_directions_stands_in_the_order_of_the_bidi_algorithm() {
        val back = shalom.reversed()
        val text = "abc $shalom 12"
        assertEquals("abc 12 $back", seen("<text y='80'>$text</text>"))
        for (way in ways("direction", "rtl") { "<text x='290' y='80' $it>$text</text>" }) {
            assertEquals("12 $back abc", seen(way), way)
            // The start is the right end.
            assertEquals(290.0, marks(way).last().let { it.x + it.width }, 1e-6, way)
            assertEquals(listOf(text), lines(way), way)
        }
        assertEquals(listOf(text), lines("<text y='80'>$text</text>"))
        assertEquals(listOf(text), lines("<text y='80'>abc <tspan fill='red'>$shalom</tspan> 12</text>"), "in runs of their own")
        val width = em(text, 16.0)
        assertEquals(150 - width / 2, marks("<text x='150' y='80' text-anchor='middle' direction='rtl'>$text</text>").first().x, 1e-6)
        assertEquals(150.0, marks("<text x='150' y='80' text-anchor='end' direction='rtl'>$text</text>").first().x, 1e-6)
    }

    /** Where a chunk is anchored says the direction of the element of its first character, as in Chromium. */
    @Test
    fun a_span_has_the_direction_of_its_chunk() {
        fun ends(text: String) = marks(text).let { it.first().x to it.last().let { m -> m.x + m.width } }
        fun assertEnds(from: Double, to: Double, text: String) = ends(text).let { (a, b) -> assertEquals(from, a, 1e-6, text); assertEquals(to, b, 1e-6, text) }
        val word = em(shalom, 16.0)
        assertEnds(200 - word, 200.0, "<text y='80'><tspan x='200' direction='rtl'>$shalom</tspan></text>")
        assertEnds(200.0, 200 + word, "<text y='80'><tspan x='200' direction='rtl' text-anchor='end'>$shalom</tspan></text>")
        assertEnds(200 - em("abc", 16.0), 200.0, "<text y='80'><tspan x='200' direction='rtl'>abc</tspan></text>")
        assertEnds(200.0, 200 + em("abc", 16.0), "<text y='80' direction='rtl'><tspan x='200' direction='ltr'>abc</tspan></text>")
    }

    @Test
    fun a_word_names_a_font_size() {
        for ((word, size) in listOf("xx-small" to 9.0, "small" to 13.0, "Medium" to 16.0, "x-large" to 24.0, "xxx-large" to 48.0, "larger" to 24.0, "smaller" to 20 / 1.2, "bogus" to 20.0)) {
            for (way in ways("font-size", word) { "<text x='0' y='80' $it>a</text>" }) {
                assertEquals(em("a", size), marks("<g font-size='20'>$way</g>").single().width, 1e-6, way)
            }
        }
    }

    @Test
    fun unicode_bidi_orders_what_it_holds() {
        assertEquals("cba", seen("<text y='80' direction='rtl' unicode-bidi='bidi-override'>abc</text>"))
        assertEquals("abc", seen("<text y='80' direction='rtl'>abc</text>"))
        assertEquals("a cb d", seen("<text y='80'>a <tspan direction='rtl' unicode-bidi='bidi-override'>bc</tspan> d</text>"))
        assertEquals("a bc d", seen("<text y='80'>a <tspan direction='rtl'>bc</tspan> d</text>"), "a direction alone orders nothing in a span")
        assertEquals("(a", seen("<text y='80' unicode-bidi='plaintext'>(a</text>"))
    }

    @Test
    fun a_word_in_hebrew_is_found_where_it_is_drawn() {
        val content = image("<text x='10' y='80' font-size='20'>ab <tspan id='w'>$shalom</tspan> c</text>").textContent(KiteMatrix.IDENTITY)
        val word = content.rectsOf("w").single()
        assertEquals(10 + em("ab "), word.left, 1e-6)
        assertEquals(10 + em("ab $shalom"), word.right, 1e-6)
        assertEquals(1, content.text.search(shalom).size)
    }

    /* the properties that place text (#1372) */

    @Test
    fun letter_and_word_spacing_follow_each_character() {
        val a = em("a")
        val b = em("b")
        for (way in ways("letter-spacing", "4") { "<text x='10' y='30' font-size='20' $it>abc</text>" }) {
            assertAt(listOf(10.0, 10 + a + 4, 10 + a + b + 8), way)
        }
        assertAt(listOf(10.0, 10 + a + 2), "<text x='10' y='30' font-size='20' letter-spacing='.1em'>ab</text>")
        assertAt(listOf(10.0, 10 + a), "<text x='10' y='30' font-size='20' letter-spacing='4'><tspan letter-spacing='normal'>ab</tspan></text>")
        // The space after the last character counts in the width that the anchor uses.
        assertEquals(100 - em("abc") - 12, marks("<text x='100' y='30' font-size='20' letter-spacing='4' text-anchor='end'>abc</text>").first().x, 1e-6)
        for (way in ways("word-spacing", "10") { "<text x='10' y='30' font-size='20' $it>a b</text>" }) {
            assertEquals(10 + em("a ") + 10, marks(way).last().x, 1e-6, way)
        }
    }

    @Test
    fun a_text_length_sets_the_width_of_a_text() {
        val natural = em("abc")
        val gap = (100 - natural) / 2
        assertAt(listOf(0.0, em("a") + gap, em("ab") + 2 * gap), "<text x='0' y='60' font-size='20' textLength='100'>abc</text>")
        val k = 100 / natural
        val stretched = "<text x='0' y='60' font-size='20' textLength='100' lengthAdjust='spacingAndGlyphs'>abc</text>"
        assertAt(listOf(0.0, em("a") * k, em("ab") * k), stretched)
        assertEquals(100.0, marks(stretched).last().let { it.x + it.width }, 1e-6)
        // It also makes a text narrower, moves its anchor, and holds for a span.
        assertAt(listOf(80.0, 80 + em("a") + (20 - em("abc")) / 2, 100 - em("c")), "<text x='100' y='60' font-size='20' text-anchor='end' textLength='20'>abc</text>", "narrow")
        val span = marks("<text x='0' y='60' font-size='20'>a<tspan textLength='80'>bc</tspan>d</text>")
        assertEquals(em("a") + 80, span.last().x, 1e-6)
        for (ignored in listOf("0", "-5", "x")) assertAt(listOf(0.0, em("a")), "<text x='0' y='60' font-size='20' textLength='$ignored'>ab</text>")
    }

    @Test
    fun a_dominant_baseline_moves_a_text_across_its_line() {
        val y = mapOf("middle" to 0.528 / 2, "central" to (0.905 - 0.212) / 2, "hanging" to 0.905 * 0.8, "text-before-edge" to 0.905, "text-after-edge" to -0.212, "alphabetic" to 0.0, "auto" to 0.0)
        for ((name, share) in y) for (way in ways("dominant-baseline", name) { "<text x='50' y='30' font-size='20' $it>Mid</text>" }) {
            assertTrue(marks(way).all { abs(it.y - 30 - share * 20) < 1e-6 }, "$way at ${marks(way).first().y}")
        }
        for (way in listOf("alignment-baseline='middle'", "style='alignment-baseline:middle'")) {
            assertEquals(30 + 0.264 * 20, marks("<text x='50' y='30' font-size='20'>a<tspan $way>b</tspan></text>").last().y, 1e-6, way)
        }
    }

    @Test
    fun a_baseline_shift_lifts_and_lowers_a_span() {
        fun y(value: String, how: String) = marks("<text x='5' y='50' font-size='30'>x<tspan font-size='15' ${if (how == "css") "style='baseline-shift:$value'" else "baseline-shift='$value'"}>2</tspan>y</text>").map { it.y }
        for (how in listOf("css", "attribute")) {
            for ((value, up) in mapOf("super" to 10.0, "sub" to -6.0, "7" to 7.0, "-2px" to -2.0, "20%" to 3.0, "baseline" to 0.0)) {
                val (first, shifted, last) = y(value, how)
                assertEquals(50.0, first, 1e-9)
                assertEquals(50 - up, shifted, 1e-6, "$value as $how")
                assertEquals(50.0, last, 1e-9, "the text after it is on its own baseline")
            }
        }
    }

    @Test
    fun a_text_decoration_draws_its_lines() {
        fun bars(body: String) = calls(body).filterIsInstance<RecordingCanvas.Call.Fill>().map { fill ->
            val corners = fill.path.segments.mapNotNull { s ->
                when (s) {
                    is io.github.yuroyami.kitecanvas.vector.KitePath.Segment.MoveTo -> s.x to s.y
                    is io.github.yuroyami.kitecanvas.vector.KitePath.Segment.LineTo -> s.x to s.y
                    else -> null
                }
            }.map { (x, y) -> (fill.ctm.a * x + fill.ctm.c * y + fill.ctm.e) to (fill.ctm.b * x + fill.ctm.d * y + fill.ctm.f) }
            listOf(corners.minOf { it.first }, corners.minOf { it.second }, corners.maxOf { it.first }, corners.maxOf { it.second })
        }
        val width = em("abc")
        for ((line, bottom) in mapOf("underline" to -0.15, "overline" to 0.8, "line-through" to 0.3)) {
            for (how in listOf("text-decoration='$line'", "style='text-decoration:$line'")) {
                val bar = bars("<text x='10' y='50' font-size='20' $how>abc</text>").single()
                for ((a, b) in listOf(10.0, 50 - bottom * 20 - 1, 10 + width, 50 - bottom * 20).zip(bar)) assertEquals(a, b, 1e-6, "$how: $bar")
            }
        }
        assertEquals(2, bars("<text y='50' text-decoration='underline overline'>abc</text>").size)
        assertEquals(0, bars("<text y='50' text-decoration='none'>abc</text>").size)
        // A span inside takes the line in the paint of the element that asks for it.
        val red = calls("<text y='50' fill='#f00' text-decoration='underline'>a<tspan fill='#00f'>b</tspan></text>").filterIsInstance<RecordingCanvas.Call.Fill>()
        assertEquals(listOf(1.0, 1.0), red.map { it.color.r })
        // The page of links and words has no lines.
        assertEquals(listOf("abc"), lines("<text y='50' text-decoration='underline'>abc</text>"))
    }

    @Test
    fun the_font_shorthand_of_css_sets_the_font() {
        for (style in listOf("<style>text{font:italic bold 30px/2 Georgia, serif}</style><text", "<text style='font:italic 700 30px serif'")) {
            val run = calls("$style y='50'>abc</text>").filterIsInstance<RecordingCanvas.Call.Glyphs>().single()
            assertTrue(run.fontSpec.bold && run.fontSpec.italic, style)
            assertEquals(io.github.yuroyami.kitepdf.core.font.KiteFontFamily.Serif, run.fontSpec.family, style)
            assertEquals(30.0, run.fontSize, 1e-9, style)
        }
        val later = calls("<style>text{font:30px serif;font-size:10px}</style><text y='50'>abc</text>").filterIsInstance<RecordingCanvas.Call.Glyphs>().single()
        assertEquals(10.0, later.fontSize, 1e-9)
        val wrong = calls("<style>text{font:bold}</style><text y='50' font-size='12'>abc</text>").filterIsInstance<RecordingCanvas.Call.Glyphs>().single()
        assertEquals(12.0, wrong.fontSize, 1e-9, "a shorthand without a size is in error")
    }

    @Test
    fun spaces_stay_where_the_text_keeps_them() {
        val space = em(" ")
        for (how in listOf("xml:space='preserve'", "style='white-space:pre'", "style='white-space:pre-wrap'", "white-space='pre'")) {
            val found = marks("<text x='10' y='50' font-size='20' $how>  a  b </text>")
            assertEquals(10 + 2 * space, found.first { it.text == "a" }.x, 1e-6, how)
            assertEquals(10 + 4 * space + em("a"), found.first { it.text == "b" }.x, 1e-6, how)
        }
        for (how in listOf("", "xml:space='default'", "style='white-space:nowrap'")) {
            assertAt(listOf(10.0, 10 + em("a"), 10 + em("a ")), "<text x='10' y='50' font-size='20' $how>  a  b </text>")
        }
    }

    /** What selects and finds the text stands where the text is drawn. */
    @Test
    fun the_boxes_of_the_words_follow_the_text() {
        for (attrs in listOf("letter-spacing='4'", "textLength='150'", "textLength='150' lengthAdjust='spacingAndGlyphs'", "word-spacing='9'", "text-anchor='end'", "direction='rtl'")) {
            val body = "<text x='140' y='50' font-size='20' $attrs>one two</text>"
            val line = image(body).textContent(KiteMatrix.IDENTITY).text.blocks.single().lines.single()
            assertEquals("one two", line.text, attrs)
            val drawn = marks(body)
            for ((i, mark) in drawn.withIndex()) assertEquals(mark.x, line.charEdges[i], 1e-6, "$attrs: character $i")
        }
        fun middle(attrs: String) = image("<text y='50' font-size='20' $attrs>one</text>").textContent(KiteMatrix.IDENTITY).text.blocks.single().lines.single().bounds.let { (it.top + it.bottom) / 2 }
        assertNotEquals(middle(""), middle("dominant-baseline='middle'"), "the box moves with its baseline")
        assertEquals(middle("") + 0.264 * 20, middle("dominant-baseline='middle'"), 1e-6)
    }
}
