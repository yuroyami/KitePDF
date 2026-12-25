package io.github.yuroyami.kitepdf.difftest

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.font.standardFaceGlyphs
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.core.render.KiteFunction
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteMaskTransfer
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** One drawing on a page of [width] by [height] points, with the origin at the top left and y down. */
public class CanvasScene(
    public val name: String,
    public val width: Double,
    public val height: Double,
    /** The text of the drawing in order, or null when it has none. White space does not count. */
    public val text: String?,
    /** Draws on the canvas through a matrix from the page to the device. */
    public val draw: KiteCanvas.(ctm: KiteMatrix) -> Unit,
) {
    override fun toString(): String = name
}

/**
 * Drawings that between them use every call of [KiteCanvas] and every value that a canvas can get
 * wrong, for the canvases that write a file. Such a canvas draws each scene, its file is opened
 * again, and [failures] compares the page with the scene drawn straight away, both with
 * [KiteRasterCanvas], so no other program and no host font takes part.
 */
public object CanvasScenes {

    private val red = RgbColor(0.9, 0.1, 0.1)
    private val green = RgbColor(0.1, 0.6, 0.2)
    private val blue = RgbColor(0.1, 0.2, 0.8)
    private val yellow = RgbColor(1.0, 0.85, 0.0)

    /**
     * What each scene became, as one line for each that differs: the scenes whose worst tile of 24
     * by 24 pixels at two pixels to the point is off by more than [tolerance], and those that threw.
     * [save] draws a scene on the canvas to test and gives the page of the opened file. With
     * [pictures], both drawings of a scene that differs are written there.
     */
    public fun failures(
        scenes: List<CanvasScene> = all,
        tolerance: Double = 0.02,
        tolerances: Map<String, Double> = emptyMap(),
        pictures: File? = null,
        save: (CanvasScene) -> KitePage,
    ): List<String> = scenes.mapNotNull { scene ->
        try {
            val expected = drawn(scene)
            val page = save(scene)
            val actual = drawn(page)
            if (actual.width != expected.width || actual.height != expected.height) return@mapNotNull "${scene.name}: ${actual.width}x${actual.height}, not ${expected.width}x${expected.height}"
            val diff = ImageDiff.compare(actual, expected)
            val allowed = tolerances[scene.name] ?: tolerance
            if (diff.largestTileError <= allowed) return@mapNotNull null
            if (pictures != null) {
                pictures.mkdirs()
                ImageIO.write(expected, "png", File(pictures, "${scene.name}-expected.png"))
                ImageIO.write(actual, "png", File(pictures, "${scene.name}-actual.png"))
            }
            "${scene.name}: the worst tile is off by %.4f, more than %.4f".format(diff.largestTileError, allowed)
        } catch (e: Exception) {
            "${scene.name}: $e at ${e.stackTrace.firstOrNull { "kitepdf" in it.className }}"
        }
    }

    /** [scene] on white at [scale] pixels to the point. */
    public fun drawn(scene: CanvasScene, scale: Double = 2.0): BufferedImage = raster(scene.width, scene.height, scale) { canvas ->
        val ctm = KiteMatrix.scaling(scale, scale)
        canvas.beginPage(scene.width, scene.height, ctm)
        scene.draw(canvas, ctm)
        canvas.endPage()
    }

    /** [page] on white at [scale] pixels to the point. */
    public fun drawn(page: KitePage, scale: Double = 2.0): BufferedImage = raster(page.displayWidth, page.displayHeight, scale) { canvas ->
        page.renderTo(canvas, KiteMatrix.scaling(scale, scale).concat(page.displayToDeviceBase()))
    }

    private fun raster(width: Double, height: Double, scale: Double, draw: (KiteCanvas) -> Unit): BufferedImage {
        // Text in a host font takes the bundled faces, so that a drawing is the same on every machine.
        val canvas = KiteRasterCanvas((width * scale + 0.5).toInt(), (height * scale + 0.5).toInt()) { text, spec -> standardFaceGlyphs(hostGlyphs(text), spec)?.singleOrNull()?.outline }
        canvas.clear(RgbColor.WHITE)
        draw(canvas)
        return image(canvas.toRaster())
    }

