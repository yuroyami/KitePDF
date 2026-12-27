package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The box that the layout gives an SVG is its viewport, also for the clip path, the mask and the transform of the `<svg>`. */
class SvgUsedBoxTest {

    /** The box of what is red on the first page of [body], in CSS pixels: left, top, right, bottom. */
    private fun red(body: String, extra: List<Pair<String, ByteArray>> = emptyList(), size: Int = 300): List<Int> {
        val settings = EpubSettings(pageWidth = size * 0.75, pageHeight = size * 0.75, margin = 0.0)
        val page = EpubDocument.open(EpubFixtures.epub("<style>body{margin:0} svg,img{display:block}</style>$body", extra), settings).pages.first()
        val canvas = KiteRasterCanvas(size, size)
        canvas.clear(RgbColor.WHITE)
        page.renderTo(canvas, KiteMatrix(4 / 3.0, 0.0, 0.0, -4 / 3.0, 0.0, size.toDouble()))
        val raster = canvas.toRaster()
        val at = (0 until size * size).filter { i -> raster[i % size, i / size].let { it shr 16 and 255 > 128 && it shr 8 and 255 < 128 } }
        assertTrue(at.isNotEmpty(), body)
        return listOf(at.minOf { it % size }, at.minOf { it / size }, at.maxOf { it % size } + 1, at.maxOf { it / size } + 1)
    }

    /** Chromium cuts what is past the limit of such a picture. A page shows all of it, smaller. */
    @Test
    fun a_limit_makes_a_picture_without_a_viewbox_smaller() {
        for ((expected, svg) in listOf(
            "0 0 200 100" to """<svg width="400" height="200" style="max-width:200px"><rect width="400" height="200" fill="#f00"/></svg>""",
            "0 0 200 100" to """<svg width="400" height="200" style="max-height:100px"><rect width="100%" height="100%" fill="#f00"/></svg>""",
            "0 0 300 150" to """<svg width="400" height="200" style="max-width:100%"><rect width="400" height="200" fill="#f00"/></svg>""",
            "0 0 200 100" to """<p style="margin:0;line-height:0"><svg width="400" height="200" style="display:inline;max-width:200px"><rect width="400" height="200" fill="#f00"/></svg></p>""",
        )) {
            val actual = red(svg)
            assertTrue(expected.split(' ').map(String::toInt).zip(actual).all { (a, b) -> a - b in -1..1 }, "$svg: $actual, not $expected")
        }
    }

    /** The numbers are those of Chromium. */
    @Test
    fun the_box_of_the_layout_is_the_viewport() {
        for ((expected, svg) in listOf(
            "0 20 120 100" to """<svg viewBox="0 0 60 40" style="width:120px;height:120px"><rect width="60" height="40" fill="#f00"/></svg>""",
            "0 0 120 120" to """<svg viewBox="0 0 60 40" style="width:120px;height:120px" preserveAspectRatio="none"><rect width="60" height="40" fill="#f00"/></svg>""",
            "0 0 60 40" to """<svg width="60" height="40" style="width:120px;height:120px"><rect width="60" height="40" fill="#f00"/></svg>""",
            "0 0 120 60" to """<svg width="60" height="40" style="width:120px;height:120px"><rect width="100%" height="50%" fill="#f00"/></svg>""",
            "10 10 40 30" to """<svg viewBox="0 0 60 40" style="width:120px;height:80px;clip-path:url(#c)"><clipPath id="c"><rect x="10" y="10" width="30" height="20"/></clipPath><rect width="60" height="40" fill="#f00"/></svg>""",
            "10 10 110 70" to """<svg viewBox="0 0 60 40" width="60" height="40" style="width:120px;height:80px;clip-path:inset(10px)"><rect width="60" height="40" fill="#f00"/></svg>""",
            "10 10 140 90" to """<svg viewBox="0 0 60 40" width="50%" style="clip-path:inset(10px)"><rect width="60" height="40" fill="#f00"/></svg>""",
            "10 10 140 90" to """<svg viewBox="0 0 600 400" style="max-width:150px;clip-path:inset(10px)"><rect width="600" height="400" fill="#f00"/></svg>""",
            "10 10 290 190" to """<svg viewBox="0 0 60 40" style="clip-path:inset(10px)"><rect width="60" height="40" fill="#f00"/></svg>""",
            "60 10 180 90" to """<svg viewBox="0 0 60 40" style="width:120px;height:80px;transform:translate(50%,10px)"><rect width="60" height="40" fill="#f00"/></svg>""",
            "60 10 120 50" to """<svg width="60" height="40" style="width:120px;height:80px;transform:translate(50%,10px)"><rect width="60" height="40" fill="#f00"/></svg>""",
            "0 20 120 100" to """IMG<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 60 40"><rect width="60" height="40" fill="#f00"/></svg>""",
            "0 20 120 100" to """IMG<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 60 40" width="60" height="40"><rect width="60" height="40" fill="#f00"/></svg>""",
            "0 0 120 120" to """IMG<svg xmlns="http://www.w3.org/2000/svg" width="60" height="40"><rect width="60" height="40" fill="#f00"/></svg>""",
            "10 20 110 100" to """IMG<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 60 40" width="60" height="40" style="clip-path:inset(10px)"><rect width="60" height="40" fill="#f00"/></svg>""",
            "10 10 110 110" to """IMG<svg xmlns="http://www.w3.org/2000/svg" width="60" height="40" style="clip-path:inset(10px)"><rect width="60" height="40" fill="#f00"/></svg>""",
        )) {
            val body = if (svg.startsWith("IMG")) "<img src='art.svg' alt='' style='width:120px;height:120px'/>" else svg
            val actual = red(body, listOf("OEBPS/art.svg" to svg.removePrefix("IMG").encodeToByteArray()))
            assertTrue(expected.split(' ').map(String::toInt).zip(actual).all { (a, b) -> a - b in -1..1 }, "$svg: $actual, not $expected")
        }
    }

    /** A page too narrow for a picture makes all of it smaller, also one that has no viewBox to fit. */
    @Test
    fun a_picture_that_the_page_has_no_room_for_shrinks_as_a_whole() {
        assertEquals(listOf(0, 0, 300, 100), red("<svg width='600' height='200'><rect width='600' height='200' fill='#f00'/></svg>"))
        assertEquals(listOf(50, 0, 250, 100), red("<svg width='600' height='200' style='clip-path:inset(0 100px)'><rect width='600' height='200' fill='#f00'/></svg>"))
    }

    /** Three thousand elements that one long rule clips share what is read of it. */
    @Test
    fun a_long_rule_for_many_elements_is_read_once() {
        val points = (0 until 20_000).joinToString(",") { "${it % 60}px ${it / 400}px" }
        val rects = (0 until 3_000).joinToString("") { "<rect width='60' height='40' fill='#f00'/>" }
        val body = "<style>rect{clip-path:polygon($points)}</style><svg width='60' height='40'>$rects<path d='M0 0h20v20h-20z' fill='#f00'/></svg>"
        assertEquals(listOf(0, 0), red(body).take(2))
    }
}
