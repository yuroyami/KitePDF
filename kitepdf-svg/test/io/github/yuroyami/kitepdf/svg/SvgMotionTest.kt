package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** What asks for a frame of an animated SVG learns when the next one is due, and what a tap starts (#1378). */
@OptIn(KiteRawApi::class)
class SvgMotionTest {

    private fun svg(body: String) = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="200" height="100">$body</svg>"""
    private fun motion(body: String): SvgMotion = assertNotNull(AnimationChecks.image(body).motion)

    /** The left side of each shape at [millis]. */
    private fun SvgMotion.lefts(millis: Long): List<Int> = RecordingCanvas().also { render(it, KiteMatrix.IDENTITY, millis) }.calls
        .filterIsInstance<RecordingCanvas.Call.Fill>().map { c -> (c.path.segments.first() as KitePath.Segment.MoveTo).let { round(c.ctm.transformX(it.x, it.y)).toInt() } }

    private fun slide(more: String) = "<rect width='10' height='10'><animate attributeName='x' from='0' to='100' dur='1s' $more/></rect>"

    @Test
    fun an_svg_that_never_moves_has_no_motion() {
        assertNull(AnimationChecks.image("<rect width='10' height='10'/>").motion)
        assertNull(AnimationChecks.image("<style>@keyframes a{to{opacity:0}}</style><rect width='10' height='10'/>").motion, "keyframes that nothing uses")
        assertNull(AnimationChecks.image("<rect width='10' height='10'><animate attributeName='x' from='1'/></rect>").motion?.nextChange(0))
    }

    @Test
    fun the_next_change_is_the_next_moment_while_it_moves_and_null_at_the_end() {
        val motion = motion(slide("begin='2s'"))
        assertEquals(2_000L, motion.nextChange(0))
        assertEquals(2_501L, motion.nextChange(2_500))
        assertEquals(3_000L, motion.nextChange(2_999))
        assertNull(motion.nextChange(3_000))
        assertEquals(3_000L, motion.durationMillis)
        assertNull(motion(slide("repeatCount='indefinite'")).durationMillis)
    }

    /** A picture that jumps asks for a frame at each jump and for none between. */
    @Test
    fun a_picture_that_jumps_waits_for_the_jump() {
        val smil = motion("<rect width='10' height='10'><animate attributeName='x' values='0;50;100' calcMode='discrete' dur='3s'/></rect>")
        assertEquals(listOf(1_000L, 2_000L, 3_000L), generateSequence(0L) { smil.nextChange(it) }.drop(1).toList())
        val css = motion("<style>@keyframes a{to{transform:translateX(100px)}}rect{animation:a 1s steps(4) forwards}</style><rect width='10' height='10'/>")
        assertEquals(listOf(250L, 500L, 750L, 1_000L), generateSequence(0L) { css.nextChange(it) }.drop(1).toList())
        assertEquals(listOf(0, 25, 50, 75, 100), listOf(0L, 250L, 500L, 750L, 1_000L).map { css.lefts(it).single() })
    }

    /** A page rests while only something moves that nobody can see (#1412). */
    @Test
    fun what_nobody_can_see_asks_for_no_frame() {
        val move = "<animate attributeName='x' from='0' to='100' dur='1s' repeatCount='indefinite'/>"
        val shape = "<rect id='r' width='10' height='10'>$move</rect>"
        val turn = "<linearGradient id='g'><stop offset='0' stop-color='red'><animate attributeName='stop-color' to='blue' dur='1s' repeatCount='indefinite'/></stop></linearGradient>"
        for (unseen in listOf(
            "<defs>$shape</defs>", "<symbol id='s'>$shape</symbol><rect id='x' fill='#fff' width='5' height='5'/>", "<g display='none'>$shape</g>", "<g style='display:none'>$shape</g>",
            "<style>.a{display:none}</style><g class='a'>$shape</g>", "<defs>$turn</defs><rect fill='url(#h)' width='5' height='5'/>", "<rect id='r' display='none'>$move</rect><use href='#r'/>",
        )) motion(unseen).let { assertNull(it.nextChange(0), unseen); assertEquals(0L, it.durationMillis, unseen) }
        for (seen in listOf(
            shape, "<defs>$shape</defs><use href='#r'/>", "<symbol id='s'>$shape</symbol><use xlink:href='#s'/>", "<g display='none'>$shape</g><use href='#r'/>",
            "$turn<rect fill='url(#g)' width='5' height='5'/>", "$turn<style>rect{fill:url(\"#g\")}</style><rect width='5' height='5'/>", "<linearGradient id='g' display='none'><stop><animate attributeName='offset' to='1' dur='9s'/></stop></linearGradient><rect style='fill:url(#g)' width='5' height='5'/>",
            "<defs>$shape</defs><use href='#%72'/>", "<g display='none'><set attributeName='display' to='inline' begin='2s'/>$shape</g>", "<defs>$shape</defs><use><set attributeName='href' to='#r'/></use>",
        )) assertNotNull(motion(seen).nextChange(0), seen)
        // What waits for something hidden still hears of it.
        val chained = motion("<defs><rect><animate id='a' attributeName='x' to='5' dur='2s'/></rect></defs><rect width='10' height='10'><set attributeName='x' to='40' begin='a.end'/></rect>")
        assertEquals(2_000L, chained.nextChange(0))
        assertEquals(40, chained.lefts(2_000).single())
    }

    /** A timer that nobody sees goes on starting what somebody does, also through another one, and one that animates nothing at all. */
    @Test
    fun a_hidden_timer_goes_on() {
        val hidden = "<defs><rect><animate id='p' attributeName='x' to='5' begin='0s;p.end+1s' dur='1s'/><set id='q' attributeName='y' to='1' begin='p.begin' dur='1s'/></rect></defs>"
        val nothing = "<rect width='1' height='1'><animate id='p' begin='0s;p.end+1s' dur='1s'/><set id='q' begin='p.begin' dur='1s'/></rect>"
        for (timer in listOf(hidden, nothing)) for (by in listOf("p", "q")) {
            val motion = motion("$timer<rect y='20' width='10' height='10'><animate attributeName='x' to='100' begin='$by.begin' dur='0.5s'/></rect>")
            // Where the time stands after each wait between two rounds.
            val rounds = generateSequence(0L) { motion.nextChange(it) }.zipWithNext().filter { (a, b) -> b - a > 1 }.map { it.second }.take(6).toList()
            assertTrue(4_000L in rounds, "$by in $timer: $rounds")
            assertEquals(50, motion.lefts(4_250).last())
        }
    }

    /** Animations that start each other need many steps in a long time, and forget the rounds of long ago (#1412). */
    @Test
    fun a_loader_never_stops_and_can_go_back() {
        fun loader() = motion("<rect width='10' height='10'><animate id='a' attributeName='x' to='100' begin='0;b.end' dur='10ms'/><animate id='b' attributeName='y' to='100' begin='a.end' dur='10ms'/></rect>")
        val motion = loader()
        // 200 steps for each second.
        for (second in 0L..4_000L step 500) assertEquals(50, motion.lefts(second * 1_000 + 5).single(), "after $second s")
        assertEquals(4_000_006L, motion.nextChange(4_000_005))
        assertEquals(listOf(50, 0, 50), listOf(1_005L, 2_015L, 500_005L).map { motion.lefts(it).single() }, "times that are long gone")
        // A jump that takes more steps than one question may: the next one goes on from there.
        val late = loader()
        for (more in 0L..4L) assertEquals(6_000_006L + more, late.nextChange(6_000_005 + more))
        assertEquals(90, late.lefts(6_000_009).single())
    }

    @Test
    fun animations_that_start_each_other_in_no_time_stand_still() {
        val motion = motion("<rect width='10' height='10'><animate id='a' attributeName='x' to='100' begin='0;b.end' dur='0.001ms'/><animate id='b' attributeName='y' to='100' begin='a.end' dur='0.001ms'/></rect>")
        motion.lefts(60_000)
        assertNull(motion.nextChange(60_000))
    }

    @Test
    fun a_tap_starts_what_waits_for_it_and_leaves_the_motion_before_as_it_was() {
        val before = motion(slide("begin='click' fill='freeze'"))
        assertNull(before.nextChange(0))
        assertNull(before.tapped(150.0, 50.0, 100), "nothing is there")
        val after = assertNotNull(before.tapped(5.0, 5.0, 400))
        assertEquals(listOf(0, 50, 100), listOf(400L, 900L, 5_000L).map { after.lefts(it).single() })
        assertEquals(0, before.lefts(900).single())
        val again = assertNotNull(after.tapped(105.0, 5.0, 5_000), "the shape is hit where it is now")
        assertEquals(50, again.lefts(5_500).single())
    }

    @Test
    fun a_link_to_an_animation_starts_it() {
        val before = motion("<rect width='10' height='10'><animate id='go' attributeName='x' from='0' to='100' dur='1s' begin='indefinite'/></rect><a xlink:href='#go'><rect y='50' width='10' height='10'/></a>")
        assertNull(before.tapped(5.0, 5.0, 0))
        assertEquals(50, assertNotNull(before.tapped(5.0, 55.0, 200)).lefts(700).first())
    }

    /** Frames are made in any order, and each looks as if it were the only one. */
    @Test
    fun frames_can_be_asked_for_in_any_order() {
        val motion = motion(slide("fill='freeze'"))
        assertEquals(listOf(50, 0, 100, 25, 50), listOf(500L, 0L, 1_000L, 250L, 500L).map { motion.lefts(it).single() })
    }

    @Test
    fun animations_that_start_each_other_go_round() {
        val motion = motion(
            "<rect width='10' height='10'><animate id='a' attributeName='x' from='0' to='100' dur='1s' begin='0;b.end'/>" +
                "<animate id='b' attributeName='x' from='100' to='0' dur='1s' begin='a.end'/></rect>",
        )
        assertEquals(listOf(50, 50, 25), listOf(500L, 1_500L, 100_250L).map { motion.lefts(it).single() })
    }

    /** Lengths of CSS that are attributes of a shape. Chromium gives `r` 10 and `cx` 55 here. */
    @Test
    fun css_moves_the_geometry_of_a_shape() {
        val image = AnimationChecks.image("<style>@keyframes a{0%{r:5px;cx:10px}100%{r:15px;cx:50%}}circle{animation:a 2s linear}</style><circle id='c' cx='20' cy='20' r='3'/>")
        val box = RecordingCanvas().also { assertNotNull(image.motion).render(it, KiteMatrix.IDENTITY, 1_000) }.calls.filterIsInstance<RecordingCanvas.Call.Fill>().single().path
            .segments.flatMap { s -> when (s) { is KitePath.Segment.MoveTo -> listOf(s.x); is KitePath.Segment.CurveTo -> listOf(s.x3); else -> emptyList() } }
        assertEquals(listOf(45, 65), listOf(round(box.min()).toInt(), round(box.max()).toInt()))
    }

    /** The clock, the calls and the starts that a script layer writes into its copy of the tree are read back. */
    @Test
    fun a_copy_of_a_live_tree_goes_on_where_the_live_one_is() {
        fun root() = assertNotNull(SvgImage.findSvg(assertNotNull(KiteXml.parse(svg(slide("id='a' begin='indefinite' fill='freeze'"))))))
        val live = root()
        val animation = (live.children.filterIsInstance<KiteXmlNode.Element>().single().children.filterIsInstance<KiteXmlNode.Element>()).single()
        val motion = SvgLiveMotion(live, { null }, { emptyList() })
        motion.begin(10_000)
        motion.call(animation, end = false, 250.0, 10_500)
        assertEquals(750.0, motion.startTime(animation, 10_500))
        assertEquals("50", motion.valueOf(animation.parent!!, "x", 11_250))

        fun copy(now: Long): SvgMotion {
            val copy = root()
            val marks = motion.marks(now)
            copy.attrs += marks.getValue(live)
            val copied = copy.children.filterIsInstance<KiteXmlNode.Element>().single().children.filterIsInstance<KiteXmlNode.Element>().single()
            copied.attrs += marks.getValue(animation)
            return assertNotNull(assertNotNull(SvgImage.fromElement(copy)).motion)
        }
        assertEquals(listOf(0, 50, 100), listOf(10_500L, 11_250L, 20_000L).map { copy(10_500).lefts(it).single() })
        motion.pause(11_250)
        assertEquals(listOf(50, 50), listOf(11_250L, 20_000L).map { copy(12_000).lefts(it).single() })
        assertNull(copy(12_000).nextChange(12_000))
        motion.unpause(20_000)
        assertEquals(75, copy(20_000).lefts(20_250).single())
        assertEquals(emptyList(), SvgLiveMotion(root(), { null }, { emptyList() }).happenings(5))
    }

    @Test
    fun a_page_of_an_animated_svg_says_how_it_moves() {
        val page = SvgDocument.open(svg(slide("")).encodeToByteArray()).pages.single()
        val motion = assertNotNull(page.motion)
        assertSame(motion, page.motion)
        assertNull(motion.currentMillis)
        val frame = motion.at(500)
        assertEquals(page.displayWidth to page.contentVersion, frame.displayWidth to frame.contentVersion)
        assertNull(frame.motion)
        assertNull(SvgDocument.open(svg("<rect width='10' height='10'/>").encodeToByteArray()).pages.single().motion)
        assertTrue(RecordingCanvas().also { frame.renderTo(it) }.calls.any { it is RecordingCanvas.Call.Fill })
    }

    @Test
    fun a_frame_has_the_reading_order_of_its_time() {
        val text = "<g role='img' aria-label='A dot'><rect y='20' width='10' height='10'/></g><text y='10' visibility='hidden'>Later<set attributeName='visibility' to='visible' begin='1s'/></text>"
        val motion = assertNotNull(SvgDocument.open(svg(text).encodeToByteArray()).pages.single().motion)
        val frames = listOf(0L, 1_000L).map(motion::at)
        assertEquals(listOf(listOf("A dot"), listOf("A dot", "Later")), frames.map { frame -> frame.readingOrder().map { it.text } })
    }
}
