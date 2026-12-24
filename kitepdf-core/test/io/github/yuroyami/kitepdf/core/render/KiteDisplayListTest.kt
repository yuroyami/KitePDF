package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A drawing kept as a tree (#1373). `CanvasScenesTest` of kitepdf-difftest plays every scene through it. */
class KiteDisplayListTest {

    private val red = RgbColor(0.9, 0.1, 0.1)
    private val blue = RgbColor(0.1, 0.2, 0.9)
    private val page = KiteRectangle(0.0, 0.0, 60.0, 40.0)

    private fun box(x: Double, y: Double, w: Double, h: Double) = KitePath.Builder().apply { rectangle(x, y, w, h) }.build()

    private fun list(pixelsPerUnit: Double = 1.0, draw: KiteDisplayList.() -> Unit) = KiteDisplayList(page, pixelsPerUnit).apply(draw)

    private fun KiteDisplayList.pixels() = KiteRasterCanvas(60, 40).also { drawOn(it) }.toRaster().pixels

    private fun direct(draw: KiteCanvas.() -> Unit) = KiteRasterCanvas(60, 40).apply(draw).toRaster().pixels

    @Test
    fun what_was_drawn_inside_a_clip_a_group_or_a_mask_is_nested_in_it() {
        val list = list {
            fillPath(box(0.0, 0.0, 60.0, 40.0), KiteMatrix.IDENTITY, red, evenOdd = false)
            pushClip(box(5.0, 5.0, 20.0, 20.0), KiteMatrix.IDENTITY, evenOdd = false)
            beginTransparencyGroup(page, KiteMatrix.IDENTITY, isolated = true, knockout = false, alpha = 0.5)
            fillPath(box(0.0, 0.0, 60.0, 40.0), KiteMatrix.IDENTITY, blue, evenOdd = false)
            endTransparencyGroup()
            popClip()
            applySoftMask(SoftMask.Kind.Alpha, page, KiteMatrix.IDENTITY, render = { fillPath(box(30.0, 0.0, 9.0, 9.0), KiteMatrix.IDENTITY, blue, evenOdd = false) }) {
                it.fillPath(box(30.0, 0.0, 5.0, 5.0), KiteMatrix.IDENTITY, red, evenOdd = false)
            }
        }
        assertEquals(3, list.items.size)
        assertIs<KiteDisplayList.Item.Fill>(list.items[0])
        val group = assertIs<KiteDisplayList.Item.Group>(assertIs<KiteDisplayList.Item.Clip>(list.items[1]).items.single())
        assertEquals(0.5, group.alpha)
        assertEquals(blue, assertIs<KiteDisplayList.Item.Fill>(group.items.single()).color)
        assertEquals(KiteRectangle(5.0, 5.0, 25.0, 25.0), list.items[1].box, "the box is cut to the clip")
        val masked = assertIs<KiteDisplayList.Item.Masked>(list.items[2])
        assertEquals(1, masked.items.size)
        assertEquals(red, assertIs<KiteDisplayList.Item.Fill>(masked.mask.items.single()).color)
    }

    @Test
    fun paints_under_one_mask_share_it() {
        val mask: (KiteCanvas) -> Unit = { it.fillPath(box(0.0, 0.0, 5.0, 5.0), KiteMatrix.IDENTITY, red, evenOdd = false) }
        val list = list {
            repeat(3) { i -> applySoftMask(SoftMask.Kind.Luminosity, page, KiteMatrix.IDENTITY, { fillPath(box(i * 9.0, 0.0, 9.0, 9.0), KiteMatrix.IDENTITY, blue, evenOdd = false) }, mask) }
        }
        val masks = list.items.map { assertIs<KiteDisplayList.Item.Masked>(it).mask }
        assertSame(masks[0], masks[1])
        assertSame(masks[0], masks[2])
    }

    @Test
    fun it_draws_again_under_another_matrix() {
        val list = list {
            pushClip(box(2.0, 2.0, 12.0, 12.0), KiteMatrix.IDENTITY, evenOdd = false)
            strokePath(box(4.0, 4.0, 20.0, 6.0), KiteMatrix.scaling(0.5, 0.5), red, 6.0)
            popClip()
        }
        val over = KiteMatrix(2.0, 0.0, 0.0, 2.0, 3.0, 1.0)
        assertContentEquals(
            direct {
                pushClip(box(2.0, 2.0, 12.0, 12.0), over, evenOdd = false)
                strokePath(box(4.0, 4.0, 20.0, 6.0), over.concat(KiteMatrix.scaling(0.5, 0.5)), red, 6.0)
                popClip()
            },
            KiteRasterCanvas(60, 40).also { list.drawOn(it, over) }.toRaster().pixels,
        )
    }

    @Test
    fun an_unbalanced_drawing_stays_a_tree() {
        val list = list {
            popClip()
            endTransparencyGroup()
            beginTransparencyGroup(page, KiteMatrix.IDENTITY, isolated = false, knockout = false, alpha = 1.0)
            popClip()
            pushClip(box(0.0, 0.0, 9.0, 9.0), KiteMatrix.IDENTITY, evenOdd = false)
            endTransparencyGroup()
            applySoftMask(SoftMask.Kind.Alpha, page, KiteMatrix.IDENTITY, render = { endTransparencyGroup(); pushClip(box(0.0, 0.0, 9.0, 9.0), KiteMatrix.IDENTITY, evenOdd = false) }) {}
            fillPath(box(0.0, 0.0, 9.0, 9.0), KiteMatrix.IDENTITY, red, evenOdd = false)
        }
        assertEquals(listOf("Group", "Masked", "Fill"), list.items.map { it::class.simpleName })
    }

    @Test
    fun what_no_canvas_draws_is_left_out() {
        val list = list {
            fillPath(box(0.0, 0.0, 9.0, 9.0), KiteMatrix(1.0, 0.0, 0.0, 0.0, 0.0, 0.0), red, evenOdd = false)
            fillPath(box(0.0, 0.0, Double.NaN, 9.0), KiteMatrix.IDENTITY, red, evenOdd = false)
            strokePath(box(0.0, 0.0, 9.0, 9.0), KiteMatrix.IDENTITY, red, Double.POSITIVE_INFINITY)
            fillPath(KitePath.Builder().build(), KiteMatrix.IDENTITY, red, evenOdd = false)
            fillShading(KiteShading.Unsupported(9, KiteColorSpace.DeviceRGB, null, null), KiteMatrix.IDENTITY, null)
        }
        assertEquals(0, list.items.size)
    }

    @Test
    fun a_box_holds_what_an_item_can_touch() {
        val glyph = TextGlyph(0, 1, 1, "a", 500.0, box(0.0, 0.0, 500.0, 700.0), false)
        val list = list {
            strokePath(box(10.0, 10.0, 10.0, 10.0), KiteMatrix.IDENTITY, red, 4.0)
            fillPath(box(50.0, 30.0, 50.0, 50.0), KiteMatrix.IDENTITY, red, evenOdd = false)
            fillPath(box(80.0, 30.0, 50.0, 50.0), KiteMatrix.IDENTITY, red, evenOdd = false)
            drawGlyphs(listOf(glyph, glyph), 10.0, 1000, true, FontSpec(KiteFontFamily.Serif, bold = false, italic = false), KiteMatrix(1.0, 0.0, 0.0, -1.0, 20.0, 30.0), red)
        }
        assertEquals(KiteRectangle(7.5, 7.5, 22.5, 22.5), list.items[0].box)
        assertEquals(KiteRectangle(50.0, 30.0, 60.0, 40.0), list.items[1].box, "cut to the page")
        assertNull(list.items[2].box, "off the page")
        assertEquals(KiteRectangle(20.0, 23.0, 30.0, 30.0), list.items[3].box)
        assertNull(KiteDisplayList().apply { pushClip(box(0.0, 0.0, 0.0, 0.0), KiteMatrix.IDENTITY, evenOdd = false); fillPath(box(0.0, 0.0, 9.0, 9.0), KiteMatrix.IDENTITY, red, evenOdd = false) }.items.single().box, "in an empty clip")
    }

    @Test
    fun it_draws_what_lies_under_an_item() {
        val list = list {
            fillPath(box(0.0, 0.0, 60.0, 40.0), KiteMatrix.IDENTITY, red, evenOdd = false)
            pushClip(box(5.0, 5.0, 20.0, 20.0), KiteMatrix.IDENTITY, evenOdd = false)
            fillPath(box(0.0, 0.0, 10.0, 40.0), KiteMatrix.IDENTITY, blue, evenOdd = false)
            fillPath(box(0.0, 0.0, 60.0, 40.0), KiteMatrix.IDENTITY, blue, evenOdd = false, blendMode = KiteBlendMode.Multiply)
            popClip()
            fillPath(box(0.0, 0.0, 60.0, 40.0), KiteMatrix.IDENTITY, RgbColor.BLACK, evenOdd = false)
        }
        val last = assertIs<KiteDisplayList.Item.Clip>(list.items[1]).items[1]
        val under = KiteRasterCanvas(60, 40)
        assertTrue(list.drawUpTo(last, inclusive = false, under))
        assertContentEquals(
            direct {
                fillPath(box(0.0, 0.0, 60.0, 40.0), KiteMatrix.IDENTITY, red, evenOdd = false)
                fillPath(box(5.0, 5.0, 5.0, 20.0), KiteMatrix.IDENTITY, blue, evenOdd = false)
            },
            under.toRaster().pixels,
        )
        assertFalse(KiteDisplayList().drawUpTo(last, inclusive = false, KiteRasterCanvas(60, 40)))
    }

    /** Turns the colours of what is under the box around, and draws [content] at half strength over it. */
    private fun invert(content: () -> Unit) = KiteRasterStep { scope ->
        val under = assertNotNull(scope.backdrop())
        val drawn = scope.render(under) { content() }
        for (i in drawn.pixels.indices) drawn.pixels[i] = drawn.pixels[i] xor 0xFFFFFF
        scope.draw(drawn, alpha = 0.5)
        true
    }

    private fun filtered(canvas: KiteCanvas) = canvas.run {
        fillPath(box(0.0, 0.0, 60.0, 40.0), KiteMatrix.IDENTITY, red, evenOdd = false)
        pushClip(box(5.0, 5.0, 40.0, 30.0), KiteMatrix.IDENTITY, evenOdd = false)
        fillPath(box(0.0, 0.0, 20.0, 40.0), KiteMatrix.IDENTITY, blue, evenOdd = false)
        val ran = rasterStep(KiteRectangle(5.0, 4.0, 20.0, 18.0), KiteMatrix.scaling(2.0, 2.0), invert {
            pushClip(box(12.0, 10.0, 20.0, 20.0), KiteMatrix.IDENTITY, evenOdd = false)
            fillPath(box(10.0, 10.0, 40.0, 12.0), KiteMatrix.IDENTITY, RgbColor(1.0, 1.0, 0.0), evenOdd = false)
            popClip()
            applySoftMask(SoftMask.Kind.Alpha, page, KiteMatrix.IDENTITY, render = { fillPath(box(30.0, 0.0, 9.0, 30.0), KiteMatrix.IDENTITY, blue, evenOdd = false) }) {
                it.fillPath(box(30.0, 0.0, 5.0, 25.0), KiteMatrix.IDENTITY, red, evenOdd = false)
            }
        })
        assertTrue(ran)
        popClip()
        fillPath(box(28.0, 15.0, 9.0, 9.0), KiteMatrix.IDENTITY, RgbColor.BLACK, evenOdd = false, alpha = 0.5)
    }

    @Test
    fun a_raster_step_runs_and_leaves_an_image() {
        val list = KiteDisplayList(page, pixelsPerUnit = 1.0).also { filtered(it) }
        val clip = assertIs<KiteDisplayList.Item.Clip>(list.items[1])
        val image = assertIs<KiteDisplayList.Item.Image>(clip.items[1])
        assertEquals(30 to 27, image.image.width to image.image.height, "the region inside the clip, a pixel for a unit")
        assertEquals(0.5, image.alpha)
        val expected = direct { filtered(this) }
        val actual = list.pixels()
        for (i in expected.indices) for (shift in listOf(24, 16, 8, 0)) {
            assertTrue(abs((expected[i] ushr shift and 255) - (actual[i] ushr shift and 255)) <= 2, "pixel ${i % 60}, ${i / 60}: ${expected[i].toUInt().toString(16)} and ${actual[i].toUInt().toString(16)}")
        }
    }

    @Test
    fun a_raster_step_off_the_page_does_not_run() {
        assertTrue(list { assertTrue(rasterStep(KiteRectangle(100.0, 0.0, 110.0, 10.0), KiteMatrix.IDENTITY) { error("ran") }) }.items.isEmpty())
    }
}
