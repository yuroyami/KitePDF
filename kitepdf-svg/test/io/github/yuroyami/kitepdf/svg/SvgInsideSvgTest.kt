package io.github.yuroyami.kitepdf.svg

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An `<image>` that leads to another SVG (SVG 2, 12.2; #1399). */
class SvgInsideSvgTest {

    private val red = 0xFF0000
    private val white = 0xFFFFFF

    /** The left half red and the right half blue. */
    private val halves = svg("""width="20" height="20"""", """<rect width="10" height="20" fill="red"/><rect x="10" width="10" height="20" fill="blue"/>""")

    private fun svg(attrs: String, body: String) = """<svg xmlns="http://www.w3.org/2000/svg" $attrs>$body</svg>"""

    private fun inBase64(svg: String) = "data:image/svg+xml;base64," + Base64.encode(svg.encodeToByteArray())

    private fun inPercent(svg: String) = "data:image/svg+xml," +
        svg.encodeToByteArray().joinToString("") { "%" + (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun image(svg: String, attrs: String) = """<image href="${inBase64(svg)}" $attrs/>"""

    @Test
    fun an_svg_in_a_data_url_is_drawn_in_its_box() {
        for (href in listOf(inBase64(halves), inPercent(halves), inPercent(halves).replace("svg+xml,", "svg+xml;charset=utf-8,"))) {
            val drawn = drawSvg("""<image href="$href" x="10" y="10" width="40" height="40"/>""")
            drawn.assertPixel(red, 15, 45)
            drawn.assertPixel(0x0000FF, 45, 15)
            drawn.assertPixel(white, 5, 5)
            drawn.assertPixel(white, 55, 30)
        }
    }

    @Test
    fun an_svg_in_another_file_is_drawn_and_reads_no_file_itself() {
        val asked = ArrayList<String>()
        val files = mapOf("a.svg" to svg("""width="20" height="20"""", """<rect width="20" height="10" fill="red"/><image href="b.svg" y="10" width="20" height="10"/>"""), "b.svg" to halves)
        val drawn = drawSvg("""<image href="a.svg" width="100" height="100"/>""", load = { asked += it; files[it]?.encodeToByteArray() })
        drawn.assertPixel(red, 50, 25)
        drawn.assertPixel(white, 25, 75)
        assertEquals(listOf("a.svg"), asked)
    }

    @Test
    fun a_missing_side_comes_from_the_size_or_the_view_box_of_the_svg() {
        val wide = svg("""viewBox="0 0 40 20"""", """<rect width="40" height="20" fill="red"/>""")
        val byWidth = drawSvg(image(wide, """width="80""""))
        byWidth.assertPixel(red, 78, 38)
        byWidth.assertPixel(white, 78, 42)
        val none = drawSvg(image(wide, ""))
        none.assertPixel(red, 38, 18)
        none.assertPixel(white, 42, 10)
    }

    @Test
    fun an_svg_without_a_size_fills_the_box() {
        val drawn = drawSvg(image(svg("", """<circle cx="50%" cy="50%" r="10" fill="red"/>"""), """x="20" y="20" width="60" height="40""""))
        drawn.assertPixel(red, 50, 40)
        drawn.assertPixel(red, 50, 48)
        drawn.assertPixel(white, 50, 55)
    }

    @Test
    fun preserve_aspect_ratio_fits_the_svg_into_the_box() {
        val meet = drawSvg(image(halves, """width="80" height="40""""))
        meet.assertPixel(white, 10, 20)
        meet.assertPixel(red, 30, 20)
        val none = drawSvg(image(halves, """width="80" height="40" preserveAspectRatio="none""""))
        none.assertPixel(red, 10, 20)
        none.assertPixel(0x0000FF, 70, 20)
        val slice = drawSvg(image(halves, """width="80" height="40" preserveAspectRatio="xMidYMid slice""""))
        slice.assertPixel(red, 10, 20)
        slice.assertPixel(white, 10, 45)
    }

    @Test
    fun what_leaves_the_viewport_of_the_svg_is_cut() {
        val drawn = drawSvg(image(svg("""width="20" height="20"""", """<rect x="-50" y="-50" width="100" height="100" fill="red"/>"""), """x="40" y="40" width="20" height="20""""))
        drawn.assertPixel(red, 50, 50)
        drawn.assertPixel(white, 30, 50)
        drawn.assertPixel(white, 70, 50)
    }

    @Test
    fun opacity_applies_to_the_svg_as_a_whole() {
        val two = svg("""width="20" height="20"""", """<rect width="20" height="20" fill="blue"/><rect width="20" height="20" fill="red"/>""")
        drawSvg(image(two, """width="100" height="100" opacity="0.5"""")).assertPixel(0xFF8080, 50, 50)
    }

    @Test
    fun nothing_moves_in_it() {
        val moving = svg("""width="20" height="20"""", """<rect width="20" height="20" fill="red"><animate attributeName="fill" to="blue" dur="1s" fill="freeze"/></rect>""")
        val document = SvgDocument.open(svg("""width="100" height="100"""", image(moving, """width="100" height="100"""")).encodeToByteArray())
        assertEquals(null, document.pages.single().motion)
        drawSvg(image(moving, """width="100" height="100"""")).assertPixel(red, 50, 50)
    }

    @Test
    fun a_filter_takes_an_svg_as_its_image() {
        val filter = """<filter id="f" x="0" y="0" width="1" height="1"><feImage href="${inBase64(halves)}"/></filter>"""
        val drawn = drawSvg("""$filter<rect width="100" height="100" filter="url(#f)"/>""")
        drawn.assertPixel(red, 25, 50)
        drawn.assertPixel(0x0000FF, 75, 50)
    }

    @Test
    fun images_inside_images_come_to_an_end() {
        var inner = halves
        repeat(3) { inner = svg("""width="20" height="20"""", image(inner, """width="20" height="20"""")) }
        drawSvg(image(inner, """width="100" height="100"""")).assertPixel(red, 25, 50)
        repeat(12) { inner = svg("""width="20" height="20"""", image(inner, """width="20" height="20"""")) }
        drawSvg(image(inner, """width="100" height="100"""")).assertPixel(white, 25, 50)
    }

    /**
     * The levels of an SVG count on from those of the image that it is in (#1412). A render of 32 levels takes up to
     * 384 KB of stack in a debug build of Kotlin/Native, and a secondary thread on Apple platforms has 512 KB.
     */
    @Test
    fun an_svg_inside_another_has_only_the_levels_that_are_left() {
        fun nested(levels: Int, body: String) = "<g>".repeat(levels) + body + "</g>".repeat(levels)
        val shape = """<rect width="20" height="20" fill="red"/>"""
        fun picture(levels: Int) = image(svg("""width="20" height="20"""", nested(levels, shape)), """width="100" height="100"""")
        drawSvg(nested(10, picture(15))).assertPixel(red, 50, 50)
        drawSvg(nested(10, picture(25))).assertPixel(white, 50, 50)
        drawSvg(picture(25)).assertPixel(red, 50, 50)
        val filter = """<filter id="f" x="0" y="0" width="1" height="1"><feImage href="${inBase64(svg("""width="20" height="20"""", nested(25, shape)))}"/></filter>"""
        drawSvg(filter + """<rect width="100" height="100" filter="url(#f)"/>""").assertPixel(red, 50, 50)
        drawSvg(filter + nested(10, """<rect width="100" height="100" filter="url(#f)"/>""")).assertPixel(white, 50, 50)
    }

    @Test
    fun the_words_and_links_of_the_svg_are_not_those_of_the_image_around_it() {
        val inner = svg("""width="100" height="50"""", """<a href="https://example.org/in"><text id="t" y="20">inside</text></a>""")
        val outer = svg("""width="100" height="100"""", """<a href="https://example.org/out">${image(inner, """width="100" height="50"""")}</a><text y="90">outside</text>""")
        val page = SvgDocument.open(outer.encodeToByteArray()).pages.single()
        assertEquals("outside", page.textContent()?.plainText?.trim())
        val link = page.hyperlinks.single()
        assertEquals("https://example.org/out", link.uri)
        assertTrue(link.rect.width in 99.0..101.0 && link.rect.height in 49.0..51.0, "${link.rect}")
    }

    @Test
    fun a_box_takes_the_size_of_the_svg() {
        val root = SvgImage.parse(svg("""width="100" height="100"""", image(halves, """id="i" x="5" y="6" width="40"""")).encodeToByteArray())!!
        val box = SvgGeometry(root.source).boundingBox(root.byId("i")!!)!!
        assertEquals(listOf(5.0, 6.0, 45.0, 46.0), listOf(box.left, box.bottom, box.right, box.top))
    }
}
