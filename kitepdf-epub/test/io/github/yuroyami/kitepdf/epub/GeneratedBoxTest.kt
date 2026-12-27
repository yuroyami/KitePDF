package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.epub.css.CssParser
import io.github.yuroyami.kitepdf.epub.css.Origin
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Boxes without text, generated ones above all: their heights, their margins, their pages and their place on the line. */
class GeneratedBoxTest {

    private fun layout(html: String, css: String = "", width: Double = 300.0): BlockBox {
        val rules = CssParser.parse("p,div{margin:0;line-height:20pt} $css", Origin.AUTHOR)
        val root = BoxBuilder(StyleResolver(rules, 12.0, width, refHeightPt = 500.0)) { it }.build(HtmlParser.parse(html))
        BoxLayout(maxImageHeight = 500.0).layout(root, width)
        return root
    }

    private fun LayoutBox.child(i: Int) = (this as BlockBox).children[i]

    private fun book(body: String) = EpubDocument.open(EpubFixtures.epub(body))

    @Test
    fun a_share_of_a_height_is_of_the_box_around() {
        val css = ".g::before{content:'';display:%s;height:100%%;width:4pt}"
        for (display in listOf("inline-block", "block")) {
            val rule = css.replace("%s", display).replace("%%", "%")
            assertTrue(layout("<div class='g'>a</div>", rule).child(0).borderBoxHeight < 40.0, "$display: auto in a box without a height")
            assertTrue(layout("<div class='g' style='height:60pt'>a</div>", rule).child(0).borderBoxHeight <= 81.0, "$display: of the 60 points")
        }
        val half = "<div style='height:50%'></div>"
        assertEquals(30.0, layout("<div style='height:60pt'>$half</div>").child(0).child(0).borderBoxHeight, 0.01)
        assertEquals(0.0, layout("<div>$half</div>").child(0).child(0).borderBoxHeight, 0.01)
        assertEquals(20.0, layout("<div style='height:80pt;max-height:40pt'>$half</div>").child(0).child(0).borderBoxHeight, 0.01)
        assertEquals(30.0, layout("<div style='height:60pt;display:flex'><div style='height:50%;width:9pt'></div></div>").child(0).child(0).borderBoxHeight, 0.01)
    }

    @Test
    fun the_clearfixes_of_books_take_no_room() {
        val body = "<div class='c'><p style='margin:10pt 0'>a</p></div><p style='margin:10pt 0'>b</p>"
        fun second(rule: String) = layout(body, ".c::after{$rule}").child(1).y
        // One margin of 10 points between the two paragraphs, or both when the box holds the first one in.
        assertEquals(40.0, second("content:'';display:block;height:0;clear:both;visibility:hidden"), 0.01)
        assertEquals(50.0, second("content:'.';display:block;height:0;clear:both;visibility:hidden"), 0.01)
        assertEquals(50.0, second("content:' ';display:table;clear:both"), 0.01)
    }

    @Test
    fun a_generated_box_that_is_not_displayed_is_no_flex_item() {
        val css = ".c{display:flex} .c::before{content:'';display:none}"
        assertEquals(1, (layout("<div class='c'><p>a</p></div>", css).child(0) as BlockBox).children.size)
    }

    @Test
    fun a_clear_without_a_float_on_its_side_does_nothing() {
        val html = "<div style='float:left;width:9pt;height:9pt'></div><div style='margin:-5pt 0 0;%s'><p style='margin:10pt 0 0'>a</p></div>"
        fun top(clear: String) = layout(html.replace("%s", clear)).child(1).child(0).y
        assertEquals(top(""), top("clear:right"), 0.01)
    }

    @Test
    fun the_sides_of_an_element_stay_with_its_text() {
        fun lines(html: String) = (layout("<p>$html</p>", width = 80.0).child(0).child(0) as TextBlockBox).lines.map { l -> l.runs.filter { it.glyphs.isNotEmpty() || it.opens.isNotEmpty() } }
        for (inner in listOf(" second", "<!-- c --> second", "<i></i> second", " <b> second</b>")) {
            val rows = lines("firstword <span style='padding:0 6pt'>$inner</span>")
            assertEquals(2, rows.size, inner)
            assertTrue(rows[0].none { it.opens.isNotEmpty() }, "$inner: no side is left on the first line")
            assertTrue(rows[1].any { it.opens.isNotEmpty() }, "$inner: the side is on the second")
        }
        // An empty element after the text hangs out of the line it is on.
        val whole = lines("firstwords <span style='padding:0 40pt'></span>")
        assertEquals(1, whole.size)
    }

