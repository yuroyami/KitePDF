package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A canvas costs what its size does and not what its history does: a long list of drawings becomes pixels. */
class CanvasWeightTest {

    /** Canvases 200 by 150 without a page, by the number a script would know them by. */
    private class Canvases(count: Int = 1, width: Int = 200, height: Int = 150) {
        val elements = List(count) { KiteXmlNode.Element("canvas", linkedMapOf("width" to "$width", "height" to "$height")) }
        private val host = CanvasHost(
            nodeOf = { elements.getOrNull(it) }, currentColor = { CanvasColor.BLACK }, fontBase = { 10.0 },
            imageOf = { null }, isHtml = { _, name -> name == "canvas" }, changed = {},
        )

        init { for (i in elements.indices) host.call(listOf(i.toDouble(), "open")) }

        fun call(canvas: Int, op: String, vararg args: Any?): Any? =
            host.call(listOf(canvas.toDouble(), op) + args.map { if (it is Int) it.toDouble() else it })

        fun color(value: String, canvas: Int = 0) = call(canvas, "setStyle", "fill", "color", value)
        fun rect(x: Int, y: Int, w: Int, h: Int, canvas: Int = 0) = call(canvas, "fillRect", x, y, w, h)

        fun ball(x: Int, y: Int) {
            call(0, "beginPath")
            call(0, "arc", x, y, 10, 0, 6.283, false)
            call(0, "fill", -1, "nonzero")
        }

        fun show(canvas: Int = 0): KiteXmlNode.Element = host.svgOf(elements[canvas])

        fun pixels(canvas: Int = 0): ByteArray = call(canvas, "getImageData", 0, 0, 200, 150) as ByteArray

        fun at(x: Int, y: Int, canvas: Int = 0): List<Int> =
            (call(canvas, "getImageData", x, y, 1, 1) as ByteArray).map { it.toInt() and 0xFF }
    }

    private fun elementsIn(el: KiteXmlNode.Element): Int = 1 + el.children.sumOf { if (it is KiteXmlNode.Element) elementsIn(it) else 0 }

    /** What an animation does first in each frame, before it draws its ball. */
    private val beginnings: Map<String, Canvases.() -> Unit> = mapOf(
        "clears" to { call(0, "clearRect", 0, 0, 200, 150) },
        "fills" to { color("#ffffff"); rect(0, 0, 200, 150) },
        "fades" to { color("rgba(255, 255, 255, 0.1)"); rect(0, 0, 200, 150) },
        "clears a part" to { call(0, "clearRect", 0, 0, 120, 150) },
        "clears in a clip" to {
            call(0, "save"); call(0, "beginPath"); call(0, "rect", 0, 0, 200, 150); call(0, "clip", -1, "nonzero")
            call(0, "clearRect", 0, 0, 200, 150)
            call(0, "restore")
        },
        "only draws" to {},
    )

    private fun Canvases.frame(n: Int, begin: Canvases.() -> Unit) {
        begin()
        color("#cc0000")
        ball(20 + n % 150, 60)
    }

    @Test
    fun an_animation_keeps_a_short_list() {
        for ((name, begin) in beginnings) {
            val c = Canvases()
            var most = 0
            repeat(1200) {
                c.frame(it, begin)
                most = maxOf(most, elementsIn(c.show()))
            }
            assertTrue(most < 1000, "$name: $most elements")
            assertEquals(listOf(204, 0, 0, 255), c.at(20 + 1199 % 150, 60), name)
        }
    }

    @Test
    fun the_pixels_stay_when_the_list_becomes_an_image() {
        for ((name, begin) in beginnings) {
            val shown = Canvases()
            val drawn = Canvases()
            repeat(200) {
                shown.frame(it, begin)
                shown.show()
                drawn.frame(it, begin)
            }
            assertTrue(elementsIn(shown.show()) <= elementsIn(drawn.show()), name)
            val a = shown.pixels()
            val b = drawn.pixels()
            assertEquals(0, a.indices.count { abs((a[it].toInt() and 0xFF) - (b[it].toInt() and 0xFF)) > 1 }, name)
        }
    }

