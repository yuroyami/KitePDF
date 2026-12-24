package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals

class SvgMotionThreadsTest {

    /** Two screens and an export can ask for the frames of one page at once, and none sees the picture of another. */
    @Test
    fun threads_that_draw_different_times_do_not_meet() {
        val shapes = (0 until 40).joinToString("") { "<rect y='$it' width='1' height='1'><animate attributeName='x' from='0' to='1000' dur='1s'/></rect>" }
        val page = SvgDocument.open("<svg xmlns='http://www.w3.org/2000/svg' width='1000' height='40'>$shapes</svg>".encodeToByteArray()).pages.single()
        val pool = Executors.newFixedThreadPool(6)
        try {
            val wrong = pool.invokeAll((0 until 600).map { i ->
                Callable {
                    val millis = (i * 37) % 1000
                    val lefts = RecordingCanvas().also { page.motion!!.at(millis.toLong()).renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Fill>()
                        .map { c -> (c.path.segments.first() as io.github.yuroyami.kitecanvas.vector.KitePath.Segment.MoveTo).let { c.ctm.transformX(it.x, it.y).roundToInt() } }
                    if (lefts.size == 40 && lefts.all { it == millis }) null else "$millis: ${lefts.distinct()}"
                }
            }).mapNotNull { it.get() }
            assertEquals(emptyList(), wrong)
        } finally {
            pool.shutdownNow()
        }
    }
}