    @Test
    fun a_block_without_text_breaks_the_page() {
        for (mark in listOf(
            "<div style='page-break-after:always'></div>", "<div style='page-break-before:always'></div>", "<hr style='page-break-after:always'/>",
            "<p style='page-break-before:always'></p>", "<div style='page-break-after:always'><div></div></div>",
        )) {
            val pages = book("<p>one</p>$mark<p>two</p>").pages
            assertEquals(2, pages.size, mark)
            assertTrue("one" in pages[0].textContent().plainText && "two" in pages[1].textContent().plainText, mark)
        }
        // No page is blank for it.
        assertEquals(1, book("<div style='page-break-before:always'></div><p>one</p>").pages.size)
        assertEquals(1, book("<p>one</p><div style='page-break-after:always'></div>").pages.size)
        val twice = "<div style='page-break-after:always'></div>"
        assertEquals(2, book("<p>one</p>$twice$twice<p>two</p>").pages.size)
    }

    @Test
    fun a_link_reaches_over_what_has_no_text() {
        val icon = "<style>.i::before{content:'';display:inline-block;width:20pt;height:10pt}</style>"
        val link = book("$icon<p>ab <a class='i' href='https://example.com/a'></a> cd</p>").pages[0].links.single().rect
        assertEquals(20.0, link.right - link.left, 0.01)
        fun width(html: String) = book("<p>ab $html cd</p>").pages[0].links.single().rect.let { it.right - it.left }
        assertEquals(16.0, width("<a style='padding:0 8pt' href='https://example.com/a'></a>"), 0.01)
    }

    @Test
    fun an_icon_without_text_ends_no_line_of_the_text() {
        val css = "<style>.i::after{content:'';display:inline-block;width:9pt;height:9pt}</style>"
        val text = book("$css<p>go to <a class='i' href='https://example.com/a'>the site</a>, please</p>").pages[0].textContent().plainText
        assertTrue("\n" !in text.trim() && text.startsWith("go to the site"), text)
    }

