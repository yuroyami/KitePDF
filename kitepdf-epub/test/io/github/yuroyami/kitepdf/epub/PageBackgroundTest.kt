package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The background of `html` or `body` covers the whole page (CSS Backgrounds 3, 2.11.1 and 2.11.2; #1174). */
class PageBackgroundTest {

    private val red = RgbColor(1.0, 0.0, 0.0)
    private val blue = RgbColor(0.0, 0.0, 1.0)
    private val settings = EpubSettings(pageWidth = 400.0, pageHeight = 640.0, margin = 48.0)

    private fun open(css: String, body: String = "<p>one</p>", settings: EpubSettings = this.settings, fixed: Boolean = false): EpubDocument {
        val entries = listOf("OEBPS/a.bmp" to EpubFixtures.bmp2x1())
        val bytes = if (!fixed) EpubFixtures.epub("<style>$css</style>$body", entries) else PrePaginatedFixture.epub(
            """<html xmlns="http://www.w3.org/1999/xhtml"><head><meta name="viewport" content="width=600, height=800"/><style>$css</style></head><body>$body</body></html>""", entries,
        )
        return EpubDocument.open(bytes, settings)
    }

    private fun bounds(p: KitePath): KiteRectangle {
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
        for (s in p.segments) when (s) {
            is KitePath.Segment.MoveTo -> { xs += s.x; ys += s.y }
            is KitePath.Segment.LineTo -> { xs += s.x; ys += s.y }
            else -> {}
        }
        return KiteRectangle(xs.min(), ys.min(), xs.max(), ys.max())
    }

    private fun calls(doc: EpubDocument, page: Int) = RecordingCanvas().also { doc.pages[page].renderTo(it, KiteMatrix.IDENTITY) }.calls
    private fun fills(doc: EpubDocument, page: Int = 0) = calls(doc, page).filterIsInstance<RecordingCanvas.Call.Fill>().map { it.color to bounds(it.path) }

    private fun assertRect(l: Double, b: Double, r: Double, t: Double, at: KiteRectangle, what: String) {
        for ((e, a) in listOf(l to at.left, b to at.bottom, r to at.right, t to at.top)) assertEquals(e, a, 1e-6, what)
    }

    @Test
    fun a_colour_covers_every_page_whole() {
        for (css in listOf("body{background:red}", "html{background:red}")) {
            val doc = open(css, "<p>${"word ".repeat(1500)}</p>")
            assertTrue(doc.pageCount > 1)
            for (page in listOf(0, doc.pageCount - 1)) {
                val (color, rect) = fills(doc, page).single()
                assertEquals(red, color)
                assertRect(0.0, 0.0, 400.0, 640.0, rect, "$css, page $page")
            }
            val fixed = open(css, fixed = true)
            assertRect(0.0, 0.0, 450.0, 600.0, fills(fixed).single().second, "$css, fixed layout")
        }
        assertRect(0.0, 0.0, 400.0, 640.0, fills(open("html{writing-mode:vertical-rl} body{background:red}")).single().second, "vertical")
    }

    @Test
    fun with_both_the_body_keeps_its_own() {
        val (page, body) = fills(open("html{background:red} body{background:blue}"))
        assertEquals(red to blue, page.first to body.first)
        assertRect(0.0, 0.0, 400.0, 640.0, page.second, "html")
        assertTrue(body.second.top < 640.0 - 40 && body.second.left > 40.0)
    }

    @Test
    fun a_picture_covers_the_page() {
        for (css in listOf("body{background:url(a.bmp)}", "html{background:url(a.bmp)}")) for (fixed in listOf(false, true)) {
            val doc = open("$css html,body{background-size:cover;background-repeat:no-repeat}", fixed = fixed)
            val images = calls(doc, 0).filterIsInstance<RecordingCanvas.Call.Image>()
            assertEquals(1, images.size, "$css $fixed")
            val m = images.single().ctm
            val (w, h) = if (fixed) 450.0 to 600.0 else 400.0 to 640.0
            // Twice as wide as high, so the height decides.
            assertEquals(listOf(2 * h, h), listOf(m.a, m.d), "$css $fixed")
            assertEquals(0.0, m.f, 1e-6)
            assertTrue(m.e <= 0.0 && m.e + m.a >= w)
        }
    }

    @Test
    fun the_colour_of_the_reader_comes_over_it() {
        val doc = open("body{background:red}", settings = settings.copy(backgroundColor = blue))
        assertEquals(listOf(blue), fills(doc).map { it.first })
    }

    @Test
    fun an_empty_chapter_with_a_colour_adds_no_page() {
        assertEquals(1, EpubDocument.open(EpubFixtures.epubMultiSpine(listOf("<style>body{background:red}</style>", "<p>x</p>")), settings).pageCount)
    }
}
