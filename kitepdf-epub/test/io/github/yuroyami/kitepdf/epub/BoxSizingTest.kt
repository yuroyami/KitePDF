package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.epub.css.CssParser
import io.github.yuroyami.kitepdf.epub.css.Origin
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import kotlin.test.Test
import kotlin.test.assertEquals

/** `box-sizing: border-box`: the sizes a rule declares are of the border box (CSS Sizing 3, 3.3; #1175). */
class BoxSizingTest {

    private val sheet = ".b{box-sizing:border-box;padding:10pt;border:2pt solid} .c{padding:10pt;border:2pt solid} td{padding:0}"

    private fun layout(html: String, css: String = "", width: Double = 300.0): BlockBox {
        val rules = CssParser.parse(sheet + css, Origin.AUTHOR)
        val root = BoxBuilder(StyleResolver(rules, 12.0, width, refHeightPt = 500.0)) { it }.build(HtmlParser.parse(html))
        BoxLayout(maxImageHeight = 10_000.0).layout(root, width)
        return root
    }

    private fun LayoutBox.child(i: Int) = (this as BlockBox).children[i]
    private fun first(html: String, css: String = "") = layout(html, css).child(0)

    @Test
    fun the_width_and_the_height_of_a_block() {
        val b = first("""<div class="b" style="width:100pt;height:80pt">x</div>""")
        assertEquals(100.0, b.borderBoxWidth, 1e-6)
        assertEquals(80.0, b.borderBoxHeight, 1e-6)
        val c = first("""<div class="c" style="width:100pt;height:80pt">x</div>""")
        assertEquals(124.0, c.borderBoxWidth, 1e-6)
        assertEquals(104.0, c.borderBoxHeight, 1e-6)
    }

    @Test
    fun a_full_width_does_not_run_out() {
        val b = first("""<div class="b" style="width:100%">x</div>""")
        assertEquals(300.0, b.borderBoxWidth, 1e-6)
        val inner = (first("""<div style="width:200pt"><div class="b" style="width:50%;padding:0 5%">x</div></div>""") as BlockBox).child(0)
        assertEquals(100.0, inner.borderBoxWidth, 1e-6)
    }

    @Test
    fun the_smallest_and_the_largest_size() {
        assertEquals(100.0, first("""<div class="b" style="max-width:100pt">x</div>""").borderBoxWidth, 1e-6)
        assertEquals(200.0, first("""<div class="b" style="width:50pt;min-width:200pt">x</div>""").borderBoxWidth, 1e-6)
        assertEquals(70.0, first("""<div class="b" style="height:150pt;max-height:70pt">x</div>""").borderBoxHeight, 1e-6)
        assertEquals(90.0, first("""<div class="b" style="min-height:90pt">x</div>""").borderBoxHeight, 1e-6)
    }

    @Test
    fun a_float_and_a_positioned_box() {
        assertEquals(100.0, first("""<div class="b" style="float:left;width:100pt">x</div>""").borderBoxWidth, 1e-6)
        assertEquals(100.0, first("""<div class="b" style="position:absolute;left:0;top:0;width:100pt">x</div>""").borderBoxWidth, 1e-6)
    }

    @Test
    fun a_flex_item_and_a_grid_item() {
        val flex = first("""<div style="display:flex"><div class="b" style="width:100pt">x</div><div>y</div></div>""") as BlockBox
        assertEquals(100.0, flex.child(0).borderBoxWidth, 1e-6)
        val grid = first("""<div style="display:grid;grid-template-columns:200pt"><div class="b" style="width:100pt">x</div></div>""") as BlockBox
        assertEquals(100.0, grid.child(0).borderBoxWidth, 1e-6)
    }

    @Test
    fun a_picture() {
        val image = first("""<svg class="b" style="display:block;width:100pt;height:60pt" viewBox="0 0 10 10"/>""")
        assertEquals(100.0, image.borderBoxWidth, 1e-6)
        assertEquals(60.0, image.borderBoxHeight, 1e-6)
    }

    @Test
    fun a_padding_wider_than_the_width_leaves_no_content() {
        assertEquals(24.0, first("""<div class="b" style="width:5pt">x</div>""").borderBoxWidth, 1e-6)
    }

    @Test
    fun the_prefixed_names_and_inherit() {
        assertEquals(100.0, first("""<div style="-webkit-box-sizing:border-box;padding:10pt;width:100pt">x</div>""").borderBoxWidth, 1e-6)
        val outer = first("""<div class="b"><div style="box-sizing:inherit;padding:10pt;width:100pt">x</div></div>""") as BlockBox
        assertEquals(100.0, outer.child(0).borderBoxWidth, 1e-6)
        val reset = first("""<div class="b" style="box-sizing:content-box;width:100pt">x</div>""")
        assertEquals(124.0, reset.borderBoxWidth, 1e-6)
    }

    @Test
    fun an_inline_block() {
        val p = first("""<div>a<span class="b" style="display:inline-block;width:100pt">x</span>b</div>""") as BlockBox
        val runs = (p.child(0) as TextBlockBox).lines.single().runs
        val box = runs.first { it.box != null }
        assertEquals(100.0, box.paintWidth, 1e-6)
    }
}
