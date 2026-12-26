package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfFormState
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.PdfScriptHandler
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The caret and the selection of a text field show, and a tap puts the insertion point at the letter it hits (#1305). */
@OptIn(InternalComposeUiApi::class)
class FieldCaretSceneTest {

    /** Keeps every key, as a field with no scripts does. */
    private class Scripts(document: PdfDocument) : PdfScriptHandler {
        override val formState: PdfFormState = PdfFormState(document)
        override suspend fun keystroke(fieldName: String, change: String, selectionStart: Int, selectionEnd: Int): String {
            val current = formState.value(fieldName).orEmpty()
            val start = selectionStart.coerceIn(0, current.length)
            return current.take(start) + change + current.drop(selectionEnd.coerceIn(start, current.length))
        }
    }

    private val field = KiteRectangle(60.0, 140.0, 240.0, 160.0)

    private fun withField(entries: String = "/V (abcdef)", rotate: Int = 0, theme: KiteDocViewColors = KiteDocViewColors(), block: ViewerScene.(Scripts) -> Unit) {
        val document = PdfDocument.open(
            pdfOf(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] >> >>",
                    "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 300 300] >>",
                    "<< /Type /Page /Parent 2 0 R /Rotate $rotate /Resources << >> /Annots [4 0 R] >>",
                    "<< /Type /Annot /Subtype /Widget /FT /Tx /T (word) $entries /DA (/Helv 12 Tf 0 g) /Rect [60 140 240 160] >>",
                ),
            ),
        )
        val scripts = Scripts(document)
        val state = KiteDocViewState(document)
        viewerSceneOf(state, 300, 300, content = {
            KiteDocView(
                state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), scripts = scripts, colors = theme,
                zoomSpec = KiteZoomSpec(doubleTapEnabled = false),
            )
        }) { block(scripts) }
    }

    /** Where the point ([x], [y]) of the page shows in the view. */
    private fun ViewerScene.at(x: Double, y: Double): Offset = areaOf(KiteRectangle(x, y, x, y)).topLeft

    private fun ViewerScene.areaOf(rect: KiteRectangle): Rect = onTestUiThread {
        val page = state.pageAt(0) as PdfPage
        state.displayRectToViewport(0, page.pageToDisplay(rect))!!
    }

    private fun ViewerScene.focusAt(point: Offset) {
        click(point)
        driver.pumpUntilState { state.focusedField == "word" && state.fieldSelection != null }
        driver.pumpFrames(5)
    }

    private fun ViewerScene.type(char: Char) {
        val awt = java.awt.event.KeyEvent(javax.swing.JLabel(), java.awt.event.KeyEvent.KEY_TYPED, 0L, 0, java.awt.event.KeyEvent.VK_UNDEFINED, char)
        scene.sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.Unknown, codePoint = char.code, nativeEvent = awt))
    }

    private fun ViewerScene.press(key: Key, shift: Boolean = false) {
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, isShiftPressed = shift))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp, isShiftPressed = shift))
        // The input takes its new selection with a frame, and the next key starts from it.
        driver.pumpFrames(1)
    }

    /** The columns of the field in which a pixel is not the one of [before]. */
    private fun ViewerScene.changedColumns(before: PixelMap): List<Int> {
        val now = pixels(1)
        val area = areaOf(field)
        return (area.left.toInt() until area.right.toInt()).filter { x ->
            (area.top.toInt() until area.bottom.toInt()).any { y -> now[x, y] != before[x, y] }
        }
    }

    /** Pumps frames until the caret is in the shown part of its blink, and gives the columns it covers. */
    private fun ViewerScene.caretColumns(before: PixelMap): List<Int> {
        driver.pumpUntilState { state.caretShown }
        return changedColumns(before)
    }

    @Test
    fun the_caret_shows_and_the_arrow_keys_move_it() = withField { _ ->
        val before = pixels(3)
        focusAt(at(200.0, 150.0))
        // Behind the last letter: Helvetica at 12 points, one point inside the widget.
        val end = caretColumns(before)
        val expected = 61.0 + 12 * (556 * 4 + 500 + 278) / 1000.0
        assertTrue(end.isNotEmpty() && end.size <= 3, "the caret changed the columns $end")
        assertEquals(expected, end.average(), 1.5, "the caret is not behind the text: $end")
        press(Key.DirectionLeft)
        press(Key.DirectionLeft)
        driver.pumpFrames(3)
        val moved = caretColumns(before)
        assertEquals(end.average() - 12 * (556 + 278) / 1000.0, moved.average(), 1.5, "two arrow keys moved the caret from $end to $moved")
        // The caret goes away and comes back.
        driver.pumpUntilState { !state.caretShown }
        assertEquals(emptyList(), changedColumns(before), "the caret stays in the hidden part of its blink")
        driver.pumpUntilState { state.caretShown }
    }

    /** A blink draws the caret alone: a form of many fields does not draw them all twice a second. */
    @Test
    fun a_blink_does_not_draw_the_fields_again() {
        var greens = 0
        val theme = io.github.yuroyami.kitepdf.core.render.ReaderTheme(io.github.yuroyami.kitepdf.core.render.RgbColor.WHITE) { color ->
            if (color.g == 1.0 && color.r == 0.0) greens++
            color
        }
        withField("/V (abcdef) /MK << /BG [0 1 0] >>", theme = KiteDocViewColors(theme = theme)) { _ ->
            focusAt(at(200.0, 150.0))
            driver.pumpFrames(5)
            val drawn = onTestUiThread { greens }
            assertTrue(drawn > 0, "the field drew without its background, so this test shows nothing")
            repeat(2) {
                driver.pumpUntilState { !state.caretShown }
                driver.pumpFrames(2)
                driver.pumpUntilState { state.caretShown }
                driver.pumpFrames(2)
            }
            assertEquals(drawn, onTestUiThread { greens }, "the caret blinked and the field drew again")
        }
    }

    @Test
    fun an_empty_field_shows_its_caret() {
        for ((entries, x) in listOf("/V ()" to 61.0, "/V () /Q 1" to 150.0, "/V () /Q 2" to 239.0)) withField(entries) { _ ->
            val before = pixels(3)
            focusAt(at(100.0, 150.0))
            assertEquals(x, caretColumns(before).average(), 1.5, "the caret of a field with $entries")
        }
    }

    @Test
    fun a_selection_shows_over_its_letters() = withField { _ ->
        val before = pixels(3)
        focusAt(at(200.0, 150.0))
        press(Key.DirectionLeft, shift = true)
        press(Key.DirectionLeft, shift = true)
        driver.pumpUntilState { state.fieldSelection?.length == 2 }
        val columns = changedColumns(before)
        assertEquals(12 * (556 + 278) / 1000.0, columns.size.toDouble(), 2.0, "the wash over two letters covers $columns")
    }

    @Test
    fun a_tap_puts_the_insertion_point_at_the_letter() {
        for (rotate in listOf(0, 90, 180, 270)) for (zoom in listOf(1f, 2f)) withField(rotate = rotate) { scripts ->
            /** Clicks the point of the page, which a zoomed page may have to bring into view first. */
            fun focusOn(x: Double) {
                onTestUiThread { state.panBy(Offset(150f, 150f) - at(x, 150.0)) }
                driver.pumpFrames(1)
                focusAt(at(x, 150.0))
            }
            onTestUiThread { state.setZoom(zoom) }
            driver.pumpFrames(3)
            focusOn(150.0)
            // Near the left edge of the first letter, in the field that has the caret already.
            focusOn(62.5)
            type('Y')
            driver.pumpUntilState { scripts.formState.value("word") == "Yabcdef" }
            // Between c and d, now that the text is wider by a Y.
            driver.pumpFrames(5)
            focusOn(61.0 + 12 * (667 + 556 * 2 + 500) / 1000.0)
            type('Z')
            driver.pumpUntilState { scripts.formState.value("word") == "YabcZdef" }
            type('W')
            driver.pumpUntilState { scripts.formState.value("word") == "YabcZWdef" }
        }
    }

    @Test
    fun the_first_tap_on_a_field_already_goes_to_the_letter() = withField { scripts ->
        focusAt(at(62.5, 150.0))
        type('Y')
        driver.pumpUntilState { scripts.formState.value("word") == "Yabcdef" }
    }

    @Test
    fun a_field_without_the_caret_draws_as_before() = withField { scripts ->
        val before = pixels(3)
        focusAt(at(200.0, 150.0))
        onTestUiThread { state.blurFocusedField() }
        driver.pumpUntilState { state.focusedField == null }
        driver.pumpFrames(5)
        assertEquals(emptyList(), changedColumns(before))
        assertEquals("abcdef", scripts.formState.value("word"))
    }

    @Test
    fun the_caret_shows_on_the_dark_paper_of_a_theme() = withField(theme = KiteDocViewColors(theme = io.github.yuroyami.kitepdf.core.render.ReaderTheme.Dark)) { _ ->
        val before = pixels(3)
        focusAt(at(200.0, 150.0))
        assertTrue(caretColumns(before).isNotEmpty(), "a black caret on dark paper")
    }
}
