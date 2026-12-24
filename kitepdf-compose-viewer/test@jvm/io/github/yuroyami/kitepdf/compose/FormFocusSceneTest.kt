package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import io.github.yuroyami.kitepdf.PdfChoiceSelection
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfFormState
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.PdfScriptHandler
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The field that has the caret stays in view (#1304). */
class FormFocusSceneTest {

    /** Keeps every key and every choice, as fields with no scripts do. */
    private class Scripts(document: PdfDocument) : PdfScriptHandler {
        override val formState: PdfFormState = PdfFormState(document)
        override suspend fun commitChoice(fieldName: String, selection: PdfChoiceSelection): Boolean = formState.setChoiceSelection(fieldName, selection)
        override suspend fun keystroke(fieldName: String, change: String, selectionStart: Int, selectionEnd: Int): String {
            val current = formState.value(fieldName).orEmpty()
            val start = selectionStart.coerceIn(0, current.length)
            return current.take(start) + change + current.drop(selectionEnd.coerceIn(start, current.length))
        }
    }

    /** [pages] pages of 300 x 600; each has the fields of [fields] that name it, as dictionaries without their /Rect type. */
    private fun form(pages: Int, fields: List<Pair<Int, String>>): PdfDocument {
        val firstField = 3 + pages
        val kids = (0 until pages).joinToString(" ") { "${3 + it} 0 R" }
        val bodies = ArrayList<String>()
        bodies += "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [${fields.indices.joinToString(" ") { "${firstField + it} 0 R" }}] >> >>"
        bodies += "<< /Type /Pages /Kids [$kids] /Count $pages /MediaBox [0 0 300 600] >>"
        for (page in 0 until pages) {
            val own = fields.indices.filter { fields[it].first == page }.joinToString(" ") { "${firstField + it} 0 R" }
            bodies += "<< /Type /Page /Parent 2 0 R /Resources << >> /Annots [$own] >>"
        }
        for ((_, field) in fields) bodies += "<< /Type /Annot /Subtype /Widget /DA (/Helv 12 Tf 0 g) $field >>"
        return PdfDocument.open(pdfOf(bodies))
    }

    private fun textField(name: String, rect: String, flags: Int = 0) = "/FT /Tx /T ($name) /V () /Ff $flags /Rect [$rect]"

    private fun ViewerScene.boxOf(name: String): Rect = onTestUiThread {
        val document = state.document as PdfDocument
        document.pages.forEachIndexed { slot, page ->
            val rect = page.visibleWidgets().firstOrNull { it.field.fullyQualifiedName == name }?.widget?.rect
            if (rect != null) return@onTestUiThread state.displayRectToViewport(slot, page.pageToDisplay(rect)) ?: Rect.Zero
        }
        throw AssertionError("no field $name")
    }

    private fun withForm(document: PdfDocument, height: Int = 600, width: Int = 300, layout: KiteDocLayout = KiteDocLayout.Paged(), block: ViewerScene.(Scripts, setHeight: (Int) -> Unit) -> Unit) {
        val scripts = Scripts(document)
        val state = KiteDocViewState(document)
        var shown by mutableIntStateOf(height)
        viewerSceneOf(state, width, height, content = {
            KiteDocView(state = state, modifier = Modifier.fillMaxWidth().height(shown.dp), layout = layout, scripts = scripts, zoomSpec = KiteZoomSpec(doubleTapEnabled = false))
        }) { block(scripts) { onTestUiThread { shown = it } } }
    }

    private fun ViewerScene.assertInView(name: String, height: Int, case: String) {
        val box = boxOf(name)
        assertTrue(box.top >= -1f && box.bottom <= height + 1f, "$case: the field $name at $box is not in a view $height high")
    }

    /** A keyboard takes the lower half of the view, and the field above it stays in sight (#1304). */
    @Test
    fun the_field_with_the_caret_stays_in_a_view_that_gets_lower() {
        val layouts = listOf(
            KiteDocLayout.Continuous() to 300,
            KiteDocLayout.Continuous(fit = KitePageFit.PAGE) to 300,
            KiteDocLayout.Paged() to 300,
            KiteDocLayout.Paged(Orientation.Vertical, fit = KitePageFit.WIDTH) to 300,
            KiteDocLayout.SinglePage(0) to 300,
            KiteDocLayout.Spread() to 600,
        )
        for ((layout, width) in layouts) for (zoom in listOf(1f, 2f)) for (page in listOf(0, 1)) {
            if (page == 1 && layout !is KiteDocLayout.Spread) continue
            val case = "$layout at zoom $zoom, page $page"
            val document = form(2, listOf(page to textField("low", "20 60 280 90")))
            withForm(document, width = width, layout = layout) { _, setHeight ->
                driver.pumpUntilState { state.stripSettled && state.pageGeometry.containsKey(page) }
                onTestUiThread {
                    state.setZoom(zoom)
                    val box = assertNotNull(state.displayRectToViewport(page, KiteRectangle(20.0, 510.0, 280.0, 540.0)))
                    // The bottom of the page, so the reader sees the field that they tap.
                    state.moveView(Offset(0f, minOf(0f, 590f - box.bottom)))
                    state.panBy(Offset((width / 2f - box.center.x).coerceIn(-300f, 300f), 0f))
                }
                driver.pumpFrames(5)
                val at = boxOf("low")
                assertTrue(at.center.y in 0f..600f && at.center.x in 0f..width.toFloat(), "$case: the field shows at $at")
                click(at.center)
                driver.pumpUntilState { state.focusedField == "low" }
                driver.pumpFrames(5)
                setHeight(300)
                driver.pumpUntilState { state.viewportSize.height == 300 }
                driver.pumpFrames(10)
                assertInView("low", 300, case)
                assertEquals("low", state.focusedField, case)
                assertEquals(zoom, state.zoom, case)
            }
        }
    }

    /** A reader who moves the page away from the field keeps it there, and a view that grows moves nothing. */
    @Test
    fun a_reader_can_scroll_away_from_the_field() {
        val document = form(3, listOf(0 to textField("top", "20 500 280 540")))
        withForm(document, layout = KiteDocLayout.Continuous()) { _, setHeight ->
            click(boxOf("top").center)
            driver.pumpUntilState { state.focusedField == "top" }
            driver.pumpFrames(5)
            driver.runOnUi { state.scrollToPage(2) }
            driver.pumpFrames(10)
            val away = state.currentScrollPosition
            assertEquals(2, away.location.page)
            setHeight(400)
            driver.pumpUntilState { state.viewportSize.height == 400 }
            driver.pumpFrames(10)
            assertEquals(2, state.currentPage, "the view went back to the field")
        }
    }
}
