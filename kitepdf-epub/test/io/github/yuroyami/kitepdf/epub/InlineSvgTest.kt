package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteRole

import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An `<svg>` in inline content flows on the line like an `<img>`, and a hidden one takes no space (#275). */
class InlineSvgTest {

    private fun page(body: String) = EpubDocument.open(
        EpubFixtures.epub(body, listOf("OEBPS/pic.bmp" to EpubFixtures.bmp2x1())),
    ).pages[0]

    private fun calls(body: String) = RecordingCanvas().also { page(body).renderTo(it, KiteMatrix.IDENTITY) }.calls

    private val icon = """<svg xmlns="http://www.w3.org/2000/svg" width="20" height="20"><title>icon</title>""" +
        """<rect width="20" height="20" fill="#00ff00"/></svg>"""

    @Test
    fun an_svg_inside_a_span_draws_on_the_line() {
        val body = "<p>Before <span>$icon</span> after</p>"
        val green = calls(body).filterIsInstance<RecordingCanvas.Call.Fill>().filter { it.color.g > 0.9 && it.color.r < 0.1 }
        assertEquals(1, green.size, "the icon paints once")
        val p = page(body)
        assertEquals("Before after", p.textContent().plainText.trim(), "the picture adds no text")
        assertTrue(p.readingOrder().any { it.role == KiteRole.IMAGE && it.text == "icon" }, "${p.readingOrder()}")
    }

    @Test
    fun em_and_ex_sizes_follow_the_font_of_the_svg() {
        // 20 CSS pixels is 15 points, so 2em by 2ex is 30 by 15 points.
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="2em" height="2ex" """ +
            """viewBox="0 0 200 100"><image width="200" height="100" xlink:href="pic.bmp"/></svg>"""
        val image = calls("""<p>x <span style="font-size:20px">$svg</span> y</p>""").filterIsInstance<RecordingCanvas.Call.Image>().single()
        assertEquals(30.0, image.ctm.a, 1e-9)
        assertEquals(15.0, image.ctm.d, 1e-9)
    }

    /** The sheet of the book turns a shape around its origin, and the outermost svg once, as the box that it is (#1344). */
    @Test
    fun the_transforms_of_the_book_reach_the_shapes_of_an_svg() {
        val css = "<style>.t { transform: rotate(90deg); transform-origin: 50px 50px } .f { rotate: .5turn; transform-origin: 0 50%; transform-box: fill-box } " +
            ".s { transform: translateX(8px); transform-origin: 0 0 }</style>"
        fun boxes(shapes: String, of: String = "") = calls("$css<div><svg xmlns='http://www.w3.org/2000/svg' width='100' height='100' $of>$shapes</svg></div>")
            .filterIsInstance<RecordingCanvas.Call.Fill>().filter { it.color.r > 0.9 && it.color.g < 0.1 }
            .map { c -> c.path.rectangleBounds(c.ctm)!!.let { b -> listOf(b.left, b.bottom, b.right, b.top).map { (it * 1000).roundToInt() } } }
        val turned = boxes("<rect class='t' x='40' y='40' width='20' height='40' fill='#f00'/><rect class='f' x='50' y='10' width='20' height='10' fill='#f00'/>")
        val placed = boxes("<rect x='20' y='40' width='40' height='20' fill='#f00'/><rect x='30' y='10' width='20' height='10' fill='#f00'/>")
        assertEquals(2, placed.size)
        assertEquals(placed, turned)
        val moved = boxes("<rect width='10' height='10' fill='#f00'/>", "class='s'").single()
        val still = boxes("<rect width='10' height='10' fill='#f00'/>").single()
        assertEquals(still[0] + 6000, moved[0], "8 pixels are 6 points, and count once")
    }

    @Test
    fun a_hidden_svg_takes_no_space() {
        fun firstLineTop(body: String) = page(body).textContent().blocks.first().lines.first().bounds.top
        val sprites = """<div><svg xmlns="http://www.w3.org/2000/svg" style="display:none"><defs><path id="g" d="M0 0L1 1"/></defs></svg></div>"""
        assertEquals(firstLineTop("<p>Text</p>"), firstLineTop("$sprites<p>Text</p>"), 1e-9)
        assertEquals(firstLineTop("<p>Text</p>"), firstLineTop("<p><span>${sprites.removePrefix("<div>").removeSuffix("</div>")}</span>Text</p>"), 1e-9)
    }

    /** The words in an `<svg>` are a part of the book, inline and in a block of its own (#1390). */
    @Test
    fun the_text_in_an_svg_is_heard_after_its_name() {
        fun svg(more: String) = """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="40" $more><title>Chart</title><desc>Two months.</desc>""" +
            """<g><title>Bar</title><rect width="20" height="20"/></g><text x="5" y="35">May</text></svg>"""
        for (around in listOf<(String) -> String>({ "<p>Before $it after</p><p>End</p>" }, { "<p>Before</p><div>$it</div><p>End</p>" })) {
            val items = page(around(svg(""))).readingOrder()
            val at = items.indexOfFirst { it.role == KiteRole.IMAGE }
            assertEquals(listOf("IMAGE Chart", "IMAGE Bar", "TEXT May"), items.subList(at, at + 3).map { "${it.role} ${it.text}" }, "$items")
            assertEquals("Two months.", items[at].description)
            assertEquals("End", items.last().text)
            val text = items[at + 2].bounds!!
            val picture = items[at].bounds!!
            assertTrue(text.left >= picture.left && text.top <= picture.top + 1 && text.bottom >= picture.bottom, "$text is not in $picture")

            val image = page(around(svg("""role="img""""))).readingOrder().filter { it.role == KiteRole.IMAGE || it.text == "May" }
            assertEquals(listOf("Chart"), image.map { it.text })
            assertTrue(page(around(svg("""role="presentation""""))).readingOrder().none { it.role == KiteRole.IMAGE || it.text == "May" })
        }
    }

    /** A cover is most often an `<image>` without a name in an `<svg>`: one picture, not two (#1390). */
    @Test
    fun a_picture_in_an_svg_is_heard_once() {
        fun pictures(title: String, inner: String) = page(
            """<div><svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="100" height="50" viewBox="0 0 2 1">$title<image width="2" height="1" xlink:href="pic.bmp">$inner</image></svg></div>""",
        ).readingOrder().filter { it.role == KiteRole.IMAGE }.map { it.text }
        assertEquals(listOf(""), pictures("", ""))
        assertEquals(listOf("Cover"), pictures("<title>Cover</title>", ""))
        assertEquals(listOf("", "A kite"), pictures("", "<title>A kite</title>"))
    }

    @Test
    fun the_heading_beside_an_svg_can_name_it() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="9" height="9" aria-labelledby="h"><title>Own</title><rect width="9" height="9"/></svg>"""
        val item = page("""<h2 id="h">Sales <i>in</i> May</h2><div>$svg</div>""").readingOrder().single { it.role == KiteRole.IMAGE }
        assertEquals("Sales in May", item.text)
        assertEquals("Own", item.description)
    }

    @Test
    fun an_svg_hidden_from_assistive_technology_stays_out_of_the_reading_order() {
        val hidden = icon.replace("<svg ", """<svg aria-hidden="true" """)
        val items = page("<p>Before <span>$hidden</span> after</p>").readingOrder()
        assertTrue(items.none { it.role == KiteRole.IMAGE }, "$items")
    }
}
