package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * A use that leads back to itself renders nothing, and the instances of one render stay within a
 * budget of elements, so a small file cannot draw billions of shapes (#991).
 */
class SvgUseBudgetTest {

    private fun page(svg: String) = SvgDocument.open(svg.encodeToByteArray()).pages.single()

    private fun fills(svg: String): Int {
        val canvas = RecordingCanvas()
        page(svg).renderTo(canvas, KiteMatrix.IDENTITY)
        return canvas.calls.count { it is RecordingCanvas.Call.Fill }
    }

    private fun quickly(what: String, body: () -> Unit) {
        val start = TimeSource.Monotonic.markNow()
        body()
        // The bound catches a render with no budget, which draws 10^8 shapes and runs for hours. A
        // debug Kotlin/Native build draws the budget's 500,000 in about 20 s on CI's Linux runner.
        assertTrue(start.elapsedNow().inWholeSeconds < 120, "$what took ${start.elapsedNow()}")
    }

    @Test
    fun aGroupThatUsesItselfDrawsOnlyItsOwnShapes() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="10" height="10">""" +
            """<g id="a"><rect width="1" height="1"/><use href="#a"/><use href="#a"/><use href="#a"/></g></svg>"""
        quickly("render") { assertEquals(1, fills(svg)) }
    }

    @Test
    fun twoGroupsThatUseEachOtherEndAfterOneRound() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10">""" +
            """<g id="a"><rect width="1" height="1"/><use href="#b"/><use href="#b"/></g>""" +
            """<g id="b"><rect width="1" height="1"/><use href="#a"/><use href="#a"/></g></svg>"""
        // Each group from the page: its own rect, twice the other group, and in each of those twice itself.
        quickly("render") { assertTrue(fills(svg) <= 14, "${fills(svg)} shapes") }
    }

    @Test
    fun aChainThatFansOutStopsAtTheBudget() {
        val levels = 8
        val defs = StringBuilder("""<rect id="g0" width="1" height="1"/>""")
        for (k in 1..levels) defs.append("""<g id="g$k">""" + (0 until 10).joinToString("") { """<use href="#g${k - 1}"/>""" } + "</g>")
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10"><defs>$defs</defs><use href="#g$levels"/><rect width="2" height="2"/></svg>"""
        quickly("render") { assertTrue(fills(svg) <= 500_000) }
        quickly("text") { page(svg).textContent() }
        // A chain within the budget draws every shape.
        val small = """<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10"><defs>""" +
            """<rect id="g0" width="1" height="1"/><g id="g1"><use href="#g0"/><use href="#g0"/></g><g id="g2"><use href="#g1"/><use href="#g1"/></g>""" +
            """</defs><use href="#g2"/></svg>"""
        assertEquals(4, fills(small))
    }

    /** Where the fills of [svg] are, as "x y". */
    private fun places(svg: String): List<String> {
        val canvas = RecordingCanvas()
        page("""<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100">$svg</svg>""").renderTo(canvas, KiteMatrix.IDENTITY)
        return canvas.calls.filterIsInstance<RecordingCanvas.Call.Fill>().map { it.path.rectangleBounds(it.ctm)!!.let { b -> "${b.left.toInt()} ${b.bottom.toInt()}" } }.sorted()
    }

    @Test
    fun groups_that_use_each_other_in_a_circle_stop_where_the_circle_closes() {
        // As Chromium draws them (SVG 2, 5.6; #1393).
        val two = """<g id="a"><rect width="1" height="1"/><use href="#b" x="1"/></g><g id="b"><use href="#a" y="1"/></g>"""
        assertEquals(listOf("0 0", "0 1"), places(two))
        val three = """<g id="a"><rect width="1" height="1"/><use href="#b" x="3"/></g><g id="b"><rect width="1" height="1" y="10"/><use href="#c" x="3"/></g>""" +
            """<g id="c"><rect width="1" height="1" y="20"/><use href="#a" x="3"/></g>"""
        assertEquals(listOf("0 0", "0 10", "0 20", "3 0", "3 10", "3 20", "6 0", "6 10", "6 20"), places(three))
        val fan = """<g id="a"><rect width="1" height="1"/><use href="#b" x="1"/><use href="#b" x="2"/><use href="#b" x="4"/></g>""" +
            """<g id="b"><use href="#a" y="1"/><use href="#a" y="2"/><use href="#a" y="4"/></g>"""
        assertEquals(listOf("0 0", "0 1", "0 2", "0 4"), places(fan))
    }

    @Test
    fun a_marker_that_leads_back_to_itself_through_a_use_is_drawn_once() {
        val svg = """<defs><marker id="m" markerWidth="10" markerHeight="10" markerUnits="userSpaceOnUse" overflow="visible">""" +
            """<rect width="2" height="2"/><use href="#p"/></marker><path id="p" fill="none" stroke="red" d="M5 5H9" marker-end="url(#m)"/></defs>""" +
            """<path d="M50 50H60" fill="none" stroke="red" marker-end="url(#m)"/>"""
        assertEquals(listOf("60 50"), places(svg))
    }
}
