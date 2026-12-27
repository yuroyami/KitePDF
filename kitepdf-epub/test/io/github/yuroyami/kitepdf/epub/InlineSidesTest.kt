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
        val root = BoxBuilder(StyleResolver(CssParser.parse("body, p, div { margin: 0; line-height: 15pt } .gap::before { content: ''; margin-right: 12pt }", Origin.AUTHOR), 12.0, width, refHeightPt = 500.0)) { it }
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

    /**
     * `box-decoration-break: clone`: each line of the element has both of its sides, and keeps room for the end one (#1469).
     * The places are those of Chromium 159 with its feature BoxDecorationBreakCloneLineBreaking on. With it off, as it is
     * by default, the end sides run past the line, against CSS Fragmentation 3, 5.4.
     */
    @Test
    fun each_line_of_an_element_has_both_sides_when_it_asks_for_them() {
        val clone = "background:lime;padding:0 10pt;border:.75pt solid red;-webkit-box-decoration-break:clone;"
        fun check(html: String, width: Double, texts: String, vararg boxes: Pair<Double, Double>, dir: String = "ltr") {
            val placed = place(html.replace("CLONE", clone), width, dir)
            val at = placed.lines.withIndex().flatMap { (l, line) -> line.runs.filter { it.glyphs.isNotEmpty() }.sortedBy { it.x }.map { r -> Triple(l, r.x, r.glyphs.joinToString("") { it.text }) } }
            val wanted = texts.split(", ").map { it.split(' ', '@') }
            assertEquals(wanted.map { it[0] + it[2] }, at.map { it.third.trim() + it.first }, html)
            for ((w, a) in wanted.zip(at)) assertEquals(w[1].toDouble(), a.second, 0.06, "$w of $html")
            assertEquals(boxes.size, placed.boxes.size, "boxes of $html: ${placed.boxes.map { it.x to it.x + it.paintWidth }}")
            for ((w, b) in boxes.zip(placed.boxes)) {
                assertEquals(w.first, b.x, 0.06, "left in $html"); assertEquals(w.second, b.x + b.paintWidth, 0.06, "right in $html")
            }
        }
        check("<p>one two <span style='CLONE'>three four five six</span> seven eight</p>", 60.0,
            "one 0@0, two 20.32@0, three 10.75@1, four 10.75@2, five 10.75@3, six 32.40@3, seven 0@4, eight 30.32@4", 0.0 to 45.48, 0.0 to 41.48, 0.0 to 57.15)
        check("<p><span style='CLONE'>three four five six seven</span> eight</p>", 60.0,
            "three 10.75@0, four 10.75@1, five 10.75@2, six 32.40@2, seven 10.75@3, eight 0@4", 0.0 to 45.48, 0.0 to 41.48, 0.0 to 57.15, 0.0 to 48.82)
        check("<p>a <span style='CLONE;margin:0 4pt 0 6pt'>three four five six</span> seven</p>", 70.0,
            "a 0@0, three 25.08@0, four 16.75@1, five 16.75@2, six 38.40@2, seven 0@3", 14.33 to 59.81, 6.0 to 47.48, 6.0 to 63.15)
        check("<p><span style='CLONE'>three <i style='font-style:normal;background:aqua;padding:0 3pt'>four five six</i> seven</span> eight</p>", 70.0,
            "three 10.75@0, four 13.75@1, five 36.74@1, six 10.75@2, seven 30.75@2, eight 0@3",
            0.0 to 45.48, 0.0 to 66.14, 10.75 to 55.39, 0.0 to 68.82, 10.75 to 27.75)
        check("<p><span style='CLONE'>three <i style='font-style:normal;CLONE'>four five six</i> seven</span> eight</p>", 80.0,
            "three 10.75@0, four 21.49@1, five 21.49@2, six 43.15@2, seven 10.75@3, eight 51.82@3",
            0.0 to 45.48, 0.0 to 62.98, 10.75 to 52.23, 0.0 to 78.64, 10.75 to 67.90, 0.0 to 48.82)
        check("<p><span style='CLONE'>one<br/>two</span> x</p>", 200.0, "one 10.75@0, two 10.75@1, x 42.49@1", 0.0 to 38.82, 0.0 to 39.49)
        check("<p style='white-space:pre-wrap'><span style='CLONE'>one \n two</span> x</p>", 200.0, "one 10.75@0, two 13.75@1, x 45.49@1", 0.0 to 41.82, 0.0 to 42.49)
        check("<p style='white-space:pre;tab-size:40pt'><span style='CLONE'>a\tb\na\tb</span> x</p>", 200.0,
            "a 10.75@0, b 40.01@0, a 10.75@1, b 40.01@1, x 59.75@1", 0.0 to 56.75, 0.0 to 56.75)
        check("<p><span style='CLONE'>three<b style='display:block;font-weight:normal'>four</b>five</span> x</p>", 300.0,
            "three 10.75@0, four 0@1, five 10.75@2, x 43.15@2", 0.0 to 45.48, 0.0 to 40.15)
        for (width in listOf("width:min-content", "")) check(
            "<p><b style='display:inline-block;font-weight:normal;$width'><span style='CLONE'>three<br/>four<br/>five</span></b>x</p>", 300.0,
            "x 45.48@0, three 10.75@1, four 10.75@2, five 10.75@3", 0.0 to 45.48, 0.0 to 41.48, 0.0 to 40.15,
        )
        check("<p><span style='CLONE;word-break:break-all'>abcdefghijklmnopq</span> x</p>", 60.0,
            "abcdefg 10.75@0, hijklmn 10.75@1, opq 10.75@2, x 42.49@2", 0.0 to 59.47, 0.0 to 58.83, 0.0 to 39.49)
        // From right to left the end side is the left one, and in an element of that direction too.
        check("<p><span style='CLONE'>three four five six</span> seven eight</p>", 60.0,
            "three 25.27@0, four 29.26@1, five 13.59@2, six 35.25@2, seven 5.68@3, eight 36@3", 14.52 to 60.0, 18.52 to 60.0, 2.85 to 60.0, dir = "rtl")
        check("<p><span dir='rtl' style='CLONE;padding:0 10pt 0 4pt'>three four five six</span> seven</p>", 60.0,
            "three 4.75@0, four 4.75@1, five 27.74@1, six 4.75@2, seven 32.50@2", 0.0 to 39.48, 0.0 to 57.14, 0.0 to 29.50)
        // Without the property an element has each side once.
        check("<p><span style='CLONE;-webkit-box-decoration-break:slice'>three four five six</span></p>", 60.0, "three 10.75@0, four 37.72@0, five 0@1, six 21.66@1",
            0.0 to 57.72, 0.0 to 46.41)
    }

    /** An element without a letter where it starts has its sides all the same (#1470). */
    @Test
    fun an_element_takes_room_without_text_too() {
        fun pad(more: String = "") = "<span style='background:lime;padding:0 8pt;$more'>"
        fun check(html: String, texts: String, vararg boxes: Triple<Int, Double, Double>, width: Double = 300.0, dir: String = "ltr") {
            val placed = place("<p>$html</p>", width, dir)
            assertEquals(texts.substringAfterLast('@', "0").toInt() + 1, placed.lines.size, "lines of $html")
            for (w in texts.split(", ").filter { it.isNotBlank() }) {
                val (text, x, line) = w.split(' ', '@')
                val run = placed.lines[line.toInt()].runs.firstOrNull { r -> r.glyphs.isNotEmpty() && r.glyphs.joinToString("") { it.text }.trim().trimEnd('\u05D0', '\u05D1') == text }
                assertEquals(x.toDouble(), (run ?: error("no $text on line $line of $dir $html in ${placed.lines.map { l -> l.runs.map { r -> r.glyphs.joinToString("") { it.text } to r.x } }}")).x, 0.06, "$text of $html")
            }
            val found = placed.lines.flatMapIndexed { l, line -> line.runs.filter { it.box != null }.map { Triple(l, it.x, it.x + it.paintWidth) } }
            assertEquals(boxes.map { it.first }, found.map { it.first }, "$found of $html")
            for ((w, b) in boxes.zip(found)) { assertEquals(w.second, b.second, 0.06, "left in $html"); assertEquals(w.third, b.third, 0.06, "right in $html") }
        }
        check("ab${pad()}</span>cd", "ab 0@0, cd 27.32@0", Triple(0, 11.33, 27.32))
        check("ab${pad("margin:0 6pt")}</span>cd", "ab 0@0, cd 39.32@0", Triple(0, 17.33, 33.32))
        check("${pad()}</span>", "", Triple(0, 0.0, 16.0))
        for (html in listOf("ab ${pad()}</span> cd", "ab ${pad()}</span>cd")) check(html, "ab 0@0, cd 30.32@0", Triple(0, 14.33, 30.32))
        check("ab${pad()} </span>cd", "ab 0@0, cd 30.32@0", Triple(0, 11.33, 30.32))
        check("ab ${pad()}</span>", "ab 0@0", Triple(0, 11.33, 27.32))
        check("${pad()}</span> cd", "cd 15.98@0", Triple(0, 0.0, 16.0))
        check("${pad()} cd</span>ef", "cd 7.99@0, ef 27.32@0", Triple(0, 0.0, 27.32))
        check("ab${pad()}<b style='margin:0 3pt'></b></span>cd", "ab 0@0, cd 33.32@0", Triple(0, 11.33, 33.32))
        check("ab${pad()}<b style='padding:0 3pt;background:aqua'></b>cd</span>ef", "ab 0@0, cd 25.32@0, ef 44.65@0", Triple(0, 11.33, 44.65), Triple(0, 19.33, 25.33))
        // Generated content without text, as a book makes a gap or a bullet.
        check("ab<span class='gap'>cd</span>", "ab 0@0, cd 23.33@0")
        // The start side is on the line that the element starts on.
        check("ab${pad()}<br/>cd</span>ef", "ab 0@0, cd 0@1, ef 19.32@1", Triple(0, 11.33, 19.33), Triple(1, 0.0, 19.33))
        check("${pad()}<br/>cd</span>ef", "cd 0@1, ef 19.32@1", Triple(0, 0.0, 8.0), Triple(1, 0.0, 19.33))
        check("ab${pad("-webkit-box-decoration-break:clone")}<br/>cd</span>ef", "ab 0@0, cd 7.99@1, ef 27.32@1", Triple(0, 11.33, 27.33), Triple(1, 0.0, 27.33))
        check("abcd${pad()} efgh</span>", "abcd 0@0, efgh 0@1", Triple(0, 22.65, 30.65), Triple(1, 0.0, 29.32), width = 40.0)
        for (html in listOf("abcd ${pad()}</span>efgh", "abcd${pad()}</span> efgh")) check(html, "abcd 0@0, efgh 0@1", Triple(0, 22.65, 38.65), width = 40.0)
        // From right to left, and in text of that direction.
        // The two Hebrew letters are 12 points wide here, as the font has none; the order is Chromium's.
        val turned = "${pad("padding:0 8pt 0 4pt")}</span>"
        check("\u05D0\u05D1${turned}cd", "cd 24@0", Triple(0, 12.0, 24.0), dir = "ltr")
        check("\u05D0\u05D1${turned}cd", "cd 276.67@0", Triple(0, 264.67, 276.67), dir = "rtl")
        check("cd${turned}\u05D0\u05D1", "cd 0@0", Triple(0, 23.33, 35.33), dir = "ltr")
        check("cd${turned}\u05D0\u05D1", "cd 288.67@0", Triple(0, 276.67, 288.67), dir = "rtl")
        check("\u05D0\u05D1${turned}", "", Triple(0, 12.0, 24.0), dir = "ltr")
        check("\u05D0\u05D1${turned}", "", Triple(0, 276.0, 288.0), dir = "rtl")
        check("${turned}\u05D0\u05D1", "", Triple(0, 12.0, 24.0), dir = "ltr")
        check("${turned}\u05D0\u05D1", "", Triple(0, 288.0, 300.0), dir = "rtl")
        check("cd${turned}", "cd 288.67@0", Triple(0, 276.67, 288.67), dir = "rtl")
        check("${turned}cd", "cd 288.67@0", Triple(0, 276.67, 288.67), dir = "rtl")
        check("\u05D0\u05D1 ${turned} cd", "cd 273.67@0", Triple(0, 261.67, 273.67), dir = "rtl")
        check("cd ${turned} \u05D0\u05D1", "cd 0@0", Triple(0, 26.33, 38.33), dir = "ltr")
        // In an inline-block.
        check("<b style='display:inline-block'>${pad()}</span></b><i style='font-style:normal'>cd</i>", "cd 15.98@0", Triple(0, 0.0, 16.0), Triple(0, 0.0, 16.0))
        // An element without sides takes none, and makes no line.
        check("ab<span style='background:lime'></span>cd", "abcd 0@0")
        assertEquals(0, place("<p><span style='background:lime;padding:3pt 0'></span></p>").lines.size)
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
