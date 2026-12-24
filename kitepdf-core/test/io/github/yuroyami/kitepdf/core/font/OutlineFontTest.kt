package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The font that a canvas builds from the outlines it is given (#1373). */
class OutlineFontTest {

    private val serif = FontSpec(KiteFontFamily.Serif, bold = false, italic = false, name = "ABCDEF+Some Serif")

    private fun box(x: Double, y: Double, size: Double) =
        KitePath.Builder().apply { moveTo(x, y); lineTo(x + size, y); lineTo(x + size, y + size); lineTo(x, y + size); close() }.build()

    /** The corners and control points of a path as cubics, which two paths that draw the same share. */
    private fun points(path: KitePath?): List<Double> {
        val out = ArrayList<Double>()
        var x = 0.0
        var y = 0.0
        for (s in path?.segments.orEmpty()) when (s) {
            is KitePath.Segment.MoveTo -> { out += listOf(s.x, s.y); x = s.x; y = s.y }
            is KitePath.Segment.LineTo -> { out += listOf(s.x, s.y); x = s.x; y = s.y }
            is KitePath.Segment.QuadTo -> {
                out += listOf(x + 2 * (s.x1 - x) / 3, y + 2 * (s.y1 - y) / 3, s.x2 + 2 * (s.x1 - s.x2) / 3, s.y2 + 2 * (s.y1 - s.y2) / 3, s.x2, s.y2)
                x = s.x2; y = s.y2
            }
            is KitePath.Segment.CurveTo -> { out += listOf(s.x1, s.y1, s.x2, s.y2, s.x3, s.y3); x = s.x3; y = s.y3 }
            KitePath.Segment.Close -> {}
        }
        return out
    }

    private fun assertSameShape(expected: KitePath?, actual: KitePath?, what: String) {
        val e = points(expected)
        val a = points(actual)
        // A reader may close a contour with the line that the outline left to the close.
        assertTrue(a.size >= e.size, "$what: ${a.size} numbers for ${e.size}")
        for (i in 0 until minOf(e.size, 8)) assertTrue(abs(e[i] - a[i]) < 0.01, "$what: number $i is ${a[i]}, not ${e[i]}")
        val be = expected?.bounds()
        val ba = actual?.bounds()
        if (be == null || ba == null) return assertEquals(be, ba, what)
        for ((x, y) in listOf(be.minX to ba.minX, be.minY to ba.minY, be.maxX to ba.maxX, be.maxY to ba.maxY)) assertTrue(abs(x - y) < 0.01, "$what: $be and $ba")
    }

    @Test
    fun a_font_of_the_standard_faces_reads_back_with_the_same_glyphs() {
        val font = OutlineFont(1000, "Kite Serif")
        val text = "The quick brown fox, 0123456789 \u00E9\u00DF\u20AC"
        val gids = text.map { c -> font.glyph(standardFaceOutline(c.toString(), serif), 250.0 + c.code % 7 * 100, c.toString()) }
        val file = font.toOpenType()
        val sfnt = TrueTypeFont.parse(file)
        val cff = assertNotNull(FontFile3.cff(file))
        val bare = CffFont.parse(font.toCff())
        assertEquals(1000, sfnt.unitsPerEm)
        assertEquals(font.glyphCount, cff.numGlyphs)
        for ((i, c) in text.withIndex()) {
            val gid = gids[i]
            assertEquals(gid, sfnt.glyphIdForCodePoint(c.code), "$c")
            assertEquals(font.advanceOf(gid).toInt(), sfnt.advanceWidth(gid), "$c")
            assertEquals(font.advanceOf(gid), bare.glyphSpaceAdvance(gid), "$c in the CFF program")
            assertSameShape(font.outlineOf(gid), cff.outline(gid), "$c")
            assertSameShape(font.outlineOf(gid), bare.outline(gid), "$c in the CFF program")
        }
        assertEquals(text.toSet().size + 1, font.glyphCount)
    }

    @Test
    fun quadratic_outlines_and_other_sizes_of_the_em_keep_their_shape() {
        val quad = KitePath(listOf(
            KitePath.Segment.MoveTo(100.0, 0.0), KitePath.Segment.QuadTo(1000.0, 50.5, 1900.0, 0.0), KitePath.Segment.LineTo(1000.0, 1500.25), KitePath.Segment.Close,
        ))
        val font = OutlineFont(2048, "Q")
        val gid = font.glyph(quad, 976.5625, "q")
        val file = font.toOpenType()
        assertEquals(2048, TrueTypeFont.parse(file).unitsPerEm)
        assertEquals(2000, TrueTypeFont.parse(file).advanceWidth(gid))
        assertSameShape(quad, FontFile3.cff(file)!!.outline(gid), "q")
        // On its own, the program says its size of the em itself.
        val alone = CffFont.parse(font.toCff())
        val glyphSpace = alone.glyphSpaceOutline(gid)!!.bounds()!!
        assertTrue(abs(glyphSpace.maxX - 1900 * 1000.0 / 2048) < 0.05, "$glyphSpace")
        assertTrue(abs(alone.glyphSpaceAdvance(gid)!! - 976.5625) < 0.5)
    }

    @Test
    fun a_contour_that_goes_on_after_its_close_starts_where_it_began() {
        val p = KitePath(listOf(
            KitePath.Segment.MoveTo(10.0, 10.0), KitePath.Segment.LineTo(50.0, 10.0), KitePath.Segment.LineTo(50.0, 50.0), KitePath.Segment.Close,
            KitePath.Segment.LineTo(10.0, 90.0), KitePath.Segment.LineTo(30.0, 90.0), KitePath.Segment.Close,
        ))
        val font = OutlineFont(1000, "C")
        val outline = CffFont.parse(font.apply { glyph(p, 100.0, "c") }.toCff()).outline(1)!!
        val moves = outline.segments.filterIsInstance<KitePath.Segment.MoveTo>()
        assertEquals(listOf(10.0 to 10.0, 10.0 to 10.0), moves.map { it.x to it.y })
    }

    @Test
    fun one_shape_of_one_letter_is_one_glyph() {
        val font = OutlineFont(1000, "D")
        val a = font.glyph(box(0.0, 0.0, 10.0), 500.0, "a")
        assertEquals(a, font.glyph(box(0.0, 0.0, 10.0), 500.0, "a"), "an equal outline")
        val other = font.glyph(box(0.0, 0.0, 20.0), 500.0, "a")
        assertNotEquals(a, other)
        assertNotEquals(a, font.glyph(box(0.0, 0.0, 10.0), 500.0, "b"), "the same shape for another letter")
        val space = font.glyph(null, 250.0, " ")
        assertEquals(space, font.glyph(KitePath(emptyList()), 250.0, " "))
        assertNull(font.outlineOf(space))
        assertEquals("a".single().code, font.codePointOf(a))
        assertEquals(0xE000, font.codePointOf(other), "the second shape of a letter")
        assertEquals(0xE001, font.codePointOf(font.glyph(box(1.0, 1.0, 5.0), 500.0, "ffi")))
        assertEquals("ffi", font.textOf(font.glyph(box(1.0, 1.0, 5.0), 500.0, "ffi")))
    }

    @Test
    fun characters_past_the_first_plane_are_mapped() {
        val font = OutlineFont(1000, "E")
        val smile = charArrayOf(0xD83D.toChar(), 0xDE00.toChar()).concatToString()
        val a = font.glyph(box(0.0, 0.0, 10.0), 500.0, "a")
        val gid = font.glyph(box(0.0, 0.0, 30.0), 1000.0, smile)
        val sfnt = TrueTypeFont.parse(font.toOpenType())
        assertEquals(gid, sfnt.glyphIdForCodePoint(0x1F600))
        assertEquals(a, sfnt.glyphIdForCodePoint('a'.code))
        assertEquals(0, sfnt.glyphIdForCodePoint('b'.code))
    }

    @Test
    fun a_font_with_no_glyphs_and_one_with_thousands_are_fonts() {
        assertEquals(0, TrueTypeFont.parse(OutlineFont(1000, "").toOpenType()).glyphIdForCodePoint(65))
        val font = OutlineFont(1000, "Many")
        // Every other code point, so that each is a segment of its own and format 4 cannot hold them all.
        for (i in 0 until 9000) font.glyph(box(0.0, 0.0, 1.0 + i), 1000.0, (0x3000 + 2 * i).toChar().toString())
        val sfnt = TrueTypeFont.parse(font.toOpenType())
        for (i in listOf(0, 1, 8000, 8189, 8190, 8999)) assertEquals(i + 1, sfnt.glyphIdForCodePoint(0x3000 + 2 * i), "$i")
    }

    @Test
    fun equal_glyphs_give_equal_bytes() {
        fun build() = OutlineFont(1000, "Same", bold = true).apply { glyph(box(0.0, 0.0, 10.0), 500.0, "a") }
        assertContentEquals(build().toOpenType(), build().toOpenType())
        assertEquals("Same-Bold", build().postScriptName)
        assertFailsWith<IllegalArgumentException> { OutlineFont(8, "x") }
    }

    private fun glyph(text: String, outline: KitePath?, advance: Double, adjust: Double = 0.0, xOffset: Double = 0.0, yOffset: Double = 0.0) = TextGlyph(
        0, 1, 1, text, advance, outline, isWordSpace = text == " ", xOffset = xOffset, yOffset = yOffset, advanceAdjust = adjust,
    )

    @Test
    fun a_run_is_placed_by_the_rules_of_the_canvas() {
        val fonts = OutlineFonts()
        val m = KiteMatrix(1.0, 0.0, 0.0, -1.0, 72.0, 100.0)
        val run = fonts.place(
            listOf(glyph("a", box(0.0, 0.0, 900.0), 500.0, adjust = 0.5), glyph("\u0301", box(0.0, 0.0, 100.0), 0.0, xOffset = -200.0, yOffset = 1000.0), glyph(" ", null, 250.0)),
            fontSize = 10.0, unitsPerEm = 2000, hasOutlines = true, fontSpec = serif, textToDevice = m,
        )!!
        assertEquals(listOf(0.0, 4.5, 5.5), run.glyphs.map { it.x })
        assertEquals(listOf(0.0, 5.0, 0.0), run.glyphs.map { it.y })
        assertEquals(listOf(5.5, 0.0, 2.5), run.glyphs.map { it.advance })
        assertEquals("a\u0301 ", run.text)
        assertEquals("Some Serif", run.font.name)
        assertEquals(2000, run.font.unitsPerEm)
        assertSame(run.font, fonts.place(listOf(glyph("a", box(0.0, 0.0, 900.0), 500.0)), 8.0, 2000, true, serif, m)!!.font)
        assertEquals(1, fonts.fonts.size)
        assertNull(fonts.place(emptyList(), 10.0, 1000, true, serif, m))
        assertNull(fonts.place(listOf(glyph("a", null, 500.0)), 0.0, 1000, true, serif, m))
    }

    @Test
    fun a_negative_size_turns_the_run() {
        val m = KiteMatrix(1.0, 0.0, 0.0, 1.0, 5.0, 5.0)
        val run = OutlineFonts().place(listOf(glyph("a", box(0.0, 0.0, 900.0), 500.0), glyph("b", box(0.0, 0.0, 800.0), 500.0)), -10.0, 1000, true, serif, m)!!
        assertEquals(10.0, run.fontSize)
        // The second glyph starts at -5 in the run's own space, so at x = 0 on the canvas, and is upside down.
        val b = run.glyphs[1]
        assertEquals(0.0, run.textToDevice.transformX(b.x, b.y))
        assertEquals(5.0, run.textToDevice.transformY(b.x, b.y))
        assertEquals(-1.0, run.textToDevice.d)
    }

    @Test
    fun host_text_takes_the_outlines_it_can_get() {
        val asked = ArrayList<String>()
        val fonts = OutlineFonts { text, _ -> asked += text; if (text == "x") box(0.0, 0.0, 77.0) else null }
        val run = fonts.place(listOf("x", "y", " ", "\u0E01").map { glyph(it, null, 500.0) }, 10.0, 2048, false, serif, KiteMatrix.IDENTITY)!!
        assertEquals(1000, run.font.unitsPerEm)
        assertEquals(77.0, run.font.outlineOf(run.glyphs[0].gid)!!.bounds()!!.maxX)
        assertNotNull(run.font.outlineOf(run.glyphs[1].gid), "from the bundled face")
        assertNull(run.font.outlineOf(run.glyphs[2].gid))
        assertNull(run.font.outlineOf(run.glyphs[3].gid), "no face has it, and its text stays")
        assertEquals("xy \u0E01", run.text)
        fonts.place(listOf(glyph("x", null, 500.0)), 10.0, 2048, false, serif, KiteMatrix.IDENTITY)
        assertEquals(listOf("x", "y", "\u0E01"), asked, "each character is asked for once")
    }
}
