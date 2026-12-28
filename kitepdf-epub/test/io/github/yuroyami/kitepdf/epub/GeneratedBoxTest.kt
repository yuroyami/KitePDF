package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.epub.css.CssParser
import io.github.yuroyami.kitepdf.epub.css.CssPosition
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

    /** The places of Chromium for the same boxes in pixels (#1472). */
    @Test
    fun a_box_moves_in_the_space_of_the_one_around_it() {
        fun turned(around: String, own: String) =
            red("<div style='padding:30pt;width:40pt;height:20pt;$around'><div class='r' style='width:40pt;height:20pt;$own'></div></div>")
        val space = "transform-style:preserve-3d;"
        fun assertAt(place: List<Int>, around: String, own: String) {
            val found = turned(around, own)
            assertTrue(found.size == place.size && found.zip(place).all { (a, b) -> kotlin.math.abs(a - b) <= 1 }, "$around | $own: $found, Chromium $place")
        }
        assertAt(emptyList(), "", "transform:scale3d(1,1,0)")
        assertAt(listOf(23, 30, 42, 50), "", "transform:rotateY(60deg);transform-origin:50% 50% 20pt")
        assertAt(listOf(30, 48, 70, 57), "", "transform:rotateX(60deg);transform-origin:0 0 20pt")
        assertAt(listOf(33, 30, 52, 50), "${space}transform:rotateY(60deg);transform-origin:0 0", "transform:translateZ(20pt)")
        assertAt(listOf(30, 16, 70, 35), "${space}transform:rotateX(45deg)", "transform:translateZ(20pt) rotateX(-45deg)")
        assertAt(listOf(15, 30, 35, 50), "transform:rotateY(60deg);transform-origin:0 0", "transform:translateZ(20pt)")
        assertAt(listOf(33, 30, 52, 50), "${space}transform:rotateY(60deg);transform-origin:0 0", "transform:translateZ(20pt);backface-visibility:hidden")
        // A box around it that stands on its edge or hides its back shows it all the same.
        assertAt(listOf(30, 30, 70, 50), "${space}transform:rotateY(90deg)", "transform:rotateY(-90deg)")
        assertAt(listOf(30, 30, 70, 50), "${space}transform:rotateY(180deg);backface-visibility:hidden", "transform:rotateY(180deg);backface-visibility:hidden")
        assertAt(emptyList(), "${space}transform:scaleZ(0)", "transform:rotateY(40deg)")
        assertAt(emptyList(), "${space}transform:rotateY(150deg)", "transform:translateZ(20pt);backface-visibility:hidden")
    }

    /** The places of Chromium (#1472). */
    @Test
    fun a_transform_with_a_crop_an_empty_box_and_an_absolute_child() {
        val child = "<div class='r' style='width:40pt;height:20pt;transform:translateX(-20pt)'></div>"
        assertEquals(listOf(0, 0, 20, 20), red("<div style='width:40pt;height:20pt;overflow:hidden'>$child</div>"), "the crop stays while the child moves")
        val inside = "<div class='r' style='position:absolute;left:10pt;top:10pt;width:30pt;height:20pt'></div>"
        assertEquals(listOf(20, 25, 50, 45), red("<div style='position:relative;height:0;transform:translate(10pt,15pt)'>$inside</div>"), "a box without height")
        assertEquals(listOf(40, 30, 70, 50), red("<p>x</p><div style='margin-left:30pt;height:40pt;transform:rotate(0deg)'>$inside</div>"), "a transformed box holds it")
    }

    /** The places of Chromium (CSS Flexbox 1, 4.5; #1472). */
    @Test
    fun an_item_of_a_column_shrinks_to_its_content() {
        fun places(vararg styles: String): List<List<Double>> {
            val items = styles.joinToString("") { "<div class='i' style='${it.substringBefore('|')}'>${it.substringAfter('|', "")}</div>" }
            val root = layoutOf("<div style='display:flex;flex-direction:column;height:80pt'>$items</div>", "div,p{margin:0;font-size:10pt;line-height:20pt}", width = 100.0)
            return root.all().filter { it.source?.attrs?.get("class") == "i" }.map { listOf(it.y, it.borderBoxHeight) }
        }
        val caption = "|two"
        assertEquals(listOf(listOf(0.0, 60.0), listOf(60.0, 20.0)), places("height:100%", caption))
        assertEquals(listOf(listOf(0.0, 60.0), listOf(60.0, 20.0)), places("height:100%|x", caption))
        assertEquals(listOf(listOf(0.0, 70.0), listOf(70.0, 20.0)), places("height:100%|<div style='height:70pt'></div>", caption))
        assertEquals(listOf(listOf(0.0, 60.0), listOf(60.0, 20.0)), places("height:100%|<div style='height:50%'></div>", caption), "with a share inside")
        assertEquals(listOf(listOf(0.0, 80.0), listOf(80.0, 20.0)), places("height:100%;flex-shrink:0", caption))
        assertEquals(listOf(listOf(0.0, 40.0), listOf(40.0, 40.0)), places("height:60pt", "height:60pt"))
        assertEquals(listOf(listOf(0.0, 30.0), listOf(30.0, 50.0)), places("height:60pt;flex-shrink:3", "height:60pt"))
        assertEquals(listOf(listOf(0.0, 50.0), listOf(50.0, 30.0)), places("height:60pt;padding:10pt 0", "height:60pt"))
        assertEquals(listOf(listOf(0.0, 75.0), listOf(75.0, 20.0)), places("height:100%;min-height:75pt", caption))
        val plate = "|<div style='width:20pt;height:40pt'></div>"
        for (style in listOf("display:flex;justify-content:center;align-items:center", "display:grid;place-items:center", "display:flex;flex-direction:column;justify-content:center")) {
            assertEquals(listOf(listOf(0.0, 60.0), listOf(60.0, 20.0)), places("height:100%;$style$plate", caption), style)
        }
        assertEquals(listOf(listOf(0.0, 60.0), listOf(60.0, 20.0)), places("height:100%;display:grid", caption), "an empty grid")
        val nested = "height:30pt;display:flex;flex-direction:column|<div style='height:120pt;flex-shrink:.4'>x</div><p>p</p>"
        val (first, second) = places(nested, caption)
        assertTrue(second[0] >= first[0] + first[1] - 1e-6, "what follows a nested column comes after it: $first $second")
    }

    /** A clip cuts an absolute box only when that counts its place from the clip or from a box in it (CSS 2.1, 11.1.1; #1472). */
    @Test
    fun a_clip_leaves_alone_the_absolute_boxes_that_it_does_not_hold() {
        val mark = "<span class='r' style='position:absolute;left:60pt;top:10pt;width:20pt;height:10pt'></span>"
        assertEquals(listOf(60, 10, 80, 20), red("<div style='width:40pt;overflow:hidden'><p>ab $mark</p></div>"))
        assertEquals(emptyList(), red("<div style='position:relative;width:40pt;overflow:hidden'><p>ab $mark</p></div>"))
        assertEquals(listOf(60, 10, 80, 20), red("<div style='position:relative'><div style='width:40pt;overflow:hidden'><div>$mark</div></div></div>"))
    }

    /** Each level asked for all the ones around it, which doubled the time of the page with each. The parser goes no deeper. */
    @Test
    fun a_deep_nest_in_one_space_paints() {
        val nest = "<div style='transform:rotateY(2deg);transform-style:preserve-3d'>".repeat(30) + "<div class='r' style='height:20pt'></div>" + "</div>".repeat(30)
        val found = red(nest)
        // Half as wide at 60 degrees, with an edge on the border of a pixel.
        assertTrue(found.zip(listOf(25, 0, 75, 20)).count { (a, b) -> kotlin.math.abs(a - b) <= 1 } == 4, "$found")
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

    @Test
    fun items_nested_in_items_do_not_double_the_layout() {
        val text = "<p>" + "word ".repeat(400) + "</p>"
        val shapes = listOf(
            "<div style='width:100%'><div style='display:flex;height:100%'>" to "</div></div>",
            "<div style='width:100%'><div style='display:grid;height:100%'>" to "</div></div>",
            "<div style='width:100%'><table style='height:100%;border-spacing:0'><tr><td style='padding:0'>" to "</td></tr></table></div>",
            "<div style='display:flex;width:100%'>" to "</div>",
            "<div style='display:grid;min-height:50%'>" to "</div>",
        )
        for ((open, close) in shapes) {
            fun blocks(depth: Int): Int {
                val body = "<div style='display:flex;height:300px'>" + open.repeat(depth) + text + close.repeat(depth) + "</div>"
                val root = BoxBuilder(StyleResolver(emptyList(), 10.0, 100.0, refHeightPt = 100.0)) { it }.build(HtmlParser.parse("<html><body>$body</body></html>"))
                val layout = BoxLayout()
                layout.layout(root, 100.0, 100.0)
                return layout.textBlockLayouts
            }
            assertTrue(blocks(12) <= 8, "$open lays the text out ${blocks(12)} times")
        }
    }

    @Test
    fun every_row_of_a_long_chapter_stretches() {
        val row = "<div style='display:flex'><div style='width:10pt'><div class='r' style='height:100%'></div></div><p>a</p></div>"
        val doc = EpubDocument.open(
            EpubFixtures.epub("<style>body,p{margin:0;font-size:10pt;line-height:20pt} .r{background:#f00}</style>" + row.repeat(2_300)),
            EpubSettings(pageWidth = 100.0, pageHeight = 100.0, margin = 0.0),
        )
        val canvas = KiteRasterCanvas(100, 100)
        canvas.clear(RgbColor.WHITE)
        doc.pages.last().renderTo(canvas, KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 100.0))
        assertEquals(0xFF0000, canvas.toRaster()[5, 5] and 0xFFFFFF)
    }

    @Test
    fun a_table_gives_its_height_to_its_rows_as_browsers_do() {
        fun first(table: String, row: String, cell: String = "", after: String = "<tr><td>b</td></tr>") =
            red("<table style='border-spacing:0;width:100%;$table'><tr $row><td class='r' $cell>a</td></tr>$after</table>", "td{padding:0}").let { it[3] - it[1] }
        assertEquals(60, first("height:80pt", "style='height:100%'"), "what the other row leaves")
        assertEquals(30, first("height:80pt", "", "style='height:30pt'"))
        assertEquals(30, first("height:80pt", "", "height='40'"))
        assertEquals(30, first("", "height='40'"))
        assertEquals(60, first("height:80pt", "", "height='100%'"))
        assertEquals(40, first("height:80pt", ""))
        assertEquals(20, red("<table style='border-spacing:0;height:80pt'><thead><tr><td class='r'>h</td></tr></thead><tbody><tr><td>b</td></tr></tbody></table>", "td{padding:0}").let { it[3] - it[1] })
        val cover = "<table style='height:100%;border-spacing:0'><tr style='height:100%'><td>title</td></tr><tr><td>foot</td></tr></table>"
        assertEquals(1, book("<style>html,body{height:100%;margin:0} td{padding:0}</style>$cover").pages.size)
    }

    @Test
    fun a_cell_centres_what_has_a_share_of_its_height() {
        val css = "html,body{height:100%} td{padding:0;vertical-align:middle}"
        assertEquals(listOf(40, 60), red("<table style='height:100%;width:100%;border-spacing:0'><tr><td><p class='r' style='max-height:100%'>&#160;</p></td></tr></table>", css).let { listOf(it[1], it[3]) })
        assertEquals(listOf(40, 60), red("<table style='border-spacing:0'><tr><td style='height:100pt'><p class='r'>&#160;</p></td></tr></table>", css).let { listOf(it[1], it[3]) })
        assertEquals(listOf(40, 60), red("<div style='display:table-cell;height:100vh;vertical-align:middle'><p class='r'>&#160;</p></div>").let { listOf(it[1], it[3]) })
    }

    @Test
    fun items_share_out_a_minimum_height_and_auto_margins() {
        val p = "<p class='r' style='width:20pt'>&#160;</p>"
        val middle = listOf(40, 40, 60, 60)
        assertEquals(middle, red("<div style='min-height:100vh;display:flex;align-items:center;justify-content:center'>$p</div>"))
        assertEquals(middle, red("<div style='min-height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center'>$p</div>"))
        assertEquals(middle, red("<div style='min-height:100vh;display:grid;align-items:center;justify-items:center'>$p</div>"))
        for (display in listOf("flex", "flex;flex-direction:column", "grid")) {
            assertEquals(middle, red("<div style='height:100pt;display:$display'><p class='r' style='width:20pt;margin:auto'>&#160;</p></div>"), display)
        }
        assertEquals(listOf(80, 100), red("<div style='height:100pt;display:flex;flex-direction:column'><p>a</p><p class='r' style='margin-top:auto'>&#160;</p></div>").let { listOf(it[1], it[3]) })
    }

    /** The height that the content of a box makes it grow to is not the one that a share counts from. */
    @Test
    fun a_share_keeps_to_the_height_that_the_style_gives() {
        val share = "<div style='height:100%'></div><p>cap</p>"
        val column = layout("<div style='display:flex;flex-direction:column;height:140pt'><div style='height:60pt'>$share</div><p>two</p></div>").child(0)
        assertEquals(60.0, column.child(0).child(0).borderBoxHeight, 0.01)
        assertEquals(80.0, column.child(1).y, 0.01)
        val flexed = layout("<div style='display:flex;flex-direction:column;height:140pt'><div style='height:60pt;flex-grow:1'>$share</div><p>two</p></div>").child(0)
        assertEquals(120.0, flexed.child(0).child(0).borderBoxHeight, 0.01)
        // Of a column with only a minimum height, there is none.
        val open = layout("<div style='display:flex;flex-direction:column;min-height:140pt'><div style='flex:1'>$share</div><p>two</p></div>").child(0)
        assertEquals(0.0, open.child(0).child(0).borderBoxHeight, 0.01)
        assertEquals(120.0, open.child(0).borderBoxHeight, 0.01)
    }

    @Test
    fun a_row_takes_its_own_height_before_a_cell_over_two_rows_does() {
        val table = layout("<table cellspacing='0' cellpadding='0'><tr height='50'><td rowspan='2'><div style='height:80pt'></div></td><td>x</td></tr><tr><td>y</td></tr></table>").child(0) as TableBox
        assertEquals(80.0, table.borderBoxHeight, 0.01)
    }

    /** The boxes at the bottom of a cell and of an item follow the height that these get, wherever they are in the text. */
    @Test
    fun an_absolute_box_follows_the_height_of_its_cell_or_item() {
        fun mark(root: LayoutBox): LayoutBox? {
            if (root !is TextBlockBox && root.style.position == CssPosition.ABSOLUTE) return root
            return when (root) {
                is BlockBox -> root.children.firstNotNullOfOrNull(::mark)
                is TableBox -> root.rows.flatMap { it.cells }.firstNotNullOfOrNull(::mark)
                is TextBlockBox -> root.lines.flatMap { it.asides }.firstNotNullOfOrNull { mark(it.box) }
                else -> null
            }
        }
        val tall = "<div style='height:100pt'></div>"
        for (insets in listOf("bottom:0", "top:0", "top:0;bottom:0")) {
            val x = "<p>ab</p><div><div style='position:absolute;right:0;height:HEIGHT;$insets'></div></div>".replace("height:HEIGHT;", if (";" in insets) "" else "height:20pt;")
            val item = layout("<div style='display:flex'><div style='position:relative;width:50pt'>$x</div>$tall</div>")
            val cell = layout("<table cellspacing='0' cellpadding='0'><tr><td style='position:relative;vertical-align:middle'>$x</td><td>$tall</td></tr></table>")
            for (root in listOf(item, cell)) {
                val box = mark(root)!!
                assertEquals(if (insets == "bottom:0") 80.0 else 0.0, box.y, 0.01, insets)
                assertEquals(if (";" in insets) 100.0 else 20.0, box.borderBoxHeight, 0.01, insets)
            }
        }
    }

    @Test
    fun the_place_shorthands_centre_a_title_page() {
        for (css in listOf("display:grid;place-items:center", "display:grid;place-items:safe center unsafe center", "display:flex;place-content:center;align-items:center")) {
            val title = layout("<div style='height:120pt;$css'><div style='width:100pt;height:20pt'></div></div>").child(0).child(0)
            assertEquals(100.0 to 50.0, title.x to title.y, css)
        }
        val own = layout("<div style='height:120pt;display:grid'><div style='width:100pt;height:20pt;place-self:end center'></div></div>").child(0).child(0)
        assertEquals(100.0 to 100.0, own.x to own.y)
        val wrong = layout("<div style='height:120pt;display:grid;place-items:center middle'><div style='width:100pt;height:20pt'></div></div>").child(0).child(0)
        assertEquals(0.0 to 0.0, wrong.x to wrong.y)
    }

    @Test
    fun lines_of_items_keep_to_their_limits_and_sides() {
        val capped = layout("<div style='display:flex;height:120pt'><div style='max-height:50pt'>a</div></div>").child(0).child(0)
        assertEquals(50.0, capped.borderBoxHeight, 0.01)
        fun y(css: String) = layout("<div style='display:flex;height:120pt;$css'><div style='height:20pt;width:200pt'></div><div style='height:20pt;width:200pt'></div></div>").child(0).child(0).y
        assertEquals(40.0, y("flex-wrap:wrap;align-content:center"), 0.01)
        assertEquals(100.0, y("flex-wrap:wrap-reverse;align-content:flex-start"), 0.01)
        assertEquals(20.0, y("flex-wrap:wrap-reverse;align-content:flex-end"), 0.01)
        val one = layout("<div style='display:flex;height:120pt;flex-wrap:wrap;align-content:center'><div style='height:20pt;width:20pt'></div></div>").child(0).child(0)
        assertEquals(50.0, one.y, 0.01)
    }

    @Test
    fun the_side_words_of_align_content_do_not_turn_around() {
        fun y(css: String) = layout("<div style='display:flex;height:120pt;flex-wrap:wrap-reverse;align-items:start;align-content:$css'><div style='height:20pt;width:20pt'></div></div>").child(0).child(0).y
        assertEquals(listOf(0.0, 100.0, 100.0, 0.0), listOf("start", "end", "flex-start", "flex-end").map(::y))
    }

    @Test
    fun a_share_in_an_item_without_a_basis_is_of_the_height_that_the_item_gets() {
        // The content is higher than the share of the item, which has a basis of 0.
        val high = "<div style='height:100%'><div style='height:70pt'></div></div><div style='height:20pt'></div>"
        for (basis in listOf("flex:1", "flex:1 1 0", "flex:1 1 0%")) {
            val item = layout("<div style='display:flex;flex-direction:column;height:80pt'><div style='$basis'>$high</div><div style='height:30pt'></div></div>").child(0).child(0)
            assertTrue(item.child(0).borderBoxHeight >= 70.0, "$basis: ${item.child(0).borderBoxHeight}")
        }
        // An item with a basis of its own has a height in a column that only has a least one.
        for (css in listOf("flex:1 0 40pt", "height:40pt;flex-grow:1")) {
            val item = layout("<div style='display:flex;flex-direction:column;min-height:100pt'><div style='$css'><div style='height:100%'></div></div></div>").child(0).child(0)
            assertEquals(100.0 to 100.0, item.borderBoxHeight to item.child(0).borderBoxHeight, css)
        }
        // One with a basis of 0 has none, whatever its height is.
        for (css in listOf("flex:1;height:60pt", "flex:1 1 0%;height:60pt")) {
            val item = layout("<div style='display:flex;flex-direction:column;min-height:100pt'><div style='$css'><div style='height:100%'>x</div></div></div>").child(0).child(0)
            assertEquals(20.0, item.child(0).borderBoxHeight, 0.01, css)
        }
    }

    @Test
    fun a_picture_in_an_item_without_a_basis_is_drawn() {
        val svg = "<svg xmlns='http://www.w3.org/2000/svg' width='100pt' height='200pt' viewBox='0 0 10 20' style='max-height:100%;display:block'><rect width='10' height='20'/></svg>"
        val root = layout("<div style='display:flex;flex-direction:column;height:100pt'><div style='flex:1'>$svg</div><p>two</p></div>")
        fun picture(b: LayoutBox): ImageBox? = b as? ImageBox ?: (b as? BlockBox)?.children?.firstNotNullOfOrNull(::picture)
        assertTrue(picture(root)!!.borderBoxHeight > 50.0, "${picture(root)!!.borderBoxHeight}")
        // In a column with only a least height the picture keeps to the height of its item, and covers nothing below.
        val open = layout("<div style='display:flex;flex-direction:column;min-height:100pt'><div style='flex:1;height:60pt'>${svg.replace("max-height", "height")}</div><p>two</p></div>")
        assertEquals(60.0, picture(open)!!.borderBoxHeight, 0.01)
    }

    @Test
    fun a_share_of_a_width_is_of_the_container_of_the_items() {
        val half = "<div style='width:50%;padding-left:10%;box-sizing:border-box'>a</div>"
        val row = layout("<div style='margin:0 50pt;display:flex;flex-wrap:wrap'>$half$half</div>").child(0)
        assertEquals(listOf(50.0 to 0.0, 150.0 to 0.0), listOf(0, 1).map { row.child(it).x to row.child(it).y })
        assertEquals(listOf(100.0, 100.0), listOf(0, 1).map { row.child(it).borderBoxWidth })
        assertEquals(70.0, row.child(0).child(0).x, 0.01)
        val column = layout("<div style='margin:0 50pt;display:flex;flex-direction:column'><div style='width:50%;margin-left:10%'>a</div></div>").child(0).child(0)
        assertEquals(70.0 to 100.0, column.x to column.borderBoxWidth)
        val grid = layout("<div style='margin:0 50pt;display:grid;grid-template-columns:1fr 1fr'><p>a</p><div style='width:50%;margin-left:10%'>b</div></div>").child(0).child(1)
        assertEquals(160.0 to 50.0, grid.x to grid.borderBoxWidth)
        val table = layout("<div style='margin:0 50pt;display:flex'><table cellspacing='0' cellpadding='0' style='width:50%'><tr><td>a</td></tr></table></div>").child(0).child(0)
        assertEquals(100.0, table.borderBoxWidth, 0.01)
    }

    @Test
    fun a_grid_column_takes_its_width_from_an_item_with_a_share_of_it() {
        val half = layout("<div style='display:grid;grid-template-columns:auto 1fr'><div style='width:50%'>aaaaaaaaaa</div><p>b</p></div>").child(0)
        val word = layout("<div style='display:grid;grid-template-columns:auto 1fr'><div>aaaaaaaaaa</div><p>b</p></div>").child(0)
        assertEquals(word.child(1).x, half.child(1).x, 0.01, "the column is as wide as the word")
        assertEquals(word.child(0).borderBoxWidth / 2, half.child(0).borderBoxWidth, 0.01)
        val padded = layout("<div style='margin:0 50pt;display:grid;grid-template-columns:1fr 1fr'><table style='padding:10%'><tr><td>a</td></tr></table><p>b</p></div>").child(0)
        assertEquals(150.0, padded.child(1).x, 0.01, "a padding in percent makes no column wider")
        // A table never goes below its longest word.
        val table = "<table cellspacing='0' cellpadding='0' style='width:%s'><tr><td>aaaaaaaaaa</td></tr></table>"
        for ((columns, width) in listOf("min-content 1fr" to "100%", "150pt 1fr" to "10%")) {
            val grid = layout("<div style='display:grid;grid-template-columns:$columns'>${table.replace("%s", width)}<p>b</p></div>").child(0)
            assertTrue(grid.child(0).borderBoxWidth >= word.child(0).borderBoxWidth - 1.0, "$columns, $width: ${grid.child(0).borderBoxWidth}")
            assertTrue(grid.child(1).x >= grid.child(0).borderBoxWidth - 0.01, "$columns, $width")
        }
    }

    @Test
    fun an_item_that_places_its_own_items_uses_the_height_that_it_stretches_to() {
        val tall = "<div style='width:20pt;height:60pt'></div>"
        assertEquals(listOf(0, 20, 20, 40), red("<div style='display:flex'><div style='display:flex;align-items:center'><p class='r' style='width:20pt'>&#160;</p></div>$tall</div>"))
        assertEquals(listOf(0, 0, 20, 60), red("<div style='display:flex'><div style='position:relative;width:20pt'><div class='r' style='position:absolute;top:0;bottom:0;width:20pt'></div></div>$tall</div>"))
    }

    @Test
    fun empty_elements_stay_on_the_line_when_the_one_around_them_ends() {
        // The break is after the empty elements, so the second line starts at the edge.
        val body = "<p style='width:40pt'>aaaa <a style='padding:0 2pt'><i style='padding:0 2pt'></i><i style='padding:0 2pt'></i></a><b class='r'>aaaaaa</b></p>"
        val (left, top) = red(body)
        assertTrue(left == 0 && top >= 20, "$left, $top")
    }
}
