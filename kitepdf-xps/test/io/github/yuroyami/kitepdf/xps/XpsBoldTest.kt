package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `StyleSimulations="BoldSimulation"`, ECMA-388, 12.1: one shape for each letter, whatever its brush (#1366). */
class XpsBoldTest {

    private val font = "Resources/00112233-4455-6677-8899-aabbccddeeff.odttf"

    private fun page(fill: String, style: String): KiteRaster = rasterPage(
        """<Glyphs OriginX="20" OriginY="80" FontRenderingEmSize="600" UnicodeString="A" FontUri="/$font" StyleSimulations="$style"><Glyphs.Fill>$fill</Glyphs.Fill></Glyphs>""",
        listOf(font to deobfuscateFont(XpsFixtures.squareTtf(), font.substringAfter('/'))!!),
    )

    private fun covered(page: KiteRaster): Int = page.pixels.count { it and 0xFFFFFF != 0xFFFFFF }

    @Test
    fun a_half_transparent_bold_letter_has_one_colour() {
        val fill = """<SolidColorBrush Color="#80FF0000"/>"""
        val bold = page(fill, "BoldSimulation")
        assertTrue(covered(bold) > covered(page(fill, "None")) + 500, "the look is bold")
        assertEquals(bold.rgb(50, 50), bold.rgb(20, 50), "the edge and the inside")
        assertTrue(bold.pixels.all { it and 255 >= 126 }, "nothing is darker than the fill")
    }

    @Test
    fun a_gradient_fills_a_bold_letter_too() {
        val fill = """<LinearGradientBrush MappingMode="Absolute" StartPoint="0,0" EndPoint="100,0"><LinearGradientBrush.GradientStops>
            <GradientStop Offset="0" Color="#FFFF0000"/><GradientStop Offset="1" Color="#FF0000FF"/></LinearGradientBrush.GradientStops></LinearGradientBrush>"""
        assertTrue(covered(page(fill, "BoldSimulation")) > covered(page(fill, "None")) + 500)
    }

    /** A letter with a counter, such as an o, whose font winds it either way. */
    @Test
    fun a_ring_gets_bolder_on_both_sides_and_stays_one_shape() {
        fun square(from: Double, to: Double, forward: Boolean, b: KitePath.Builder) {
            b.moveTo(from, from)
            if (forward) { b.lineTo(to, from); b.lineTo(to, to); b.lineTo(from, to) } else { b.quadTo(from, 50.0, from, to); b.curveTo(50.0, to, 50.0, to, to, to); b.lineTo(to, from) }
            b.close()
        }
        for (forward in listOf(true, false)) {
            val ring = KitePath.Builder().apply { square(20.0, 80.0, forward, this); square(40.0, 60.0, !forward, this) }.build()
            val canvas = KiteRasterCanvas(100, 100)
            canvas.clear(RgbColor.WHITE)
            canvas.fillPath(XpsBold.embolden(ring, 8.0), KiteMatrix.IDENTITY, RgbColor.BLACK, false, 0.5)
            val raster = canvas.toRaster()
            for (x in 0 until 100) {
                val inside = x in 16 until 44 || x in 56 until 84
                assertEquals(if (inside) raster.rgb(30, 50) else 0xFFFFFF, raster.rgb(x, 50), "forward $forward: column $x")
            }
            assertTrue(raster.rgb(30, 50) and 255 in 126..129)
        }
    }
}
