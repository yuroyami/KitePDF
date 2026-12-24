package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Dashed, dotted and double borders paint as such (CSS Backgrounds 3, 4.2; #1182). */
class BorderStyleTest {

    private val red = RgbColor(1.0, 0.0, 0.0)

    private fun calls(body: String, mode: String = "horizontal-tb"): List<RecordingCanvas.Call> {
        val doc = EpubDocument.open(EpubFixtures.epub("<body style='writing-mode:$mode'>$body</body>"))
        return RecordingCanvas().also { doc.pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls
    }

    private fun List<RecordingCanvas.Call>.strokes() = filterIsInstance<RecordingCanvas.Call.Stroke>().filter { it.color == red }
    private fun List<RecordingCanvas.Call>.fills() = filterIsInstance<RecordingCanvas.Call.Fill>().filter { it.color == red }

    @Test
    fun a_dashed_border_strokes_dashes() {
        for (mode in listOf("horizontal-tb", "vertical-rl", "vertical-lr")) {
            val c = calls("<div style='border:2pt dashed red'>word</div>", mode)
            assertEquals(4, c.strokes().size, mode)
            assertTrue(c.strokes().all { it.lineWidth == 2.0 && it.lineCap == 0 && it.dashArray!!.size == 2 }, mode)
            assertTrue(c.fills().isEmpty(), mode)
        }
    }

    @Test
    fun a_dotted_border_strokes_round_dots() {
        val c = calls("<div style='border-top:3pt dotted red'>word</div>")
        val s = c.strokes().single()
        assertEquals(1, s.lineCap, "round")
        assertEquals(0.0, s.dashArray!![0], "a dash of no length is a dot as wide as the line")
        assertTrue(s.dashArray!![1] in 4.0..8.0, "${s.dashArray}")
    }

    @Test
    fun a_double_border_is_two_lines_a_third_each() {
        val c = calls("<div style='border-top:9pt double red'>word</div>")
        assertEquals(2, c.fills().size)
        for (f in c.fills()) assertEquals(3.0, f.path.boundsHeight(), 1e-9)
        val (a, b) = c.fills().map { it.path.lowest() }.sorted()
        assertEquals(6.0, b - a, 1e-9, "a third between them")
    }

    @Test
    fun a_thin_double_border_still_shows() {
        val c = calls("<div style='border-bottom:1pt double red'>word</div>")
        assertTrue(c.fills().isNotEmpty())
        assertEquals(1.0, c.fills().let { fs -> fs.maxOf { it.path.lowest() + it.path.boundsHeight() } - fs.minOf { it.path.lowest() } }, 1e-9)
    }

    @Test
    fun a_rule_and_a_cell() {
        assertEquals(1, calls("<hr style='border:none;border-top:2pt dashed red'/>").strokes().size)
        val separate = calls("<table><tr><td style='border:2pt dotted red'>a</td></tr></table>")
        assertEquals(4, separate.strokes().size)
        val collapsed = calls("<table style='border-collapse:collapse'><tr><td style='border:2pt dashed red'>a</td><td style='border:2pt dashed red'>b</td></tr></table>")
        assertTrue(collapsed.strokes().isNotEmpty() && collapsed.fills().isEmpty())
        assertEquals(1, calls("<p><span style='display:inline-block;border-bottom:2pt dashed red'>a</span></p>").strokes().size, "an inline-block")
    }

    @Test
    fun a_solid_border_stays_a_fill() {
        val c = calls("<div style='border:2pt solid red'>word</div>")
        assertEquals(4, c.fills().size)
        assertTrue(c.strokes().isEmpty())
    }

    @Test
    fun rounded_corners_keep_the_dashes() {
        val c = calls("<div style='border:2pt dashed red;border-radius:6pt'>word</div>")
        assertEquals(1, c.strokes().size)
        assertTrue(c.strokes().single().dashArray!!.all { it > 0.0 })
    }

    private fun ys(p: io.github.yuroyami.kitecanvas.vector.KitePath) = p.segments.mapNotNull {
        when (it) {
            is io.github.yuroyami.kitecanvas.vector.KitePath.Segment.MoveTo -> it.y
            is io.github.yuroyami.kitecanvas.vector.KitePath.Segment.LineTo -> it.y
            else -> null
        }
    }

    private fun io.github.yuroyami.kitecanvas.vector.KitePath.lowest() = ys(this).min()
    private fun io.github.yuroyami.kitecanvas.vector.KitePath.boundsHeight() = abs(ys(this).max() - ys(this).min())
}
