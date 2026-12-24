package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** One painter draws the boxes of every writing mode (CSS Writing Modes 3, 7.6; #1234, #1235, #1236). */
class VerticalBoxPaintTest {

    private val red = RgbColor(1.0, 0.0, 0.0)
    private val settings = EpubSettings(pageWidth = 200.0, pageHeight = 300.0, margin = 20.0)
    private val vertical = listOf("vertical-rl", "vertical-lr")

    private fun open(body: String, mode: String) = EpubDocument.open(
        EpubFixtures.epub("<style>html{writing-mode:$mode} body,p{margin:0}</style>$body", extraEntries = listOf("OEBPS/a.bmp" to EpubFixtures.bmp2x1())),
        settings,
    )

    private fun calls(doc: EpubDocument, page: Int = 0) = RecordingCanvas().also { doc.pages[page].renderTo(it, KiteMatrix.IDENTITY) }.calls
    private fun List<RecordingCanvas.Call>.red() = filterIsInstance<RecordingCanvas.Call.Fill>().filter { it.color == red }.map { bounds(it.path) }

    private fun bounds(p: KitePath): KiteRectangle {
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
        for (s in p.segments) when (s) {
            is KitePath.Segment.MoveTo -> { xs += s.x; ys += s.y }
            is KitePath.Segment.LineTo -> { xs += s.x; ys += s.y }
            is KitePath.Segment.CurveTo -> { xs += s.x3; ys += s.y3 }
            else -> {}
        }
        return KiteRectangle(xs.min(), ys.min(), xs.max(), ys.max())
    }

    private fun near(expected: Double, actual: Double, what: String) = assertEquals(expected, actual, 1e-6, what)

    @Test
    fun a_background_covers_its_own_columns() {
        for (mode in vertical) {
            val doc = open("<p style='background:red'>AB</p><p>CD</p>", mode)
            val fill = calls(doc).red().single()
            val text = doc.pages[0].textContent().blocks.first().lines.first().bounds
            near(text.left, fill.left, mode)
            near(text.right, fill.right, mode)
            near(if (mode == "vertical-rl") 180.0 else 20.0, if (mode == "vertical-rl") fill.right else fill.left, "$mode starts at the first column")
        }
    }

    @Test
    fun the_four_borders_are_on_their_sides() {
        for (mode in vertical) for ((side, width) in listOf("top" to 1.0, "right" to 2.0, "bottom" to 3.0, "left" to 4.0)) {
            val fills = calls(open("<p style='background:red;border-$side:${width}pt solid red;padding:5pt'>AB</p>", mode)).red()
            assertEquals(2, fills.size)
            val (box, edge) = fills
            near(width, if (side == "top" || side == "bottom") edge.top - edge.bottom else edge.right - edge.left, "$mode $side width")
            when (side) {
                "top" -> near(box.top, edge.top, mode)
                "bottom" -> near(box.bottom, edge.bottom, mode)
                "left" -> near(box.left, edge.left, mode)
                else -> near(box.right, edge.right, mode)
            }
        }
    }

    @Test
    fun a_box_over_two_pages_goes_on() {
        val text = "あ".repeat(400)
        for (mode in vertical) {
            val doc = open("<p style='background:red;border:2pt solid red'>$text</p>", mode)
            assertTrue(doc.pages.size > 1)
            val first = calls(doc, 0).red()
            val last = calls(doc, doc.pages.size - 1).red()
            // The band of a page is 160 points wide, from 20 to 180.
            near(20.0, first[0].left, mode); near(180.0, first[0].right, mode)
            assertEquals(4, first.size, "$mode: the background, the top, the bottom and the side it starts at")
            assertEquals(4, last.size, "$mode: the background, the top, the bottom and the side it ends at")
            val starts = first[3]; val ends = last[3]
            if (mode == "vertical-rl") { near(180.0, starts.right, mode); near(last[0].left, ends.left, mode) }
            else { near(20.0, starts.left, mode); near(last[0].right, ends.right, mode) }
        }
    }

    @Test
    fun pictures_corners_and_shadows_paint_as_on_a_horizontal_page() {
        // A square box, so it is the same box whichever way its text runs.
        val size = "width:60pt;height:60pt;margin:10pt"
        val boxes = listOf(
            "border-radius:9pt;background:#ff0000",
            "background-image:url(a.bmp)",
            "background-image:url(a.bmp);background-repeat:no-repeat;background-position:right bottom",
            "box-shadow:3pt 5pt red",
            "background-image:linear-gradient(to right,red,blue)",
            "border-radius:4pt 8pt 12pt 16pt;border-style:solid;border-color:red;border-width:1pt 2pt 3pt 4pt",
        )
        for (style in boxes) {
            fun shapes(mode: String): List<String> {
                val calls = calls(open("<div style='$size;$style'></div>", mode))
                // The box is at the left of the page or at its right, so its place across the page is told from the first shape.
                var at: Double? = null
                fun relative(r: KiteRectangle): String {
                    val x = at ?: r.left.also { at = it }
                    return listOf(r.left - x, r.bottom, r.right - x, r.top).joinToString { ((it * 1000).toLong() / 1000.0).toString() }
                }
                return calls.mapNotNull {
                    when (it) {
                        is RecordingCanvas.Call.Fill -> "fill ${it.color} ${relative(bounds(it.path))}"
                        is RecordingCanvas.Call.Image -> "image ${relative(KiteRectangle(it.ctm.e, it.ctm.f, it.ctm.e + it.ctm.a, it.ctm.f + it.ctm.d))}"
                        else -> null
                    }
                }
            }
            val expected = shapes("horizontal-tb")
            assertTrue(expected.isNotEmpty(), style)
            for (mode in vertical) assertEquals(expected, shapes(mode), "$mode $style")
        }
    }

    @Test
    fun a_link_that_fills_a_block_has_an_area() {
        for (mode in vertical) {
            for (body in listOf("<a href='http://e.com/1' style='display:block'>縦書き</a>", "<a href='http://e.com/1'><div>縦書き</div></a>")) {
                val page = open(body, mode).pages[0]
                val line = page.textContent().blocks.first().lines.first().bounds
                val link = assertNotNull(page.links.maxByOrNull { it.rect.top - it.rect.bottom }, "$mode $body")
                near(line.left, link.rect.left, mode); near(line.right, link.rect.right, mode)
                near(20.0, link.rect.bottom, mode); near(280.0, link.rect.top, "$mode: down the whole column")
            }
        }
    }

    @Test
    fun a_block_link_over_two_pages_has_an_area_on_each() {
        for (mode in vertical) {
            val doc = open("<a href='http://e.com/1' style='display:block'>${"あ".repeat(400)}</a>", mode)
            for (p in doc.pages) assertTrue(p.links.any { it.rect.top - it.rect.bottom > 259.9 }, mode)
        }
    }

    @Test
    fun double_and_dashed_borders_of_an_inline_block_in_a_column() {
        for (mode in vertical) {
            val body = "<p>縦<span style='display:inline-block;border-right:4pt solid red'>書</span></p>"
            val edge = calls(open(body, mode)).filterIsInstance<RecordingCanvas.Call.Fill>().single { it.color == red }
            val b = bounds(edge.path)
            val corners = listOf(b.left to b.bottom, b.right to b.top).map { (x, y) -> edge.ctm.transformX(x, y) }
            val glyph = calls(open(body, mode)).filterIsInstance<RecordingCanvas.Call.Glyphs>().last().textToDevice.e
            assertTrue(corners.all { it > glyph + 11.0 }, "$mode: right of the letter, $corners past $glyph")
        }
    }
}