    /** The pixels of [raster] as the JDK holds them. */
    public fun image(raster: KiteRaster): BufferedImage =
        BufferedImage(raster.width, raster.height, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, raster.width, raster.height, raster.pixels, 0, raster.width) }

    public val all: List<CanvasScene> by lazy { shapes() + strokes() + clips() + gradients() + pictures() + texts() + layers() + oddities() }

    /* Building blocks. */

    private fun scene(name: String, width: Double = 120.0, height: Double = 120.0, text: String? = null, draw: KiteCanvas.(KiteMatrix) -> Unit) =
        CanvasScene(name, width, height, text, draw)

    private fun path(build: KitePath.Builder.() -> Unit): KitePath = KitePath.Builder().apply(build).build()

    private fun rect(x: Double, y: Double, w: Double, h: Double) = path { moveTo(x, y); lineTo(x + w, y); lineTo(x + w, y + h); lineTo(x, y + h); close() }

    private fun circle(cx: Double, cy: Double, r: Double) = path {
        val k = r * 0.5522847498
        moveTo(cx + r, cy)
        curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r)
        curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy)
        curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r)
        curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy)
        close()
    }

    /** A star of five points, whose middle the two fill rules treat differently. */
    private fun star(cx: Double, cy: Double, r: Double) = path {
        for (i in 0 until 5) {
            val a = -PI / 2 + i * 4 * PI / 5
            if (i == 0) moveTo(cx + r * cos(a), cy + r * sin(a)) else lineTo(cx + r * cos(a), cy + r * sin(a))
        }
        close()
    }

    private fun move(x: Double, y: Double) = KiteMatrix(1.0, 0.0, 0.0, 1.0, x, y)
    private fun turn(degrees: Double, cx: Double, cy: Double): KiteMatrix {
        val a = degrees * PI / 180
        return move(cx, cy).concat(KiteMatrix(cos(a), sin(a), -sin(a), cos(a), 0.0, 0.0)).concat(move(-cx, -cy))
    }

    /** Colours at even steps of t from 0 to 1. */
    private fun ramp(vararg colors: Int): KiteFunction = KiteFunction.Type0(
        domain = doubleArrayOf(0.0, 1.0), range = doubleArrayOf(0.0, 1.0, 0.0, 1.0, 0.0, 1.0), size = intArrayOf(colors.size), bitsPerSample = 8,
        encode = doubleArrayOf(0.0, (colors.size - 1).toDouble()), decode = doubleArrayOf(0.0, 1.0, 0.0, 1.0, 0.0, 1.0),
        samples = ByteArray(colors.size * 3) { (colors[it / 3] ushr (16 - 8 * (it % 3))).toByte() },
    )

    private fun axial(x0: Double, y0: Double, x1: Double, y1: Double, extend: Boolean, function: KiteFunction, bbox: KiteRectangle? = null, background: RgbColor? = null) =
        KiteShading.Axial(KiteColorSpace.DeviceRGB, background, bbox, doubleArrayOf(x0, y0, x1, y1), doubleArrayOf(0.0, 1.0), function, extend, extend)

    private fun radial(coords: DoubleArray, extendStart: Boolean, extendEnd: Boolean, function: KiteFunction) =
        KiteShading.Radial(KiteColorSpace.DeviceRGB, null, null, coords, doubleArrayOf(0.0, 1.0), function, extendStart, extendEnd)

    private val serif = FontSpec(KiteFontFamily.Serif, bold = false, italic = false, name = "SCENES+Kite Serif")
    private val sans = FontSpec(KiteFontFamily.SansSerif, bold = true, italic = false, name = "Kite Sans-Bold")

    private fun hostGlyphs(text: String, advance: Double = 520.0) = text.map { TextGlyph(0, 1, -1, it.toString(), advance, null, isWordSpace = it == ' ') }
    private fun glyphs(text: String, spec: FontSpec, advance: Double = 520.0) = standardFaceGlyphs(hostGlyphs(text, advance), spec)!!

    /** From a baseline at ([x], [y]) of the page to the page, with the y of the text up. */
    private fun baseline(x: Double, y: Double) = KiteMatrix(1.0, 0.0, 0.0, -1.0, x, y)

    /** From the unit square of an image, whose first row is at y = 1, to a rectangle of the page. */
    private fun imageIn(x: Double, y: Double, w: Double, h: Double) = KiteMatrix(w, 0.0, 0.0, -h, x, y + h)

    /** Eight by eight blocks of colour, so that a flip or a swap of channels shows. */
    private val blocks = IntArray(48 * 48) { i ->
        val bx = i % 48 / 6
        val by = i / 48 / 6
        (0xFF shl 24) or ((bx * 36) shl 16) or ((by * 36) shl 8) or (if ((bx + by) % 2 == 0) 40 else 200)
    }
    private val photo = KiteBitmap(48, 48, blocks)
    private val opaque by lazy { KiteImageData.fromEncodedImage(ImageKodec.encodePng(photo))!! }
    private val jpeg by lazy { KiteImageData.fromEncodedImage(ImageKodec.encodeJpeg(photo, 95))!! }
    private val glass by lazy {
        KiteImageData.fromEncodedImage(ImageKodec.encodePng(KiteBitmap(48, 48, IntArray(48 * 48) { (blocks[it] and 0xFFFFFF) or ((it % 48 * 5) shl 24) })))!!
    }
    private val stencil by lazy {
        KiteImageData.from(
            PdfStream(
                PdfDictionary(mapOf("Width" to PdfInt(8), "Height" to PdfInt(8), "ImageMask" to PdfBoolean(true))),
                byteArrayOf(0x00, 0x7F, 0x41, 0x5D, 0x5D, 0x41, 0x7F, 0x0F),
            ),
            fillColor = green,
        )
    }

    /* The scenes. */

    private fun shapes() = listOf(
        scene("fill-rules") { m ->
            fillPath(star(32.0, 34.0, 28.0), m, red, evenOdd = false)
            fillPath(star(88.0, 34.0, 28.0), m, blue, evenOdd = true)
            fillPath(path { moveTo(10.0, 70.0); quadTo(60.0, 130.0, 110.0, 70.0); close(); moveTo(50.0, 72.0); lineTo(70.0, 72.0); lineTo(60.0, 90.0); close() }, m, green, evenOdd = true)
        },
        scene("fill-alpha") { m ->
            fillPath(circle(45.0, 45.0, 35.0), m, red, evenOdd = false, alpha = 0.5)
            fillPath(circle(75.0, 45.0, 35.0), m, blue, evenOdd = false, alpha = 0.5)
            fillPath(circle(60.0, 75.0, 35.0), m, yellow, evenOdd = false, alpha = 0.25)
            fillPath(rect(5.0, 100.0, 110.0, 15.0), m, green, evenOdd = false)
            fillPath(rect(5.0, 5.0, 10.0, 10.0), m, green, evenOdd = false, alpha = 0.0)
        },
        scene("fill-matrices") { m ->
            fillPath(rect(0.0, 0.0, 30.0, 20.0), m.concat(turn(30.0, 60.0, 60.0)).concat(move(20.0, 20.0)), red, evenOdd = false)
            fillPath(rect(0.0, 0.0, 30.0, 20.0), m.concat(KiteMatrix(1.0, 0.0, 0.8, 1.0, 30.0, 70.0)), blue, evenOdd = false)
            fillPath(star(0.0, 0.0, 1.0), m.concat(KiteMatrix(20.0, 0.0, 0.0, -30.0, 95.0, 85.0)), green, evenOdd = false)
        },
        scene("size-not-whole", width = 100.25, height = 61.5) { m ->
            fillPath(rect(0.0, 0.0, 100.25, 61.5), m, yellow, evenOdd = false)
            fillPath(circle(50.0, 30.0, 25.0), m, blue, evenOdd = false)
        },
    )

    private fun strokes(): List<CanvasScene> {
        val corner = path { moveTo(8.0, 30.0); lineTo(20.0, 8.0); lineTo(32.0, 30.0) }
        return listOf(
            scene("stroke-joins-and-caps") { m ->
                for (join in 0..2) for (cap in 0..2) strokePath(corner, m.concat(move(join * 40.0, cap * 40.0)), blue, 7.0, lineCap = cap, lineJoin = join)
            },
            scene("stroke-miter-limit") { m ->
                val sharp = path { moveTo(10.0, 50.0); lineTo(30.0, 10.0); lineTo(38.0, 50.0) }
                strokePath(sharp, m, red, 5.0, miterLimit = 1.5)
                strokePath(sharp, m.concat(move(50.0, 0.0)), red, 5.0, miterLimit = 20.0)
                strokePath(rect(10.0, 70.0, 90.0, 35.0), m, green, 6.0)
            },
            scene("stroke-dashes") { m ->
                val line = path { moveTo(10.0, 0.0); lineTo(110.0, 0.0) }
                strokePath(line, m.concat(move(0.0, 12.0)), blue, 4.0, dashArray = listOf(12.0, 6.0))
                strokePath(line, m.concat(move(0.0, 26.0)), blue, 4.0, dashArray = listOf(12.0, 6.0), dashPhase = 9.0)
                strokePath(line, m.concat(move(0.0, 40.0)), blue, 4.0, dashArray = listOf(8.0))
                strokePath(line, m.concat(move(0.0, 54.0)), blue, 6.0, dashArray = listOf(0.0, 10.0), lineCap = 1)
                strokePath(line, m.concat(move(0.0, 68.0)), blue, 4.0, dashArray = listOf(10.0, 4.0, 2.0), lineCap = 2)
                strokePath(circle(60.0, 95.0, 18.0), m, red, 3.0, dashArray = listOf(5.0, 3.0), dashPhase = 2.0)
            },
            scene("stroke-under-a-matrix") { m ->
                strokePath(circle(0.0, 0.0, 10.0), m.concat(KiteMatrix(5.0, 0.0, 0.0, 1.5, 60.0, 30.0)), red, 2.0)
                strokePath(rect(-10.0, -10.0, 20.0, 20.0), m.concat(KiteMatrix(1.5, 0.5, -1.0, 1.2, 60.0, 85.0)), blue, 4.0, dashArray = listOf(6.0, 3.0))
            },
            scene("stroke-thin-and-clear") { m ->
                for (i in 0..5) strokePath(path { moveTo(10.0, 10.0 + i * 8); lineTo(110.0, 14.0 + i * 8) }, m, RgbColor.BLACK, i * 0.25)
                strokePath(path { moveTo(20.0, 70.0); lineTo(100.0, 110.0); lineTo(100.0, 70.0); lineTo(20.0, 110.0); close() }, m, green, 10.0, alpha = 0.4)
            },
            scene("stroke-points") { m ->
                val dot = path { moveTo(20.0, 20.0); lineTo(20.0, 20.0) }
                strokePath(dot, m, red, 16.0, lineCap = 1)
                strokePath(path { moveTo(60.0, 20.0); close() }, m, red, 16.0, lineCap = 2)
                strokePath(path { moveTo(20.0, 60.0); lineTo(80.0, 60.0); moveTo(20.0, 90.0); curveTo(40.0, 60.0, 60.0, 120.0, 80.0, 90.0) }, m, blue, 5.0, lineCap = 1)
            },
        )
    }

    private fun clips() = listOf(
        scene("clip-nested") { m ->
            pushClip(circle(60.0, 60.0, 50.0), m, evenOdd = false)
            fillPath(rect(0.0, 0.0, 120.0, 120.0), m, yellow, evenOdd = false)
            pushClip(rect(30.0, 0.0, 60.0, 80.0), m.concat(turn(20.0, 60.0, 60.0)), evenOdd = false)
            fillPath(rect(0.0, 0.0, 120.0, 120.0), m, blue, evenOdd = false)
            popClip()
            fillPath(rect(0.0, 85.0, 120.0, 10.0), m, red, evenOdd = false)
            popClip()
            fillPath(rect(0.0, 0.0, 12.0, 12.0), m, green, evenOdd = false)
        },
        scene("clip-even-odd") { m ->
            pushClip(star(60.0, 62.0, 55.0), m, evenOdd = true)
            fillPath(rect(0.0, 0.0, 120.0, 120.0), m, red, evenOdd = false)
            popClip()
        },
        scene("clip-empty") { m ->
            fillPath(rect(20.0, 20.0, 80.0, 80.0), m, green, evenOdd = false)
            pushClip(KitePath(emptyList()), m, evenOdd = false)
            fillPath(rect(0.0, 0.0, 120.0, 120.0), m, red, evenOdd = false)
            popClip()
            pushClip(rect(200.0, 200.0, 10.0, 10.0), m, evenOdd = false)
            fillPath(rect(0.0, 0.0, 120.0, 120.0), m, red, evenOdd = false)
            popClip()
        },
        scene("clip-image-and-text", text = "Kite") { m ->
            pushClip(circle(60.0, 60.0, 45.0), m, evenOdd = false)
            drawImage(opaque, m.concat(imageIn(10.0, 10.0, 100.0, 100.0)))
            drawGlyphs(glyphs("Kite", sans), 50.0, 1000, true, sans, m.concat(baseline(6.0, 76.0)), RgbColor.WHITE)
            popClip()
        },
    )

    private fun gradients(): List<CanvasScene> {
        val three = ramp(0xE01010, 0xFFE000, 0x1030D0)
        return listOf(
            scene("axial") { m ->
                fillShading(axial(20.0, 0.0, 100.0, 0.0, extend = true, three), m, rect(5.0, 5.0, 110.0, 30.0))
                fillShading(axial(20.0, 0.0, 100.0, 0.0, extend = false, three), m, rect(5.0, 42.0, 110.0, 30.0))
                fillShading(axial(20.0, 80.0, 100.0, 115.0, extend = true, ramp(0x000000, 0xFFFFFF)), m, circle(60.0, 97.0, 18.0), alpha = 0.6)
            },
            scene("axial-steps") { m ->
                // A hard change of colour and many stops, which few samples would blur or miss.
                val colors = IntArray(33) { if (it < 16) 0x2040C0 else if (it % 2 == 0) 0xF0D000 else 0x902020 }
                fillShading(axial(10.0, 0.0, 110.0, 0.0, extend = true, ramp(*colors)), m, rect(10.0, 10.0, 100.0, 100.0))
            },
            scene("axial-under-a-matrix") { m ->
                fillShading(axial(0.0, 0.0, 1.0, 0.0, extend = true, three), m.concat(KiteMatrix(70.0, 40.0, -20.0, 60.0, 30.0, 10.0)), rect(0.0, 0.0, 1.0, 1.0))
            },
            scene("axial-box-and-page") { m ->
                // No clip: the shading paints everything, inside its box alone.
                fillShading(axial(0.0, 0.0, 120.0, 120.0, extend = true, three), m, null)
                fillShading(axial(0.0, 0.0, 120.0, 0.0, extend = true, ramp(0xFFFFFF, 0x000000), bbox = KiteRectangle(30.0, 30.0, 90.0, 90.0)), m, null)
            },
            scene("radial") { m ->
                fillShading(radial(doubleArrayOf(35.0, 35.0, 0.0, 35.0, 35.0, 28.0), extendStart = false, extendEnd = false, three), m, rect(0.0, 0.0, 70.0, 70.0))
                fillShading(radial(doubleArrayOf(85.0, 25.0, 4.0, 92.0, 35.0, 25.0), extendStart = true, extendEnd = true, three), m, rect(72.0, 4.0, 44.0, 62.0))
                fillShading(radial(doubleArrayOf(0.0, 0.0, 0.2, 0.0, 0.0, 1.0), extendStart = false, extendEnd = false, three), m.concat(KiteMatrix(50.0, 0.0, 0.0, 20.0, 60.0, 94.0)), rect(-1.0, -1.0, 2.0, 2.0), alpha = 0.7)
            },
            scene("radial-cone") { m ->
                // Neither circle holds the other, so the shading is a cone (ISO 32000-1, 8.7.4.5.4).
                fillShading(radial(doubleArrayOf(30.0, 60.0, 8.0, 90.0, 60.0, 24.0), extendStart = false, extendEnd = false, three), m, rect(0.0, 0.0, 120.0, 120.0))
            },
            scene("function-shading") { m ->
                val f = KiteFunction.Type0(
                    doubleArrayOf(0.0, 1.0, 0.0, 1.0), doubleArrayOf(0.0, 1.0, 0.0, 1.0, 0.0, 1.0), intArrayOf(2, 2), 8,
                    doubleArrayOf(0.0, 1.0, 0.0, 1.0), doubleArrayOf(0.0, 1.0, 0.0, 1.0, 0.0, 1.0),
                    byteArrayOf(-1, 0, 0, 0, -1, 0, 0, 0, -1, -1, -1, 0),
                )
                fillShading(KiteShading.FunctionBased(KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(0.0, 1.0, 0.0, 1.0), KiteMatrix(100.0, 0.0, 0.0, 100.0, 10.0, 10.0), f), m, circle(60.0, 60.0, 48.0))
            },
            scene("mesh-shadings") { m ->
                val triangle = KiteShading.MeshTriangle(doubleArrayOf(10.0, 110.0, 60.0), doubleArrayOf(55.0, 55.0, 5.0), arrayOf(red, green, blue))
                fillShading(KiteShading.TriangleMesh(KiteColorSpace.DeviceRGB, null, null, listOf(triangle)), m, rect(0.0, 0.0, 120.0, 60.0))
                val xs = DoubleArray(16) { 15.0 + it / 4 * 30.0 + if (it / 4 in 1..2) (it % 4) * 2.0 else 0.0 }
                val ys = DoubleArray(16) { 65.0 + it % 4 * 15.0 }
                fillShading(KiteShading.PatchMesh(KiteColorSpace.DeviceRGB, null, null, listOf(KiteShading.MeshPatch(xs, ys, arrayOf(red, yellow, blue, green)))), m, rect(0.0, 60.0, 120.0, 60.0), alpha = 0.8)
            },
        )
    }

    private fun pictures() = listOf(
        scene("images") { m ->
            fillPath(rect(0.0, 0.0, 120.0, 60.0), m, yellow, evenOdd = false)
            drawImage(opaque, m.concat(imageIn(4.0, 4.0, 48.0, 48.0)))
            drawImage(glass, m.concat(imageIn(64.0, 4.0, 48.0, 48.0)))
            drawImage(jpeg, m.concat(imageIn(4.0, 66.0, 48.0, 48.0)), alpha = 0.5)
            drawImage(stencil, m.concat(imageIn(64.0, 66.0, 48.0, 48.0)))
        },
        scene("image-under-a-matrix") { m ->
            drawImage(opaque, m.concat(turn(25.0, 60.0, 60.0)).concat(imageIn(30.0, 30.0, 60.0, 60.0)))
            drawImage(opaque, m.concat(KiteMatrix(-24.0, 0.0, 0.0, 24.0, 28.0, 2.0)))
        },
        scene("image-again") { m ->
            // One image in many places, which a file should hold once.
            for (i in 0 until 9) drawImage(opaque, m.concat(imageIn(4.0 + i % 3 * 38, 4.0 + i / 3 * 38, 34.0, 34.0)), alpha = 1.0 - i * 0.1)
        },
        scene("image-blend") { m ->
            fillPath(rect(0.0, 0.0, 120.0, 120.0), m, yellow, evenOdd = false)
            drawImage(opaque, m.concat(imageIn(10.0, 10.0, 48.0, 96.0)), 1.0, KiteBlendMode.Multiply)
            drawImage(glass, m.concat(imageIn(62.0, 10.0, 48.0, 96.0)), 0.8, KiteBlendMode.Difference)
        },
    )

    private fun texts() = listOf(
        scene("text", 200.0, 100.0, text = "The quick brown foxsans, bold: fi & <b>") { m ->
            drawGlyphs(glyphs("The quick brown fox", serif), 18.0, 1000, true, serif, m.concat(baseline(8.0, 30.0)), RgbColor.BLACK)
            drawGlyphs(glyphs("sans, bold: fi & <b>", sans, 560.0), 12.5, 1000, true, sans, m.concat(baseline(8.0, 60.0)), red, alpha = 0.6)
        },
        scene("text-turned", text = "upsideslant") { m ->
            drawGlyphs(glyphs("up", serif), 24.0, 1000, true, serif, m.concat(turn(-90.0, 30.0, 60.0)).concat(baseline(10.0, 60.0)), blue)
            drawGlyphs(glyphs("side", serif), -20.0, 1000, true, serif, m.concat(baseline(100.0, 20.0)), green)
            drawGlyphs(glyphs("slant", serif), 16.0, 1000, true, serif, m.concat(KiteMatrix(1.4, 0.0, 0.5, -1.0, 40.0, 100.0)), red)
        },
        scene("text-spacing-and-marks", 160.0, 80.0, text = "a bce\u0301X") { m ->
            val spaced = glyphs("a bc", serif).map { it.copy(advanceAdjust = if (it.isWordSpace) 14.0 else 3.0) }
            val base = glyphs("e", serif)
            val mark = glyphs("'", serif).map { it.copy(text = "\u0301", advanceWidth = 0.0, xOffset = -330.0, yOffset = 60.0) }
            drawGlyphs(spaced + base + mark + glyphs("X", serif), 26.0, 1000, true, serif, m.concat(baseline(6.0, 50.0)), RgbColor.BLACK)
        },
        scene("text-host-font", 160.0, 60.0, text = "Host font 123") { m ->
            // No outlines: the raster takes them from the bundled faces, and so must the file.
            drawGlyphs(hostGlyphs("Host font 123"), 20.0, 1000, false, serif, m.concat(baseline(6.0, 36.0)), RgbColor.BLACK)
        },
        scene("text-shapes-of-one-letter", 160.0, 60.0, text = "aaaffi") { m ->
            // Two shapes for one letter, and one shape for three letters.
            val a = glyphs("a", serif).single()
            val other = glyphs("d", serif).single().copy(text = "a")
            val ligature = glyphs("H", serif).single().copy(text = "ffi")
            drawGlyphs(listOf(a, other, a, ligature), 30.0, 1000, true, serif, m.concat(baseline(10.0, 40.0)), RgbColor.BLACK)
        },
        // A font file takes neither of the two outlines in the middle, one for its size and one for its length (#1412).
        scene("text-too-large-for-a-font", 160.0, 60.0, text = "abcd") { m ->
            val large = path { moveTo(0.0, 0.0); lineTo(40_000.0, 0.0); lineTo(20_000.0, 40_000.0); close() }
            // A comb of 10,000 teeth, too thin to see one by one.
            val long = path {
                moveTo(0.0, 0.0)
                for (i in 0 until 10_000) { lineTo(i * 3.0 + 1.5, 30_000.0 + i % 7); lineTo(i * 3.0 + 3.0, 30_000.0) }
                lineTo(30_000.0, 0.0); close()
            }
            val small = path { rectangle(0.0, 0.0, 12_000.0, 12_000.0) }
            val glyphs = listOf("a" to small, "b" to large, "c" to long, "d" to small).map { (text, outline) ->
                TextGlyph(0, 1, 1, text, if (outline === small) 1000.0 else 2700.0, outline, isWordSpace = false)
            }
            drawGlyphs(glyphs, 18.0, 16_384, true, FontSpec(KiteFontFamily.SansSerif, bold = false, italic = false, name = "Huge"), m.concat(KiteMatrix(1.0, 0.0, 0.0, -1.0, 5.0, 55.0)), blue)
        },
        scene("text-of-2048-units", text = "Em") { m ->
            val large = glyphs("Em", serif, 800.0).map { g ->
                g.copy(outline = KitePath(g.outline!!.segments.map { s ->
                    when (s) {
                        is KitePath.Segment.MoveTo -> KitePath.Segment.MoveTo(s.x * 2.048, s.y * 2.048)
                        is KitePath.Segment.LineTo -> KitePath.Segment.LineTo(s.x * 2.048, s.y * 2.048)
                        is KitePath.Segment.QuadTo -> KitePath.Segment.QuadTo(s.x1 * 2.048, s.y1 * 2.048, s.x2 * 2.048, s.y2 * 2.048)
                        is KitePath.Segment.CurveTo -> KitePath.Segment.CurveTo(s.x1 * 2.048, s.y1 * 2.048, s.x2 * 2.048, s.y2 * 2.048, s.x3 * 2.048, s.y3 * 2.048)
                        KitePath.Segment.Close -> s
                    }
                }))
            }
            drawGlyphs(large, 50.0, 2048, true, serif, m.concat(baseline(8.0, 80.0)), blue)
        },
    )

    private fun layers(): List<CanvasScene> {
        val page = KiteRectangle(0.0, 0.0, 120.0, 120.0)
        fun KiteCanvas.discs(m: KiteMatrix, blendMode: KiteBlendMode = KiteBlendMode.Normal) {
            fillPath(circle(45.0, 60.0, 30.0), m, red, evenOdd = false, blendMode = blendMode)
            fillPath(circle(75.0, 60.0, 30.0), m, blue, evenOdd = false, blendMode = blendMode)
        }
        return listOf(
            scene("group-alpha") { m ->
                fillPath(rect(0.0, 50.0, 120.0, 20.0), m, RgbColor.BLACK, evenOdd = false)
                beginTransparencyGroup(page, m, isolated = true, alpha = 0.5)
                discs(m)
                endTransparencyGroup()
            },
            scene("group-nested") { m ->
                fillPath(rect(0.0, 0.0, 120.0, 120.0), m, yellow, evenOdd = false)
                beginTransparencyGroup(page, m, isolated = true, alpha = 0.8, blendMode = KiteBlendMode.Multiply)
                fillPath(rect(10.0, 10.0, 60.0, 60.0), m, green, evenOdd = false)
                beginTransparencyGroup(KiteRectangle(30.0, 30.0, 100.0, 100.0), m, isolated = true, alpha = 0.5)
                discs(m)
                endTransparencyGroup()
                strokePath(rect(20.0, 20.0, 80.0, 80.0), m, RgbColor.BLACK, 3.0)
                endTransparencyGroup()
            },
            scene("group-not-isolated") { m ->
                fillPath(rect(0.0, 40.0, 120.0, 40.0), m, yellow, evenOdd = false)
                beginTransparencyGroup(page, m, isolated = false, alpha = 1.0)
                discs(m, KiteBlendMode.Multiply)
                endTransparencyGroup()
            },
            scene("group-knockout") { m ->
                fillPath(rect(0.0, 40.0, 120.0, 40.0), m, yellow, evenOdd = false)
                beginTransparencyGroup(page, m, isolated = true, knockout = true)
                fillPath(circle(45.0, 60.0, 30.0), m, red, evenOdd = false, alpha = 0.5)
                fillPath(circle(75.0, 60.0, 30.0), m, blue, evenOdd = false, alpha = 0.5)
                endTransparencyGroup()
            },
            scene("group-empty") { m ->
                beginTransparencyGroup(page, m, isolated = true, alpha = 0.5)
                endTransparencyGroup()
                discs(m)
            },
            scene("blend-modes", 160.0, 160.0) { m ->
                fillShading(axial(0.0, 0.0, 160.0, 160.0, extend = true, ramp(0xE01010, 0xFFE000, 0x10A040, 0x1030D0)), m, rect(0.0, 0.0, 160.0, 160.0))
                for ((i, mode) in KiteBlendMode.entries.withIndex()) {
                    fillPath(rect(4.0 + i % 4 * 40, 4.0 + i / 4 * 40, 32.0, 32.0), m, RgbColor(0.35, 0.6, 0.8), evenOdd = false, alpha = 0.9, blendMode = mode)
                }
            },
            scene("blend-strokes-and-text", text = "Mix") { m ->
                fillPath(rect(0.0, 0.0, 60.0, 120.0), m, yellow, evenOdd = false)
                strokePath(circle(60.0, 60.0, 40.0), m, blue, 14.0, blendMode = KiteBlendMode.Multiply)
                drawGlyphs(glyphs("Mix", sans), 50.0, 1000, true, sans, m.concat(baseline(18.0, 78.0)), red, blendMode = KiteBlendMode.Exclusion)
            },
            scene("mask-luminosity") { m ->
                applySoftMask(SoftMask.Kind.Luminosity, page, m, render = { discs(m) }) { mask ->
                    mask.fillShading(axial(20.0, 0.0, 100.0, 0.0, extend = true, ramp(0x000000, 0xFFFFFF)), m, rect(0.0, 0.0, 120.0, 120.0))
                }
            },
            scene("mask-alpha") { m ->
                fillPath(rect(0.0, 50.0, 120.0, 20.0), m, green, evenOdd = false)
                applySoftMask(SoftMask.Kind.Alpha, page, m, render = { discs(m) }) { mask ->
                    mask.fillPath(star(60.0, 60.0, 45.0), m, RgbColor.BLACK, evenOdd = false)
                    mask.fillPath(rect(0.0, 90.0, 120.0, 30.0), m, RgbColor.WHITE, evenOdd = false, alpha = 0.5)
                }
            },
            scene("mask-css-luminance") { m ->
                applySoftMask(SoftMask.Kind.CssLuminance, page, m, render = { fillPath(rect(10.0, 10.0, 100.0, 100.0), m, blue, evenOdd = false) }) { mask ->
                    mask.fillPath(rect(0.0, 0.0, 60.0, 120.0), m, RgbColor(0.0, 1.0, 0.0), evenOdd = false)
                    mask.fillPath(rect(60.0, 0.0, 60.0, 120.0), m, RgbColor(1.0, 0.0, 0.0), evenOdd = false)
                }
            },
            scene("mask-transfer") { m ->
                applySoftMask(SoftMask.Kind.Luminosity, page, m, KiteMaskTransfer.of { 1.0 - it }, render = { discs(m) }) { mask ->
                    mask.fillPath(circle(60.0, 60.0, 22.0), m, RgbColor.WHITE, evenOdd = false)
                }
            },
            scene("mask-of-an-image-in-a-group") { m ->
                beginTransparencyGroup(page, m, isolated = true, alpha = 0.7)
                applySoftMask(SoftMask.Kind.Luminosity, page, m, render = { drawImage(opaque, m.concat(imageIn(12.0, 12.0, 96.0, 96.0))) }) { mask ->
                    mask.fillPath(circle(60.0, 60.0, 45.0), m, RgbColor.gray(0.8), evenOdd = false)
                    mask.fillPath(circle(60.0, 60.0, 20.0), m, RgbColor.gray(0.2), evenOdd = false)
                }
                endTransparencyGroup()
            },
        )
    }

    private fun oddities() = listOf(
        scene("nothing") { },
        scene("numbers-that-are-none") { m ->
            // Broken files give these, and none of them may reach the file as text.
            val square = rect(10.0, 10.0, 30.0, 30.0)
            fillPath(path { moveTo(Double.NaN, 0.0); lineTo(50.0, Double.POSITIVE_INFINITY); lineTo(1.0, 1.0); close() }, m, red, evenOdd = false)
            fillPath(square, m.concat(KiteMatrix(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)), red, evenOdd = false)
            fillPath(square, KiteMatrix(Double.NaN, 0.0, 0.0, 1.0, 0.0, 0.0), red, evenOdd = false)
            strokePath(square, m.concat(KiteMatrix(1.0, 0.0, 0.0, 0.0, 0.0, 200.0)), red, 2.0)
            drawImage(opaque, m.concat(KiteMatrix(0.0, 0.0, 0.0, 0.0, 5.0, 5.0)))
            drawGlyphs(emptyList(), 12.0, 1000, true, serif, m, red)
            drawGlyphs(glyphs("x", serif), 0.0, 1000, true, serif, m, red)
            fillPath(KitePath(emptyList()), m, red, evenOdd = false)
            fillPath(rect(50.0, 50.0, 40.0, 40.0), m, green, evenOdd = false)
        },
        scene("clip-inside-a-group") { m ->
            beginTransparencyGroup(KiteRectangle(0.0, 0.0, 120.0, 120.0), m, isolated = true, alpha = 0.6)
            pushClip(circle(60.0, 60.0, 40.0), m, evenOdd = false)
            fillPath(rect(0.0, 0.0, 60.0, 120.0), m, red, evenOdd = false)
            popClip()
            fillPath(rect(80.0, 0.0, 40.0, 40.0), m, blue, evenOdd = false)
            endTransparencyGroup()
        },
    )
}
