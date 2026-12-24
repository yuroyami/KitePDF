package io.github.yuroyami.kitepdf.difftest

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The scenes draw something each, and the check on them sees a drawing that is wrong (#1373). */
class CanvasScenesTest {

    /** A page that draws [scene] as it is. */
    private fun page(scene: CanvasScene) = object : KitePage {
        override val displayWidth get() = scene.width
        override val displayHeight get() = scene.height
        override fun displayToDeviceBase() = KiteMatrix.IDENTITY
        override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) = scene.draw(canvas, deviceCtm)
    }

    @Test
    fun a_scene_that_comes_back_as_it_was_passes() {
        assertEquals(emptyList(), CanvasScenes.failures(tolerance = 0.0) { page(it) })
        assertEquals(CanvasScenes.all.size, CanvasScenes.all.distinctBy { it.name }.size)
    }

    @Test
    fun every_scene_draws_and_a_blank_page_fails_it() {
        val blank = CanvasScenes.all.single { it.name == "nothing" }
        val reported = CanvasScenes.failures(tolerance = 0.02) { page(CanvasScene(it.name, it.width, it.height, null, blank.draw)) }.map { it.substringBefore(':') }
        assertEquals(CanvasScenes.all.map { it.name } - "nothing", reported)
    }

    @Test
    fun a_display_list_draws_every_scene_as_it_was() {
        val reported = CanvasScenes.failures(tolerance = 0.0) { scene ->
            val list = KiteDisplayList(KiteRectangle(0.0, 0.0, scene.width, scene.height), pixelsPerUnit = 2.0).also { scene.draw(it, KiteMatrix.IDENTITY) }
            page(CanvasScene(scene.name, scene.width, scene.height, null) { ctm -> list.drawOn(this, ctm) })
        }
        assertEquals(emptyList(), reported)
    }

    @Test
    fun a_scene_that_throws_is_reported_and_the_rest_go_on() {
        val reported = CanvasScenes.failures { if (it.name == "axial") error("no") else page(it) }
        assertTrue(reported.single().startsWith("axial: java.lang.IllegalStateException: no"), "$reported")
    }
}
