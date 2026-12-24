package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals

/** Which edge a box narrower than its container keeps to (CSS 2.1, 10.3.3; #1173, #1198, #1221). */
class AutoMarginTest {

    private fun span(html: String, css: String = ""): Pair<Double, Double> {
        val b = layoutOf(html, css, width = 304.0).byId("b")
        return b.x to b.x + b.borderBoxWidth
    }

    private fun assertSpan(from: Double, to: Double, html: String) {
        val (l, r) = span(html)
        assertEquals(from, l, 0.05, html)
        assertEquals(to, r, 0.05, html)
    }

    @Test
    fun one_auto_margin_takes_the_free_room() {
        assertSpan(152.0, 304.0, """<div id="b" style="margin-left:auto;width:50%">right side</div>""")
        assertSpan(142.0, 294.0, """<div id="b" style="margin-left:auto;margin-right:10pt;width:50%">right side</div>""")
        assertSpan(0.0, 152.0, """<div id="b" style="margin-right:auto;width:50%">left side</div>""")
        assertSpan(76.0, 228.0, """<div id="b" style="margin:0 auto;width:50%">middle</div>""")
        assertEquals(304.0, span("""<table id="b" style="margin-left:auto;margin-right:0"><tr><td>x</td></tr></table>""").second, 0.05)
    }

    @Test
    fun a_right_to_left_container_puts_a_narrow_box_at_the_right() {
        assertSpan(204.0, 304.0, """<div dir="rtl"><div id="b" style="width:100pt">x</div></div>""")
        assertSpan(204.0, 304.0, """<div dir="rtl"><div id="b" style="max-width:100pt">x</div></div>""")
        assertSpan(194.0, 294.0, """<div dir="rtl"><div id="b" style="margin:0 10pt 0 40pt;width:100pt">x</div></div>""")
        assertSpan(102.0, 202.0, """<div dir="rtl"><div id="b" style="margin:0 auto;width:100pt">x</div></div>""")
        assertSpan(0.0, 304.0, """<div dir="rtl"><div id="b">x</div></div>""")
        assertEquals(304.0, span("""<div dir="rtl"><table id="b"><tr><td>x</td></tr></table></div>""").second, 0.05)
        assertSpan(204.0, 304.0, """<div dir="rtl"><hr id="b" style="margin:0;width:98.5pt"/></div>""")
    }

    @Test
    fun a_narrow_rule_is_centred() {
        assertSpan(75.25, 228.75, """<hr id="b" style="width:50%"/>""")
        assertSpan(75.25, 228.75, """<hr id="b" width="50%"/>""")
        assertSpan(0.0, 153.5, """<hr id="b" width="50%" align="left"/>""")
        assertSpan(150.5, 304.0, """<hr id="b" width="50%" align="right"/>""")
        assertSpan(0.0, 304.0, """<hr id="b"/>""")
    }
}
