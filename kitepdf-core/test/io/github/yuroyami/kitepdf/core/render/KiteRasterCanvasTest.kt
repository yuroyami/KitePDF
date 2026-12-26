package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The pixels that the canvas in plain Kotlin paints. */
class KiteRasterCanvasTest {

    private fun rect(x: Double, y: Double, w: Double, h: Double) = KitePath.Builder().apply { rectangle(x, y, w, h) }.build()

    private fun circle(cx: Double, cy: Double, r: Double): KitePath {
        val k = 0.5522847498 * r
        return KitePath.Builder().apply {
            moveTo(cx + r, cy)
            curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r)
            curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy)
            curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r)
            curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy)
            close()
        }.build()
    }

    private val red = RgbColor(1.0, 0.0, 0.0)
    private val blue = RgbColor(0.0, 0.0, 1.0)

    private fun KiteRaster.alpha(x: Int, y: Int) = this[x, y] ushr 24
    private fun KiteRaster.rgb(x: Int, y: Int) = this[x, y] and 0xFFFFFF

    @Test
    fun a_rectangle_on_whole_pixels_fills_them_and_nothing_else() {
        val c = KiteRasterCanvas(20, 10)
        c.fillPath(rect(2.0, 3.0, 5.0, 4.0), KiteMatrix.IDENTITY, red, evenOdd = false)
        val r = c.toRaster()
        for (y in 0 until 10) for (x in 0 until 20) {
            val inside = x in 2..6 && y in 3..6
            assertEquals(if (inside) 0xFFFF0000.toInt() else 0, r[x, y], "pixel ($x, $y)")
        }
    }

    @Test
    fun an_edge_through_the_middle_of_a_pixel_covers_half_of_it() {
        val c = KiteRasterCanvas(10, 10)
        c.fillPath(rect(2.5, 2.0, 5.0, 5.0), KiteMatrix.IDENTITY, red, evenOdd = false)
        val r = c.toRaster()
        assertEquals(128, r.alpha(2, 4), 1)
        assertEquals(255, r.alpha(3, 4))
        assertEquals(128, r.alpha(7, 4), 1)
        assertEquals(0xFF0000, r.rgb(2, 4), "straight colour stays red at the edge")
    }

    private fun assertEquals(expected: Int, actual: Int, tolerance: Int) =
        assertTrue(abs(expected - actual) <= tolerance, "expected $expected within $tolerance, got $actual")

    @Test
    fun a_circle_covers_its_area() {
        val c = KiteRasterCanvas(64, 64)
        c.fillPath(circle(32.0, 32.0, 20.0), KiteMatrix.IDENTITY, red, evenOdd = false)
        val r = c.toRaster()
        var sum = 0.0
        for (y in 0 until 64) for (x in 0 until 64) sum += r.alpha(x, y) / 255.0
        assertTrue(abs(sum - PI * 400) < PI * 400 * 0.003, "covered $sum, the circle has ${PI * 400}")
    }

    @Test
    fun the_even_odd_rule_leaves_a_hole_where_the_nonzero_rule_does_not() {
        val both = KitePath.Builder().apply { rectangle(0.0, 0.0, 10.0, 10.0); rectangle(3.0, 3.0, 4.0, 4.0) }.build()
        val nonzero = KiteRasterCanvas(10, 10).also { it.fillPath(both, KiteMatrix.IDENTITY, red, evenOdd = false) }.toRaster()
        val evenOdd = KiteRasterCanvas(10, 10).also { it.fillPath(both, KiteMatrix.IDENTITY, red, evenOdd = true) }.toRaster()
        assertEquals(255, nonzero.alpha(5, 5))
        assertEquals(0, evenOdd.alpha(5, 5))
        assertEquals(255, evenOdd.alpha(1, 1))
    }

    @Test
    fun a_clip_cuts_what_is_drawn_and_its_pop_restores_the_whole_canvas() {
        val c = KiteRasterCanvas(10, 10)
        c.pushClip(rect(0.0, 0.0, 5.0, 10.0), KiteMatrix.IDENTITY, evenOdd = false)
        c.pushClip(rect(0.0, 0.0, 10.0, 5.0), KiteMatrix.IDENTITY, evenOdd = false)
        c.fillPath(rect(0.0, 0.0, 10.0, 10.0), KiteMatrix.IDENTITY, red, evenOdd = false)
        c.popClip()
        c.popClip()
        c.fillPath(rect(9.0, 9.0, 1.0, 1.0), KiteMatrix.IDENTITY, blue, evenOdd = false)
        val r = c.toRaster()
        assertEquals(0xFFFF0000.toInt(), r[2, 2])
        assertEquals(0, r[7, 2], "outside the first clip")
        assertEquals(0, r[2, 7], "outside the second clip")
        assertEquals(0xFF0000FF.toInt(), r[9, 9])
    }

    @Test
    fun a_clip_that_is_set_again_clips_and_ends_as_a_new_one_does() {
        val edge = rect(0.0, 0.0, 10.5, 20.0)
        fun KiteRasterCanvas.fill(color: RgbColor, y: Double) = fillPath(rect(0.0, y, 20.0, 1.0), KiteMatrix.IDENTITY, color, evenOdd = false)
        fun KiteRasterCanvas.clipped(color: RgbColor, y: Double, path: KitePath = edge, ctm: KiteMatrix = KiteMatrix.IDENTITY, evenOdd: Boolean = false) {
            pushClip(path, ctm, evenOdd); fill(color, y); popClip()
        }
        val c = KiteRasterCanvas(20, 20)
        c.clipped(red, 0.0)
        c.clipped(red, 1.0)
        c.fill(red, 2.0)
        c.clipped(red, 3.0)
        c.clipped(red, 4.0, ctm = KiteMatrix.scaling(0.5, 1.0))
        val ring = KitePath(rect(0.0, 0.0, 20.0, 20.0).segments + rect(5.0, 0.0, 10.0, 20.0).segments)
        c.clipped(red, 5.0, ring)
        c.clipped(red, 6.0, ring, evenOdd = true)
        // The same path twice inside itself counts its soft edge twice, and both ends count.
        c.pushClip(edge, KiteMatrix.IDENTITY, false)
        c.clipped(red, 7.0)
        c.clipped(red, 8.0)
        c.fill(red, 9.0)
        c.popClip()
        c.fill(red, 10.0)
        // A clip that ends just before a group or a capture ends is over after it.
        c.pushClip(edge, KiteMatrix.IDENTITY, false)
        c.beginTransparencyGroup(KiteRectangle(0.0, 0.0, 20.0, 20.0), KiteMatrix.IDENTITY, isolated = true, knockout = false, alpha = 1.0)
        c.clipped(red, 11.0)
        c.endTransparencyGroup()
        c.fill(red, 12.0)
        val box = KiteRectangle(0.0, 0.0, 20.0, 20.0)
        c.applySoftMask(SoftMask.Kind.Alpha, box, KiteMatrix.IDENTITY, render = { c.clipped(red, 13.0) }) { it.fillPath(rect(0.0, 0.0, 20.0, 20.0), KiteMatrix.IDENTITY, red, evenOdd = false) }
        c.fill(red, 14.0)
        assertFailsWith<IllegalStateException> {
            c.applySoftMask(SoftMask.Kind.Alpha, box, KiteMatrix.IDENTITY, render = { c.clipped(red, 15.0); error("stop") }) {}
        }
        c.fill(red, 16.0)
        c.popClip()
        c.fill(red, 17.0)
        val r = c.toRaster()
        fun row(y: Int) = listOf(2, 7, 10, 18).map { r.alpha(it, y) }
        val half = 128
        val expected = mapOf(
            0 to listOf(255, 255, half, 0), 1 to listOf(255, 255, half, 0), 2 to listOf(255, 255, 255, 255), 3 to listOf(255, 255, half, 0),
            4 to listOf(255, 0, 0, 0), 5 to listOf(255, 255, 255, 255), 6 to listOf(255, 0, 0, 255),
            7 to listOf(255, 255, 64, 0), 8 to listOf(255, 255, 64, 0), 9 to listOf(255, 255, half, 0), 10 to listOf(255, 255, 255, 255),
            11 to listOf(255, 255, 64, 0), 12 to listOf(255, 255, half, 0), 13 to listOf(255, 255, 64, 0), 14 to listOf(255, 255, half, 0),
            15 to listOf(0, 0, 0, 0), 16 to listOf(255, 255, half, 0), 17 to listOf(255, 255, 255, 255),
        )
        for ((y, alphas) in expected) for ((i, a) in alphas.withIndex()) {
            assertTrue(abs(a - row(y)[i]) <= 1, "row $y: ${row(y)}, not $alphas")
        }
    }

    @Test
    fun a_translucent_group_composites_its_overlap_once() {
        val c = KiteRasterCanvas(10, 10)
        c.beginTransparencyGroup(KiteRectangle(0.0, 0.0, 10.0, 10.0), KiteMatrix.IDENTITY, isolated = true, alpha = 0.5)
        c.fillPath(rect(0.0, 0.0, 6.0, 10.0), KiteMatrix.IDENTITY, red, evenOdd = false)
        c.fillPath(rect(4.0, 0.0, 6.0, 10.0), KiteMatrix.IDENTITY, red, evenOdd = false)
        c.endTransparencyGroup()
        val r = c.toRaster()
        assertEquals(r.alpha(1, 5), r.alpha(5, 5), "no darker seam")
        assertEquals(128, r.alpha(5, 5), 1)
    }

    @Test
    fun multiply_and_screen_follow_their_formulas() {
        fun over(mode: KiteBlendMode): Int {
            val c = KiteRasterCanvas(1, 1)
            c.fillPath(rect(0.0, 0.0, 1.0, 1.0), KiteMatrix.IDENTITY, RgbColor(1.0, 0.5, 0.0), evenOdd = false)
            c.fillPath(rect(0.0, 0.0, 1.0, 1.0), KiteMatrix.IDENTITY, RgbColor(0.5, 0.5, 1.0), evenOdd = false, blendMode = mode)
            return c.toRaster()[0, 0] and 0xFFFFFF
        }
        // The backdrop is already bytes, so 0.5 reads as 128 / 255 and a channel may be one level off.
        fun near(expected: Int, actual: Int) {
            for (shift in intArrayOf(16, 8, 0)) assertEquals(expected shr shift and 255, actual shr shift and 255, 1)
        }
        near(0x804000, over(KiteBlendMode.Multiply))
        near(0xFFC0FF, over(KiteBlendMode.Screen))
        near(0x8000FF, over(KiteBlendMode.Difference))
    }

    @Test
    fun an_axial_gradient_runs_between_its_points_and_extends_only_where_asked() {
        val shading = KiteShading.Axial(
            KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(10.0, 0.0, 90.0, 0.0), doubleArrayOf(0.0, 1.0),
            KiteFunction.Type2(doubleArrayOf(0.0, 1.0), null, doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(1.0, 1.0, 1.0), 1.0),
            extendStart = false, extendEnd = true,
        )
        val c = KiteRasterCanvas(100, 1)
        c.fillShading(shading, KiteMatrix.IDENTITY, null)
        val r = c.toRaster()
        assertEquals(0, r.alpha(5, 0), "before the start, which does not extend")
        assertEquals(127, r[50, 0] shr 16 and 255, 2)
        assertEquals(0xFFFFFF, r.rgb(95, 0), "past the end, which extends")
    }

    @Test
    fun an_image_lands_on_its_unit_square_with_row_zero_at_the_top() {
        val image = KiteImageData(
            width = 2, height = 2, bitsPerComponent = 8, colorSpace = "DeviceRGB", kind = KiteImageData.Kind.RAW,
            encodedBytes = ByteArray(0),
            pixelBytes = byteArrayOf(-1, 0, 0, 0, -1, 0, 0, 0, -1, -1, -1, -1),
            resolvedColorSpace = KiteColorSpace.DeviceRGB, interpolate = false,
        )
        val c = KiteRasterCanvas(4, 4)
        // The unit square onto the 4 by 4 pixels, its top at y = 0 as the y-down device has it.
        c.drawImage(image, KiteMatrix(4.0, 0.0, 0.0, -4.0, 0.0, 4.0))
        val r = c.toRaster()
        assertEquals(0xFF0000, r.rgb(0, 0))
        assertEquals(0x00FF00, r.rgb(3, 0))
        assertEquals(0x0000FF, r.rgb(0, 3))
        assertEquals(0xFFFFFF, r.rgb(3, 3))
    }

    @Test
    fun a_luminosity_mask_lets_through_where_it_is_white() {
        val c = KiteRasterCanvas(10, 10)
        c.applySoftMask(
            SoftMask.Kind.Luminosity, KiteRectangle(0.0, 0.0, 10.0, 10.0), KiteMatrix.IDENTITY,
            render = { c.fillPath(rect(0.0, 0.0, 10.0, 10.0), KiteMatrix.IDENTITY, red, evenOdd = false) },
            renderMask = { m -> m.fillPath(rect(0.0, 0.0, 5.0, 10.0), KiteMatrix.IDENTITY, RgbColor.WHITE, evenOdd = false) },
        )
        val r = c.toRaster()
        assertEquals(255, r.alpha(2, 5))
        assertEquals(0, r.alpha(7, 5))
    }

    @Test
    fun a_stroke_is_as_wide_as_its_line() {
        val c = KiteRasterCanvas(20, 20)
        val line = KitePath.Builder().apply { moveTo(2.0, 10.0); lineTo(18.0, 10.0) }.build()
        c.strokePath(line, KiteMatrix.IDENTITY, red, lineWidth = 4.0)
        val r = c.toRaster()
        assertEquals(0, r.alpha(10, 7))
        assertEquals(255, r.alpha(10, 8))
        assertEquals(255, r.alpha(10, 11))
        assertEquals(0, r.alpha(10, 12))
    }

    @Test
    fun text_without_outlines_paints_what_the_host_gives() {
        val square = rect(0.0, 0.0, 500.0, 500.0)
        val c = KiteRasterCanvas(40, 20, hostOutlines = { _, _ -> square })
        val glyphs = listOf(TextGlyph(0, 1, -1, "a", 600.0, null, false), TextGlyph(1, 1, -1, "b", 600.0, null, false))
        // 20 units a em, the baseline at y = 15, text space y-up onto the y-down pixels.
        c.drawGlyphs(glyphs, 20.0, 1000, hasOutlines = false, FontSpec.SansSerif, KiteMatrix(1.0, 0.0, 0.0, -1.0, 2.0, 15.0), blue)
        val r = c.toRaster()
        assertEquals(255, r.alpha(5, 10), "the first glyph, 10 pixels square from x = 2")
        assertEquals(0, r.alpha(13, 10), "the gap before the second, which starts at 2 + 12")
        assertEquals(255, r.alpha(16, 10))
        val none = KiteRasterCanvas(40, 20)
        none.drawGlyphs(glyphs, 20.0, 1000, hasOutlines = false, FontSpec.SansSerif, KiteMatrix(1.0, 0.0, 0.0, -1.0, 2.0, 15.0), blue)
        assertEquals(0, none.toRaster().alpha(5, 10), "no host outlines, no text")
    }

    @Test
    fun a_host_font_glyph_draws_at_the_pen_whatever_its_offsets() {
        // Every canvas draws a glyph of a host-font run at the pen; the offsets move outlines only (#904).
        val square = rect(0.0, 0.0, 500.0, 500.0)
        val c = KiteRasterCanvas(40, 20, hostOutlines = { _, _ -> square })
        val moved = TextGlyph(0, 1, -1, "a", 600.0, null, false, xOffset = 400.0, yOffset = 300.0)
        c.drawGlyphs(listOf(moved), 20.0, 1000, hasOutlines = false, FontSpec.SansSerif, KiteMatrix(1.0, 0.0, 0.0, -1.0, 2.0, 15.0), blue)
        val r = c.toRaster()
        assertEquals(255, r.alpha(3, 14), "the glyph's corner at the pen")
        assertEquals(0, r.alpha(13, 10), "nothing 8 pixels right, where the offset would put it")
    }

    @Test
    fun a_raster_step_reads_the_backdrop_and_draws_back() {
        val c = KiteRasterCanvas(10, 10)
        c.fillPath(rect(0.0, 0.0, 10.0, 10.0), KiteMatrix.IDENTITY, red, evenOdd = false)
        val ran = c.rasterStep(KiteRectangle(2.0, 2.0, 6.0, 6.0), KiteMatrix.IDENTITY) { scope ->
            val back = scope.backdrop()!!
            assertEquals(4, back.width)
            assertEquals(0xFFFF0000.toInt(), back[0, 0])
            val inner = scope.render { c.fillPath(rect(0.0, 0.0, 10.0, 10.0), KiteMatrix.IDENTITY, blue, evenOdd = false) }
            assertEquals(0xFF0000FF.toInt(), inner[3, 3])
            scope.draw(inner)
            true
        }
        assertTrue(ran)
        val r = c.toRaster()
        assertEquals(0xFF0000FF.toInt(), r[3, 3])
        assertEquals(0xFFFF0000.toInt(), r[7, 7])
    }

    @Test
    fun a_soft_mask_callback_that_throws_leaves_the_canvas_usable() {
        // Its layer stayed open, and every later paint went into it unseen (#765).
        val c = KiteRasterCanvas(10, 10)
        val box = io.github.yuroyami.kitepdf.core.KiteRectangle(0.0, 0.0, 10.0, 10.0)
        for (fails in listOf("content", "mask")) {
            kotlin.test.assertFailsWith<IllegalStateException> {
                c.applySoftMask(SoftMask.Kind.Alpha, box, KiteMatrix.IDENTITY,
                    { if (fails == "content") error("content") },
                    { if (fails == "mask") error("mask") })
            }
        }
        c.fillPath(rect(0.0, 0.0, 10.0, 10.0), KiteMatrix.IDENTITY, red, evenOdd = false)
        assertEquals(0xFFFF0000.toInt(), c.toRaster().pixels[55])
    }

    @Test
    fun a_non_isolated_group_blends_with_the_page_and_a_knockout_group_replaces_its_earlier_paints() {
        val all = rect(0.0, 0.0, 10.0, 10.0)
        val box = KiteRectangle(0.0, 0.0, 10.0, 10.0)
        // ISO 32000-1, 11.4.5: blue multiplied onto red inside a non-isolated group is black (#759).
        val nonIsolated = KiteRasterCanvas(10, 10)
        nonIsolated.fillPath(all, KiteMatrix.IDENTITY, red, evenOdd = false)
        nonIsolated.beginTransparencyGroup(box, KiteMatrix.IDENTITY, isolated = false, knockout = false, alpha = 1.0, blendMode = KiteBlendMode.Normal)
        nonIsolated.fillPath(all, KiteMatrix.IDENTITY, blue, evenOdd = false, alpha = 1.0, blendMode = KiteBlendMode.Multiply)
        nonIsolated.endTransparencyGroup()
        assertEquals(0xFF000000.toInt(), nonIsolated.toRaster()[5, 5])
        // 11.4.6: in a knockout group a half blue over red shows half blue over the white page, not over the red.
        val knockout = KiteRasterCanvas(10, 10)
        knockout.clear(RgbColor(1.0, 1.0, 1.0))
        knockout.beginTransparencyGroup(box, KiteMatrix.IDENTITY, isolated = true, knockout = true, alpha = 1.0, blendMode = KiteBlendMode.Normal)
        knockout.fillPath(all, KiteMatrix.IDENTITY, red, evenOdd = false)
        knockout.fillPath(all, KiteMatrix.IDENTITY, blue, evenOdd = false, alpha = 0.5)
        knockout.endTransparencyGroup()
        val p = knockout.toRaster()[5, 5]
        assertTrue((p ushr 16 and 0xFF) in 125..130 && (p ushr 8 and 0xFF) in 125..130 && (p and 0xFF) == 255, "half blue over white: ${p.toString(16)}")
    }

    /** A group that is neither isolated nor knockout, at full strength in Normal, needs no layer (ISO 32000-1, 11.4.8, #1418). */
    @Test
    fun a_plain_group_paints_as_its_content_does() {
        val random = Random(1418)
        repeat(40) { round ->
            val seed = random.nextInt()
            // An alpha a hair under 1 opens the layer and rounds to the same pixels.
            val (direct, layered) = listOf(1.0, 1.0 - 1e-12).map { alpha ->
                val r = Random(seed)
                KiteRasterCanvas(40, 40).also { c ->
                    c.clear(RgbColor(0.9, 0.8, 0.7))
                    repeat(3) {
                        c.pushClip(rect(r.nextInt(10).toDouble(), r.nextInt(10).toDouble(), 28.0, 28.0), KiteMatrix.IDENTITY, evenOdd = false)
                        // A box that can be smaller than the clip, whose layer covers the pixels that it touches.
                        val box = KiteRectangle(r.nextDouble(12.0), r.nextDouble(12.0), 24 + r.nextDouble(16.0), 24 + r.nextDouble(16.0))
                        c.beginTransparencyGroup(box, KiteMatrix.IDENTITY, isolated = false, knockout = false, alpha = alpha, blendMode = KiteBlendMode.Normal)
                        // A clip that the group leaves open ends with it.
                        c.pushClip(rect(5.0, 5.0, 25.0, 25.0), KiteMatrix.IDENTITY, evenOdd = false)
                        repeat(4) {
                            val color = RgbColor(r.nextDouble(), r.nextDouble(), r.nextDouble())
                            val mode = listOf(KiteBlendMode.Normal, KiteBlendMode.Multiply, KiteBlendMode.Screen)[r.nextInt(3)]
                            c.fillPath(circle(r.nextDouble(40.0), r.nextDouble(40.0), 4 + r.nextDouble(12.0)), KiteMatrix.IDENTITY, color, evenOdd = false, alpha = r.nextDouble(), blendMode = mode)
                        }
                        c.endTransparencyGroup()
                        c.popClip()
                    }
                    c.fillPath(rect(36.0, 36.0, 4.0, 4.0), KiteMatrix.IDENTITY, blue, evenOdd = false)
                }.toRaster().pixels
            }
            for (i in direct.indices) for (shift in listOf(24, 16, 8, 0)) {
                assertTrue(abs((direct[i] ushr shift and 255) - (layered[i] ushr shift and 255)) <= 1, "round $round, pixel $i: ${direct[i].toUInt().toString(16)}, ${layered[i].toUInt().toString(16)}")
            }
            assertEquals(0xFF0000FF.toInt(), direct[38 * 40 + 38], "no clip stays behind")
        }
    }

    /** In a knockout group a plain group is one element: its own paints lie over each other (ISO 32000-1, 11.4.6, #1418). */
    @Test
    fun a_plain_group_inside_a_knockout_group_is_one_element() {
        val c = KiteRasterCanvas(10, 10)
        c.clear(RgbColor.WHITE)
        val box = KiteRectangle(0.0, 0.0, 10.0, 10.0)
        val all = rect(0.0, 0.0, 10.0, 10.0)
        c.beginTransparencyGroup(box, KiteMatrix.IDENTITY, isolated = true, knockout = true, alpha = 1.0, blendMode = KiteBlendMode.Normal)
        c.fillPath(all, KiteMatrix.IDENTITY, RgbColor(0.0, 1.0, 0.0), evenOdd = false)
        c.beginTransparencyGroup(box, KiteMatrix.IDENTITY, isolated = false, knockout = false, alpha = 1.0, blendMode = KiteBlendMode.Normal)
        c.fillPath(all, KiteMatrix.IDENTITY, red, evenOdd = false)
        c.fillPath(all, KiteMatrix.IDENTITY, blue, evenOdd = false, alpha = 0.5)
        c.endTransparencyGroup()
        c.endTransparencyGroup()
        val p = c.toRaster()[5, 5]
        assertTrue((p ushr 16 and 255) in 125..130 && (p ushr 8 and 255) <= 1 && (p and 255) in 125..130, "half blue over the red of its own group: ${p.toUInt().toString(16)}")
    }

    @Test
    fun a_non_isolated_group_counts_a_see_through_backdrop_once() {
        // ISO 32000-1, 11.4.8: the group takes the backdrop out of its result before it composites (#1035).
        val all = rect(0.0, 0.0, 1.0, 1.0)
        val box = KiteRectangle(0.0, 0.0, 1.0, 1.0)
        fun halfRedPage() = KiteRasterCanvas(1, 1).apply {
            fillPath(all, KiteMatrix.IDENTITY, red, evenOdd = false, alpha = 0.5, blendMode = KiteBlendMode.Normal)
        }
        val empty = halfRedPage()
        val before = empty.toPremultipliedRaster().pixels[0]
        empty.beginTransparencyGroup(box, KiteMatrix.IDENTITY, isolated = false, knockout = false, alpha = 1.0, blendMode = KiteBlendMode.Normal)
        empty.endTransparencyGroup()
        assertEquals(before, empty.toPremultipliedRaster().pixels[0], "an empty group leaves the pixel as it was")
        // Half blue inside the group over the half red page is half blue over half red: alpha 0.75, not 0.875.
        val painted = halfRedPage()
        painted.beginTransparencyGroup(box, KiteMatrix.IDENTITY, isolated = false, knockout = false, alpha = 1.0, blendMode = KiteBlendMode.Normal)
        painted.fillPath(all, KiteMatrix.IDENTITY, blue, evenOdd = false, alpha = 0.5, blendMode = KiteBlendMode.Normal)
        painted.endTransparencyGroup()
        val direct = halfRedPage()
        direct.fillPath(all, KiteMatrix.IDENTITY, blue, evenOdd = false, alpha = 0.5, blendMode = KiteBlendMode.Normal)
        assertEquals(direct.toPremultipliedRaster().pixels[0], painted.toPremultipliedRaster().pixels[0], "the same as without the group")
    }

    @Test
    fun a_soft_masked_paint_keeps_its_blend_mode() {
        // ISO 32000-1, 11.6.4.3: an opaque mask leaves a Multiply paint as it is: red onto blue is black (#764).
        val all = rect(0.0, 0.0, 10.0, 10.0)
        val c = KiteRasterCanvas(10, 10)
        c.fillPath(all, KiteMatrix.IDENTITY, blue, evenOdd = false)
        c.applySoftMask(SoftMask.Kind.Alpha, KiteRectangle(0.0, 0.0, 10.0, 10.0), KiteMatrix.IDENTITY,
            render = { c.fillPath(all, KiteMatrix.IDENTITY, red, evenOdd = false, alpha = 1.0, blendMode = KiteBlendMode.Multiply) },
            renderMask = { mask -> mask.fillPath(all, KiteMatrix.IDENTITY, RgbColor(1.0, 1.0, 1.0), evenOdd = false) },
        )
        assertEquals(0xFF000000.toInt(), c.toRaster()[5, 5])
        // A half mask leaves half of the page and half of the black.
        val half = KiteRasterCanvas(10, 10)
        half.fillPath(all, KiteMatrix.IDENTITY, blue, evenOdd = false)
        half.applySoftMask(SoftMask.Kind.Alpha, KiteRectangle(0.0, 0.0, 10.0, 10.0), KiteMatrix.IDENTITY,
            render = { half.fillPath(all, KiteMatrix.IDENTITY, red, evenOdd = false, alpha = 1.0, blendMode = KiteBlendMode.Multiply) },
            renderMask = { mask -> mask.fillPath(all, KiteMatrix.IDENTITY, RgbColor(1.0, 1.0, 1.0), evenOdd = false, alpha = 0.5) },
        )
        val p = half.toRaster()[5, 5]
        assertTrue((p and 0xFF) in 125..130 && (p ushr 16 and 0xFF) == 0, "half blue: ${p.toString(16)}")
    }

    @Test
    fun a_side_too_long_is_refused_even_when_the_other_side_is_zero() {
        // The scan keeps two rows of floats as wide as the canvas, so this width would ask for 8 GB (#1032).
        assertFailsWith<IllegalArgumentException> { KiteRasterCanvas(1_000_000_000, 0) }
        assertFailsWith<IllegalArgumentException> { KiteRasterCanvas(0, 1_000_000_000) }
    }

    @Test
    fun a_stroked_curve_stays_on_its_outline_under_a_stretched_matrix() {
        // x stretches 4,000 times as far as y. The curve must be cut by the largest stretch of
        // the matrix, not by the square root of its area scale, which let it stray by 3 pixels (#1033).
        // The curve is the arc of a circle of radius 4,000 around its rightmost point, which is at x = 0.
        val radius = 4000.0
        val half = 10.0 / radius
        fun x(a: Double) = radius * cos(a) - radius
        fun y(a: Double) = radius * sin(a)
        val k = 4.0 / 3.0 * tan(half / 2) * radius
        val arc = KitePath.Builder().apply {
            moveTo(x(-half), y(-half))
            curveTo(
                x(-half) + k * sin(half), y(-half) + k * cos(half),
                x(half) + k * sin(half), y(half) - k * cos(half),
                x(half), y(half),
            )
        }.build()
        val fine = KitePath.Builder().apply {
            val n = 2000
            for (i in 0..n) {
                val a = -half + 2 * half * i / n
                if (i == 0) moveTo(x(a), y(a)) else lineTo(x(a), y(a))
            }
        }.build()
        val ctm = KiteMatrix(4000.0, 0.0, 0.0, 1.0, 60.0, 12.0)
        val curved = KiteRasterCanvas(80, 24).apply { strokePath(arc, ctm, red, 0.002, lineJoin = 1) }.toRaster()
        val reference = KiteRasterCanvas(80, 24).apply { strokePath(fine, ctm, red, 0.002, lineJoin = 1) }.toRaster()
        var worst = 0
        var at = ""
        for (py in 0 until 24) for (px in 0 until 80) {
            val d = abs(curved.alpha(px, py) - reference.alpha(px, py))
            if (d > worst) { worst = d; at = "($px, $py)" }
        }
        assertTrue(reference.alpha(56, 12) == 255, "the reference stroke paints where the arc runs")
        assertTrue(worst <= 32, "the curved stroke differs from the fine polyline by alpha $worst at $at")
    }

    @Test
    fun a_contour_with_a_point_that_is_not_finite_paints_nothing() {
        // Dropping only the edges at the NaN corner left the left edge of that square, and the
        // nonzero rule filled from it to the other square (#1034).
        val path = KitePath.Builder().apply {
            moveTo(2.0, 2.0); lineTo(10.0, 2.0); lineTo(Double.NaN, 6.0); lineTo(10.0, 10.0); lineTo(2.0, 10.0); close()
            moveTo(20.0, 2.0); lineTo(28.0, 2.0); lineTo(28.0, 10.0); lineTo(20.0, 10.0); close()
        }.build()
        val c = KiteRasterCanvas(32, 12)
        c.fillPath(path, KiteMatrix.IDENTITY, red, evenOdd = false)
        val r = c.toRaster()
        assertEquals(0, r.alpha(5, 6), "the square with the NaN corner paints nothing")
        assertEquals(0, r.alpha(15, 6), "the gap between the squares stays empty")
        assertEquals(255, r.alpha(24, 6), "the other square still paints")
    }

    /** #1367: ISO 32000-1, 8.7.4.5.3 and 8.7.4.5.4. */
    @Test
    fun a_gradient_between_one_point_or_two_equal_circles_paints_nothing() {
        val f = KiteFunction.Type2(doubleArrayOf(0.0, 1.0), null, doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0), 1.0)
        val one = doubleArrayOf(0.0, 1.0)
        for (shading in listOf(
            KiteShading.Axial(KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(5.0, 5.0, 5.0, 5.0), one, f, extendStart = true, extendEnd = true),
            KiteShading.Radial(KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(5.0, 5.0, 2.0, 5.0, 5.0, 2.0), one, f, extendStart = true, extendEnd = true),
            KiteShading.Radial(KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(2.0, 5.0, 0.0, 8.0, 5.0, 0.0), one, f, extendStart = true, extendEnd = true),
        )) {
            val c = KiteRasterCanvas(10, 10)
            c.fillShading(shading, KiteMatrix.IDENTITY, null)
            assertTrue(c.toRaster().pixels.all { it == 0 }, "${shading::class.simpleName}")
        }
    }

    /** An image that did not decode draws as the grey box of every canvas (#184, #1295). */
    @Test
    fun an_image_that_does_not_decode_draws_the_placeholder() {
        fun image(kind: KiteImageData.Kind, samples: ByteArray?) = KiteImageData(
            width = 4, height = 4, bitsPerComponent = 8, colorSpace = "DeviceRGB", kind = kind,
            encodedBytes = ByteArray(8), pixelBytes = samples, resolvedColorSpace = KiteColorSpace.DeviceRGB,
        )
        val cases = listOf(
            "a JPEG" to image(KiteImageData.Kind.JPEG, null),
            "a JPEG 2000 image" to image(KiteImageData.Kind.JPEG2000, null),
            "a kind that did not decode, with samples" to image(KiteImageData.Kind.JPEG, ByteArray(48)),
            "no samples" to image(KiteImageData.Kind.RAW, null),
            // The other canvases do not tell a stencil from an image here.
            "a stencil without samples" to KiteImageData(
                width = 4, height = 4, bitsPerComponent = 1, colorSpace = "DeviceGray", kind = KiteImageData.Kind.RAW,
                encodedBytes = ByteArray(0), isImageMask = true, maskFill = red,
            ),
        )
        for ((what, broken) in cases) {
            val c = KiteRasterCanvas(40, 40)
            c.drawImage(broken, KiteMatrix(20.0, 0.0, 0.0, -20.0, 10.0, 30.0))
            val r = c.toRaster()
            assertEquals(0xFFE0E0E0.toInt(), r[20, 20], "$what: the box")
            assertEquals(0, r[5, 20], "$what: beside the box")
            assertEquals(0, r[20, 35], "$what: below the box")
        }
    }

    /** One blue pixel, or one black pixel, that a canvas stretches over the unit square. */
    private fun flat(color: RgbColor) = KiteImageData(
        width = 1, height = 1, bitsPerComponent = 8, colorSpace = "DeviceRGB", kind = KiteImageData.Kind.RAW,
        encodedBytes = ByteArray(0), pixelBytes = byteArrayOf((color.r * 255).toInt().toByte(), (color.g * 255).toInt().toByte(), (color.b * 255).toInt().toByte()),
        resolvedColorSpace = KiteColorSpace.DeviceRGB,
    )

    /** The edges of an upright image move out to whole pixels, as on every canvas (#300, #1338). */
    @Test
    fun two_strips_that_meet_inside_a_pixel_leave_no_line() {
        for (turned in listOf(false, true)) {
            val c = KiteRasterCanvas(24, 24)
            c.clear(RgbColor.WHITE)
            for (at in listOf(0.5, 10.5)) {
                val ctm = if (turned) KiteMatrix(0.0, 10.0, 20.0, 0.0, 2.0, at) else KiteMatrix(10.0, 0.0, 0.0, -20.0, at, 22.0)
                c.drawImage(flat(blue), ctm)
            }
            val r = c.toRaster()
            for (i in 0..20) {
                assertEquals(0xFF0000FF.toInt(), if (turned) r[12, i] else r[i, 12], "pixel $i, turned $turned")
            }
        }
    }

    @Test
    fun an_image_thinner_than_a_pixel_fills_its_row() {
        val c = KiteRasterCanvas(24, 24)
        c.clear(RgbColor.WHITE)
        c.drawImage(flat(RgbColor.BLACK), KiteMatrix(20.0, 0.0, 0.0, -0.3, 2.0, 10.5))
        val r = c.toRaster()
        for (x in 2..21) assertEquals(0, r.rgb(x, 10), "column $x")
        assertEquals(0xFFFFFF, r.rgb(12, 9))
        assertEquals(0xFFFFFF, r.rgb(12, 11))
    }

    @Test
    fun a_rotated_image_keeps_its_matrix() {
        // 10 by 5 pixels, turned by 30 degrees: the ink is the area of the rectangle.
        val (cos, sin) = cos(PI / 6) to sin(PI / 6)
        val c = KiteRasterCanvas(24, 24)
        c.drawImage(flat(blue), KiteMatrix(10 * cos, 10 * sin, -5 * sin, 5 * cos, 8.3, 6.7))
        val r = c.toRaster()
        val ink = (0 until 24).sumOf { y -> (0 until 24).sumOf { x -> r.alpha(x, y) } } / 255.0
        assertEquals(50.0, ink, 1.0)
    }
}
