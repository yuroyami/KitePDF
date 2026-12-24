package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** A pre-paginated page keeps the sizes that its author gave its text (#1189). */
class FixedPageSizeTest {

    private fun page(body: String, css: String = "body{margin:0}") =
        """<html xmlns="http://www.w3.org/1999/xhtml"><head><meta name="viewport" content="width=600, height=800"/><style>$css</style></head><body>$body</body></html>"""

    private val texts = page(
        """<p style="position:absolute;top:0">plain text in a line</p><p style="position:absolute;top:60px;font-size:1.5em">ems</p>
        <p style="position:absolute;top:120px;font-size:large">large</p><p style="position:absolute;top:180px;font-size:20px;line-height:24px">pixels</p>
        <p style="position:absolute;top:240px;width:400px;text-align:center">centred</p><p style="position:absolute;top:300px;font-size:1rem">rem</p>""",
    )

    /** Each run of a page: its text, its size and its place. */
    private fun runs(doc: EpubDocument, page: Int) = RecordingCanvas().also { doc.pages[page].renderTo(it, KiteMatrix.IDENTITY) }.calls
        .filterIsInstance<RecordingCanvas.Call.Glyphs>().map { listOf(it.text, it.fontSize, it.textToDevice.e, it.textToDevice.f) }

    /** Where each line of a page starts, ends and stands. */
    private fun lines(doc: EpubDocument, page: Int) =
        doc.pages[page].textContent().blocks.flatMap { it.lines }.map { listOf(it.bounds.left, it.bounds.right, it.bounds.top) }

    private val changed = listOf(
        EpubSettings(fontSize = 24.0), EpubSettings(lineHeightScale = 2.0), EpubSettings(justify = true), EpubSettings(justify = false),
    )

    @Test
    fun the_settings_of_the_reader_do_not_move_a_placed_text() {
        val book = PrePaginatedFixture.epub(texts)
        val plain = runs(EpubDocument.open(book, EpubSettings()), 0)
        assertEquals(listOf(12.0, 18.0, 14.4, 15.0, 12.0, 12.0), plain.map { it[1] })
        for (settings in changed) assertEquals(plain, runs(EpubDocument.open(book, settings), 0), "$settings")
    }

    @Test
    fun a_flowing_chapter_of_the_same_book_follows_them() {
        val words = "word ".repeat(60)
        val flowing = """<html xmlns="http://www.w3.org/1999/xhtml"><body><p style="text-align:left">$words</p><p style="text-align:justify">$words</p></body></html>"""
        val book = PrePaginatedFixture.epub(texts, flowing = flowing)
        val plain = EpubDocument.open(book, EpubSettings())
        for (settings in changed) {
            val doc = EpubDocument.open(book, settings)
            assertEquals(runs(plain, 0), runs(doc, 0), "$settings")
            assertNotEquals(lines(plain, 1), lines(doc, 1), "$settings")
        }
    }
}
