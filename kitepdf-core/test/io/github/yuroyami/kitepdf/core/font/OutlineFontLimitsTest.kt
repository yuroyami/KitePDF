package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a font cannot hold stays out of its file, so that browsers and readers take the rest (#1412). */
class OutlineFontLimitsTest {

    private fun box(x: Double, y: Double, size: Double) =
        KitePath.Builder().apply { moveTo(x, y); lineTo(x + size, y); lineTo(x + size, y + size); lineTo(x, y + size); close() }.build()

    /** [count] boxes that do not touch, in a square of 1000 units. */
    private fun boxes(count: Int): KitePath = KitePath((0 until count).flatMap { box(it % 200 * 5.0, it / 200 * 5.0, 3.0).segments })

    private fun u16(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

    @Test
    fun a_glyph_that_a_charstring_cannot_hold_is_empty_and_its_neighbours_are_there() {
        val wrong = mapOf(
            "too long" to boxes(20_000),
            "too large" to box(0.0, 0.0, 40_000.0),
            "too far out" to box(-40_000.0, 0.0, 10.0),
            // Each point fits 16 bits, and the step between two does not.
            "too wide" to box(-20_000.0, 0.0, 40_000.0),
            "no number" to box(Double.NaN, 0.0, 10.0),
            "without an end" to box(0.0, Double.NEGATIVE_INFINITY, 10.0),
        )
        for ((what, outline) in wrong) {
            val font = OutlineFont(1000, "Limits")
            val a = font.glyph(box(0.0, 0.0, 500.0), 600.0, "a")
            val bad = font.glyph(outline, 700.0, "b")
            assertTrue(font.holds(a), what)
            assertFalse(font.holds(bad), what)
            assertNotNull(font.outlineOf(bad), "$what: whoever writes the font needs it")
            val file = font.toOpenType()
            val sfnt = TrueTypeFont.parse(file)
            val cff = assertNotNull(FontFile3.cff(file), what)
            assertEquals(500.0, cff.outline(a)?.bounds()?.maxX, what)
            assertTrue(cff.outline(bad)?.segments.orEmpty().isEmpty(), what)
            assertEquals(bad, sfnt.glyphIdForCodePoint('b'.code), what)
            assertEquals(700, sfnt.advanceWidth(bad), what)
            val head = assertNotNull(sfnt.rawTable("head"))
            assertEquals(listOf(0, 0, 500, 500), List(4) { u16(head, 36 + 2 * it).toShort().toInt() }, what)
        }
    }

    @Test
    fun the_longest_and_the_largest_glyph_that_fit_are_held() {
        val font = OutlineFont(1000, "Limits")
        val many = font.glyph(boxes(5000), 600.0, "a")
        val large = font.glyph(box(-16_383.0, 0.0, 32_767.0), 600.0, "b")
        assertTrue(font.holds(many) && font.holds(large) && font.holds(font.glyph(null, 250.0, " ")))
        val cff = CffFont.parse(font.toCff())
        assertEquals(5000, cff.outline(many)!!.segments.count { it is KitePath.Segment.MoveTo })
        val b = cff.outline(large)!!.bounds()!!
        assertTrue(abs(b.minX + 16_383) < 0.01 && abs(b.maxX - 16_384) < 0.01, "$b")
    }

    @Test
    fun a_font_without_glyphs_has_a_second_empty_one_in_its_file() {
        // Browsers refuse a CFF program with .notdef alone.
        val font = OutlineFont(1000, "Limits")
        assertEquals(1, font.glyphCount)
        val file = font.toOpenType()
        assertEquals(2, TrueTypeFont.parse(file).numGlyphs)
        assertEquals(2, FontFile3.cff(file)?.numGlyphs)
        assertEquals(2, CffFont.parse(font.toCff()).numGlyphs)
        font.glyph(null, 250.0, " ")
        assertEquals(2, TrueTypeFont.parse(font.toOpenType()).numGlyphs)
    }

    @Test
    fun numbers_that_are_none_do_not_stop_a_run_or_move_the_rest_of_it() {
        val serif = FontSpec(KiteFontFamily.Serif, bold = false, italic = false, name = "Some Serif")
        fun glyph(text: String, advance: Double, adjust: Double = 0.0, x: Double = 0.0) =
            TextGlyph(0, 1, 1, text, advance, box(0.0, 0.0, 500.0), isWordSpace = false, xOffset = x, yOffset = 0.0, advanceAdjust = adjust)
        val fonts = OutlineFonts()
        val run = assertNotNull(fonts.place(
            listOf(glyph("a", 500.0), glyph("b", Double.NaN), glyph("c", 500.0, adjust = Double.NaN), glyph("d", Double.POSITIVE_INFINITY, x = Double.NaN), glyph("e", 500.0)),
            10.0, 1000, true, serif, KiteMatrix.IDENTITY,
        ))
        assertEquals(listOf(0.0, 5.0, 5.0, 10.0, 10.0), run.glyphs.map { it.x })
        assertEquals(0.0, run.font.advanceOf(run.glyphs[1].gid))
        assertEquals(500, TrueTypeFont.parse(run.font.toOpenType()).advanceWidth(run.glyphs[4].gid))
        assertNull(fonts.place(listOf(glyph("a", 500.0)), Double.POSITIVE_INFINITY, 1000, true, serif, KiteMatrix.IDENTITY))
    }
}
