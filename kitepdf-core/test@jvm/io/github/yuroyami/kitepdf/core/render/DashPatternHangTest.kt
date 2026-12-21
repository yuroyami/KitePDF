// These tests keep covering the deprecated PDF wrappers over the KiteCanvas stroker.
@file:Suppress("DEPRECATION")

package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KitePath
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A dash pattern whose entries are each finite but add up to infinity draws a solid line.
 * With a negative phase, the phase walk subtracted finite entries from infinity forever (#1031).
 * The stroke runs on its own thread, so a hang fails the test instead of the whole run.
 */
class DashPatternHangTest {

    @Test
    fun a_pattern_whose_total_is_infinite_returns_and_draws_solid() {
        val line = KitePath.Builder().apply { moveTo(0.0, 0.0); lineTo(10.0, 0.0) }.build()
        var outline: KitePath? = null
        val worker = Thread { outline = line.strokeOutline(2.0, dashArray = listOf(1e308, 1e308), dashPhase = -1.0) }
        worker.isDaemon = true
        worker.start()
        worker.join(10_000)
        assertFalse(worker.isAlive, "the stroke did not return within 10 seconds")
        val o = assertNotNull(outline)
        val solid = line.strokeOutline(2.0)
        assertTrue(o.segments == solid.segments, "the pattern draws the same outline as a solid stroke")
    }
}
