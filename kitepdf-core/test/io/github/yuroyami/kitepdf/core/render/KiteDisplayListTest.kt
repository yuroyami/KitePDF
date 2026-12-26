package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import kotlin.math.abs
import kotlin.random.Random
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

    /** The half of a box above its diagonal, which no rectangle stands for. */
    private fun wedge(x: Double, y: Double, w: Double, h: Double) = KitePath.Builder().apply { moveTo(x, y); lineTo(x + w, y); lineTo(x, y + h); close() }.build()

    private fun KiteCanvas.fill(path: KitePath, color: RgbColor = blue, alpha: Double = 1.0, blendMode: KiteBlendMode = KiteBlendMode.Normal) =
        fillPath(path, KiteMatrix.IDENTITY, color, evenOdd = false, alpha = alpha, blendMode = blendMode)

    private fun KiteCanvas.clip(path: KitePath, content: KiteCanvas.() -> Unit) {
        pushClip(path, KiteMatrix.IDENTITY, evenOdd = false)
        content()
        popClip()
    }

    private fun KiteCanvas.group(
        alpha: Double = 1.0, blendMode: KiteBlendMode = KiteBlendMode.Normal, isolated: Boolean = true, knockout: Boolean = false,
        bbox: KiteRectangle = page, content: KiteCanvas.() -> Unit,
    ) {
        beginTransparencyGroup(bbox, KiteMatrix.IDENTITY, isolated, knockout, alpha, blendMode)
        content()
        endTransparencyGroup()
    }

    /** The items as `Clip[Fill Fill]`. */
    private fun List<KiteDisplayList.Item>.shape(): String = joinToString(" ") { item ->
        item::class.simpleName + if (item is KiteDisplayList.Item.Container) "[${item.items.shape()}]" else ""
    }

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
            fillPath(box(0.0, 0.0, 30.0, 40.0), KiteMatrix.IDENTITY, red, evenOdd = false)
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
        assertEquals(listOf(blue, red), group.items.map { assertIs<KiteDisplayList.Item.Fill>(it).color })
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
        val cut = wedge(0.0, 0.0, 9.0, 9.0)
        val list = list {
            popClip()
            endTransparencyGroup()
            beginTransparencyGroup(page, KiteMatrix.IDENTITY, isolated = false, knockout = false, alpha = 0.5)
            popClip()
            fill(box(0.0, 0.0, 9.0, 9.0))
            pushClip(cut, KiteMatrix.IDENTITY, evenOdd = false)
            fill(box(0.0, 0.0, 9.0, 9.0))
            endTransparencyGroup()
            applySoftMask(SoftMask.Kind.Alpha, page, KiteMatrix.IDENTITY, render = {
                endTransparencyGroup()
                pushClip(cut, KiteMatrix.IDENTITY, evenOdd = false)
                fill(box(0.0, 0.0, 9.0, 9.0))
            }) {}
            fill(box(0.0, 0.0, 9.0, 9.0))
            pushClip(cut, KiteMatrix.IDENTITY, evenOdd = false)
            fill(box(0.0, 0.0, 9.0, 9.0))
        }
        assertEquals("Group[Fill Clip[Fill]] Masked[Clip[Fill]] Fill Clip[Fill]", list.items.shape())
    }

    @Test
    fun what_no_canvas_draws_is_left_out() {
        val list = list {
            fillPath(box(0.0, 0.0, 9.0, 9.0), KiteMatrix(1.0, 0.0, 0.0, 0.0, 0.0, 0.0), red, evenOdd = false)
            fillPath(box(0.0, 0.0, Double.NaN, 9.0), KiteMatrix.IDENTITY, red, evenOdd = false)
            strokePath(box(0.0, 0.0, 9.0, 9.0), KiteMatrix.IDENTITY, red, Double.POSITIVE_INFINITY)
            fillPath(KitePath.Builder().build(), KiteMatrix.IDENTITY, red, evenOdd = false)
            fillShading(KiteShading.Unsupported(9, KiteColorSpace.DeviceRGB, null, null), KiteMatrix.IDENTITY, null)
            fill(box(80.0, 30.0, 50.0, 50.0))
            clip(wedge(30.0, 0.0, 9.0, 9.0)) { fill(box(0.0, 0.0, 9.0, 9.0)) }
            clip(box(0.0, 0.0, 0.0, 0.0)) { fill(box(0.0, 0.0, 9.0, 9.0)) }
            clip(KitePath.Builder().build()) { group(alpha = 0.5) { fill(box(0.0, 0.0, 9.0, 9.0)) } }
            clip(wedge(0.0, 0.0, 9.0, 9.0)) {}
            group(alpha = 0.5) {}
        }
        assertEquals("", list.items.shape())
        assertNull(list { fill(box(5.0, 5.0, 9.0, 0.0)) }.items.single().box, "some viewers draw a line for a fill without a height")
    }

    @Test
    fun a_clip_that_cuts_nothing_is_not_there() {
        val list = list {
            repeat(3) { i ->
                clip(box(0.0, 0.0, 60.0, 40.0)) {
                    clip(box(5.0, 5.0, 50.0, 30.0)) { fill(box(10.0 + i, 10.0, 9.0, 9.0)) }
                }
            }
        }
        assertEquals("Fill Fill Fill", list.items.shape())
    }

    /** A canvas moves the edges of an image out to whole pixels, and the clip then cuts the pixels at its edge. */
    @Test
    fun a_clip_to_the_edge_of_an_image_stays() {
        val gray = KiteRaster(1, 1, intArrayOf(0xFF5A5A5A.toInt())).toImageData()
        fun draw(x: Double, turned: Boolean = false): KiteCanvas.() -> Unit = {
            val place = if (turned) KiteMatrix(0.0, 20.0, 20.0, 0.0, x, 5.3) else KiteMatrix(20.0, 0.0, 0.0, 20.0, x, 5.3)
            clip(box(5.4, 5.3, 20.0, 20.0)) { drawImage(gray, place) }
        }
        for (turned in listOf(false, true)) {
            val list = list(draw = draw(5.4, turned))
            assertEquals("Clip[Image]", list.items.shape())
            assertContentEquals(direct(draw(5.4, turned)), list.pixels())
        }
        val inside = list { clip(box(1.0, 1.0, 40.0, 38.0)) { drawImage(gray, KiteMatrix(20.0, 0.0, 0.0, 20.0, 5.4, 5.3)) } }
        assertEquals("Image", inside.items.shape())
    }

    @Test
    fun rectangles_in_each_other_are_one_clip() {
        val list = list {
            repeat(2) {
                clip(box(5.0, 5.0, 30.0, 30.0)) {
                    // Page 1 of some files clips again before each paint, and never goes back.
                    repeat(5_000) { pushClip(box(10.0, 0.0, 50.0, 20.0), KiteMatrix.IDENTITY, evenOdd = false) }
                    fill(box(0.0, 0.0, 60.0, 40.0))
                    repeat(5_000) { popClip() }
                    fill(box(12.0, 7.0, 3.0, 3.0))
                }
            }
        }
        assertEquals("Clip[Fill] Fill Clip[Fill] Fill", list.items.shape())
        val clip = assertIs<KiteDisplayList.Item.Clip>(list.items[0])
        assertEquals(KiteRectangle(10.0, 5.0, 35.0, 20.0), clip.rectangle)
        assertEquals(clip.rectangle, clip.box)
    }

    @Test
    fun what_is_drawn_under_the_same_clip_again_goes_into_it() {
        val cut = box(0.0, 0.0, 20.0, 40.0)
        val list = list {
            repeat(3) { i -> clip(wedge(0.0, 0.0, 40.0, 40.0)) { fill(box(i * 10.0, 0.0, 10.0, 40.0)) } }
            pushClip(wedge(0.0, 0.0, 40.0, 40.0), KiteMatrix.IDENTITY, evenOdd = true)
            fill(box(0.0, 0.0, 9.0, 9.0))
            popClip()
            repeat(2) { clip(cut) { clip(wedge(0.0, 0.0, 30.0, 40.0)) { fill(box(0.0, 0.0, 60.0, 40.0)) } } }
            repeat(2) { clip(cut) { fill(box(0.0, 0.0, 60.0, 40.0)) } }
        }
        assertEquals("Clip[Fill Fill Fill] Clip[Fill] Clip[Clip[Fill Fill] Fill Fill]", list.items.shape())
        assertNull(assertIs<KiteDisplayList.Item.Clip>(list.items[0]).rectangle)
    }

    @Test
    fun the_same_clip_under_a_smaller_one_stays_under_it() {
        fun draw(canvas: KiteCanvas) = canvas.clip(box(0.0, 0.0, 20.0, 40.0)) {
            clip(wedge(0.0, 0.0, 50.0, 50.0)) { fill(box(0.0, 0.0, 10.0, 10.0)) }
            clip(wedge(0.0, 0.0, 50.0, 50.0)) { fill(box(0.0, 0.0, 40.0, 30.0), red) }
        }
        val list = list(draw = ::draw)
        assertEquals("Clip[Fill] Clip[Clip[Fill]]", list.items.shape())
        assertContentEquals(direct(::draw), list.pixels())
    }

    @Test
    fun a_group_that_changes_nothing_is_not_there() {
        assertEquals("Fill Fill", list { group { fill(box(0.0, 0.0, 9.0, 9.0)); fill(box(4.0, 0.0, 9.0, 9.0), alpha = 0.5) } }.items.shape())
        assertEquals("Fill", list { group(isolated = false) { fill(box(0.0, 0.0, 9.0, 9.0), blendMode = KiteBlendMode.Multiply) } }.items.shape())
        val clip = assertIs<KiteDisplayList.Item.Clip>(
            list { group(alpha = 0.5, blendMode = KiteBlendMode.Screen) { clip(wedge(0.0, 0.0, 9.0, 9.0)) { fill(box(0.0, 0.0, 9.0, 9.0), alpha = 0.5) } } }.items.single(),
        )
        val fill = assertIs<KiteDisplayList.Item.Fill>(clip.items.single())
        assertEquals(0.25, fill.alpha)
        assertEquals(KiteBlendMode.Screen, fill.blendMode)
        val group = assertIs<KiteDisplayList.Item.Group>(
            list { group(alpha = 0.5) { group(alpha = 0.5, isolated = false) { repeat(2) { fill(box(0.0, 0.0, 9.0, 9.0)) } } } }.items.single(),
        )
        assertEquals(0.25, group.alpha)
        assertTrue(group.isolated)
        assertEquals("Fill Fill", group.items.shape())
    }

    @Test
    fun a_group_that_changes_something_stays() {
        val two: KiteCanvas.() -> Unit = { fill(box(0.0, 0.0, 9.0, 9.0)); fill(box(4.0, 0.0, 9.0, 9.0), red) }
        assertEquals("Group[Fill Fill]", list { group(alpha = 0.5, content = two) }.items.shape())
        assertEquals("Group[Fill Fill]", list { group(blendMode = KiteBlendMode.Multiply, content = two) }.items.shape())
        assertEquals("Group[Fill Fill]", list { group(knockout = true, content = two) }.items.shape())
        assertEquals("Group[Fill Fill]", list { group(bbox = KiteRectangle(0.0, 0.0, 5.0, 5.0), content = two) }.items.shape(), "its box cuts what it holds")
        assertEquals("Group[Fill]", list { group { fill(box(0.0, 0.0, 9.0, 9.0), blendMode = KiteBlendMode.Multiply) } }.items.shape(), "the mode does not read the page")
        val glyph = TextGlyph(0, 1, 1, "a", 200.0, box(0.0, 0.0, 500.0, 700.0), false)
        val text = list {
            group(alpha = 0.5) { drawGlyphs(listOf(glyph, glyph), 10.0, 1000, true, FontSpec(KiteFontFamily.Serif, bold = false, italic = false), KiteMatrix(1.0, 0.0, 0.0, -1.0, 20.0, 30.0), red) }
        }
        assertEquals("Group[Glyphs]", text.items.shape(), "glyphs can lie on each other")
    }

    @Test
    fun a_paint_is_no_deeper_than_a_reader_goes() {
        fun deep(rectangles: Boolean) = list {
            repeat(300) { i ->
                pushClip(wedge(0.0, 0.0, 120.0 - i * 0.1, 80.0), KiteMatrix.IDENTITY, evenOdd = false)
                if (rectangles) pushClip(box(0.0, 0.0, 60.0 - i * 0.1, 40.0), KiteMatrix.IDENTITY, evenOdd = false)
            }
            pushClip(box(0.0, 0.0, 30.0, 40.0), KiteMatrix.IDENTITY, evenOdd = false)
            fill(box(0.0, 0.0, 60.0, 40.0))
        }
        fun List<KiteDisplayList.Item>.depth(): Int = maxOf { if (it is KiteDisplayList.Item.Container) 1 + it.items.depth() else 0 }
        assertEquals(28, deep(rectangles = false).items.depth())
        assertTrue(deep(rectangles = true).items.depth() in 14..28)
        val pixels = deep(rectangles = true).pixels()
        assertEquals(direct { fill(box(0.0, 0.0, 9.0, 9.0)) }[0], pixels[0], "it still shows")
        assertEquals(0, pixels[35], "and it is still cut")
        // Without its mask, what a mask hides would show.
        val masked = list {
            repeat(40) { i -> pushClip(wedge(0.0, 0.0, 120.0 - i, 80.0), KiteMatrix.IDENTITY, evenOdd = false) }
            applySoftMask(SoftMask.Kind.Alpha, page, KiteMatrix.IDENTITY, render = { fill(box(0.0, 0.0, 9.0, 9.0)) }) {}
        }
        assertEquals("", masked.items.shape())
    }

    /** The corner of a box, which no rectangle stands for either. Its edges fall between pixels, where a clip blends nothing. */
    private fun corner(x: Double, y: Double, w: Double, h: Double) = KitePath.Builder().apply {
        val midX = x + (w / 2).toInt()
        val midY = y + (h / 2).toInt()
        moveTo(x, y); lineTo(x + w, y); lineTo(x + w, midY); lineTo(midX, midY); lineTo(midX, y + h); lineTo(x, y + h); close()
    }.build()

    /**
     * A random drawing of clips, groups, masks, pixel steps and paints inside each other. It is made before
     * it is drawn, because a canvas may draw a mask twice or not at all. A step does not come inside a
     * knockout group, for which its pixels are not the shape of what it drew.
     */
    private fun scribble(random: Random, depth: Int = 0, inKnockout: Boolean = false): KiteCanvas.() -> Unit {
        val x = random.nextInt(-5, 45).toDouble()
        val y = random.nextInt(-5, 30).toDouble()
        val w = random.nextInt(1, 50).toDouble()
        val h = random.nextInt(1, 40).toDouble()
        val upright = random.nextBoolean()
        val shape = if (upright) box(x, y, w, h) else wedge(x, y, w, h)
        val area = if (upright) shape else corner(x, y, w, h)
        val alpha = listOf(1.0, 0.7, 0.4).random(random)
        val mode = if (random.nextInt(3) == 0) listOf(KiteBlendMode.Multiply, KiteBlendMode.Screen, KiteBlendMode.Difference).random(random) else KiteBlendMode.Normal
        val color = RgbColor(random.nextDouble(), random.nextDouble(), random.nextDouble())
        val isolated = random.nextBoolean()
        val knockout = random.nextInt(4) == 0
        val part = KiteRectangle(x, y, x + w, y + h)
        val bbox = if (random.nextInt(4) == 0) part else page
        val kind = if (random.nextBoolean()) SoftMask.Kind.Alpha else SoftMask.Kind.Luminosity
        val what = (if (depth > 5) 0 else random.nextInt(10)).let { if (it == 9 && inKnockout) 0 else it }
        val inside = if (what < 3) emptyList() else List(random.nextInt(1, 4)) { scribble(random, depth + 1, inKnockout || what in 6..7 && knockout) }
        val mask: KiteCanvas.() -> Unit = if (what != 8) ({}) else scribble(random, maxOf(depth + 1, 4), inKnockout)
        val again = random.nextInt(1, 3)
        val content: KiteCanvas.() -> Unit = { for (draw in inside) draw() }
        return {
            when (what) {
                0, 1 -> fill(shape, color, alpha, mode)
                2 -> strokePath(shape, KiteMatrix.IDENTITY, color, 3.0, alpha, mode)
                3, 4, 5 -> repeat(again) { clip(area, content) }
                6, 7 -> group(alpha, mode, isolated, knockout, bbox, content)
                8 -> applySoftMask(kind, page, KiteMatrix.IDENTITY, render = { content() }, renderMask = mask)
                else -> rasterStep(part, KiteMatrix.IDENTITY, invert { content() })
            }
        }
    }

    @Test
    fun a_flatter_tree_draws_the_same_picture() {
        var containers = 0
        for (seed in 0 until 500) {
            val drawing = Random(seed).let { random -> List(5) { scribble(random) } }
            val draw: KiteCanvas.() -> Unit = { fill(box(0.0, 0.0, 60.0, 40.0), RgbColor.WHITE); for (part in drawing) part() }
            val list = list(draw = draw)
            containers += list.items.count { it is KiteDisplayList.Item.Container }
            assertNear(direct(draw), list.pixels(), 6) { "drawing $seed, ${list.items.shape()}" }
        }
        assertTrue(containers > 500, "the drawings nest: $containers")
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
        assertEquals(KiteRectangle(20.0, 23.0, 30.0, 30.0), list.items[2].box)
        assertEquals(3, list.items.size, "one is off the page")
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
        assertNear(direct { filtered(this) }, list.pixels(), 2) { "" }
    }

    @Test
    fun a_raster_step_reads_what_is_under_it_in_a_clip_or_a_mask() {
        val half: KiteCanvas.() -> Unit = { fill(box(0.0, 0.0, 30.0, 40.0), red) }
        // The clip leaves less of the box than its bounds do, because its tips fill no pixel.
        val clipped: KiteCanvas.() -> Unit = { half(); clip(wedge(2.0, 3.0, 50.0, 0.4)) { rasterStep(page, KiteMatrix.IDENTITY, invert {}) }; clip(wedge(5.0, 5.0, 50.0, 30.0)) { rasterStep(page, KiteMatrix.IDENTITY, invert {}) } }
        assertNear(direct(clipped), list(draw = clipped).pixels(), 2) { "in a clip" }
        val masked: KiteCanvas.() -> Unit = {
            applySoftMask(SoftMask.Kind.Luminosity, page, KiteMatrix.IDENTITY, render = { half() }) { it.rasterStep(page, KiteMatrix.IDENTITY, invert {}) }
        }
        assertNear(direct(masked), list(draw = masked).pixels(), 2) { "in a mask, which has black under it" }
        assertTrue(list(draw = masked).pixels()[0] != 0, "black turned around is white, which the mask lets through")
    }

    private fun assertNear(expected: IntArray, actual: IntArray, tolerance: Int, what: () -> String) {
        for (i in expected.indices) for (shift in listOf(24, 16, 8, 0)) {
            val off = abs((expected[i] ushr shift and 255) - (actual[i] ushr shift and 255))
            assertTrue(off <= tolerance, "${what()} at pixel ${i % 60}, ${i / 60}: ${expected[i].toUInt().toString(16)} and ${actual[i].toUInt().toString(16)}")
        }
    }

    @Test
    fun a_raster_step_off_the_page_does_not_run() {
        assertTrue(list { assertTrue(rasterStep(KiteRectangle(100.0, 0.0, 110.0, 10.0), KiteMatrix.IDENTITY) { error("ran") }) }.items.isEmpty())
    }
}
