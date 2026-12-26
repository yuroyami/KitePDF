package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** An SVG page gives each `<a>` with an `href` as a link over what it draws (#433). */
class SvgLinkTest {

    private fun assertBox(expected: KiteRectangle, link: KiteLink, slack: Double = 0.01) {
        val r = link.rect
        for ((want, got) in listOf(expected.left to r.left, expected.bottom to r.bottom, expected.right to r.right, expected.top to r.top)) {
            assertEquals(want, got, slack, "$link is not at $expected")
        }
    }

    @Test
    fun each_link_covers_what_it_draws_and_leads_to_its_address_or_element() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="200" height="300">
            <a href="https://example.com/rect"><rect x="10" y="20" width="30" height="40" fill="red"/></a>
            <a xlink:href="#spot"><circle cx="100" cy="50" r="10" fill="blue"/></a>
            <clipPath id="band"><rect x="0" y="120" width="50" height="10"/></clipPath>
            <g clip-path="url(#band)"><a href="https://example.com/clipped"><rect x="0" y="100" width="200" height="100" fill="green"/></a></g>
            <a href="https://example.com/line"><line x1="10" y1="250" x2="110" y2="250" stroke="black" stroke-width="4"/></a>
            <a href="https://example.com/text"><text x="10" y="280" font-size="20">Hi</text></a>
            <a href="https://example.com/outer"><rect x="150" y="0" width="10" height="10"/><a href="https://example.com/inner"><rect x="170" y="0" width="10" height="10"/></a></a>
            <a href="#nowhere"><rect x="0" y="0" width="5" height="5"/></a>
            <rect id="spot" x="0" y="200" width="10" height="10" fill="black"/>
        </svg>"""
        val links = SvgDocument.open(svg.encodeToByteArray()).pages.single().hyperlinks
        assertEquals(
            listOf("https://example.com/rect", null, "https://example.com/clipped", "https://example.com/line", "https://example.com/text", "https://example.com/inner", "https://example.com/outer"),
            links.map { it.uri },
        )
        assertBox(KiteRectangle(10.0, 20.0, 40.0, 60.0), links[0])
        assertNull(links[0].target)
        // A link to an id brings that element to the top of the view.
        assertBox(KiteRectangle(90.0, 40.0, 110.0, 60.0), links[1])
        assertEquals(KiteBookmark.Page(0), links[1].target)
        assertEquals(200.0, links[1].targetY)
        // Only what the clip shows counts, and a stroke reaches half its width past the line.
        assertBox(KiteRectangle(0.0, 120.0, 50.0, 130.0), links[2])
        assertBox(KiteRectangle(8.0, 248.0, 112.0, 252.0), links[3])
        // The text reaches 0.8 em above its baseline and 0.2 em below it.
        val text = links[4].rect
        assertEquals(10.0, text.left, 0.01)
        assertEquals(264.0, text.bottom, 0.01)
        assertEquals(284.0, text.top, 0.01)
        assertTrue(text.right > 20.0, "the text box has no width: $text")
        // The inner link takes its own shape, and the outer one the rest.
        assertBox(KiteRectangle(170.0, 0.0, 180.0, 10.0), links[5])
        assertBox(KiteRectangle(150.0, 0.0, 160.0, 10.0), links[6])
    }

    private val sentence = """<text id="t" x="10" y="25">See <a id="a" href="https://example.org" fill="#00f">the guide</a> first</text>"""

    private fun page(content: String) = SvgDocument.open("""<svg xmlns="http://www.w3.org/2000/svg" width="200" height="40">$content</svg>""".encodeToByteArray()).pages.single()

    /** The words of an `a` in a text stand in their place, in their own style (SVG 2, 11.1.1, #1398). */
    @Test
    fun the_words_of_a_link_in_a_text_are_a_part_of_it() {
        val page = page(sentence)
        assertEquals("See the guide first", page.textContent()?.plainText?.trim())
        fun words(of: KitePage) = RecordingCanvas().also { of.renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>()
        val drawn = words(page)
        val spans = words(page(sentence.replace("<a ", "<tspan ").replace("</a>", "</tspan>")))
        assertEquals(3, drawn.size)
        assertEquals(spans.map { it.textToDevice to it.color }, drawn.map { it.textToDevice to it.color })
        assertEquals(1.0, drawn[1].color.b)

        val link = page.hyperlinks.single()
        assertEquals("https://example.org", link.uri)
        fun width(text: String) = SvgImage.textAdvance(text, null, null, null, 16.0)
        assertBox(KiteRectangle(10 + width("See "), 25 - 12.8, 10 + width("See the guide"), 25 + 3.2), link)
    }

    /** The words of a link once drew nothing, so nobody could read or find them (#1359). */
    @Test
    fun a_text_that_is_all_link_draws_and_moves_nothing() {
        val text = """<text x="0" y="80" font-size="100" fill="#f00"><a href="https://example.com/">HHH</a></text>"""
        drawSvg(text, glyphs = { squareGlyph() }).assertPixel(0xff0000, 12, 50, "the first letter")
        val page = page(text)
        assertEquals("HHH", page.textContent()?.plainText?.trim())
        assertEquals(listOf<String?>("https://example.com/"), page.hyperlinks.map { it.uri })

        // Each word stands where it does without the link.
        fun starts(content: String) = RecordingCanvas().also { page(content).renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>()
            .flatMap { run -> run.glyphs.runningFold(run.textToDevice.e) { x, g -> x + g.advanceWidth * run.fontSize / 1000 }.dropLast(1) }
        for (anchor in listOf("start", "middle", "end")) {
            val plain = """<text x="100" y="25" text-anchor="$anchor">See the guide first</text>"""
            val linked = starts(plain.replace("the guide", "<a href='https://example.org'>the guide</a>"))
            assertEquals(19, linked.size)
            for ((a, b) in starts(plain).zip(linked)) assertEquals(a, b, 1e-6, anchor)
        }
    }

    @Test
    fun one_link_has_an_area_for_each_line_and_the_innermost_one_wins() {
        val href = "https://example.org"
        // Runs that go on along the line are one area, also with a span or a small move in it.
        assertEquals(listOf<String?>(href), page("<text x='5' y='20'><a href='$href'>one <tspan fill='red' dx='2'>two</tspan> three</a></text>").hyperlinks.map { it.uri })
        val lines = page("<text x='5' y='15'><a href='$href'>one<tspan x='5' y='35'>two</tspan></a> end</text>").hyperlinks
        assertEquals(listOf(18.2, 38.2), lines.map { it.rect.top.let { y -> (y * 10).roundToInt() / 10.0 } })
        assertEquals(2, page("<text x='5' y='15'><a href='$href'>one<tspan x='150'>two</tspan></a></text>").hyperlinks.size)
        assertEquals(listOf<String?>("https://in.example", "https://out.example"), page("<a href='https://out.example'><text x='5' y='20'>out <a href='https://in.example'>in</a></text></a>").hyperlinks.map { it.uri })
        // No address is no link, and the words are there all the same. A list of the `a` itself moves nothing.
        val bare = page("<text x='5' y='20'>to <a x='90' dy='9' rotate='45'>here</a></text>")
        assertEquals(emptyList(), bare.hyperlinks)
        assertEquals("to here", bare.textContent()?.plainText?.trim())
        assertEquals(1, bare.textContent()?.blocks?.sumOf { it.lines.size })
        assertEquals("to", page("<text x='5' y='20'>to <a href='$href' display='none'>here</a></text>").textContent()?.plainText?.trim())
        assertEquals("up here", page("<path id='p' d='M5 20H190'/><text><textPath href='#p'>up <a href='$href'>here</a></textPath></text>").textContent()?.plainText?.trim())
    }

    /** What scripts ask of a text counts the words of a link, and a tap on them finds it. */
    @Test
    fun the_geometry_of_a_text_counts_the_words_of_a_link() {
        val root = SvgImage.parse("""<svg xmlns="http://www.w3.org/2000/svg" width="200" height="40">$sentence</svg>""".encodeToByteArray())!!.root
        fun all(el: KiteXmlNode.Element): List<KiteXmlNode.Element> = listOf(el) + el.children.filterIsInstance<KiteXmlNode.Element>().flatMap(::all)
        val text = all(root).single { it.tag == "text" }
        val a = all(root).single { it.tag == "a" }
        val geometry = SvgGeometry(root)
        assertEquals(listOf(19, 9), listOf(geometry.charCount(text), geometry.charCount(a)))
        val whole = geometry.boundingBox(text)!!
        val part = geometry.boundingBox(a)!!
        assertEquals(geometry.charPlace(text, 4)!!.startX, part.left, 1e-9)
        assertEquals(geometry.charPlace(text, 12)!!.endX, part.right, 1e-9)
        assertTrue(whole.left < part.left && part.right < whole.right)
        assertSame(a, geometry.elementAt((part.left + part.right) / 2, 20.0))
        assertSame(text, geometry.elementAt(15.0, 20.0))
        // A transform does nothing to a part of a text.
        a.attrs = a.attrs + ("transform" to "translate(50)")
        geometry.attributeChanged(a, "transform")
        assertEquals(part.left, geometry.imageBox(a)!!.left, 1e-9)
    }
}
