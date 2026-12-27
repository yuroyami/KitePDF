package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An `<svg>` is inline, as an `<img>` is, so one in a sentence flows on its line (#580). */
class SvgOnTheLineTest {

    private val icon = """<svg xmlns="http://www.w3.org/2000/svg" width="20" height="12">""" +
        """<rect id="dot" width="20" height="12" fill="#ff0000"/></svg>"""

    /** The baseline of each word drawn, and the box of the red picture, in display space. */
    private class Drawn(val words: Map<String, Pair<Double, Double>>, val picture: KiteRectangle)

    private fun draw(body: String): Drawn {
        val page = EpubDocument.open(EpubFixtures.epub(body)).pages.single()
        val calls = RecordingCanvas().also { page.renderTo(it, page.displayToDeviceBase()) }.calls
        val words = calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().associate { it.text to (it.textToDevice.e to it.textToDevice.f) }
        val red = calls.filterIsInstance<RecordingCanvas.Call.Fill>().single { it.color.r > 0.9 && it.color.g < 0.1 }
        return Drawn(words, checkNotNull(red.path.rectangleBounds(red.ctm)))
    }

    @Test
    fun an_svg_in_a_sentence_sits_on_the_line_between_its_words() {
        val drawn = draw("<p>Press $icon to go on</p>")
        val baseline = drawn.words.getValue("Press").second
        assertTrue(drawn.words.values.all { it.second == baseline }, "one line: ${drawn.words}")
        val p = drawn.picture
        assertTrue(p.left > drawn.words.getValue("Press").first && p.right < drawn.words.getValue("to").first, "between the words: $p, ${drawn.words}")
        assertEquals(baseline, p.top, 1e-6)
    }

    @Test
    fun text_in_an_inline_element_beside_it_keeps_it_on_the_line() {
        val drawn = draw("<p><b>Press</b> $icon <i>to go on</i></p>")
        assertEquals(1, drawn.words.values.map { it.second }.distinct().size, "${drawn.words}")
        assertEquals(drawn.words.getValue("Press").second, drawn.picture.top, 1e-6)
    }

    @Test
    fun an_svg_that_a_style_sheet_makes_a_block_still_breaks_the_line() {
        val drawn = draw("""<p>Press ${icon.replace("<svg ", """<svg style="display: block" """)} to go on</p>""")
        val press = drawn.words.getValue("Press").second
        val to = drawn.words.getValue("to").second
        assertTrue(to > press, "the words after the block start a new line: ${drawn.words}")
        assertTrue(drawn.picture.bottom > press && drawn.picture.top < to, "the picture sits between the lines: ${drawn.picture}")
    }

    /** The left and top sides of each picture, and then the top of the box after them, are those of Chromium in CSS pixels. */
    @Test
    fun an_svg_without_text_beside_it_stands_on_a_line_too() {
        fun svg(style: String = "") = """<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40" style="$style"><rect width="40" height="40" fill="#ff0000"/></svg>"""
        val two = svg() + svg()
        for ((expected, style, body) in listOf(
            Triple("0,0 40,0 0,45", "", two),
            Triple("15,15 0,75", "", svg("margin:15px")),
            Triple("160,0 200,0 0,45", "text-align:center", two),
            Triple("180,0 0,45", "text-align:center", svg()),
            Triple("360,0 320,0 0,45", "direction:rtl", two),
            Triple("355,15 0,75", "direction:rtl", svg("margin:15px 5px 15px 25px")),
            Triple("0,0 44,0 0,45", "", "<b>${svg()}</b> ${svg()}"),
            Triple("0,0 0,40 0,85", "", svg("display:block") + svg()),
            Triple("0,0 0,45 0,90", "", svg() + "<br/>" + svg()),
            Triple("360,0 360,40 320,0", "writing-mode:vertical-rl", two),
            Triple("345,15 290,0", "writing-mode:vertical-rl", svg("margin:15px")),
        )) {
            val vertical = "vertical" in style
            val html = if (vertical) "" else style
            val doc = EpubDocument.open(
                EpubFixtures.epub("""<style>html{${if (vertical) style else ""}}body{margin:0;font:16px/20px serif}</style><div style="$html">$body</div><div style="background:#ff0000;width:40px;height:40px"></div>"""),
                EpubSettings(pageWidth = 300.0, pageHeight = 300.0, margin = 0.0),
            )
            val page = doc.pages.single()
            val reds = RecordingCanvas().also { page.renderTo(it, page.displayToDeviceBase()) }.calls.filterIsInstance<RecordingCanvas.Call.Fill>().filter { it.color.r > 0.9 && it.color.g < 0.1 }
            val actual = reds.map { call -> checkNotNull(call.path.rectangleBounds(call.ctm)).let { listOf(it.left / 0.75, it.bottom / 0.75) } }
            val wanted = expected.split(' ').map { it.split(',').map(String::toDouble) }
            assertEquals(wanted.size, actual.size, "$style $body")
            for ((want, have) in wanted.sortedBy { it[0] * 1000 + it[1] }.flatten().zip(actual.sortedBy { it[0] * 1000 + it[1] }.flatten())) assertEquals(want, have, 0.6, "$style $body: $actual, not $wanted")
        }
    }

    /** A line has room for descenders below a picture, which opens no page of its own. */
    @Test
    fun a_cover_that_fills_the_page_stays_one_page() {
        for (svg in listOf(
            """<svg xmlns="http://www.w3.org/2000/svg" width="100%" height="100%" viewBox="0 0 300 400" preserveAspectRatio="none"><rect width="300" height="400"/></svg>""",
            """<svg xmlns="http://www.w3.org/2000/svg" width="100%" height="100%" viewBox="0 0 300 400"><rect width="300" height="400"/></svg>""",
            """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 400"><rect width="300" height="400"/></svg>""",
            """<svg xmlns="http://www.w3.org/2000/svg" width="400" height="533.3333"><rect width="300" height="400"/></svg>""",
            """<svg xmlns="http://www.w3.org/2000/svg" style="width:100vw;height:100vh"><rect width="300" height="400"/></svg>""",
        )) for (around in listOf("<div>X</div>", "X", "<div style='height:100%'>X</div>", "<div style='text-align:center'>X</div>")) {
            val doc = EpubDocument.open(
                EpubFixtures.epub("<style>html,body{margin:0;height:100%}</style>" + around.replace("X", svg)),
                EpubSettings(pageWidth = 300.0, pageHeight = 400.0, margin = 0.0),
            )
            assertEquals(1, doc.pages.size, "$around $svg")
        }
    }

    @Test
    fun an_id_inside_an_svg_on_the_line_is_a_fragment() {
        val doc = EpubDocument.open(EpubFixtures.epub("<p>Press $icon to go on</p>"))
        val box = doc.locateFragment("OEBPS/chapter1.xhtml#dot")
        assertEquals(1, box?.rects?.size)
    }

    /** An svg with a ratio and no size is as wide as its column, as in Chromium (CSS 2.1, 10.3.2). */
    @Test
    fun an_svg_with_only_a_viewBox_fills_its_column() {
        fun svg(more: String = "") = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 60 40" $more><rect width="60" height="40" fill="#ff0000"/></svg>"""
        for ((body, size) in listOf(
            svg() to (150.0 to 100.0), svg("""width="auto" height="auto"""") to (150.0 to 100.0), svg("""style="max-width:100%"""") to (150.0 to 100.0), "ab ${svg()} cd" to (150.0 to 100.0),
            svg("""height="30"""") to (33.75 to 22.5), svg("""width="30"""") to (22.5 to 15.0),
            "<span style='padding:0 10px'>${svg()}</span>" to (150.0 to 100.0), svg("""style="margin:0 10px"""") to (135.0 to 90.0),
        )) {
            val page = EpubDocument.open(
                EpubFixtures.epub("<style>body{margin:0}</style><div>$body</div>"), EpubSettings(pageWidth = 150.0, pageHeight = 400.0, margin = 0.0),
            ).pages.single()
            val red = RecordingCanvas().also { page.renderTo(it, page.displayToDeviceBase()) }.calls.filterIsInstance<RecordingCanvas.Call.Fill>().single { it.color.r > 0.9 && it.color.g < 0.1 }
            val box = checkNotNull(red.path.rectangleBounds(red.ctm))
            assertEquals(size.first, box.right - box.left, 0.1, body)
            assertEquals(size.second, box.top - box.bottom, 0.1, body)
        }
    }
}
