package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import kotlin.test.Test
import kotlin.test.assertEquals

/** Paths as the text that SVG and XPS share (#1373). */
class PathDataTest {

    private fun path(build: KitePath.Builder.() -> Unit) = KitePath.Builder().apply(build).build()

    @Test
    fun every_segment_has_its_command() {
        val p = path { moveTo(1.0, 2.0); lineTo(3.5, 4.25); curveTo(1.0, 1.0, 2.0, 2.0, 3.0, 3.0); close() }
        assertEquals("M1,2L3.5,4.25C1,1 2,2 3,3Z", p.toPathData())
        val quad = KitePath(listOf(KitePath.Segment.MoveTo(0.0, 0.0), KitePath.Segment.QuadTo(5.0, 5.0, 10.0, 0.0)))
        assertEquals("M0,0Q5,5 10,0", quad.toPathData())
        assertEquals("", KitePath(emptyList()).toPathData())
    }

    @Test
    fun straight_lines_along_an_axis_are_short() {
        val box = path { moveTo(0.0, 0.0); lineTo(10.0, 0.0); lineTo(10.0, 5.0); lineTo(0.0, 5.0); close(); lineTo(0.0, 9.0) }
        assertEquals("M0,0H10V5H0ZV9", box.toPathData())
        // A point keeps its line, which a round cap draws as a dot.
        assertEquals("M1,1L1,1", path { moveTo(1.0, 1.0); lineTo(1.0, 1.0) }.toPathData())
    }

    @Test
    fun the_matrix_and_the_rounding_apply_to_each_point() {
        val p = path { moveTo(1.0, 1.0); lineTo(2.0, 1.0) }
        assertEquals("M12,-1H14", p.toPathData(KiteMatrix(2.0, 0.0, 0.0, -1.0, 10.0, 0.0)))
        assertEquals("M0.33,0.67H1", path { moveTo(1.0 / 3, 2.0 / 3); lineTo(1.0, 0.6699) }.toPathData(fractionDigits = 2))
    }

    @Test
    fun a_path_without_a_move_starts_at_its_first_point() {
        assertEquals("M5,6H7", KitePath(listOf(KitePath.Segment.LineTo(5.0, 6.0), KitePath.Segment.LineTo(7.0, 6.0))).toPathData())
        assertEquals("M1,1C1,1 2,2 3,3", KitePath(listOf(KitePath.Segment.CurveTo(1.0, 1.0, 2.0, 2.0, 3.0, 3.0))).toPathData())
        assertEquals("", KitePath(listOf(KitePath.Segment.Close)).toPathData())
    }
}
