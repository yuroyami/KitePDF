package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What is at the edges of a page: the lines a break keeps together (#1208), the margins, borders and paddings after it (#1209), and only the boxes of the page (#1216). */
class PageEdgeTest {

    private val settings = EpubSettings(pageWidth = 400.0, pageHeight = 640.0, margin = 48.0)
    private val top = 48.0
    private val room = 640.0 - 2 * 48.0
    private val red = RgbColor(1.0, 0.0, 0.0)
    private val blue = RgbColor(0.0, 0.0, 1.0)

    private fun open(body: String, settings: EpubSettings = this.settings) = EpubDocument.open(
        EpubFixtures.epub("<style>body,p,h1{margin:0;font-size:10pt;line-height:20pt}</style>$body", listOf("OEBPS/a.bmp" to EpubFixtures.bmp2x1())), settings,
    )

    private fun bounds(p: KitePath): KiteRectangle {
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
        for (s in p.segments) when (s) {
            is KitePath.Segment.MoveTo -> { xs += s.x; ys += s.y }
            is KitePath.Segment.LineTo -> { xs += s.x; ys += s.y }
            else -> {}
        }
        return KiteRectangle(xs.min(), ys.min(), xs.max(), ys.max())
    }

    /** The fills of [color] on [page], each as its top and bottom down from the top of the page. */
    private fun fills(doc: EpubDocument, page: Int, color: RgbColor): List<Pair<Double, Double>> =
        RecordingCanvas().also { doc.pages[page].renderTo(it, KiteMatrix.IDENTITY) }.calls
            .filterIsInstance<RecordingCanvas.Call.Fill>().filter { it.color == color }.map { c -> bounds(c.path).let { 640.0 - it.top to 640.0 - it.bottom } }

    private fun lineCount(doc: EpubDocument) = doc.pages.map { p -> p.textContent().blocks.sumOf { it.lines.size } }
    private fun topOf(doc: EpubDocument, page: Int) = doc.pages[page].textContent().blocks.first().lines.first().bounds.bottom
    private fun near(expected: Double, actual: Double, what: String = "") = assertEquals(expected, actual, 1e-6, what)

    /** A paragraph of [n] lines. */
    private fun lines(n: Int) = (1..n).joinToString("<br/>") { "x" }

    // ---- #1208 ----

    /** How many lines of a paragraph of [count] lines stay on the first page, which has room for [free] of them. */
    private fun kept(css: String, count: Int, free: Int): Int {
        val doc = open("<style>body{$css}</style><p>${lines(27 - free)}</p><p>${lines(count)}</p>")
        return lineCount(doc)[0] - (27 - free)
    }

    @Test
    fun orphans_and_widows_say_how_many_lines_stay_together() {
        assertEquals(27, (room / 20).toInt())
        // The initial value is 2 of each.
        assertEquals(listOf(0, 2, 3), listOf(kept("", 8, 1), kept("", 8, 2), kept("", 4, 3).let { if (it == 2) 3 else -1 }))
        assertEquals(1, kept("orphans:1", 8, 1))
        assertEquals(7, kept("widows:1", 8, 7))
        assertEquals(6, kept("widows:2", 8, 7))
        assertEquals(4, kept("widows:4", 8, 7))
        assertEquals(0, kept("orphans:4", 8, 3))
        assertEquals(4, kept("orphans:4", 8, 4))
        // The two together: 5 lines cannot leave 4 on both sides, so the paragraph moves whole.
        assertEquals(0, kept("orphans:4;widows:4", 5, 4))
        assertEquals(4, kept("orphans:4;widows:4", 8, 6))
        // Not a positive integer, so not valid.
        assertEquals(6, kept("widows:0", 8, 7))
        assertEquals(6, kept("widows:2.5", 8, 7))
    }

    @Test
    fun a_paragraph_longer_than_a_page_still_breaks() {
        val doc = open("<p style='orphans:40;widows:40'>${lines(60)}</p>")
        assertEquals(listOf(27, 27, 6), lineCount(doc))
        // One that fills its page keeps its widows too.
        assertEquals(listOf(25, 3), lineCount(open("<p style='widows:3'>${lines(28)}</p>")).let { listOf(it[0], it[1]) })
    }

    @Test
    fun a_paragraph_inside_another_value_goes_back_to_its_own() {
        val doc = open("<div style='orphans:4'><p>${lines(26)}</p><p style='orphans:initial;widows:inherit'>${lines(5)}</p></div>")
        assertEquals(26, lineCount(doc)[0])
        assertEquals(1, kept("orphans:4} p{orphans:1", 8, 1))
    }

    // ---- #1209 ----

    @Test
    fun a_break_the_book_asks_for_keeps_the_margin_after_it() {
        val first = topOf(open("<h1 style='margin-top:100pt'>Two</h1>"), 0)
        for (body in listOf(
            "<p>a</p><h1 style='margin-top:100pt;page-break-before:always'>Two</h1>",
            "<p style='page-break-after:always'>a</p><h1 style='margin-top:100pt'>Two</h1>",
            "<p style='margin-bottom:30pt'>a</p><div style='break-before:page;margin-top:20pt'><div><h1 style='margin-top:100pt'>Two</h1></div></div>",
        )) near(first, topOf(open(body), 1), body)
        // The margin before the break goes.
        near(top, topOf(open("<p style='margin-bottom:100pt'>a</p><p style='page-break-before:always'>b</p>"), 1))
        // A margin that does not fit above the text gives way.
        assertEquals(2, open("<p>a</p><p style='margin-top:900pt;page-break-before:always'>b</p>").pageCount)
    }

    @Test
    fun a_box_keeps_its_border_and_padding_after_a_break() {
        val box = "background:#ff0000;border:2pt solid blue;padding:10pt"
        val asked = open("<p>a</p><div style='page-break-before:always;$box'>b</div>")
        near(top + 12, topOf(asked, 1))
        near(top, fills(asked, 1, red).single().first)
        near(top, fills(asked, 1, blue).minOf { it.first })
        // The same when the box moves whole, and its margin goes, as at any break that the page makes (#442).
        val moved = open("<p>${lines(26)}</p><div style='margin-top:9pt;$box;break-inside:avoid'>b<br/>c</div>")
        near(top + 12, topOf(moved, 1))
        near(top, fills(moved, 1, red).single().first)
        assertEquals(emptyList(), fills(moved, 0, red) + fills(moved, 0, blue))
        near(top, topOf(open("<p>${lines(26)}</p><p style='margin-top:60pt'>b</p>"), 1))
    }

    // ---- #1216 ----

    @Test
    fun a_page_paints_nothing_of_the_next_one() {
        val doc = open(
            """<p>a</p><h1 style="page-break-before:always;background:red;padding:20pt">Chapter 2</h1>
            <div style="background:blue;opacity:0.5"><p>words</p><p>words</p></div>""",
        )
        assertEquals(emptyList(), fills(doc, 0, red) + fills(doc, 0, blue))
        assertEquals(1 to 1, fills(doc, 1, red).size to fills(doc, 1, blue).size)
        assertTrue(RecordingCanvas().also { doc.pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls.none { "Group" in it::class.simpleName.orEmpty() })
        val link = open("""<p>a</p><p style="page-break-before:always"><a href="#q" style="display:block">next</a></p>""")
        assertEquals(listOf(0, 1), link.pages.map { it.links.size })
        val picture = open("""<p>${lines(20)}</p><img src="a.bmp" style="display:block;height:200pt;border:3pt solid red"/>""")
        assertEquals(emptyList(), fills(picture, 0, red))
    }

    @Test
    fun a_box_over_several_pages_paints_on_each() {
        val doc = open("<p>a</p><div style='background:red'><p>${lines(60)}</p></div><p>z</p>")
        assertEquals(3, doc.pageCount)
        near(top + 20, fills(doc, 0, red).single().first)
        near(top + room, fills(doc, 0, red).single().second)
        near(top, fills(doc, 1, red).single().first)
        near(top, fills(doc, 2, red).single().first)
        // Its last page has it to its end only.
        assertTrue(fills(doc, 2, red).single().second < top + 200)
        // The shorter of two cells side by side goes on beside the longer one.
        val row = open("<table style='border-spacing:0'><tr><td style='background:red;vertical-align:top;padding:0'>a</td><td style='padding:0'>${lines(40)}</td></tr></table>")
        assertEquals(listOf(1, 1), listOf(fills(row, 0, red).size, fills(row, 1, red).size))
    }

    @Test
    fun a_rule_without_text_paints_on_its_own_page_only() {
        val doc = open("<p>a</p><div style='height:30pt;background:red'></div><h1 style='page-break-before:always'><span>b</span></h1>")
        assertEquals(listOf(1, 0), listOf(fills(doc, 0, red).size, fills(doc, 1, red).size))
    }
}
