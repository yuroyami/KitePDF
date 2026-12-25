package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.math.abs
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The animated SVGs of a book move on the clock of their page (#1378). */
class EpubSvgMotionTest {

    private fun page(body: String, extra: List<Pair<String, ByteArray>> = emptyList()): EpubPage =
        EpubDocument.open(EpubFixtures.epub(body, extra), EpubSettings(pageWidth = 400.0, pageHeight = 640.0, margin = 0.0)).pages.first()

    private fun svg(inner: String, attrs: String = "") =
        """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="100" $attrs>$inner</svg>"""

    private val sliding = "<rect width='10' height='10' fill='#f00'><animate attributeName='x' from='0' to='100' dur='1s' fill='freeze'/></rect>"

    /** The left side of what [page] fills in red [millis] after its start. */
    private fun lefts(page: KitePage, millis: Long? = null): List<Int> {
        val shown = if (millis == null) page else assertNotNull(page.motion).at(millis)
        return RecordingCanvas().also { shown.renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Fill>().filter { it.color.r > 0.9 && it.color.g < 0.1 }.map { c ->
            val first = c.path.segments.first() as KitePath.Segment.MoveTo
            round(c.ctm.transformX(first.x, first.y)).toInt()
        }
    }

    @Test
    fun a_page_without_a_moving_svg_has_no_motion() {
        assertNull(page("<p>Text</p>").motion)
        assertNull(page("<p>${svg("<rect width='10' height='10' fill='#f00'/>")}</p>").motion)
    }

    @Test
    fun an_inline_svg_and_an_image_move_on_one_clock() {
        val page = page("<div>${svg(sliding)}</div><div><img src='pic.svg' alt=''/></div>", listOf("OEBPS/pic.svg" to svg(sliding).encodeToByteArray()))
        val start = lefts(page)
        assertEquals(2, start.size)
        val whole = lefts(page, 1_000).zip(start) { a, b -> a - b }
        assertEquals(1, whole.distinct().size, "both go as far: $whole")
        for ((half, all) in lefts(page, 500).zip(start) { a, b -> a - b }.zip(whole)) assertTrue(abs(2 * half - all) <= 1, "$half of $all")
        assertEquals(1_000L, page.motion!!.durationMillis)
        assertNull(page.motion!!.nextChange(1_000))
    }

    /** The `@keyframes` and the rule of a book's own sheet move an SVG in its text, and do not reach one that an `img` shows. */
    @Test
    fun the_style_of_the_book_animates_the_svg_in_its_text() {
        val css = "<style>@keyframes go { to { transform: translateX(100px) } } .mover { animation: go 1s linear both }</style>"
        val still = "<rect class='mover' width='10' height='10' fill='#f00'/>"
        val page = page("$css<div>${svg(still)}</div>")
        val start = lefts(page).single()
        val half = lefts(page, 500).single()
        assertTrue(abs(2 * (half - start) - (lefts(page, 1_000).single() - start)) <= 1)
        assertTrue(half > start)
        assertNull(page("$css<div><img src='pic.svg' alt=''/></div>", listOf("OEBPS/pic.svg" to svg(still).encodeToByteArray())).motion)
    }

    /** An SVG that moves still takes a symbol, a gradient and a style from the others of its page (#1352). */
    @Test
    fun a_moving_svg_uses_what_its_neighbour_holds() {
        val shelf = svg("<style>.y { fill: #0000ff }</style><symbol id='mark'><rect class='y' width='10' height='10'/></symbol><linearGradient id='fade'><stop stop-color='#ff0000'/><stop offset='1' stop-color='#ff0000'/></linearGradient>", "style='display:none'")
        val moving = svg("<rect y='50' width='10' height='10' fill='url(#fade)'/><use href='#mark'><animate attributeName='x' from='0' to='100' dur='1s'/></use>")
        val page = page("<div>$shelf</div><div>$moving</div>")
        fun calls(millis: Long) = RecordingCanvas().also { assertNotNull(page.motion).at(millis).renderTo(it) }.calls
        fun blue(millis: Long) = calls(millis).filterIsInstance<RecordingCanvas.Call.Fill>().single { it.color.b > 0.9 && it.color.r < 0.1 }
            .let { c -> (c.path.segments.first() as KitePath.Segment.MoveTo).let { c.ctm.transformX(it.x, it.y) } }
        assertTrue(blue(500) > blue(0) + 30)
        val still = RecordingCanvas().also { page.renderTo(it) }.calls
        assertEquals(still.map { it::class }, calls(500).map { it::class }, "the gradient paints as in the still page")
        assertTrue(still.size > 1)
    }

    @Test
    fun an_svg_behind_a_box_moves() {
        val page = page("<div style=\"width:200px;height:100px;background-image:url('pic.svg')\">x</div>", listOf("OEBPS/pic.svg" to svg(sliding).encodeToByteArray()))
        assertTrue(lefts(page, 500).first() > lefts(page, 0).first())
    }

    /** A tap starts what waits for it in an `svg` of the text, and the page itself stays as it was. */
    @Test
    fun a_tap_starts_an_animation() {
        val waiting = "<rect width='100' height='100' fill='#f00'><animate attributeName='x' from='0' to='100' dur='1s' begin='click'/></rect>"
        val page = page("<div>${svg(waiting)}</div>")
        val motion = assertNotNull(page.motion)
        assertNull(motion.nextChange(0))
        assertNull(motion.tapped(300.0, 300.0, 200))
        val after = assertNotNull(motion.tapped(20.0, 20.0, 200))
        val start = lefts(page).single()
        assertEquals(start, lefts(after.at(200)).single())
        assertTrue(lefts(after.at(700)).single() > start)
        assertEquals(start, lefts(page, 700).single())
        assertEquals(page.motion, motion, "a page keeps its motion")
    }
}
