package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.RgbColor
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A blend function takes the colour of a pixel, not its colour times its alpha (ISO 32000-1, 11.3.3).
 * Java2D scales a picture into premultiplied pixels before it blends them (#1326).
 */
class PdfBlendCompositeTest {

    /** One pixel of [rgb] with an alpha of 128. */
    private fun pixel(rgb: Int): KiteImageData {
        val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, (128 shl 24) or rgb) }
        val png = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        return assertNotNull(KiteImageData.fromEncodedImage(png))
    }

    private fun canvasOf(type: Int, backdrop: Color): BufferedImage = BufferedImage(40, 40, type).also { image ->
        val g = image.createGraphics()
        g.composite = AlphaComposite.Src
        g.color = backdrop
        g.fillRect(0, 0, 40, 40)
        g.dispose()
    }

    private fun expect(expected: Int, image: BufferedImage, what: String) {
        val got = image.getRGB(20, 20)
        val near = listOf(24, 16, 8, 0).all { abs((got ushr it and 0xFF) - (expected ushr it and 0xFF)) <= 2 }
        assertTrue(near, "$what: expected ${expected.toUInt().toString(16)}, got ${got.toUInt().toString(16)}")
    }

    private val types = listOf(
        "ARGB" to BufferedImage.TYPE_INT_ARGB, "premultiplied ARGB" to BufferedImage.TYPE_INT_ARGB_PRE,
        "RGB" to BufferedImage.TYPE_INT_RGB, "BGR" to BufferedImage.TYPE_3BYTE_BGR,
    )

    private val upright = KiteMatrix(30.0, 0.0, 0.0, -30.0, 5.0, 35.0)
    private val turned = (Math.PI / 6).let { KiteMatrix(30 * cos(it), 30 * sin(it), -30 * sin(it), 30 * cos(it), 14.5, -0.5) }

    @Test
    fun a_translucent_picture_keeps_its_colour_in_a_blend_mode() {
        for ((name, type) in types) for ((shape, ctm) in listOf("upright" to upright, "turned" to turned)) {
            val multiplied = canvasOf(type, Color.WHITE)
            AwtCanvas(multiplied.createGraphics()).drawImage(pixel(0xFF8040), ctm, 0.5, KiteBlendMode.Multiply)
            expect(0xFFFFDFCF.toInt(), multiplied, "Multiply on white, $shape, $name")
            val screened = canvasOf(type, Color.BLACK)
            AwtCanvas(screened.createGraphics()).drawImage(pixel(0xFFFFFF), ctm, 0.5, KiteBlendMode.Screen)
            expect(0xFF404040.toInt(), screened, "Screen on black, $shape, $name")
        }
    }

    @Test
    fun a_translucent_backdrop_keeps_its_colour_in_a_blend_mode() {
        val square = KitePath.Builder().apply { rectangle(0.0, 0.0, 40.0, 40.0) }.build()
        for ((name, type) in types.take(2)) {
            // White over a red of alpha 0.5: half of it lands on red, which Multiply keeps, and half on nothing.
            val image = canvasOf(type, Color(255, 0, 0, 128))
            AwtCanvas(image.createGraphics()).fillPath(square, KiteMatrix.IDENTITY, RgbColor.WHITE, evenOdd = false, blendMode = KiteBlendMode.Multiply)
            expect(0xFFFF7F7F.toInt(), image, name)
        }
    }
}
