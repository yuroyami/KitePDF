package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** A pre-paginated page keeps the sizes its author gave, of its text (#1189) and of its pictures (#1196). */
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
        // Each word is a run. The first line has five of them.
        val sizes = plain.map { kotlin.math.round(it[1] as Double * 1000.0) / 1000.0 }
        assertEquals(List(5) { 12.0 } + listOf(18.0, 14.4, 15.0, 12.0, 12.0), sizes)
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

    /** The width and height of the one picture on the first page. */
    private fun picture(bytes: ByteArray): Pair<Double, Double> =
        RecordingCanvas().also { EpubDocument.open(bytes, EpubSettings()).pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls
            .filterIsInstance<RecordingCanvas.Call.Image>().single().ctm.let { it.a to it.d }

    @Test
    fun a_picture_as_large_as_the_page_covers_it() {
        val extra = listOf("OEBPS/a.bmp" to EpubFixtures.bmp2x1())
        for (body in listOf(
            """<div style="width:600px;height:800px"><img src="a.bmp" style="width:100%;height:100%"/></div>""",
            """<div><img src="a.bmp" width="600" height="800"/></div>""",
            """<p style="margin:0"><img src="a.bmp" style="width:600px;height:800px"/></p>""",
            """<p style="margin:0">a <img src="a.bmp" style="width:300px;height:800px"/></p>""",
        )) {
            val (w, h) = picture(PrePaginatedFixture.epub(page(body), extra))
            assertEquals(if ("300px" in body) 225.0 else 450.0, w, 1e-6, body)
            assertEquals(600.0, h, 1e-6, body)
        }
    }

    @Test
    fun a_tall_picture_of_a_flowing_chapter_still_fits_its_page() {
        // #426.
        val book = EpubFixtures.epub("""<p>a <img src="a.bmp" style="width:200pt;height:900pt"/></p>""", listOf("OEBPS/a.bmp" to EpubFixtures.bmp2x1()))
        assertTrue(picture(book).second < 640.0 - 2 * 36.0)
    }
}
