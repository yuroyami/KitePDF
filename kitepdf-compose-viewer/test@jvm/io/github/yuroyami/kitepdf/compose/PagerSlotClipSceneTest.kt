package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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

    /** Under a finger that is half way through a swipe, each page stays in its slot, and the gap shows the background. */
    @Test
    fun a_swipe_shows_each_page_in_its_own_slot() {
        for (layout in layouts) for (spec in listOf(KiteRenderSpec.Default, KiteRenderSpec.Vectorized())) {
            // Tall pages beside a short one, which has nowhere to pan, so the drag turns the pager.
            val heights = listOf(300, 100, 300)
            val state = KiteDocViewState(sizedPdf(*heights.map { 200 to it }.toTypedArray()) { page -> flood(paper[page], 200, heights[page]) }, initialPage = 1)
            viewerSceneOf(state, 300, 260, content = {
                KiteDocView(
                    state = state, modifier = Modifier.fillMaxSize(), layout = layout, renderSpec = spec,
                    colors = KiteDocViewColors(viewportBackground = Color.Black), pageSpacing = 8.dp,
                )
            }) {
                val name = "$layout, $spec"
                driver.pumpUntil { it[150, 130] == paper[1] }
                driver.pumpUntilState { (0..2).all { page -> spec !is KiteRenderSpec.Rasterized || state.pageRenderState(page) == KitePageRenderState.Ready } }
                driver.pumpFrames(40)
                val vertical = layout.orientation == Orientation.Vertical
                val step = (if (vertical) Offset(0f, 10f) else Offset(10f, 0f)) * if (layout.reverseLayout) 1f else -1f
                val from = Offset(150f, 130f)
                scene.sendPointerEvent(PointerEventType.Press, from, timeMillis = 100_000, type = PointerType.Touch)
                for (move in 1..12) {
                    scene.sendPointerEvent(PointerEventType.Move, from + step * move.toFloat(), timeMillis = 100_000L + 30 * move, type = PointerType.Touch)
                    driver.pumpFrames(1)
                }
                val line = pixels(2).let { map -> if (vertical) (0 until 260).map { map[150, it] } else (0 until 300).map { map[it, 130] } }
                // The colours along the pager in the order they show, and how far each goes. A pixel at an edge can be a mix.
                val runs = ArrayList<Pair<Color, Int>>()
                for (color in line.filter { it in paper || it == Color.Black }) {
                    if (runs.lastOrNull()?.first == color) runs[runs.lastIndex] = color to runs.last().second + 1 else runs += color to 1
                }
                val shown = listOf(Color.Green, Color.Black, Color.Blue)
                // The short page is in the middle of its slot down the view, so the background shows past it too.
                if (runs.first().first == Color.Black) runs.removeAt(0)
                if (runs.last().first == Color.Black) runs.removeAt(runs.lastIndex)
                assertEquals(if (layout.reverseLayout) shown.reversed() else shown, runs.map { it.first }, "$name: $runs")
                assertEquals(if (vertical) 63f else 8f, runs[1].second.toFloat(), 1.5f, "$name: the gap in $runs")
                assertTrue(runs.all { it.second >= 7 }, "$name: $runs")
                scene.sendPointerEvent(PointerEventType.Release, from + step * 12f, timeMillis = 100_400, type = PointerType.Touch)
            }
        }
    }
}