    @Test
    fun a_turned_card_shows_its_back() {
        fun colors(turn: String, style: String = "transform-style:preserve-3d;"): Set<String> {
            val face = "position:absolute;left:0;top:0;width:100px;height:100px;backface-visibility:hidden;"
            val page = book(
                "<div style='position:relative;width:100px;height:100px;${style}transform:$turn'><div style='$face;background:#f00'></div>" +
                    "<div style='$face;background:#00f;transform:rotateY(180deg)'></div></div><p>x</p>",
            ).pages[0]
            val canvas = KiteRasterCanvas(600, 800)
            canvas.clear(RgbColor.WHITE)
            page.renderTo(canvas, KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 800.0))
            val raster = canvas.toRaster()
            return (0 until 480_000).mapNotNull { at ->
                when (raster[at % 600, at / 600] and 0xFFFFFF) { 0xFF0000 -> "front"; 0x0000FF -> "back"; else -> null }
            }.toSet()
        }
        assertEquals(setOf("front"), colors("rotateY(0deg)"))
        assertEquals(setOf("back"), colors("rotateY(180deg)"))
        assertEquals(setOf("front"), colors("rotateY(180deg)", style = ""), "a flat box turns as one picture")
    }

    /** The red pixels of the first page of a book of 100 by 100 points without margins, as left, top, right and bottom in points. */
    private fun red(body: String, css: String = ""): List<Int> {
        val page = EpubDocument.open(
            EpubFixtures.epub("<style>body,p{margin:0;font-size:10pt;line-height:20pt} .r{background:#f00} $css</style>$body"),
            EpubSettings(pageWidth = 100.0, pageHeight = 100.0, margin = 0.0),
        ).pages[0]
        val canvas = KiteRasterCanvas(100, 100)
        canvas.clear(RgbColor.WHITE)
        page.renderTo(canvas, KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 100.0))
        val raster = canvas.toRaster()
        val at = (0 until 10_000).filter { raster[it % 100, it / 100] and 0xFFFFFF == 0xFF0000 }
        return if (at.isEmpty()) emptyList() else listOf(at.minOf { it % 100 }, at.minOf { it / 100 }, at.maxOf { it % 100 } + 1, at.maxOf { it / 100 } + 1)
    }

    @Test
    fun a_share_of_the_page_reaches_the_boxes_of_a_book() {
        val full = "html,body{height:100%}"
        val half = "<div class='r' style='height:50%'>&#160;</div>"
        assertEquals(listOf(0, 0, 100, 50), red(half, full))
        assertEquals(listOf(0, 0, 100, 20), red(half), "the body has no height")
        assertEquals(listOf(0, 40, 100, 60), red("<div style='height:100%;display:flex;align-items:center'><p class='r' style='width:100%'>&#160;</p></div>", full))
        assertEquals(
            listOf(0, 40, 100, 60),
            red("<table style='height:100%;width:100%;border-spacing:0'><tr><td style='vertical-align:middle;padding:0'><p class='r'>&#160;</p></td></tr></table>", full),
        )
        assertEquals(2, book("<style>$full</style><div style='height:100%'>a</div><div style='height:100%'>b</div>").pages.size)
    }

    @Test
    fun a_share_in_an_item_is_of_the_height_that_it_stretches_to() {
        val bar = "<div style='width:10pt'><div class='r' style='height:100%'></div></div>"
        val tall = "<div style='width:20pt;height:60pt'></div>"
        assertEquals(listOf(0, 0, 10, 60), red("<div style='display:flex'>$bar$tall</div>"))
        assertEquals(listOf(0, 0, 10, 60), red("<div style='display:grid;grid-template-columns:10pt 20pt'>$bar$tall</div>"))
        assertEquals(listOf(0, 0, 100, 20), red("<div style='display:flex;flex-direction:column;height:80pt'><div class='r' style='height:25%'></div></div>"))
        assertEquals(listOf(0, 0, 100, 20), red("<div style='display:grid;height:80pt'><div class='r' style='height:25%'></div></div>"))
        val row = "<table style='border-spacing:0;height:80pt'><tr><td style='padding:0;width:10pt'><div class='r' style='height:100%'></div></td></tr></table>"
        assertEquals(listOf(0, 0, 10, 80), red(row))
    }

    @Test
    fun an_inline_block_without_text_wraps_and_an_empty_element_hangs_out() {
        val button = "<p style='width:40pt'>aaaaaa <span class='r' style='display:inline-block;padding:0 10pt'><i style='padding:0 6pt'></i></span></p>"
        val (left, top) = red(button)
        assertTrue(left == 0 && top >= 15, "the box is on the second line: $left, $top")
        // In right-to-left text it hangs out on the left, and the text stays.
        val text = "<p dir='rtl' style='width:50pt;margin-left:40pt'><span style='display:inline-block;width:45pt;height:9pt;background:#f00'></span>%s</p>"
        assertEquals(red(text.replace("%s", "")), red(text.replace("%s", " <a href='#x' style='padding-right:12pt'></a>")))
    }

    @Test
    fun only_the_flow_of_the_page_breaks_it() {
        for (style in listOf("float:left", "position:absolute")) {
            assertEquals(1, book("<p>a</p><div style='$style;page-break-before:always'></div><p>b</p>").pages.size, style)
        }
        assertEquals(1, book("<p>a</p><p style='page-break-before:always'></p>").pages.size, "no blank page at the end")
        assertEquals(2, book("<p>a</p><div style='page-break-after:always;height:0;overflow:hidden'></div><p>b</p>").pages.size)
        assertEquals(2, book("<p>a</p><table style='page-break-after:always'></table><p>b</p>").pages.size)
    }

    @Test
    fun thousands_of_empty_elements_lay_out_in_one_go() {
        val many = "<p>" + "<span style='padding:0 1pt'></span>".repeat(20_000) + "</p>" + "<div style='page-break-after:always'></div>".repeat(20_000)
        assertEquals(1, book(many).pages.size)
    }
}
