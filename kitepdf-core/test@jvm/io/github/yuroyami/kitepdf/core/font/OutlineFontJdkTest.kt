package io.github.yuroyami.kitepdf.core.font

import java.awt.Font
import java.awt.font.FontRenderContext
import java.io.ByteArrayInputStream
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The built font in the font engine of the JDK, which reads the tables with a reader that is not ours (#1373). */
class OutlineFontJdkTest {

    @Test
    fun the_jdk_draws_the_glyphs_where_the_outlines_are() {
        val spec = FontSpec(KiteFontFamily.Serif, bold = false, italic = true)
        val built = OutlineFont(1000, "Kite Oracle", italic = true)
        val text = "Hamburgefonstiv 0123456789 \u00E9\u00DF"
        for (c in text) built.glyph(standardFaceOutline(c.toString(), spec), 300.0 + c.code % 5 * 50, c.toString())
        val font = Font.createFont(Font.TRUETYPE_FONT, ByteArrayInputStream(built.toOpenType())).deriveFont(1000f)
        assertEquals("Kite Oracle", font.family)
        assertEquals(built.glyphCount, font.numGlyphs)
        assertEquals(-1, font.canDisplayUpTo(text))
        val context = FontRenderContext(null, true, true)
        for (c in text) {
            val vector = font.createGlyphVector(context, c.toString())
            val gid = vector.getGlyphCode(0)
            assertEquals(c.toString(), built.textOf(gid))
            assertEquals(built.advanceOf(gid), vector.getGlyphMetrics(0).advanceX.toDouble(), 0.6, "$c")
            val expected = built.outlineOf(gid)?.bounds() ?: continue
            // The JDK gives the box of the points, as KitePath does, with y down.
            val box = vector.getGlyphOutline(0).bounds2D
            val same = abs(expected.minX - box.minX) < 1.5 && abs(expected.maxX - box.maxX) < 1.5 && abs(expected.minY + box.maxY) < 1.5 && abs(expected.maxY + box.minY) < 1.5
            assertTrue(same, "$c: $expected and $box")
        }
    }
}
