package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.epub.css.CssParser
import io.github.yuroyami.kitepdf.epub.css.Origin
import io.github.yuroyami.kitepdf.epub.css.StyleFixtures
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import io.github.yuroyami.kitepdf.epub.css.WritingMode
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * In a vertical chapter the physical names keep the page's own sides, and the flow-relative names
 * follow the columns (CSS Writing Modes 3, 7.2; CSS Logical Properties 1, 4; #1181, #1237).
 */
class VerticalSidesTest {

    private val modes = listOf("vertical-rl", "vertical-lr")

    /** A box on a page 300 points wide and 500 high, from the page's top left. */
    private data class Rect(val left: Double, val top: Double, val right: Double, val bottom: Double) {
        val width get() = right - left
        val height get() = bottom - top
    }

    private class Laid(val body: BlockBox, val mode: WritingMode) {
        fun rect(b: LayoutBox): Rect =
            if (mode == WritingMode.VERTICAL_RL) Rect(300.0 - b.bottom, b.x, 300.0 - b.y, b.x + b.borderBoxWidth)
            else Rect(b.y, b.x, b.bottom, b.x + b.borderBoxWidth)
        fun child(i: Int) = body.children[i]
    }

    private fun layout(mode: String, body: String, css: String = ""): Laid {
        val rules = CssParser.parse("html{writing-mode:$mode} body{margin:0} $css", Origin.AUTHOR)
        val resolver = StyleResolver(rules, 12.0, 300.0, refHeightPt = 500.0)
        val root = BoxBuilder(resolver) { it }.build(HtmlParser.parse("<html><body>$body</body></html>"))
        BoxLayout(maxImageHeight = 300.0, vertical = true).layout(root, 500.0, 300.0)
        // The document, its html and its body.
        val at = (root.children.single() as BlockBox).children.single() as BlockBox
        return Laid(at, resolver.principalMode)
    }

    private fun close(expected: Double, actual: Double, what: String) = assertEquals(expected, actual, 1e-6, what)

    @Test
    fun margins_borders_and_paddings_of_a_block() {
        val style = "margin:1pt 2pt 3pt 4pt;border-style:solid;border-width:5pt 6pt 7pt 8pt;padding:9pt 10pt 11pt 12pt"
        for (mode in modes) {
            val l = layout(mode, "<div style='$style'>縦</div>")
            val box = l.rect(l.child(0))
            val text = l.rect((l.child(0) as BlockBox).children[0])
            close(1.0, box.top, "$mode margin-top")
            close(497.0, box.bottom, "$mode margin-bottom")
            if (mode == "vertical-rl") close(298.0, box.right, "margin-right") else close(4.0, box.left, "margin-left")
            close(14.0, text.top - box.top, "$mode top")
            close(16.0, box.right - text.right, "$mode right")
            close(18.0, box.bottom - text.bottom, "$mode bottom")
            close(20.0, text.left - box.left, "$mode left")
        }
    }

    @Test
    fun margins_between_blocks() {
        for (mode in modes) {
            val l = layout(mode, "<div>縦</div><div style='margin-left:20pt;margin-right:30pt'>書</div><div>き</div>")
            val (a, b, c) = (0..2).map { l.rect(l.child(it)) }
            if (mode == "vertical-rl") {
                close(30.0, a.left - b.right, "margin-right is before")
                close(20.0, b.left - c.right, "margin-left is after")
            } else {
                close(20.0, b.left - a.right, "margin-left is before")
                close(30.0, c.left - b.right, "margin-right is after")
            }
        }
    }

    @Test
    fun sizes_of_a_block_and_a_float() {
        for (mode in modes) for (float in listOf("none", "left")) {
            val l = layout(mode, "<div style='float:$float;width:100pt;height:80pt;margin-top:5pt;padding-top:7pt'>縦</div>")
            val r = l.rect(l.child(0))
            close(100.0, r.width, "$mode $float width")
            close(87.0, r.height, "$mode $float height")
            close(5.0, r.top, "$mode $float margin-top")
        }
        for (mode in modes) {
            val half = layout(mode, "<div style='width:50%;height:50%;margin-top:10%'>縦</div>", "html,body{width:100%}")
            val r = half.rect(half.child(0))
            close(150.0, r.width, "$mode a share of the page's width")
            close(250.0, r.height, "$mode a share of its height")
            close(50.0, r.top, "$mode a margin is a share of the column's length")
            val most = layout(mode, "<div style='max-height:90pt;min-width:70pt'>縦</div>")
            close(90.0, most.rect(most.child(0)).height, "$mode max-height")
            close(70.0, most.rect(most.child(0)).width, "$mode min-width")
        }
    }

    @Test
    fun a_table_cell() {
        for (mode in modes) {
            val l = layout(mode, "<table style='border-spacing:0;table-layout:fixed;height:64pt'><tr><td style='padding:1pt 2pt 3pt 4pt;height:60pt'>縦</td></tr></table>")
            val cell = (l.child(0) as TableBox).rows[0].cells[0]
            val box = l.rect(cell)
            val text = l.rect(cell.children[0])
            close(64.0, box.height, "$mode height")
            close(1.0, text.top - box.top, "$mode top")
            close(2.0, box.right - text.right, "$mode right")
            close(3.0, box.bottom - text.bottom, "$mode bottom")
            close(4.0, text.left - box.left, "$mode left")
        }
    }

    @Test
    fun a_picture() {
        val svg = "<svg style='display:block;width:100pt;height:60pt;margin-top:9pt;padding:1pt 2pt 3pt 4pt' viewBox='0 0 10 10'/>"
        for (mode in modes) {
            val l = layout(mode, svg)
            val image = l.child(0) as ImageBox
            val r = l.rect(image)
            close(106.0, r.width, "$mode width")
            close(64.0, r.height, "$mode height")
            close(9.0, r.top, "$mode top")
            assertEquals(100.0 to 60.0, image.drawWidth to image.drawHeight)
        }
    }

    @Test
    fun the_default_margins_follow_the_columns() {
        for (mode in modes) {
            fun gap(tag: String): Double {
                val l = layout(mode, "<div>縦</div><$tag>書</$tag>")
                val (a, b) = (0..1).map { l.rect(l.child(it)) }
                return if (mode == "vertical-rl") a.left - b.right else b.left - a.right
            }
            close(12.0, gap("p"), "$mode p")
            close(16.08, gap("h1"), "$mode h1")
            close(12.0, gap("blockquote"), "$mode blockquote")
            val quote = layout(mode, "<blockquote>縦</blockquote>").let { it.rect(it.child(0)) }
            close(30.0, quote.top, "$mode a quote starts lower")
            close(470.0, quote.bottom, "$mode and ends higher")
            val list = layout(mode, "<ul><li>縦</li></ul>")
            close(30.0, list.rect((list.child(0) as BlockBox).children[0]).top, "$mode a list makes room above its markers")
        }
    }

    @Test
    fun the_flow_relative_names() {
        for (mode in modes) {
            val l = layout(mode, "<div>縦</div><div style='margin-block-start:20pt;margin-inline-start:30pt;inline-size:100pt;block-size:50pt'>書</div>")
            val (a, b) = (0..1).map { l.rect(l.child(it)) }
            close(20.0, if (mode == "vertical-rl") a.left - b.right else b.left - a.right, "$mode block-start")
            close(30.0, b.top, "$mode inline-start")
            close(100.0, b.height, "$mode inline-size")
            close(50.0, b.width, "$mode block-size")
            val rtl = layout(mode, "<div dir='rtl' style='margin-inline-start:30pt'>書</div>")
            close(470.0, rtl.rect(rtl.child(0)).bottom, "$mode a right-to-left line starts at the bottom")
            val shared = layout(mode, "<div style='margin-top:9pt;margin-inline-start:30pt'>縦</div><div style='margin-inline-start:30pt;margin-top:9pt'>縦</div>")
            close(30.0, shared.rect(shared.child(0)).top, "$mode the later of the two")
            close(9.0, shared.rect(shared.child(1)).top, "$mode the later of the two")
        }
    }

    @Test
    fun a_parents_value_inherits_on_the_same_side() {
        val l = layout("vertical-rl", "<div style='padding-top:9pt'><div style='padding-top:inherit'>縦</div></div>")
        val inner = (l.child(0) as BlockBox).children[0] as BlockBox
        close(9.0, l.rect(inner.children[0]).top - l.rect(inner).top, "padding-top")
    }

    @Test
    fun an_auto_margin_before_and_after_is_0() {
        for (mode in modes) {
            val l = layout(mode, "<p>縦</p><p>書</p>", "p{margin:0 auto}")
            val (a, b) = (0..1).map { l.rect(l.child(it)) }
            close(0.0, if (mode == "vertical-rl") a.left - b.right else b.left - a.right, mode)
        }
        val p = StyleFixtures.ofP("margin:auto")
        close(0.0, p.marginTopPt, "horizontal margin-top")
        close(0.0, p.marginBottomPt, "horizontal margin-bottom")
    }
}
