package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.epub.css.CssParser
import io.github.yuroyami.kitepdf.epub.css.CssPosition
import io.github.yuroyami.kitepdf.epub.css.Origin
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The margin, border and padding of an inline element take room before its first character and after its
 * last (CSS 2.1, 9.4.2 and 10.3.1; #1466), and its background and border paint around that. The places
 * are those of Chromium, whose serif has the widths of the standard font here.
 */
class InlineSidesTest {

    private class Placed(val texts: Map<String, Double>, val boxes: List<PlacedRun>, val lines: List<PositionedLine>)

    private fun place(html: String, width: Double = 300.0, dir: String = "ltr"): Placed {
        val root = BoxBuilder(StyleResolver(CssParser.parse("body, p, div { margin: 0; line-height: 15pt }", Origin.AUTHOR), 12.0, width, refHeightPt = 500.0)) { it }
            .build(HtmlParser.parse("<body><div dir='$dir'>$html</div></body>"))
        BoxLayout(maxImageHeight = 10_000.0).layout(root, width)
        val lines = ArrayList<PositionedLine>()
        fun walk(b: LayoutBox) {
            when (b) {
                is TextBlockBox -> { lines += b.lines; b.lines.forEach { line -> line.blocks.forEach(::walk) } }
                is BlockBox -> b.children.forEach(::walk)
                is TableBox -> b.rows.forEach { row -> row.cells.forEach(::walk) }
                else -> {}
            }
        }
        walk(root)
        val runs = lines.flatMap { it.runs }
        return Placed(runs.filter { it.glyphs.isNotEmpty() }.associate { r -> r.glyphs.joinToString("") { it.text } to r.x }, runs.filter { it.box != null }, lines)
    }

    private fun Placed.check(vararg texts: Pair<String, Double>, boxes: List<Pair<Double, Double>>) {
        for ((text, x) in texts) assertEquals(x, this.texts[text] ?: error("no $text among ${this.texts}"), 0.06, text)
        assertEquals(boxes.size, this.boxes.size, "boxes")
        for ((box, at) in this.boxes.zip(boxes)) {
            assertEquals(at.first, box.x, 0.06, "left of a box")
            assertEquals(at.second, box.x + box.paintWidth, 0.06, "right of a box")
        }
    }

    @Test
    fun the_padding_stands_before_and_after_the_text() {
        place("<p><span style='padding:0 6pt;background:lime'>text</span>more</p>").check("text" to 6.0, "more" to 30.0, boxes = listOf(0.0 to 30.0))
        // The spaces are outside or inside of the padding, and the text stands in the same places.
        for (inner in listOf("text", " text")) {
            place("<p>one <span style='padding:0 6pt;background:lime'>$inner</span> more</p>").check("text" to 26.33, "more" to 53.33, boxes = listOf(20.33 to 50.33))
        }
        // No box paints when there is nothing to paint.
        place("<p><span style='padding:0 6pt'>text</span>more</p>").check("text" to 6.0, "more" to 30.0, boxes = emptyList())
        place("<p>a<span style='padding:0 5%;background:lime'>b</span>c</p>").check("b" to 20.33, "c" to 41.33, boxes = listOf(5.33 to 41.33))
        place("<p>a <span style='padding:0 3pt;background:lime'>&#160;b&#160;</span> c</p>").check("b" to 14.33, "c" to 29.33, boxes = listOf(8.33 to 26.33))
    }

    @Test
    fun a_box_holds_the_spaces_at_its_edges_and_not_its_margin() {
        val lime = "background:lime"
        place("<p><span style='margin-right:20pt;$lime'>ab </span>cd</p>").check("cd" to 34.33, boxes = listOf(0.0 to 14.33))
        place("<p>ab<span style='margin-left:20pt;$lime'> cd</span></p>").check("cd" to 34.33, boxes = listOf(31.33 to 45.66))
        place("<p>ab<span style='margin:0 5pt;padding:0 3pt;$lime'> <b style='font-weight:normal;margin:0 7pt'>cd </b></span>ef</p>")
            .check("cd" to 29.33, boxes = listOf(16.33 to 53.66))
        // A space at the end of the line goes away, unless `white-space` keeps it.
        place("<p>ab <span style='$lime'>cd </span></p>").check("cd" to 14.33, boxes = listOf(14.33 to 25.66))
        place("<p style='white-space:pre-wrap'>ab<span style='$lime'>cd  </span></p>").check(boxes = listOf(11.33 to 28.66))
        place("<pre style='font-family:serif;font-size:12pt'><span style='$lime'>ab   </span>\ncd</pre>").check(boxes = listOf(0.0 to 20.33))
        place("<p style='white-space:pre-wrap'><span style='$lime'>    </span></p>").check(boxes = listOf(0.0 to 12.0))
        // The space that ends the text in the element is at its right here, and at the end of the line.
        val turned = place("<p><span style='direction:rtl;unicode-bidi:embed'><span style='direction:ltr;unicode-bidi:embed;$lime'>ell </span>\u05D0\u05D1</span></p>")
        assertEquals(15.0, turned.boxes.single().paintWidth, 0.06)
    }

    @Test
    fun a_border_and_a_negative_margin_count_too() {
        val placed = place("<p>a<span style='margin:0 3pt 0 -4pt;border:3pt solid red;padding:1pt 5pt 2pt 7pt;background:lime'>bcd</span>e</p>")
        placed.check("bcd" to 11.33, "e" to 39.65, boxes = listOf(1.33 to 36.65))
        // The box is as high as the font, the padding and the border, and the line is no higher for it.
        assertEquals(12.0 + 3.0 + 6.0, placed.boxes.single().boxHeight, 1e-6)
        assertEquals(-(2.4 + 2.0 + 3.0), placed.boxes.single().boxBottom, 1e-6)
        assertEquals(15.0, placed.lines.single().height, 1e-6)
    }

    @Test
    fun elements_in_one_another_add_their_sides() {
        place("<p>a <span style='padding:0 4pt;background:lime'>b <i style='padding:0 5pt;border-left:3pt solid red;background:aqua'>c d</i> e</span> f</p>")
            .check("b" to 12.33, "c" to 29.33, "e" to 51.65, "f" to 63.98, boxes = listOf(8.33 to 60.98, 21.33 to 48.65))
        place("<p><span style='padding:0 4pt;background:lime'><i style='padding:0 5pt;background:aqua'>c</i></span>f</p>")
            .check("c" to 9.0, "f" to 23.33, boxes = listOf(0.0 to 23.33, 4.0 to 19.33))
        // An inline-block in an element, with an element in it.
        place("<p>a <span style='padding:0 5pt;background:lime'><i style='display:inline-block;padding:0 3pt;background:aqua'>x <u style='padding:0 2pt;background:red'>y</u></i> z</span> b</p>")
            .check("x" to 16.33, "y" to 26.65, "z" to 39.98, "b" to 53.31, boxes = listOf(8.33 to 50.31, 13.33 to 36.98, 24.65 to 33.98))
    }

    @Test
    fun over_two_lines_each_side_stands_once() {
        val placed = place("<p>one two <span style='padding:0 10pt;border:1pt solid red;background:lime'>three four five six</span> seven eight</p>", width = 60.0)
        placed.check("three" to 11.0, "four" to 38.0, "five" to 0.0, "six" to 21.66, "seven" to 0.0, boxes = listOf(0.0 to 57.98, 0.0 to 46.67))
        assertEquals(listOf(true to false, false to true), placed.boxes.map { it.boxLeft to it.boxRight })
        place("<p>one <span style='margin-left:-8pt;margin-right:12pt;background:lime'>two three four</span> five six</p>", width = 60.0)
            .check("two" to 12.33, "four" to 0.0, "five" to 35.0, "six" to 0.0, boxes = listOf(12.33 to 57.3, 0.0 to 20.0))
        val vertical = place("<div style='box-sizing:border-box'><p><span style='padding:0 9pt;background:lime'>one<br/>two</span></p></div>")
        vertical.check("one" to 9.0, "two" to 0.0, boxes = listOf(0.0 to 26.33, 0.0 to 27.0))
    }

    @Test
    fun from_right_to_left_the_sides_change_places() {
        val sides = "padding:0 6pt 0 2pt;background:lime"
        place("<p><span style='$sides'>text</span>more</p>", dir = "rtl").check("text" to 251.34, "more" to 275.34, boxes = listOf(249.34 to 275.34))
        val hebrew = place("<p><span style='$sides'>אבג</span>דהו</p>", dir = "rtl")
        val box = hebrew.boxes.single()
        val text = hebrew.lines.single().runs.first { r -> r.glyphs.any { it.text == "א" } }
        assertEquals(300.0, box.x + box.paintWidth, 1e-6)
        assertEquals(294.0, text.x + text.paintWidth, 1e-6, "6 points at the right, where the text starts")
        assertEquals(text.x - 2.0, box.x, 1e-6)
        // The left side is at the left also where the text in it runs the other way, or the element does.
        for (inner in listOf("<span style='padding:0 9pt 0 4pt;background:lime'>אבג</span>", "<span dir='rtl' style='padding:0 9pt 0 4pt;background:lime'>def</span>", "<span style='display:inline-block;padding:0 9pt 0 4pt;background:lime'>אבג</span>")) {
            val placed = place("<p>abc $inner z</p>")
            val b = placed.boxes.single()
            val own = placed.lines.single().runs.filter { it.box == null && it.x >= b.x && it.x < b.x + b.paintWidth }
            assertEquals(b.x + 4.0, own.minOf { it.x }, 1e-6, inner)
            assertEquals(b.x + b.paintWidth - 9.0, own.maxOf { it.x + it.paintWidth }, 1e-6, inner)
        }
        // Over two lines the right side is on the first one.
        val two = place("<p><span style='padding:0 9pt 0 4pt;background:lime'>אבגד הוז חטי כלמ</span></p>", width = 60.0, dir = "rtl").boxes
        assertEquals(listOf(false to true, true to false), two.map { it.boxLeft to it.boxRight })
    }

    @Test
    fun a_block_inside_the_element_divides_it() {
        val placed = place("a <span style='padding:0 5pt;background:lime'>b<div>block</div>c</span> d")
        placed.check("b" to 13.33, "block" to 0.0, "c" to 0.0, "d" to 13.33, boxes = listOf(8.33 to 19.33, 0.0 to 10.33))
        place("a <span style='padding:0 5pt;background:lime'><div>block</div>c</span> d").check("c" to 0.0, "d" to 13.33, boxes = listOf(0.0 to 10.33))
    }

    @Test
    fun the_box_of_the_element_follows_its_text() {
        place("<p>a <span style='position:relative;left:7pt;padding:0 3pt;background:lime'>b</span> c</p>")
            .check("b" to 18.33, "c" to 23.33, boxes = listOf(15.33 to 27.33))
        val raised = place("<p>a<sup style='padding:0 3pt;background:lime'>b</sup>c</p>")
        assertEquals(raised.lines.single().runs.first { r -> r.glyphs.any { it.text == "b" } }.baselineShift, raised.boxes.single().baselineShift, 1e-9)
        assertTrue(raised.boxes.single().baselineShift > 0.0)
    }

    @Test
    fun an_absolute_box_stands_inside_or_outside_of_the_sides() {
        fun at(html: String, dir: String = "ltr"): Double {
            val root = BoxBuilder(StyleResolver(CssParser.parse("body, p { margin: 0 }", Origin.AUTHOR), 12.0, 300.0, refHeightPt = 500.0)) { it }
                .build(HtmlParser.parse("<body dir='$dir'><p>${html.replace("BOX", "<b style='position:absolute'>x</b>")}</p></body>"))
            BoxLayout(maxImageHeight = 10_000.0).layout(root, 300.0)
            val found = ArrayList<Double>()
            fun walk(b: LayoutBox) {
                if (b.style.position == CssPosition.ABSOLUTE) found += if (dir == "ltr") b.x else 300.0 - b.x - b.borderBoxWidth
                when (b) {
                    is BlockBox -> b.children.forEach(::walk)
                    is TextBlockBox -> b.runs.mapNotNull { it.aside }.forEach(::walk)
                    else -> {}
                }
            }
            walk(root)
            return found.distinct().single()
        }
        val pad = "<span style='padding:0 6pt'>"
        for ((html, x) in listOf(
            "${pad}text</span>BOX" to 30.0, "${pad}text</span>BOXtext" to 30.0, "${pad}textBOX</span>text" to 24.0, "BOX${pad}text</span>" to 0.0,
            "${pad}BOXtext</span>" to 6.0, "text ${pad}BOXtext</span>" to 27.0, "text ${pad}<i>text</i>BOX</span>" to 44.33, "text ${pad}text</span>BOX" to 51.0,
        )) assertEquals(x, at(html), 0.06, html)
        for ((html, x) in listOf("${pad}text</span>BOX" to 30.0, "BOX${pad}text</span>" to 0.0, "${pad}BOXtext</span>" to 6.0)) assertEquals(x, at(html, "rtl"), 0.06, "from right to left $html")
    }

    @Test
    fun a_box_as_wide_as_its_content_has_room_for_the_sides() {
        for (style in listOf("float:left", "display:inline-block", "display:table-cell")) {
            for (inner in listOf("text", "te<img src='x' alt='xt'/>", "<i style='padding:0 6pt'>t</i>ext")) {
                val placed = place("<div style='$style'><span style='padding:0 60pt'>$inner</span></div>")
                assertEquals(1, placed.lines.count { l -> l.runs.any { it.glyphs.isNotEmpty() } }, "$style $inner")
            }
        }
    }

    @Test
    fun a_link_reaches_over_its_padding_and_border() {
        fun links(style: String, inner: String = "cd", dir: String = "ltr"): List<Pair<Double, Double>> = EpubDocument.open(
            EpubFixtures.epub("<style>body,p{margin:0;font:12pt serif}</style><p dir='$dir'>ab<a href='https://e.com/' style='$style'>$inner</a>ef</p>"),
            EpubSettings(pageWidth = 300.0, pageHeight = 200.0, margin = 0.0),
        ).pages[0].links.map { it.rect.left to it.rect.right }
        fun check(expected: Pair<Double, Double>, links: List<Pair<Double, Double>>) {
            assertEquals(1, links.size)
            assertEquals(expected.first, links[0].first, 0.06)
            assertEquals(expected.second, links[0].second, 0.06)
        }
        check(11.33 to 22.66, links(""))
        check(11.33 to 58.66, links("padding:0 15pt;border:3pt solid red"))
        // The margin of the link is outside it, and that of an element in it is inside.
        check(16.33 to 41.66, links("margin:0 5pt;padding:0 4pt 0 10pt"))
        check(16.33 to 47.66, links("margin:0 5pt", "<b style='font-weight:normal;margin:0 9pt 0 11pt'>cd</b>"))
        check(11.33 to 52.66, links("display:inline-block;padding:0 15pt"))
    }
}
