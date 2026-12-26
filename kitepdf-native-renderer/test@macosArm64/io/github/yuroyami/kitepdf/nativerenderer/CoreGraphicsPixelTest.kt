package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.core.render.KiteFunction
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.svg.SvgDocument
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGRectMake
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Real pixels out of [CoreGraphicsCanvas]: the D-3 acceptance for the Apple
 * backend, runnable natively on a Mac.
 */
@OptIn(ExperimentalForeignApi::class)
class CoreGraphicsPixelTest {

    private val side = 40

    /** Draw through [block] into an RGBA bitmap context, return the pixels. */
    private fun render(block: (CoreGraphicsCanvas) -> Unit): UByteArray {
        val pixels = UByteArray(side * side * 4)
        pixels.usePinned { pinned ->
            val ctx = CGBitmapContextCreate(
                pinned.addressOf(0), side.toULong(), side.toULong(),
                8u, (side * 4).toULong(), CGColorSpaceCreateDeviceRGB(),
                CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
            )!!
            // White ground: a fresh context is transparent black, which a
            // dark-ink counter cannot tell from painted text.
            CGContextSetRGBFillColor(ctx, 1.0, 1.0, 1.0, 1.0)
            CGContextFillRect(ctx, CGRectMake(0.0, 0.0, side.toDouble(), side.toDouble()))
            block(CoreGraphicsCanvas(ctx))
            CGContextRelease(ctx)
        }
        return pixels
    }

    private fun UByteArray.px(x: Int, y: Int): Triple<Int, Int, Int> {
        // `side`, not `size`: inside this extension, `size` is the ARRAY's length.
        val p = (y * side + x) * 4
        return Triple(this[p].toInt(), this[p + 1].toInt(), this[p + 2].toInt())
    }

    /** 2x1 24-bit BMP, red pixel then blue, decoded by core into a RAW image. */
    private fun rawRedBlue2x1(): KiteImageData {
        val header = ByteArray(54)
        header[0] = 'B'.code.toByte(); header[1] = 'M'.code.toByte()
        fun le32(o: Int, v: Int) { var s = 0; var i = o; while (s < 32) { header[i++] = ((v ushr s) and 0xFF).toByte(); s += 8 } }
        fun le16(o: Int, v: Int) { header[o] = (v and 0xFF).toByte(); header[o + 1] = ((v ushr 8) and 0xFF).toByte() }
        le32(2, 62); le32(10, 54); le32(14, 40); le32(18, 2); le32(22, 1)
        le16(26, 1); le16(28, 24); le32(34, 8)
        val bmp = header + byteArrayOf(0, 0, 0xFF.toByte(), 0xFF.toByte(), 0, 0, 0, 0)
        val image = KiteImageData.fromEncodedImage(bmp)!!
        assertEquals(KiteImageData.Kind.RAW, image.kind, "core decodes BMP to RAW")
        return image
    }

    /** Unit square over the whole context, image upright (row 0 at v = 1). */
    private fun fullContextCtm(): KiteMatrix =
        KiteMatrix(side.toDouble(), 0.0, 0.0, -side.toDouble(), 0.0, side.toDouble())

    @Test
    fun raw_image_paints_red_left_blue_right() {
        val pixels = render { canvas ->
            canvas.drawImage(rawRedBlue2x1(), fullContextCtm())
        }
        val (lr, lg, lb) = pixels.px(side / 4, side / 2)
        val (rr, rg, rb) = pixels.px(3 * side / 4, side / 2)
        assertTrue(lr > 200 && lb < 60, "left half red, got ($lr,$lg,$lb)")
        assertTrue(rb > 200 && rr < 60, "right half blue, got ($rr,$rg,$rb)")
    }

    @Test
    fun raw_image_alpha_halves_the_ink() {
        // Over a white ground, half-alpha red keeps red at 255; the fade shows
        // in the OTHER channels, which climb from 0 toward white's 255.
        val opaque = render { c -> c.drawImage(rawRedBlue2x1(), fullContextCtm()) }
        val half = render { c -> c.drawImage(rawRedBlue2x1(), fullContextCtm(), alpha = 0.5) }
        val opaqueGreen = opaque.px(side / 4, side / 2).second
        val halfGreen = half.px(side / 4, side / 2).second
        assertTrue(opaqueGreen < 40, "opaque red has no green: $opaqueGreen")
        assertTrue(halfGreen > opaqueGreen + 60, "half alpha lets the ground through: $halfGreen vs $opaqueGreen")
    }

