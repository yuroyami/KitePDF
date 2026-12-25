package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KiteRectangle
import java.util.Collections
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A view in a parent that scrolls has no bound on one axis. The page is where the state says it is there too (#1315). */
class UnboundedViewSceneTest {

    /** Two pages of 200 x 300 points, green in /Rect [20 200 180 280], which is a link. */
    private fun linkPdf(): PdfDocument {
        val content = "0 1 0 rg 20 200 160 80 re f"
        val page = "<< /Type /Page /Parent 2 0 R /Resources << >> /Contents 5 0 R /Annots [6 0 R] >>"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 200 300] >>",
            page, page,
            "<< /Length ${content.length} >>\nstream\n$content\nendstream",
            "<< /Type /Annot /Subtype /Link /Rect [20 200 180 280] /Border [0 0 0] /A << /S /URI /URI (https://example.com/) >> >>",
        )
        val sb = StringBuilder("%PDF-1.7\n")
        val offsets = objects.mapIndexed { i, body -> sb.length.also { sb.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = sb.length
        sb.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) sb.append("${offset.toString().padStart(10, '0')} 00000 n \n")
        sb.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return PdfDocument.open(sb.toString().encodeToByteArray())
    }

    private fun check(layout: KiteDocLayout, sideways: Boolean) {
        val name = "$layout, ${if (sideways) "row" else "column"}"
        val state = KiteDocViewState(linkPdf())
        val links = Collections.synchronizedList(ArrayList<Any>())
        viewerSceneOf(state, 200, 400, content = {
            val view: @androidx.compose.runtime.Composable (Modifier) -> Unit = {
                KiteDocView(state = state, modifier = it, layout = layout, onLinkTap = { link -> links += link; true })
            }
            if (sideways) Row(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
                view(Modifier.fillMaxHeight())
                Spacer(Modifier.width(500.dp))
            } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                view(Modifier.fillMaxWidth())
                Spacer(Modifier.height(500.dp))
            }
        }) {
            driver.pumpUntil { map -> (0 until 200 step 5).any { x -> (0 until 400 step 5).any { map[x, it].isGreen() } } }
            driver.pumpFrames(30)
            val map = pixels(1)
            val green = ArrayList<Offset>()
            for (y in 0 until 400) for (x in 0 until 200) if (map[x, y].isGreen()) green += Offset(x.toFloat(), y.toFloat())
            // Page 0 has the leftmost green in every layout here.
            val rect = onTestUiThread { assertNotNull(state.pageRectToViewport(0, KiteRectangle(20.0, 200.0, 180.0, 280.0)), name) }
            assertEquals(green.minOf { it.x }, rect.left, 1.5f, "$name: left of $rect")
            assertEquals(green.minOf { it.y }, rect.top, 1.5f, "$name: top of $rect")
            assertEquals(green.maxOf { it.y } + 1, rect.bottom, 1.5f, "$name: bottom of $rect")
            click(Rect(rect.left, rect.top, minOf(rect.right, 200f), rect.bottom).center)
            driver.pumpUntilState { links.isNotEmpty() }
            assertEquals(1, links.size, name)
        }
    }

    private fun Color.isGreen() = green > 0.9f && red < 0.2f && blue < 0.2f

    @Test
    fun a_view_in_a_scrolling_column_is_where_it_says() {
        for (layout in listOf(KiteDocLayout.SinglePage(0), KiteDocLayout.Paged(Orientation.Horizontal), KiteDocLayout.Spread(Orientation.Horizontal))) check(layout, sideways = false)
    }

    @Test
    fun a_view_in_a_scrolling_row_is_where_it_says() {
        check(KiteDocLayout.SinglePage(0), sideways = true)
    }

    /** The pages of a spread keep their shape and touch in the middle, in a column as in a box. */
    @Test
    fun a_spread_in_a_scrolling_column_is_as_high_as_its_pages() {
        val state = KiteDocViewState(sizedPdf(200 to 300, 200 to 200))
        viewerSceneOf(state, 400, 400, content = {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                KiteDocView(state = state, modifier = Modifier.fillMaxWidth(), layout = KiteDocLayout.Spread())
                Spacer(Modifier.height(500.dp))
            }
        }) {
            assertTrue(abs(placeOf(0).height - 300f) < 1f && abs(placeOf(0).top) < 1f, "${placeOf(0)}")
            assertTrue(abs(placeOf(1).top - 50f) < 1f && abs(placeOf(1).left - 200f) < 1f, "${placeOf(1)}")
        }
    }

    /** Pages of unequal size in one pager: a shorter page is at the start of the view, and is where the state says (#1315). */
    private fun checkUnequal(layout: KiteDocLayout, sideways: Boolean, zoom: Float) {
        val name = "$layout, ${if (sideways) "row" else "column"}, zoom $zoom"
        val sizes = if (sideways) listOf(300 to 200, 100 to 200, 300 to 200) else listOf(200 to 300, 200 to 100, 200 to 300)
        val state = KiteDocViewState(sizedPdf(*sizes.toTypedArray()) { page -> if (page == 1) flood(Color.Green, sizes[page].first, sizes[page].second) })
        val taps = Collections.synchronizedList(ArrayList<Offset>())
        viewerSceneOf(state, if (sideways) 400 else 200, if (sideways) 200 else 400, content = {
            val view: @androidx.compose.runtime.Composable (Modifier) -> Unit = {
                KiteDocView(state = state, modifier = it, layout = layout, onTap = { at -> taps += at })
            }
            if (sideways) Row(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) { view(Modifier.fillMaxHeight()) }
            else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { view(Modifier.fillMaxWidth()) }
        }) {
            driver.runOnUi { state.scrollToPage(1) }
            onTestUiThread { state.setZoom(zoom) }
            driver.pumpFrames(5)
            driver.pumpUntil { map -> (0 until map.height step 5).any { y -> (0 until map.width step 5).any { map[it, y].isGreen() } } }
            val map = pixels(30)
            val green = ArrayList<Offset>()
            for (y in 0 until map.height) for (x in 0 until map.width) if (map[x, y].isGreen()) green += Offset(x.toFloat(), y.toFloat())
            val place = placeOf(1).intersect(Rect(0f, 0f, state.viewportSize.width.toFloat(), state.viewportSize.height.toFloat()))
            assertEquals(green.minOf { it.x }, place.left, 1.5f, "$name: left of $place")
            assertEquals(green.minOf { it.y }, place.top, 1.5f, "$name: top of $place")
            assertEquals(green.maxOf { it.x } + 1, place.right, 1.5f, "$name: right of $place")
            assertEquals(green.maxOf { it.y } + 1, place.bottom, 1.5f, "$name: bottom of $place")
            if (zoom == 1f) assertEquals(Offset.Zero, place.topLeft, "$name: $place")
            val hit = onTestUiThread { state.hitTestDisplay(place.center) }
            assertEquals(1, hit?.pageIndex, name)
            click(place.center)
            driver.pumpUntilState { taps.isNotEmpty() }
            assertTrue((taps.single() - place.center).getDistance() < 1.5f, "$name: a tap at ${taps.single()} and not ${place.center}")
        }
    }

    @Test
    fun a_page_shorter_than_its_neighbours_is_where_the_state_says() {
        for (zoom in listOf(1f, 2f)) {
            checkUnequal(KiteDocLayout.Paged(Orientation.Horizontal), sideways = false, zoom)
            checkUnequal(KiteDocLayout.Paged(Orientation.Horizontal, fit = KitePageFit.WIDTH), sideways = false, zoom)
            checkUnequal(KiteDocLayout.Paged(Orientation.Vertical), sideways = true, zoom)
        }
    }

    /** A spread of short pages beside one of tall pages is at the top too. */
    @Test
    fun a_spread_shorter_than_its_neighbour_is_where_the_state_says() {
        val state = KiteDocViewState(sizedPdf(200 to 300, 200 to 300, 200 to 100, 200 to 100) { page -> if (page > 1) flood(Color.Green, 200, 100) })
        viewerSceneOf(state, 400, 400, content = {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                KiteDocView(state = state, modifier = Modifier.fillMaxWidth(), layout = KiteDocLayout.Spread())
            }
        }) {
            driver.runOnUi { state.scrollToPage(2) }
            driver.pumpUntil { it[100, 50].isGreen() }
            val map = pixels(30)
            assertTrue(map[100, 5].isGreen() && map[300, 95].isGreen() && !map[100, 110].isGreen(), "the spread is not at the top")
            assertEquals(Rect(0f, 0f, 200f, 100f), placeOf(2))
            assertEquals(Rect(200f, 0f, 400f, 100f), placeOf(3))
        }
    }
}
