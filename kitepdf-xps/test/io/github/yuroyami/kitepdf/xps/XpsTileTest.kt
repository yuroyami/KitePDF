package io.github.yuroyami.kitepdf.xps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Brushes that repeat, ECMA-388, 13.4. */
class XpsTileTest {

    private val stripes = XpsFixtures.bmp(8, 8) { x, _ -> if (x < 4) 0 else 0xFFFFFF }

    private fun image(viewport: String, more: String = "", mode: String = "Tile", size: Int = 8) =
        """<ImageBrush ImageSource="/Resources/t.bmp" Viewbox="0,0,$size,$size" Viewport="$viewport" ViewboxUnits="Absolute" ViewportUnits="Absolute" TileMode="$mode" $more/>"""

    private fun visual(viewport: String, box: String, content: String) =
        """<VisualBrush Viewbox="$box" Viewport="$viewport" ViewboxUnits="Absolute" ViewportUnits="Absolute" TileMode="Tile"><VisualBrush.Visual>$content</VisualBrush.Visual></VisualBrush>"""

    private fun filled(data: String, brush: String) = """<Path Data="$data"><Path.Fill>$brush</Path.Fill></Path>"""

    /** The pattern reaches the last row of a page, 13,464 tiles of 8 units (#1362). */
    @Test
    fun a_pattern_fills_the_whole_page() {
        val half = """<Path Data="M0,0 L4,0 4,8 0,8 Z" Fill="#FF000000"/>"""
        for ((name, brush) in listOf("image" to image("0,0,8,8"), "visual" to visual("0,0,8,8", "0,0,8,8", half))) {
            val page = rasterPage(filled("M0,0 L816,0 816,1056 0,1056 Z", brush), listOf("Resources/t.bmp" to stripes), 816, 1056)
            for (y in listOf(1, 528, 1054)) for (x in listOf(1, 401, 809)) {
                assertEquals(0, page.rgb(x, y), "$name: a dark column at ($x, $y)")
                assertEquals(0xFFFFFF, page.rgb(x + 4, y), "$name: a light column at (${x + 4}, $y)")
            }
        }
    }

    /** A pattern of 8 pixels at 600 dpi, whose viewport is far from the shape, fills all of it. */
    @Test
    fun a_very_fine_pattern_fills_its_shape() {
        val gray = XpsFixtures.bmp(8, 8) { _, _ -> 0x808080 }
        val page = rasterPage(filled("M20,20 L320,20 320,220 20,220 Z", image("-90000,-90000,1.28,1.28")), listOf("Resources/t.bmp" to gray), 340, 240)
        for (y in 0 until 240) for (x in 0 until 340) {
            assertEquals(if (x in 20 until 320 && y in 20 until 220) 0x808080 else 0xFFFFFF, page.rgb(x, y), "($x, $y)")
        }
    }

    @Test
    fun a_pattern_in_blocks_turns_its_tiles_over() {
        // Red, green, blue, then the turned tile, blue, green, red.
        val colors = listOf(0xFF0000, 0x00FF00, 0x0000FF)
        val tile = XpsFixtures.bmp(3, 3) { x, y -> if (y == 0) 0 else colors[x] }
        val page = rasterPage(filled("M0,0 L192,0 192,96 0,96 Z", image("0,0,3,3", mode = "FlipXY", size = 3)), listOf("Resources/t.bmp" to tile))
        for (x in 0 until 192) {
            val expected = if (x / 3 % 2 == 0) colors[x % 3] else colors[2 - x % 3]
            assertEquals(expected, page.rgb(x, 1), "column $x")
            assertEquals(0, page.rgb(x, 0)); assertEquals(0, page.rgb(x, 5)); assertEquals(0, page.rgb(x, 6))
        }
    }

    /** The tiles of a brush are one paint, so the paper does not show between them (#1365). */
    @Test
    fun a_flat_pattern_is_flat() {
        val red = XpsFixtures.bmp(8, 8) { _, _ -> 0x800000 }
        val box = "M10,10 L210,10 210,210 10,210 Z"
        val brushes = listOf(
            "image" to image("10,10,20.5,20.5"),
            "visual" to visual("10,10,20.5,20.5", "0,0,8,8", """<Path Data="M0,0 L8,0 8,8 0,8 Z" Fill="#FF800000"/>"""),
            "turned" to image("10,10,20.5,20.5", """Transform="0.8,0.6,-0.6,0.8,0,0""""),
        )
        for ((name, brush) in brushes) for (scale in listOf(1.0, 1.25, 1.5)) {
            val page = rasterPage(filled(box, brush), listOf("Resources/t.bmp" to red), 220, 220, scale)
            val inside = (15 * scale).toInt()..(205 * scale).toInt()
            for (y in inside) for (x in inside) assertEquals(0x800000, page.rgb(x, y), "$name at $scale: ($x, $y)")
        }
        val half = rasterPage(filled(box, image("10,10,20.5,20.5", """Opacity="0.5"""")), listOf("Resources/t.bmp" to red), 220, 220)
        val color = half.rgb(20, 20)
        assertTrue((color and 255) in 126..129, color.toString(16))
        for (y in 15..205) for (x in 15..205) assertEquals(color, half.rgb(x, y), "half: ($x, $y)")
    }

    /** What is half transparent is not painted twice where two tiles meet. */
    @Test
    fun a_flat_half_transparent_visual_is_flat() {
        val brush = visual("10,10,20.5,20.5", "0,0,8,8", """<Path Data="M0,0 L8,0 8,8 0,8 Z" Fill="#80800000"/>""")
        for (scale in listOf(1.0, 1.25, 1.5)) {
            val page = rasterPage(filled("M10,10 L210,10 210,210 10,210 Z", brush), scale = scale, width = 220, height = 220)
            val inside = (15 * scale).toInt()..(205 * scale).toInt()
            val color = page.rgb((20 * scale).toInt(), (20 * scale).toInt())
            for (y in inside) for (x in inside) assertEquals(color, page.rgb(x, y), "at $scale: ($x, $y)")
        }
    }
}
