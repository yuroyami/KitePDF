package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KiteTextLine
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubSettings
import io.github.yuroyami.kitepdf.writer.StandardFont
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A selection goes on over a page break, by its first drag and by its handles (#1312), and a long press takes a whole word (#1040). */
class SelectionPagesSceneTest {

    private fun linesPdf(count: Int = 6): PdfDocument = evenPdf(count, 200, 200) { page ->
        text(StandardFont.Helvetica, 12.0, 20.0, 160.0, "top line of page $page")
        text(StandardFont.Helvetica, 12.0, 20.0, 40.0, "last line of page $page")
    }

    private fun lineOf(document: KiteDocument, page: Int, start: String): KiteTextLine =
        document.pages[page].textContent()!!.blocks.flatMap { it.lines }.first { it.text.startsWith(start) }

    /** The middle of the letter [char] of the line of [page] that begins with [start], in the view. */
    private fun ViewerScene.letter(page: Int, start: String, char: Int): Offset {
        val line = lineOf(state.document, page, start)
        return onTestUiThread {
            assertNotNull(state.displayToViewport(page, (line.charEdges[char] + line.charEdges[char + 1]) / 2, (line.bounds.bottom + line.bounds.top) / 2))
        }
    }

    private val held = PointerButtons(isPrimaryPressed = true)
    private var clock = 100_000L

    private fun ViewerScene.send(kind: PointerEventType, at: Offset, type: PointerType) {
        clock += 20
        val buttons = if (type != PointerType.Mouse) null else if (kind == PointerEventType.Release) PointerButtons() else held
        scene.sendPointerEvent(kind, at, timeMillis = clock, type = type, buttons = buttons)
        driver.pumpFrames(1)
    }

    /** Takes a selection up at [from], with the mouse or by a long press, moves it to [to] and leaves the pointer down. */
    private fun ViewerScene.select(from: Offset, to: Offset, type: PointerType) {
        send(PointerEventType.Press, from, type)
        if (type == PointerType.Touch) {
            driver.pumpUntilState { state.selection != null }
            // The long press ends on the timer's thread, which may not wait for the next event yet.
            driver.pumpFrames(5)
        }
        val steps = ceil((to - from).getDistance() / 10).toInt()
        for (step in 1..steps) send(PointerEventType.Move, from + (to - from) * (step.toFloat() / steps), type)
    }

    private fun ViewerScene.lift(at: Offset, type: PointerType) {
        send(PointerEventType.Release, at, type)
        driver.pumpFrames(2)
    }

    @Test
    fun a_drag_over_a_page_break_selects_on_both_pages() {
        for ((layout, width, height) in listOf(Triple(KiteDocLayout.Continuous(), 200, 440), Triple(KiteDocLayout.Spread(), 400, 200))) {
            for (type in listOf(PointerType.Mouse, PointerType.Touch)) {
                val name = "${layout::class.simpleName} with ${if (type == PointerType.Mouse) "the mouse" else "a long press"}"
                viewerScene(KiteDocViewState(linesPdf()), width, height, layout = layout) {
                    // From "line" on the first page to the "l" of "line" on the second.
                    val to = letter(1, "top", 4)
                    select(letter(0, "last", 5), to, type)
                    val first = "line of page 0"
                    assertEquals("$first\ntop l", state.selection?.text, name)
                    lift(to, type)
                    val selection = assertNotNull(state.selection, name)
                    assertEquals(listOf(0, 1), selection.parts.map { it.pageIndex }, name)
                    assertEquals(listOf(first, "top l"), selection.parts.map { it.text }, name)
                    assertEquals(selection.parts[0].quads, selection.quads, name)
                    assertEquals(0, selection.pageIndex, name)
                    assertEquals(false, state.selectionInProgress, "$name: the drag did not end")
                }
            }
        }
    }

    @Test
    fun a_drag_back_over_a_page_break_selects_on_both_pages() {
        viewerScene(KiteDocViewState(linesPdf()), 200, 440) {
            val to = letter(0, "last", 5)
            select(letter(1, "top", 7), to, PointerType.Mouse)
            lift(to, PointerType.Mouse)
            assertEquals("line of page 0\ntop line", state.selection?.text)
        }
    }

    @Test
    fun a_drag_over_several_pages_takes_the_pages_between_whole() {
        viewerScene(KiteDocViewState(linesPdf()), 200, 640) {
            val to = letter(2, "top", 2)
            select(letter(0, "last", 0), to, PointerType.Mouse)
            lift(to, PointerType.Mouse)
            val whole = state.pageAt(1)!!.textContent()!!.let { it.copyText(0, it.charCount - 1) }
            assertTrue("top line of page 1" in whole && "last line of page 1" in whole)
            assertEquals("last line of page 0\n$whole\ntop", state.selection?.text)
        }
    }

    @Test
    fun a_selection_over_two_pages_highlights_on_both() {
        viewerScene(KiteDocViewState(linesPdf()), 200, 440) {
            val to = letter(1, "top", 7)
            select(letter(0, "last", 0), to, PointerType.Mouse)
            lift(to, PointerType.Mouse)
            val spots = listOf(letter(0, "last", 6), letter(1, "top", 1)).map { Offset(it.x, it.y - 6f) }
            fun tinted(): List<Boolean> = pixels().let { map -> spots.map { map[it.x.toInt(), it.y.toInt()].let { c -> c.red + c.green + c.blue < 2.9f } } }
            driver.pumpFrames(40)
            assertEquals(listOf(true, true), tinted(), "the selection shows on both pages")
            val parts = state.selection!!.parts
            onTestUiThread { state.clearSelection() }
            driver.pumpFrames(2)
            assertEquals(listOf(false, false), tinted(), "a cleared selection still shows")
            onTestUiThread {
                state.highlights = parts.map { KiteHighlight(io.github.yuroyami.kitepdf.core.KiteSearchHit(it.pageIndex, it.quads, it.text, it.location), androidx.compose.ui.graphics.Color(0x80FFD54F)) }
            }
            driver.pumpFrames(2)
            assertEquals(listOf(true, true), tinted(), "the highlight shows on both pages")
        }
    }

    /** The handles go over the page break too, each from the end of the selection it holds. */
    @Test
    fun a_handle_drags_over_a_page_break() {
        viewerScene(KiteDocViewState(linesPdf()), 200, 440) {
            val word = letter(0, "last", 5)
            select(word, word, PointerType.Touch)
            lift(word, PointerType.Touch)
            assertEquals("line", state.selection?.text)
            for ((edge, to, expected) in listOf(
                Triple(KiteSelectionHandleEdge.End, letter(1, "top", 4), "line of page 0\ntop l"),
                Triple(KiteSelectionHandleEdge.Start, letter(1, "top", 1), "op l"),
            )) {
                val from = onTestUiThread { assertNotNull(state.handlePoint(edge)) }
                clock += 1_000
                select(from, to, PointerType.Touch)
                lift(to, PointerType.Touch)
                assertEquals(expected, state.selection?.text, "$edge")
            }
        }
    }

    /** At rest at the edge of the view, the strip goes on under the pointer and stops when the pointer leaves the edge. */
    @Test
    fun a_drag_at_the_edge_scrolls_the_strip() {
        for (zoom in listOf(1f, 2f)) viewerScene(KiteDocViewState(linesPdf()), 200, 200) {
            onTestUiThread { state.setZoom(zoom) }
            driver.pumpFrames(3)
            val from = letter(0, "top", 5).let { if (it.x in 0f..200f && it.y in 0f..200f) it else {
                driver.runOnUi { state.scrollTo(KiteScrollPosition(KiteLocation(0, 0), 0)) }
                onTestUiThread { state.panBy(Offset(100f, 0f)) }
                driver.pumpFrames(2)
                letter(0, "top", 5)
            } }
            assertTrue(from.x in 0f..200f && from.y in 0f..200f, "zoom $zoom: the text shows at $from")
            val edge = Offset(from.x, 199f)
            select(from, edge, PointerType.Mouse)
            driver.pumpUntilState { state.currentScrollPosition.location.page >= 2 }
            assertTrue(assertNotNull(state.selection).parts.size >= 2, "zoom $zoom: ${state.selection}")
            send(PointerEventType.Move, Offset(from.x, 100f), PointerType.Mouse)
            driver.pumpFrames(3)
            val rest = state.currentScrollPosition
            driver.pumpFrames(30)
            assertEquals(rest, state.currentScrollPosition, "zoom $zoom: the strip went on after the pointer left the edge")
            lift(Offset(from.x, 100f), PointerType.Mouse)
            val text = state.selection!!.text
            assertTrue(text.startsWith("ine of page 0") && "last line of page 0\ntop line of page 1" in text, "zoom $zoom: $text")
        }
    }

    /** A pager turns its page under a pointer that rests at the edge, and the selection goes on there. */
    @Test
    fun a_drag_at_the_edge_turns_the_page_of_a_pager() {
        val cases = listOf(
            KiteDocLayout.Paged() to Offset(100f, 199f),
            KiteDocLayout.Paged() to Offset(199f, 100f),
            KiteDocLayout.Paged(reverseLayout = true) to Offset(1f, 100f),
            KiteDocLayout.Paged(Orientation.Vertical) to Offset(100f, 199f),
        )
        for ((layout, edge) in cases) for (type in listOf(PointerType.Mouse, PointerType.Touch)) {
            val name = "$layout at $edge with $type"
            viewerScene(KiteDocViewState(linesPdf()), 200, 200, layout = layout) {
                select(letter(0, "last", 5), edge, type)
                driver.pumpUntilState { state.currentPage == 1 && state.pageGeometry.keys.toSet() == setOf(1) }
                val to = letter(1, "top", 7)
                for (step in 1..5) send(PointerEventType.Move, edge + (to - edge) * (step / 5f), type)
                driver.pumpFrames(60)
                assertEquals(1, state.currentPage, "$name: the pager went on after the pointer left the edge")
                lift(to, type)
                assertEquals("line of page 0\ntop line", state.selection?.text, name)
            }
        }
    }

    /** A book gives one range over the parts, and the text joins at the break as the lines of a paragraph do. */
    @Test
    fun a_book_selection_gives_one_range_and_reads_as_one_sentence() {
        val words = (0 until 400).joinToString(" ") { "word$it" }
        val book = EpubDocument.open(multiSpineEpub(listOf("<p>$words</p>")), EpubSettings(pageWidth = 240.0, pageHeight = 200.0, fontSize = 12.0, margin = 16.0))
        viewerScene(KiteDocViewState(book), 240, 440) {
            driver.pumpUntilState { state.itemCount >= 2 && state.pageGeometry.keys.containsAll(listOf(0, 1)) }
            val last = book.pages[0].textContent()!!.blocks.flatMap { it.lines }.last()
            val first = book.pages[1].textContent()!!.blocks.flatMap { it.lines }.first()
            val to = letter(1, first.text, 3)
            select(letter(0, last.text, 0), to, PointerType.Mouse)
            lift(to, PointerType.Mouse)
            val selection = assertNotNull(state.selection)
            assertEquals("${last.text.trim()} ${first.text.take(4)}", selection.text)
            val range = assertNotNull(state.textRangeOf(selection))
            fun fold(text: String) = text.replace(Regex("\\s+"), " ").trim()
            assertEquals(fold(selection.text), fold(range.text))
        }
    }

    /** A page edge splits a table row, so the next page holds text of the first cell, which is before that of the second. */
    @Test
    fun a_selection_over_the_cells_of_a_split_row_gives_one_range() {
        fun cell(name: String, count: Int) = "<td>${(0 until count).joinToString(" ") { "$name$it" }}</td>"
        val book = EpubDocument.open(multiSpineEpub(listOf("<table><tr>${cell("one", 60)}${cell("two", 60)}</tr></table>")), EpubSettings(pageWidth = 240.0, pageHeight = 200.0, fontSize = 12.0, margin = 16.0))
        viewerScene(KiteDocViewState(book), 240, 440) {
            driver.pumpUntilState { state.itemCount >= 2 && state.pageGeometry.keys.containsAll(listOf(0, 1)) }
            fun lines(page: Int) = book.pages[page].textContent()!!.blocks.flatMap { it.lines }
            val from = lines(0).last { it.text.startsWith("two") }
            val to = lines(1).first { it.text.startsWith("one") }
            select(letter(0, from.text, 0), letter(1, to.text, 3), PointerType.Mouse)
            lift(letter(1, to.text, 3), PointerType.Mouse)
            val selection = assertNotNull(state.selection)
            assertEquals(listOf(0, 1), selection.parts.map { it.pageIndex })
            val offsets = selection.parts.flatMap { part -> (part.start..part.end).map(book.pages[part.pageIndex].textContent()!!::sourceOffsetAt) }.filter { it >= 0 }
            val range = assertNotNull(state.textRangeOf(selection))
            assertEquals(offsets.min() to offsets.max() + 1, range.start.charOffset to range.end.charOffset)
            assertTrue(to.text.take(4) in range.text && from.text.trim() in range.text, "both ends are in the range")
        }
    }

    /** Whole pages between the ends are read once, and a far point is out of reach. */
    @Test
    fun a_long_selection_stays_fast_and_bounded() {
        val state = KiteDocViewState(linesPdf(400))
        viewerScene(state, 200, 440) {
            val from = letter(0, "last", 5)
            onTestUiThread { state.beginSelection(from) }
            var slowest = 0L
            for (page in listOf(100, 150, 199, 390)) {
                driver.runOnUi { state.scrollToPage(page) }
                driver.pumpUntilState { state.currentPage == page && state.pageGeometry.containsKey(page) }
                val at = letter(page, "top", 4)
                val start = System.nanoTime()
                onTestUiThread { state.extendSelection(at) }
                slowest = maxOf(slowest, System.nanoTime() - start)
            }
            assertEquals(200, state.selection!!.parts.size, "the drag went further than its bound")
            assertTrue(slowest < 5_000_000_000L, "a selection of 200 pages took ${slowest / 1_000_000} ms")
        }
    }

    @Test
    fun a_long_press_selects_the_word_and_a_drag_goes_on_from_it() {
        val pdf = evenPdf(1, 200, 200) { text(StandardFont.Helvetica, 14.0, 20.0, 150.0, "Choose one useful goal") }
        viewerScene(KiteDocViewState(pdf), 200, 200, layout = KiteDocLayout.Paged()) {
            val word = letter(0, "Choose", 3)
            val goal = letter(0, "Choose", 18)
            send(PointerEventType.Press, word, PointerType.Touch)
            driver.pumpUntilState { state.selection != null }
            assertEquals("Choose", state.selection?.text)
            for (step in 1..10) send(PointerEventType.Move, word + (goal - word) * (step / 10f), PointerType.Touch)
            assertEquals("Choose one useful g", state.selection?.text)
            // Back past the start of the word: the whole word stays.
            val back = letter(0, "Choose", 1)
            for (step in 1..10) send(PointerEventType.Move, goal + (back - goal) * (step / 10f), PointerType.Touch)
            assertEquals("Choose", state.selection?.text)
            lift(back, PointerType.Touch)
            onTestUiThread { state.clearSelection() }
            clock += 1_000
            // The space between "one" and "useful" is no word: the press takes the char it hits, as before.
            val space = letter(0, "Choose", 10)
            val char = state.pageAt(0)!!.textContent()!!.let { text ->
                val at = onTestUiThread { state.hitTestDisplay(space)!! }
                assertNull(text.wordAt(at.x, at.y))
                text.charIndexAt(at.x, at.y)!!
            }
            send(PointerEventType.Press, space, PointerType.Touch)
            driver.pumpUntilState { state.selection != null }
            assertEquals(char to char, state.selection!!.let { it.start to it.end })
            lift(space, PointerType.Touch)
        }
    }

    /** From the middle of a word, a drag to the left keeps the word and takes the chars before it. */
    @Test
    fun a_long_press_drag_to_the_left_keeps_the_word() {
        val pdf = evenPdf(1, 200, 200) { text(StandardFont.Helvetica, 14.0, 20.0, 150.0, "Choose one useful goal") }
        viewerScene(KiteDocViewState(pdf), 200, 200, layout = KiteDocLayout.Paged()) {
            val to = letter(0, "Choose", 8)
            select(letter(0, "Choose", 13), to, PointerType.Touch)
            assertEquals("ne useful", state.selection?.text)
            lift(to, PointerType.Touch)
        }
    }
}
