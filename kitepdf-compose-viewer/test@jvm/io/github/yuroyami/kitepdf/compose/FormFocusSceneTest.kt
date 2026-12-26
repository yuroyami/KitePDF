package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.dp
import io.github.yuroyami.kitepdf.PdfChoiceSelection
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfFormState
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.PdfScriptHandler
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.test.Test
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The caret goes from field to field with Tab (#1318), and the field that has it stays in view (#1304). */
@OptIn(InternalComposeUiApi::class)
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

    private fun ViewerScene.type(char: Char) {
        val awt = java.awt.event.KeyEvent(javax.swing.JLabel(), java.awt.event.KeyEvent.KEY_TYPED, 0L, 0, java.awt.event.KeyEvent.VK_UNDEFINED, char)
        scene.sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.Unknown, codePoint = char.code, nativeEvent = awt))
        driver.pumpFrames(5)
    }

    private fun ViewerScene.tab(back: Boolean = false) {
        scene.sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyDown, isShiftPressed = back))
        scene.sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyUp, isShiftPressed = back))
    }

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

    @Test
    fun tab_goes_from_field_to_field_and_back() {
        val document = form(
            1,
            listOf(
                0 to textField("first", "20 500 280 540"),
                // Read only, so Tab goes past it.
                0 to textField("fixed", "20 440 280 480", flags = 1),
                0 to "/FT /Ch /T (size) /Ff 131072 /Opt [(Small) (Medium) (Large)] /V (Small) /Rect [20 380 280 420]",
                0 to textField("notes", "20 200 280 360", flags = 4096),
            ),
        )
        withForm(document) { scripts, _ ->
            click(boxOf("first").center)
            driver.pumpUntilState { state.focusedField == "first" }
            driver.pumpFrames(5)
            type('a')
            driver.pumpUntilState { scripts.formState.value("first") == "a" }
            tab()
            driver.pumpUntilState { state.choiceField == "size" }
            driver.pumpFrames(5)
            tab()
            driver.pumpUntilState { state.focusedField == "notes" }
            driver.pumpFrames(5)
            type('b')
            driver.pumpUntilState { scripts.formState.value("notes") == "b" }
            tab(back = true)
            driver.pumpUntilState { state.choiceField == "size" }
            driver.pumpFrames(5)
            tab(back = true)
            driver.pumpUntilState { state.focusedField == "first" }
            driver.pumpFrames(5)
            type('c')
            driver.pumpUntilState { scripts.formState.value("first").orEmpty().let { it.length == 2 && 'c' in it } }
            // Before the first field there is none, so the caret leaves, and the page keys work.
            tab(back = true)
            driver.pumpUntilState { state.focusedField == null && state.choiceField == null }
            assertEquals("Small", scripts.formState.value("size"), "a tab through the choice changed it")
            assertEquals("b", scripts.formState.value("notes"), "a tab was typed into the field of several lines")
        }
    }

    @Test
    fun tab_goes_on_to_the_next_page_that_has_a_field() {
        for (layout in listOf(KiteDocLayout.Paged(), KiteDocLayout.Continuous(), KiteDocLayout.Spread())) {
            val document = form(5, listOf(0 to textField("first", "20 500 280 540"), 4 to textField("last", "20 60 280 100")))
            withForm(document, width = 600, layout = layout) { scripts, _ ->
                driver.pumpUntilState { state.stripSettled }
                click(boxOf("first").center)
                driver.pumpUntilState { state.focusedField == "first" }
                driver.pumpFrames(5)
                tab()
                driver.pumpUntilState { state.focusedField == "last" }
                driver.pumpFrames(10)
                assertInView("last", 600, "$layout, on")
                type('z')
                driver.pumpUntilState { scripts.formState.value("last") == "z" }
                tab(back = true)
                driver.pumpUntilState { state.focusedField == "first" }
                driver.pumpFrames(10)
                assertInView("first", 600, "$layout, back")
                type('y')
                driver.pumpUntilState { scripts.formState.value("first") == "y" }
            }
        }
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
                onTestUiThread { state.setZoom(zoom) }
                driver.pumpFrames(2)
                // The bottom of the page, so the reader sees the field that they tap.
                driver.runOnUi { state.scrollTo(state.locationOf(page)!!, KiteRectangle(20.0, 510.0, 280.0, 540.0)) }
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

    /** A drag that takes the scroll away while a field comes into view does not end that for the fields after it. */
    @Test
    fun a_field_comes_into_view_after_a_drag_took_the_scroll() {
        val document = form(2, listOf(0 to textField("low", "20 60 280 90")))
        withForm(document, layout = KiteDocLayout.Continuous()) { _, setHeight ->
            driver.pumpUntilState { state.stripSettled && state.pageGeometry.containsKey(0) }
            click(boxOf("low").center)
            driver.pumpUntilState { state.focusedField == "low" }
            driver.pumpFrames(5)
            val strip = onTestUiThread { state.adapter as LazyListScrollAdapter }
            driver.runOnUi {
                // The field is out of sight, so that showing it needs the scroll.
                state.scrollToPage(1)
                val drag = launch(start = CoroutineStart.UNDISPATCHED) { strip.holdScroll { awaitCancellation() } }
                assertFailsWith<CancellationException> { state.revealWidget(assertNotNull(state.inputWidgetBox)) }
                drag.cancelAndJoin()
                state.scrollToPage(0)
            }
            driver.pumpFrames(5)
            val drag = onTestUiThread { CoroutineScope(Dispatchers.Unconfined).launch { strip.holdScroll { awaitCancellation() } } }
            setHeight(400)
            driver.pumpUntilState { state.viewportSize.height == 400 }
            driver.pumpFrames(10)
            onTestUiThread { drag.cancel() }
            driver.pumpFrames(5)
            setHeight(300)
            driver.pumpUntilState { state.viewportSize.height == 300 }
            driver.pumpFrames(10)
            assertInView("low", 300, "after a drag")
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
