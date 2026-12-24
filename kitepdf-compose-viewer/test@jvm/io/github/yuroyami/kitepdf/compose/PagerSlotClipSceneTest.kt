package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals

/** At rest a pager shows the current page and the background: a tall neighbour never runs out of its slot (#1370). */
class PagerSlotClipSceneTest {

    private val paper = listOf(Color.Red, Color.Green, Color.Blue)

    private val layouts = listOf(Orientation.Vertical, Orientation.Horizontal).flatMap { orientation ->
        listOf(false, true).map { KiteDocLayout.Paged(orientation, reverseLayout = it, fit = KitePageFit.WIDTH) }
    }

    /** The colours down the middle of a view of 300 x 260 px that rests on the middle page of [heights], at [zoom]. */
    private fun column(layout: KiteDocLayout, heights: List<Int>, spec: KiteRenderSpec, zoom: Float): Map<Int, Color> {
        val sizes = heights.map { 200 to it }.toTypedArray()
        val state = KiteDocViewState(sizedPdf(*sizes) { page -> flood(paper[page], 200, heights[page]) }, initialPage = 1)
        var seen = emptyMap<Int, Color>()
        viewerSceneOf(state, 300, 260, content = {
            KiteDocView(
                state = state, modifier = Modifier.fillMaxSize(), layout = layout, renderSpec = spec,
                colors = KiteDocViewColors(viewportBackground = Color.Black),
            )
        }) {
            onTestUiThread { state.setZoom(zoom) }
            driver.pumpUntil { it[150, 130] == paper[1] }
            // The neighbours land after the page, and fade in.
            driver.pumpUntilState { (0..2).all { page -> spec !is KiteRenderSpec.Rasterized || state.pageRenderState(page) == KitePageRenderState.Ready } }
            seen = pixels(40).let { map -> listOf(5, 40, 80, 130, 180, 200, 255).associateWith { map[150, it] } }
        }
        return seen
    }

    @Test
    fun a_tall_page_does_not_paint_over_its_neighbour() {
        for (layout in layouts) for (spec in listOf(KiteRenderSpec.Default, KiteRenderSpec.Vectorized())) for (zoom in listOf(1f, 2f)) {
            val seen = column(layout, listOf(300, 300, 300), spec, zoom)
            assertEquals(seen.mapValues { Color.Green }, seen, "$layout, $spec, zoom $zoom")
        }
    }

    @Test
    fun the_space_around_a_short_page_is_the_background() {
        for (layout in layouts) for (spec in listOf(KiteRenderSpec.Default, KiteRenderSpec.Vectorized())) {
            val seen = column(layout, listOf(300, 100, 300), spec, 1f)
            // The page is 150 px tall, from 55 to 205.
            assertEquals(seen.mapValues { (y, _) -> if (y in 55 until 205) Color.Green else Color.Black }, seen, "$layout, $spec")
        }
    }
}
