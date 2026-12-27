package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.epub.css.CssParser
import io.github.yuroyami.kitepdf.epub.css.Origin
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Margins collapse as CSS 2.1, 8.3.1 has them (#836): a block's top margin with its first child's,
 * its bottom margin with its last child's, the two margins of an empty block through it, and with
 * a negative margin to the largest positive one plus the most negative one. Only siblings did.
 */
class MarginCollapseTest {

    private fun layout(html: String, css: String = "", width: Double = 300.0): BlockBox {
        val tree = HtmlParser.parse(html)
        val rules = CssParser.parse(css, Origin.AUTHOR)
        val root = BoxBuilder(StyleResolver(rules, 12.0, width)) { it }.build(tree)
        BoxLayout(maxImageHeight = 500.0).layout(root, width)
        return root
    }

    private fun LayoutBox.child(i: Int) = (this as BlockBox).children[i]

    @Test
    fun a_first_child_s_margin_collapses_with_its_parent_s() {
        val div = layout("<div><p>a</p></div>").child(0)
        val p = div.child(0)
        assertEquals(12.0, div.y, 1e-6, "the div moves down with its paragraph's margin")
        assertEquals(div.y, p.y, 1e-6, "the paragraph starts at the top of the div")
    }

    @Test
    fun a_last_child_s_margin_leaves_through_its_parent() {
        val root = layout("<div><p>a</p></div><p>b</p>")
        val a = root.child(0).child(0)
        val b = root.child(1)
        assertEquals(12.0, b.y - a.bottom, 1e-6, "12 and 12 collapse to 12, not 24")
        assertEquals(a.bottom, root.child(0).bottom, 1e-6, "the div ends where its paragraph does")
    }

    @Test
    fun an_empty_block_collapses_through() {
        val root = layout("""<p>a</p><div style="margin:20px 0"></div><p>b</p>""")
        assertEquals(15.0, root.child(2).y - root.child(0).bottom, 1e-6, "one gap of 15, not 15 twice")
    }

    @Test
    fun a_negative_margin_takes_from_the_positive_one() {
        val root = layout("""<p>a</p><p style="margin-top:-20px">b</p>""")
        assertEquals(-3.0, root.child(1).y - root.child(0).bottom, 1e-6, "12 + (-15)")
    }

    @Test
    fun a_border_keeps_the_margins_apart() {
        val div = layout("""<div style="border-top:1px solid black"><p>a</p></div>""").child(0)
        assertEquals(0.0, div.y, 1e-6)
        assertEquals(0.75 + 12.0, div.child(0).y, 1e-6)
    }

    /** The tops of the cleared box and of the one after it are those of Chromium, in CSS pixels (CSS 2.1, 9.5.2). */
    @Test
    fun a_box_that_clears_a_float_starts_at_its_end_without_its_margin() {
        fun float(height: Int) = "<div style='float:left;width:30px;height:${height}px'></div>"
        val u = "<p id='u' style='margin:0'>x</p>"
        val t = "<p id='t' style='clear:both;margin:20px 0;height:30px'></p>"
        val x = "<p style='margin:0'>x</p>"
        for ((html, first, second) in listOf(
            Triple("<div style='height:20px'></div>${float(40)}$t$u", 60, 110),
            Triple("<div style='height:20px;margin-bottom:10px'></div>${float(40)}$t$u", 70, 120),
            Triple("<div>${float(40)}$t</div>$u", 40, 90),
            Triple("${float(10)}$x$t$u", 40, 90),
            Triple("$x${float(10)}$t$u", 40, 90),
            Triple("$x${float(40)}<div id='t' style='clear:both'></div><p id='u' style='margin:15px 0'>x</p>", 60, 75),
            Triple("<p style='margin:0 0 10px'>x</p>${float(40)}<div id='t' style='clear:both;margin:5px 0'></div><p id='u' style='margin:15px 0'>x</p>", 70, 80),
            Triple("${float(40)}<div id='t' style='clear:both;margin:5px 0'><p id='u' style='margin:15px 0'>x</p></div>", 40, 40),
            Triple("$x${float(20)}<div id='t' style='clear:both;margin:5px 0'><p id='u' style='margin:35px 0'>x</p></div>", 55, 55),
            Triple("${float(40)}<p id='t' style='clear:right;margin:20px 0;height:30px'></p>$u", 20, 70),
            Triple("$x${float(40)}<table id='t' style='clear:both;margin:20px 0;height:30px'><tr><td></td></tr></table>$u", 60, -1),
        )) {
            val root = layout(html, "p,div{line-height:20px}")
            fun find(b: LayoutBox, id: String): LayoutBox? = b.takeIf { it.source?.attrs?.get("id") == id } ?: (b as? BlockBox)?.children?.firstNotNullOfOrNull { find(it, id) }
            assertEquals(first * 0.75, find(root, "t")!!.y, 0.01, html)
            if (second >= 0) assertEquals(second * 0.75, find(root, "u")!!.y, 0.01, html)
            else assertEquals(20 * 0.75, find(root, "u")!!.y - find(root, "t")!!.bottom, 0.01, html)
        }
    }

    @Test
    fun a_margin_goes_past_a_height_of_its_own() {
        for (inner in listOf("<div style='height:30px;margin:0 0 20px'></div>", "<table style='height:30px;margin:0 0 20px'><tr><td></td></tr></table>")) {
            val root = layout("<div style='height:35px'>$inner</div><p style='margin:0'>x</p>")
            assertEquals(35 * 0.75, root.child(1).y, 0.5, inner)
        }
    }

    @Test
    fun a_table_with_captions_keeps_its_margins_as_a_flex_item() {
        val html = "<table style='margin:10px 4px'><caption>c</caption><tr><td>a</td></tr></table>"
        val flex = layout("<div style='display:flex'>$html</div>").child(0)
        val item = flex.child(0) as BlockBox
        assertEquals(2, item.children.size, "the caption and the table are one item")
        val table = item.children[1]
        assertEquals(7.5, item.children[0].y - flex.y, 0.01)
        assertEquals(7.5, flex.bottom - table.bottom, 0.01)
    }
}
