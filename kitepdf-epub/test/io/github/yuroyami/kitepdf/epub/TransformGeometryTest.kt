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
    fun a_moved_box_of_vertical_writing_moves_its_links_text_and_fragments() {
        fun book(style: String) = EpubDocument.open(
            EpubFixtures.epub("""<style>body{writing-mode:vertical-rl}</style><p style="$style"><a id="t" href="https://example.com/a">Link text</a></p>"""),
        )
        val still = book("")
        val moved = book("transform:translate(-20px, 100px)")
        fun places(book: EpubDocument): List<List<Double>> {
            val page = book.pages[0]
            val line = page.textContent().blocks.single().lines.single()
            val rects = listOf(page.links.single().rect, line.bounds, book.locateFragment("OEBPS/chapter1.xhtml#t")!!.rects.single())
            assertTrue(line.vertical)
            return rects.map { listOf(it.left, it.bottom, it.right, it.top) } + listOf(listOf(0.0, line.charEdges[3]))
        }
        for ((a, b) in places(still).zip(places(moved))) {
            for (i in a.indices) assertEquals(a[i] + if (i % 2 == 0) (if (a.size == 2) 0.0 else -15.0) else 75.0, b[i], 0.01)
        }
    }

    /** The link of a picture is where the picture paints, with text beside it too. */
    @Test
    fun a_picture_that_moves_by_itself_takes_its_link_along() {
        for (mode in listOf("horizontal-tb", "vertical-rl")) for (text in listOf("", "text ")) {
            val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40" style="transform:translate(40px,60px)"><rect width="40" height="40"/></svg>"""
            val page = EpubDocument.open(
                EpubFixtures.epub("""<style>body{writing-mode:$mode;color:white}</style><p>word <a href="https://example.com/a">$text$svg</a> word</p>"""),
                EpubSettings(pageWidth = 300.0, pageHeight = 300.0, margin = 60.0),
            ).pages[0]
            val canvas = KiteRasterCanvas(300, 300)
            canvas.clear(RgbColor(1.0, 1.0, 1.0))
            page.renderTo(canvas, KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 300.0))
            val raster = canvas.toRaster()
            val ink = (0 until 90_000).filter { raster[it % 300, it / 300] and 0xFF < 0x80 }
            val rect = page.links.last().rect
            assertEquals(if (text.isEmpty()) 1 else 2, page.links.size, "$mode $text")
            assertEquals(rect.left, ink.minOf { it % 300 }.toDouble(), 1.0, "$mode $text")
            assertEquals(rect.bottom, ink.minOf { it / 300 }.toDouble(), 1.0, "$mode $text")
            assertEquals(30.0, rect.right - rect.left, 0.01)
        }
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

    @Test
    fun a_box_that_turns_its_back_can_hide_it() {
        val hidden = "left:0;top:0;backface-visibility:hidden;"
        for (style in listOf("", "transform:rotateY(80deg)", "transform:scaleX(-1)", "transform:rotateY(180deg) rotateX(180deg)", "transform:rotate(180deg) translateZ(1px)")) {
            assertTrue(painted(hidden + style, 0x80).isNotEmpty(), style)
        }
        for (style in listOf("transform:rotateY(180deg)", "transform:rotateX(100deg)", "rotate:y 180deg", "transform:scaleX(-1) rotateY(180deg)", "transform:perspective(100px) translateZ(200px)")) {
            assertEquals(emptySet(), painted(hidden + style, 0xF0), style)
        }
        assertTrue(painted("left:0;top:0;transform:rotateY(180deg)", 0x80).isNotEmpty())
    }

    /** The numbers are those of Chromium, in CSS pixels. */
    @Test
    fun a_transform_reads_math_functions_and_the_functions_of_space() {
        for ((expected, style) in listOf(
            "135 114 215 154" to "transform:translate(calc(50% - 5px),calc(10px + 10%))",
            "110 120 190 160" to "transform:translate(min(50%,10px),max(50%,10px))",
            "130 100 210 140" to "transform:translate(clamp(5px,50%,30px))",
            "120 80 160 160" to "transform:rotate(calc(45deg * 2))",
            "102.68 75.36 177.32 164.64" to "transform:rotate(calc(.25turn - 30deg))",
            "80 90 200 150" to "transform:scale(calc(1 + .5))",
            "80 90 200 150" to "transform:scale(calc(100% + 50%))",
            "135 110 215 150" to "translate:calc(50% - 5px) 10px",
            "110 110 190 150" to "translate:10px calc( 100% / 4 ) 3px",
            "97.57 77.57 182.43 162.43" to "rotate:calc(30deg + 15deg)",
            "95.36 82.68 184.64 157.32" to "rotate:0 0 1 30deg",
            "100 105.86 180 134.14" to "rotate:x 45deg",
            "95.36 82.68 184.64 157.32" to "rotate:30deg z",
            "120 100 160 140" to "rotate:0 1 0 60deg",
            "120 100 160 140" to "rotate:y 60deg",
            "120 110 160 130" to "scale:calc(1 / 2)",
            "80 80 200 160" to "scale:150% calc(2 * 1)",
            "110 120 190 160" to "transform:translate3d(10px,20px,0)",
            "95.36 82.68 184.64 157.32" to "transform:rotatez(30deg)",
            "95.36 82.68 184.64 157.32" to "transform:rotate3d(0,0,-1,30deg)",
            "60 100 220 140" to "transform:scale3d(2,1,1)",
            "100 110 180 130" to "transform:rotateX(60deg)",
            "67 108 227 148" to "transform:matrix3d(2,0,0,0,0,1,0,0,0,0,1,0,7,8,0,1)",
            "100 100 180 140" to "transform:rotate(calc(10px))",
            "100 100 180 140" to "transform:scale(calc(5px))",
            "100 100 180 140" to "rotate:0",
            "100 100 180 140" to "transform:translateZ(0)",
            // The functions of space work together (#1471).
            "100 100 180 140" to "transform:rotateX(60deg) rotateX(-60deg)",
            "100 120 180 120" to "transform:rotateX(45deg) rotateX(45deg)",
            "100 110 180 130" to "transform:rotateX(45deg) rotateX(15deg)",
            "145.98 100 185.98 140" to "transform:rotateY(60deg) translateZ(30px)",
            "110 94.02 190 114.02" to "transform:rotateX(60deg) translate3d(10px,20px,30px)",
            "95.57 87.53 184.43 152.47" to "transform:perspective(400px) rotate(20deg)",
            "86.67 93.33 193.33 146.67" to "transform:perspective(200px) translateZ(50px)",
            "97.13 93.36 182.87 146.64" to "transform:perspective(none) rotate(10deg)",
            "100 100 180 140" to "transform:perspective(-5px) rotate(10deg)",
            "70 100 210 140" to "transform:rotateY(60deg) scaleZ(2) rotateY(-60deg)",
            "105 95 175 145" to "transform:rotate3d(1,1,0,60deg)",
            "111.25 75.5 168.75 164.5" to "transform:rotate3d(1,2,3,70deg)",
            "116.86 88.95 163.14 151.05" to "transform:rotateZ(30deg) rotateY(50deg) rotateX(40deg)",
            "128.66 100 168.66 140" to "transform:matrix3d(.5,0,-.866,0,0,1,0,0,.866,0,.5,0,0,0,0,1) translateZ(10px)",
            "105 95 175 145" to "rotate:1 1 0 60deg",
            "100 110 180 130" to "translate:0 0 30px;transform:rotateX(60deg)",
            "145.98 100 185.98 140" to "rotate:y 60deg;transform:translateZ(30px)",
            "97.13 93.36 182.87 146.64" to "transform:rotate(calc(1e1deg))",
            "96.19 90.33 183.81 149.67" to "transform:rotate(calc(.1e2deg + 5deg))",
            "100 100 180 140" to "transform:translate3d(10px,20px,10%)",
            "100 100 180 140" to "transform:matrix(120%,0,0,1,0,0)",
            "100 100 180 140" to "translate:10px 20px 10%",
            "94.38 66.34 183.66 140.98" to "transform-origin:calc(100% - 10px) calc(5px + 5px);transform:rotate(30deg)",
            "90 100 250 180" to "transform-origin:min(10px,50%) 0;transform:scale(2)",
        )) {
            val page = EpubDocument.open(
                EpubFixtures.epub("""<style>body{margin:0}</style><a href="https://example.com/a" style="display:block;position:absolute;left:100px;top:100px;width:80px;height:40px;$style">a</a>"""),
                EpubSettings(pageWidth = 300.0, pageHeight = 300.0, margin = 0.0),
            ).pages[0]
            val rect = page.links.single().rect
            val actual = listOf(rect.left, rect.bottom, rect.right, rect.top).map { it / 0.75 }
            assertTrue(expected.split(' ').map(String::toDouble).zip(actual).all { (a, b) -> kotlin.math.abs(a - b) < 0.02 }, "$style: $actual, not $expected")
        }
    }
}
