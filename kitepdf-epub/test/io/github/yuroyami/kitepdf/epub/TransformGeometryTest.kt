package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A transformed box moves its links, its text and its fragments with its paint (#28). */
class TransformGeometryTest {

    private fun page(body: String) = EpubDocument.open(EpubFixtures.epub(body)).pages[0]

    @Test
    fun a_moved_box_moves_its_links_text_and_fragments() {
        val still = page("""<p><a id="t" href="https://example.com/a">Link text</a></p>""")
        val moved = page("""<p style="transform:translate(100px, 20px)"><a id="t" href="https://example.com/a">Link text</a></p>""")
        // 100 by 20 pixels are 75 by 15 points.
        val a = still.links.single().rect
        val b = moved.links.single().rect
        assertEquals(a.left + 75.0, b.left, 0.01)
        assertEquals(a.bottom + 15.0, b.bottom, 0.01)
        val lineA = still.textContent().blocks.single().lines.single()
        val lineB = moved.textContent().blocks.single().lines.single()
        assertEquals(lineA.bounds.left + 75.0, lineB.bounds.left, 0.01)
        assertEquals(lineA.charEdges[3] + 75.0, lineB.charEdges[3], 0.01)
        assertEquals(lineA.bounds.bottom + 15.0, lineB.bounds.bottom, 0.01)
        val href = "OEBPS/chapter1.xhtml#t"
        val fa = EpubDocument.open(EpubFixtures.epub("""<p><a id="t" href="https://example.com/a">Link text</a></p>""")).locateFragment(href)!!.rects.single()
        val fb = EpubDocument.open(EpubFixtures.epub("""<p style="transform:translate(100px, 20px)"><a id="t" href="https://example.com/a">Link text</a></p>""")).locateFragment(href)!!.rects.single()
        assertEquals(fa.left + 75.0, fb.left, 0.01)
    }

    @Test
    fun a_turned_box_keeps_its_text_but_moves_its_link_box() {
        val still = page("""<p><a href="https://example.com/a">Link text</a></p>""")
        val turned = page("""<p style="transform:rotate(90deg)"><a href="https://example.com/a">Link text</a></p>""")
        val a = still.links.single().rect
        val b = turned.links.single().rect
        // A quarter turn swaps the width and the height of the link's box.
        assertEquals(a.right - a.left, b.top - b.bottom, 0.01)
        assertEquals(a.top - a.bottom, b.right - b.left, 0.01)
        // The text of a turned box stays where the layout put it.
        assertEquals(still.textContent().blocks.single().lines.single().bounds, turned.textContent().blocks.single().lines.single().bounds)
    }

    /** The pixels darker than [grey] where the black box of [style] paints on a page of its own. */
    private fun painted(style: String, grey: Int): Set<Pair<Int, Int>> {
        val body = """<div style="position:relative;height:200px"><div style="position:absolute;width:80px;height:40px;background:black;$style"></div></div>"""
        val page = EpubDocument.open(EpubFixtures.epub(body), EpubSettings(pageWidth = 200.0, pageHeight = 300.0, margin = 20.0)).pages[0]
        val canvas = KiteRasterCanvas(200, 300)
        canvas.clear(RgbColor(1.0, 1.0, 1.0))
        page.renderTo(canvas, KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 300.0))
        val raster = canvas.toRaster()
        return (0 until 300).flatMapTo(HashSet()) { y -> (0 until 200).mapNotNull { x -> (x to y).takeIf { raster[x, y] and 0xFF < grey } } }
    }

    @Test
    fun a_translucent_box_keeps_its_shape_wherever_a_transform_moves_it() {
        // CSS Color 4, 14: the group of an opacity holds the whole box, on every part of the page (#1413).
        for (style in listOf(
            "left:100%;transform:translateX(-100%)",
            "left:0;top:0;transform:rotate(90deg)",
            "left:0;top:0;transform:scale(0.5)",
            "left:60px;top:80px;transform:scale(2) rotate(30deg)",
        )) {
            val whole = painted(style, 0x80)
            assertTrue(whole.isNotEmpty(), style)
            assertEquals(whole.size, painted("$style;opacity:0.5", 0xF0).intersect(whole).size, style)
        }
    }
}
