package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.core.render.KiteFunction
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** Drawings that nobody would think of, of a seed so that each is the same every time (#1376). */
internal object RandomDrawing {
    const val WIDTH = 60
    const val HEIGHT = 40
    private val page = KiteRectangle(0.0, 0.0, 60.0, 40.0)

    fun of(seed: Int, modes: List<KiteBlendMode> = KiteBlendMode.entries): KiteCanvas.() -> Unit {
        val parts = Random(seed).let { random -> List(5) { part(random, 0, modes) } }
        return {
            fillPath(box(0.0, 0.0, 60.0, 40.0), KiteMatrix.IDENTITY, RgbColor.WHITE, evenOdd = false)
            for (part in parts) part()
        }
    }

    fun svg(seed: Int, modes: List<KiteBlendMode> = KiteBlendMode.entries): ByteArray =
        SvgCanvas(60.0, 40.0, SvgOptions(unit = SvgUnit.Pixels, pixelsPerPoint = 1.0)).apply(of(seed, modes)).toByteArray()

    private fun box(x: Double, y: Double, w: Double, h: Double) = KitePath.Builder().apply { rectangle(x, y, w, h) }.build()

    private fun part(random: Random, depth: Int, modes: List<KiteBlendMode>): KiteCanvas.() -> Unit {
        val x = random.nextInt(-5, 45).toDouble()
        val y = random.nextInt(-5, 30).toDouble()
        val w = random.nextInt(1, 50).toDouble()
        val h = random.nextInt(1, 40).toDouble()
        // Steps in place of slopes: an edge between two pixels smooths another way each time it is cut.
        val shape = if (random.nextBoolean()) box(x, y, w, h) else KitePath.Builder().apply {
            moveTo(x, y); lineTo(x + w, y); lineTo(x + w, y + h); lineTo(x + w / 2 - (w / 2) % 1, y + h)
            lineTo(x + w / 2 - (w / 2) % 1, y + h / 2 - (h / 2) % 1); lineTo(x, y + h / 2 - (h / 2) % 1); close()
        }.build()
        val alpha = listOf(1.0, 0.7, 0.4).random(random)
        val mode = if (random.nextInt(3) == 0) modes.random(random) else KiteBlendMode.Normal
        val color = RgbColor(random.nextDouble(), random.nextDouble(), random.nextDouble())
        val other = RgbColor(random.nextDouble(), random.nextDouble(), random.nextDouble())
        val isolated = random.nextBoolean()
        val knockout = random.nextInt(4) == 0
        val bbox = if (random.nextInt(4) == 0) KiteRectangle(x, y, x + w, y + h) else page
        val kind = if (random.nextBoolean()) SoftMask.Kind.Alpha else SoftMask.Kind.Luminosity
        val what = if (depth > 5) 0 else random.nextInt(10)
        val inside = if (what < 4) emptyList() else List(random.nextInt(1, 4)) { part(random, depth + 1, modes) }
        val mask: KiteCanvas.() -> Unit = if (what != 9) ({}) else part(random, maxOf(depth + 1, 4), modes)
        val shading = KiteShading.Axial(
            KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(x, y, x + w, y), doubleArrayOf(0.0, 1.0),
            KiteFunction.Type2(doubleArrayOf(0.0, 1.0), null, doubleArrayOf(color.r, color.g, color.b), doubleArrayOf(other.r, other.g, other.b), 1.0), true, true,
        )
        val content: KiteCanvas.() -> Unit = { for (draw in inside) draw() }
        return {
            when (what) {
                0, 1 -> fillPath(shape, KiteMatrix.IDENTITY, color, evenOdd = false, alpha = alpha, blendMode = mode)
                2 -> strokePath(shape, KiteMatrix.IDENTITY, color, 4.0, alpha, mode)
                3 -> fillShading(shading, KiteMatrix.IDENTITY, shape, alpha, mode)
                4, 5, 6 -> { pushClip(shape, KiteMatrix.IDENTITY, evenOdd = false); content(); popClip() }
                7, 8 -> { beginTransparencyGroup(bbox, KiteMatrix.IDENTITY, isolated, knockout, alpha, mode); content(); endTransparencyGroup() }
                // One paint or one group to a mask, as the pages of every format have it.
                else -> applySoftMask(kind, page, KiteMatrix.IDENTITY, renderMask = { it.mask() }, render = {
                    beginTransparencyGroup(page, KiteMatrix.IDENTITY, isolated = true, knockout = false, alpha, mode)
                    content()
                    endTransparencyGroup()
                })
            }
        }
    }
}

class SvgRandomDrawingTest {

    @Test
    fun a_random_drawing_comes_back_as_it_was() {
        val failures = ArrayList<String>()
        // 245 has a mask in a mask in a mask, and the reader stops at two (#209). librsvg and Chromium draw it right,
        // and the JVM test with librsvg has it.
        for (seed in (0 until 300) - 245) {
            val direct = KiteRasterCanvas(RandomDrawing.WIDTH, RandomDrawing.HEIGHT).apply(RandomDrawing.of(seed)).toRaster().pixels
            val canvas = KiteRasterCanvas(RandomDrawing.WIDTH, RandomDrawing.HEIGHT)
            SvgDocument.open(RandomDrawing.svg(seed)).pages.single().let { it.renderTo(canvas, it.displayToDeviceBase()) }
            val again = canvas.toRaster().pixels
            val off = direct.indices.count { i -> listOf(0, 8, 16, 24).any { abs((direct[i] ushr it and 0xFF) - (again[i] ushr it and 0xFF)) > 8 } }
            if (off > 5) failures += "$seed: $off"
        }
        assertEquals(emptyList(), failures)
    }
}