    @Test
    fun a_drawing_made_once_stays_shapes() {
        val c = Canvases()
        c.color("#cc0000")
        repeat(1000) { c.rect(it % 200, it / 10, 1, 1) }
        val svg = c.show()
        assertTrue(elementsIn(svg) > 1000)
        assertEquals(svg.children.size, c.show().children.size)
    }

    @Test
    fun a_loop_of_drawings_ends_as_pixels() {
        val c = Canvases()
        c.color("#cc0000")
        repeat(9_000) { c.rect(it % 200, it % 150, 1, 1) }
        assertTrue(elementsIn(c.show()) < 5000)
        assertEquals(listOf(204, 0, 0, 255), c.at(0, 0))
    }

    /** A path that no `beginPath` ends grows with each stroke, and so does what each stroke holds. */
    @Test
    fun a_path_that_never_ends_becomes_pixels_too() {
        val c = Canvases()
        c.call(0, "moveTo", 0, 0)
        repeat(1000) { c.call(0, "lineTo", it % 200, it % 150); c.call(0, "stroke", -1) }
        fun chars(el: KiteXmlNode.Element): Long = el.attrs.values.sumOf { it.length.toLong() } + el.children.sumOf { if (it is KiteXmlNode.Element) chars(it) else 0L }
        assertTrue(chars(c.show()) < 2_500_000)
    }

    @Test
    fun canvases_that_draw_each_other_do_not_double() {
        for (count in 1..2) {
            val c = Canvases(count)
            c.color("#0000ff")
            c.rect(0, 0, 20, 20)
            repeat(40) {
                for (i in 0 until count) c.call(i, "drawImage", (i + 1) % count, 2, 2, 0)
            }
            assertTrue(elementsIn(c.show()) < 1000)
            assertEquals(listOf(0, 0, 255, 255), c.at(60, 10))
            assertEquals(listOf(0, 0, 0, 0), c.at(60, 30))
        }
    }

    @Test
    fun a_copy_of_a_long_list_is_a_picture_of_it() {
        val c = Canvases(2)
        c.color("#0000ff")
        repeat(100) { c.rect(it, it, 1, 1) }
        val before = c.pixels()
        c.call(1, "drawImage", 0, 2, 0, 0)
        assertTrue(elementsIn(c.show(1)) < 20)
        assertTrue(before.contentEquals(c.pixels(1)))
        // The source keeps its shapes, and what is drawn on it later does not reach the copy.
        assertTrue(elementsIn(c.show(0)) > 100)
        c.rect(100, 0, 5, 5)
        assertEquals(listOf(0, 0, 0, 0), c.at(102, 2, canvas = 1))
    }

    /** Without outlines a canvas has no text in its pixels, so its text keeps it shapes for as long as it can. */
    @Test
    fun text_that_would_not_stay_keeps_the_shapes() {
        val c = Canvases()
        repeat(100) {
            c.call(0, "fillText", "word", 10, 20)
            c.rect(it, it, 1, 1)
            c.show()
        }
        assertTrue(elementsIn(c.show()) > 200)
    }

    @Test
    fun an_opaque_fill_in_a_smaller_clip_keeps_what_is_outside() {
        val c = Canvases()
        c.color("#0000ff")
        c.rect(0, 0, 200, 150)
        c.call(0, "beginPath"); c.call(0, "rect", 0, 0, 100, 150); c.call(0, "clip", -1, "nonzero")
        c.color("#00ff00")
        c.rect(0, 0, 200, 150)
        assertEquals(listOf(0, 255, 0, 255), c.at(50, 50))
        assertEquals(listOf(0, 0, 255, 255), c.at(150, 50))
    }
}
