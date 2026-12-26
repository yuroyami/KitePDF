package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A viewport that changes size keeps the point of the page at its centre, and the pan stays
 * inside the new bounds, so a zoomed page never ends up outside a smaller viewport (#399).
 */
class PanResizeSceneTest {

    /** One page of [width] x [height] pt. */
    private fun pagePdf(width: Int, height: Int): ByteArray {
        val sb = StringBuilder("%PDF-1.7\n")
        val offsets = ArrayList<Int>()
        fun add(body: String) {
            offsets.add(sb.length)
            sb.append("${offsets.size} 0 obj\n$body\nendobj\n")
        }
        add("<< /Type /Catalog /Pages 2 0 R >>")
        add("<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 $width $height] >>")
        add("<< /Type /Page /Parent 2 0 R /Resources << >> >>")
        val xref = sb.length
        sb.append("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) sb.append("${offset.toString().padStart(10, '0')} 00000 n \n")
        sb.append("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return sb.toString().encodeToByteArray()
    }

    /**
     * Shows a [page]-sized page in [layout] in a viewport of [start], zooms to [zoom], pans by
     * [pan], and then checks the pan after each size in [steps]: the size, and the pan expected.
     */
    private fun check(
        layout: KiteDocLayout,
        page: IntSize,
        start: IntSize,
        zoom: Float,
        pan: Offset,
        steps: List<Pair<IntSize, Offset>>,
    ) {
        forBothEffectOrders { queued ->
            val doc = PdfDocument.open(pagePdf(page.width, page.height))
            lateinit var state: KiteDocViewState
            var box by mutableStateOf(start)
            val (scene, driver) = drivenScene(1000, 1000, queued) {
                state = rememberKiteDocViewState(doc)
                Box(Modifier.size(box.width.dp, box.height.dp)) {
                    KiteDocView(
                        state = state,
                        modifier = Modifier.size(box.width.dp, box.height.dp),
                        layout = layout,
                        zoomSpec = KiteZoomSpec(resetZoomOnPageChange = false),
                    )
                }
            }
            scene.use {
                driver.pumpUntilState { state.pageGeometry.isNotEmpty() || layout is KiteDocLayout.Continuous }
                driver.pumpFrames(4)
                onTestUiThread { state.setZoom(zoom) }
                onTestUiThread { state.panBy(pan) }
                driver.pumpFrames(2)
                for ((size, expected) in steps) {
                    box = size
                    driver.pumpFrames(3)
                    val name = "${layout::class.simpleName} at $size"
                    assertEquals(expected.x, state.panOffset.x, 0.5f, "$name: pan x")
                    assertEquals(expected.y, state.panOffset.y, 0.5f, "$name: pan y")
                }
            }
        }
    }

    @Test
    fun a_pager_keeps_its_pan_inside_a_viewport_that_shrinks_grows_or_turns() {
        // A 1,000 x 200 page at zoom 3 panned to its right edge: the bound is 1,000 at 1,000 wide,
        // and the page is five times narrower at 200 wide, where the bound is 200.
        check(
            KiteDocLayout.SinglePage(0), page = IntSize(1000, 200), start = IntSize(1000, 200), zoom = 3f,
            pan = Offset(1000f, 0f),
            steps = listOf(
                IntSize(200, 200) to Offset(200f, 0f),
                IntSize(1000, 200) to Offset(1000f, 0f),
                IntSize(200, 1000) to Offset(200f, 0f),
            ),
        )
    }

    @Test
    fun a_vertical_strip_keeps_its_pan_inside_a_narrower_viewport() {
        check(
            KiteDocLayout.Continuous(), page = IntSize(400, 400), start = IntSize(400, 400), zoom = 2f,
            pan = Offset(400f, 0f),
            steps = listOf(IntSize(200, 400) to Offset(100f, 0f), IntSize(400, 400) to Offset(200f, 0f)),
        )
    }

    @Test
    fun a_horizontal_strip_keeps_its_pan_inside_a_lower_viewport() {
        check(
            KiteDocLayout.Continuous(orientation = Orientation.Horizontal), page = IntSize(400, 400), start = IntSize(400, 400),
            zoom = 2f, pan = Offset(0f, 400f),
            steps = listOf(IntSize(400, 200) to Offset(0f, 100f), IntSize(400, 400) to Offset(0f, 200f)),
        )
    }

    /** Shows [state] in [layout] in a box of [start], and gives [block] a way to resize that box. */
    private fun resizing(state: KiteDocViewState, layout: KiteDocLayout, start: IntSize, block: ViewerScene.(resize: (IntSize) -> Unit) -> Unit) {
        var box by mutableStateOf(start)
        viewerSceneOf(state, 700, 700, content = {
            Box(Modifier.size(box.width.dp, box.height.dp)) {
                KiteDocView(state = state, modifier = Modifier.size(box.width.dp, box.height.dp), layout = layout, pageSpacing = 0.dp)
            }
        }) {
            block { size ->
                box = size
                // The first frame at the new size is right already.
                driver.pumpFrames(2)
            }
        }
    }

    private fun ViewerScene.atCentre(size: IntSize) = onTestUiThread { state.hitTestDisplay(Offset(size.width / 2f, size.height / 2f)) }!!

    /** A tall page that scrolls inside a pager keeps the line at the centre of the view (#1310). */
    @Test
    fun a_tall_page_in_a_pager_keeps_its_centre_when_the_view_turns() {
        val upright = IntSize(300, 400)
        for (orientation in Orientation.entries) for (zoom in listOf(1f, 2f)) {
            val state = KiteDocViewState(evenPdf(2, 300, 1500))
            resizing(state, KiteDocLayout.Paged(orientation, fit = KitePageFit.WIDTH), upright) { resize ->
                onTestUiThread {
                    state.setZoom(zoom)
                    state.panBy(Offset(0f, -500f))
                }
                val before = atCentre(upright)
                for (size in listOf(IntSize(600, 300), upright, IntSize(300, 250), IntSize(500, 600), upright)) {
                    resize(size)
                    val now = atCentre(size)
                    assertEquals(before.y, now.y, 2.0, "$orientation at zoom $zoom, $size: y")
                    assertEquals(before.x, now.x, 2.0, "$orientation at zoom $zoom, $size: x")
                }
            }
        }
    }

    /** A reader at the top of a tall page is at the top after a resize too, as when a keyboard opens. */
    @Test
    fun the_top_of_a_tall_page_stays_at_the_top() {
        val state = KiteDocViewState(evenPdf(2, 300, 1500))
        resizing(state, KiteDocLayout.Paged(fit = KitePageFit.WIDTH), IntSize(300, 600)) { resize ->
            for (size in listOf(IntSize(300, 300), IntSize(600, 300), IntSize(300, 600))) {
                resize(size)
                assertEquals(0f, placeOf(0).top, 1f, "$size")
            }
        }
        val strip = KiteDocViewState(evenPdf(4, 300, 400))
        resizing(strip, KiteDocLayout.Continuous(), IntSize(300, 600)) { resize ->
            for (size in listOf(IntSize(300, 300), IntSize(600, 300), IntSize(300, 600))) {
                resize(size)
                assertEquals(0f, placeOf(0).top, 1f, "strip, $size")
            }
        }
    }

    /** A strip keeps the page and the line at the centre of the view, wherever it stands (#1041). */
    @Test
    fun a_strip_keeps_its_centre_when_the_view_turns() {
        val upright = IntSize(300, 660)
        val turned = IntSize(660, 300)
        val layouts = listOf(
            KiteDocLayout.Continuous(), KiteDocLayout.Continuous(fit = KitePageFit.PAGE),
            KiteDocLayout.Continuous(Orientation.Horizontal), KiteDocLayout.Continuous(Orientation.Horizontal, reverseLayout = true),
        )
        for (layout in layouts) for (zoom in listOf(1f, 2f)) for (offset in listOf(0, 150, 360)) {
            val state = KiteDocViewState(evenPdf(12, 612, 792))
            val start = if (layout.orientation == Orientation.Vertical) upright else turned
            resizing(state, layout, start) { resize ->
                driver.runOnUi { state.scrollTo(KiteScrollPosition(state.locationOf(4)!!, offset)) }
                onTestUiThread { state.setZoom(zoom) }
                driver.pumpFrames(3)
                val before = atCentre(start)
                val current = state.currentPage
                for (size in listOf(if (start == upright) turned else upright, start, IntSize(400, 500), start)) {
                    resize(size)
                    val name = "$layout at zoom $zoom, offset $offset, $size"
                    val now = atCentre(size)
                    assertEquals(before.pageIndex, now.pageIndex, "$name: page at the centre")
                    // The list stands on whole pixels, and a page is smaller than its 792 points here.
                    assertEquals(before.y, now.y, 8.0, "$name: y")
                    assertEquals(before.x, now.x, 8.0, "$name: x")
                    // A page that reached into the view above the centre can be past its edge in a lower view.
                    val expected = if (current in state.visiblePages) current else now.pageIndex
                    assertEquals(expected, state.currentPage, "$name: current page")
                    if (size == start) assertEquals(current, state.currentPage, "$name: current page")
                }
            }
        }
    }

    /** A window that a hand drags changes size by a pixel a frame, and the strip stays in its place all the way (#1041). */
    @Test
    fun a_strip_keeps_its_centre_through_a_run_of_small_resizes() {
        val layouts = listOf(
            KiteDocLayout.Continuous(), KiteDocLayout.Continuous(fit = KitePageFit.PAGE),
            KiteDocLayout.Continuous(Orientation.Horizontal), KiteDocLayout.Continuous(Orientation.Horizontal, reverseLayout = true),
        )
        for (layout in layouts) for (zoom in listOf(1f, 2f)) {
            val state = KiteDocViewState(evenPdf(12, 612, 792))
            val start = IntSize(500, 460)
            resizing(state, layout, start) { resize ->
                driver.runOnUi { state.scrollTo(KiteScrollPosition(state.locationOf(4)!!, 150)) }
                onTestUiThread { state.setZoom(zoom) }
                driver.pumpFrames(3)
                val before = atCentre(start)
                val current = state.currentPage
                val less = (2..200 step 2).toList()
                for (by in less + less.reversed() + 0) {
                    val size = IntSize(start.width - by, start.height - by)
                    resize(size)
                    val name = "$layout at zoom $zoom, $size"
                    val now = atCentre(size)
                    assertEquals(before.pageIndex, now.pageIndex, "$name: page at the centre")
                    assertEquals(before.y, now.y, 8.0, "$name: y")
                    assertEquals(before.x, now.x, 8.0, "$name: x")
                }
                assertEquals(current, state.currentPage, "$layout at zoom $zoom: current page")
                // A reader who scrolls between two resizes keeps the new place, and not the old one.
                driver.runOnUi { state.scrollTo(KiteScrollPosition(state.locationOf(7)!!, 150)) }
                driver.pumpFrames(3)
                val moved = atCentre(start)
                resize(IntSize(460, 420))
                assertEquals(moved.pageIndex, atCentre(IntSize(460, 420)).pageIndex, "$layout at zoom $zoom: after a scroll")
            }
        }
    }
}