    @Test
    fun standard14_text_paints_ink() {
        val pixels = render { canvas ->
            canvas.drawGlyphs(
                glyphs = listOf(
                    TextGlyph(
                        byteOffset = 0, byteCount = 1, gid = -1, text = "H",
                        advanceWidth = 722.0, outline = null, isWordSpace = false,
                    ),
                ),
                fontSize = 30.0,
                unitsPerEm = 1000,
                hasOutlines = false,
                fontSpec = FontSpec.SansSerif,
                // Text space y-up onto a y-down device: flip, baseline near the bottom.
                textToDevice = KiteMatrix(1.0, 0.0, 0.0, -1.0, 4.0, 34.0),
                color = RgbColor(0.0, 0.0, 0.0),
                alpha = 1.0,
                blendMode = KiteBlendMode.Normal,
            )
        }
        var inked = 0
        for (y in 0 until side) for (x in 0 until side) {
            val (r, g, b) = pixels.px(x, y)
            if (r < 100 && g < 100 && b < 100) inked++
        }
        assertTrue(inked > 20, "an H at 30pt must ink pixels, found $inked")
    }

    /** #1367: ISO 32000-1, 8.7.4.5.3 and 8.7.4.5.4. */
    @Test
    fun a_shading_between_one_point_or_two_equal_circles_paints_nothing() {
        val f = KiteFunction.Type2(doubleArrayOf(0.0, 1.0), null, doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0), 1.0)
        val domain = doubleArrayOf(0.0, 1.0)
        val axial = KiteShading.Axial(KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(10.0, 10.0, 10.0, 10.0), domain, f, extendStart = true, extendEnd = true)
        val radial = KiteShading.Radial(KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(20.0, 20.0, 8.0, 20.0, 20.0, 8.0), domain, f, extendStart = true, extendEnd = true)
        for (shading in listOf(axial, radial)) {
            val pixels = render { it.fillShading(shading, KiteMatrix.IDENTITY, null) }
            for ((x, y) in listOf(2 to 2, 10 to 10, 20 to 20, 38 to 38)) assertEquals(Triple(255, 255, 255), pixels.px(x, y))
        }
    }

    /** #1330: CoreGraphics ignores a clip to an empty path, and one with a NaN corner. */
    @Test
    fun a_clip_to_an_empty_or_a_broken_path_hides_everything() {
        val page = KitePath.Builder().apply { rectangle(0.0, 0.0, side.toDouble(), side.toDouble()) }.build()
        val empty = KitePath(emptyList())
        val broken = KitePath.Builder().apply { moveTo(5.0, 5.0); lineTo(35.0, 5.0); lineTo(Double.NaN, 35.0); close() }.build()
        for ((path, name) in listOf(empty to "empty", broken to "NaN corner")) for (evenOdd in listOf(false, true)) {
            val pixels = render { canvas ->
                canvas.pushClip(path, KiteMatrix.IDENTITY, evenOdd)
                canvas.fillPath(page, KiteMatrix.IDENTITY, RgbColor(1.0, 0.0, 0.0), evenOdd = false, alpha = 1.0, blendMode = KiteBlendMode.Normal)
                canvas.popClip()
            }
            for ((x, y) in listOf(2 to 2, 20 to 10, 38 to 38)) assertEquals(Triple(255, 255, 255), pixels.px(x, y), "$name, even-odd $evenOdd")
        }
    }
    /** An SVG clip path without an area is such an empty path. */
    @Test
    fun an_svg_with_an_empty_clip_path_hides_its_element() {
        val clip = "<clipPath id=\"c\"><rect width=\"0\" height=\"40\"/></clipPath>"
        for ((use, color) in listOf(" clip-path=\"url(#c)\"" to Triple(255, 255, 255), "" to Triple(255, 0, 0))) {
            val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"40\" height=\"40\">$clip<rect width=\"40\" height=\"40\" fill=\"red\"$use/></svg>"
            val page = SvgDocument.open(svg.encodeToByteArray()).pages[0]
            val pixels = render { page.renderTo(it, KiteMatrix.IDENTITY) }
            assertEquals(color, pixels.px(15, 15), "clip '$use'")
        }
    }
}
