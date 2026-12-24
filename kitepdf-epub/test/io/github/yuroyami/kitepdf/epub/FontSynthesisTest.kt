package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.epub.css.FontSynthesis
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Bold and oblique text in a family that has no such face (CSS Fonts 4, 2.8; #1185). */
class FontSynthesisTest {

    private val regular = "@font-face{font-family:F;src:url(f.ttf)}"
    private val bold = "@font-face{font-family:F;font-weight:bold;src:url(f.ttf)}"
    private val italic = "@font-face{font-family:F;font-style:italic;src:url(f.ttf)}"

    /** The glyph of "a" in the text style [css]; in the font it is the box from 50 to 450, 500 high. */
    private fun glyph(faces: String, css: String): TextGlyph {
        val doc = EpubDocument.open(
            EpubFixtures.epub("<style>$faces p{font-family:F;$css}</style><p>a</p>", listOf("OEBPS/f.ttf" to ShapingFonts.plain)),
        )
        return RecordingCanvas().also { doc.pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls
            .filterIsInstance<RecordingCanvas.Call.Glyphs>().single().glyphs.single()
    }

    private fun corners(path: KitePath?): List<Pair<Double, Double>> = path!!.segments.mapNotNull { s ->
        when (s) {
            is KitePath.Segment.MoveTo -> s.x to s.y
            is KitePath.Segment.LineTo -> s.x to s.y
            else -> null
        }
    }.distinct()

    private fun assertBox(left: Double, bottom: Double, right: Double, top: Double, slant: Double, g: TextGlyph) {
        val expected = listOf(left to bottom, left to top, right to top, right to bottom).map { (x, y) -> x + slant * y to y }
        val actual = corners(g.outline)
        assertEquals(4, actual.size, "$actual")
        for ((x, y) in expected) assertTrue(actual.any { abs(it.first - x) < 0.01 && abs(it.second - y) < 0.01 }, "$x $y in $actual")
        assertEquals(500.0, g.advanceWidth, "the letter takes the room it took")
    }

    private val half = 1000.0 / 48

    @Test
    fun a_family_with_one_face_gets_the_others_from_it() {
        assertBox(50.0, 0.0, 450.0, 500.0, 0.0, glyph(regular, ""))
        assertBox(50 - half, -half, 450 + half, 500 + half, 0.0, glyph(regular, "font-weight:bold"))
        assertBox(50.0, 0.0, 450.0, 500.0, 0.25, glyph(regular, "font-style:italic"))
        assertBox(50 - half, -half, 450 + half, 500 + half, 0.25, glyph(regular, "font-weight:bold;font-style:italic"))
        assertBox(50.0, 0.0, 450.0, 500.0, 0.0, glyph(regular, "font-weight:500"))
    }

    @Test
    fun a_face_that_is_bold_or_italic_stays_as_it_is() {
        assertBox(50.0, 0.0, 450.0, 500.0, 0.0, glyph(regular + bold, "font-weight:bold"))
        assertBox(50.0, 0.0, 450.0, 500.0, 0.25, glyph(regular + bold, "font-weight:bold;font-style:italic"))
        assertBox(50.0, 0.0, 450.0, 500.0, 0.0, glyph(regular + italic, "font-style:italic"))
        assertBox(50 - half, -half, 450 + half, 500 + half, 0.0, glyph(regular + italic, "font-style:italic;font-weight:bold"))
    }

    @Test
    fun the_book_can_turn_it_off() {
        val both = "font-weight:bold;font-style:italic;"
        for (off in listOf("font-synthesis:none", "font-synthesis-weight:none;font-synthesis-style:none", "font-synthesis:small-caps")) {
            assertBox(50.0, 0.0, 450.0, 500.0, 0.0, glyph(regular, both + off))
        }
        assertBox(50.0, 0.0, 450.0, 500.0, 0.25, glyph(regular, both + "font-synthesis:style"))
        assertBox(50 - half, -half, 450 + half, 500 + half, 0.0, glyph(regular, both + "font-synthesis-style:none"))
        assertBox(50 - half, -half, 450 + half, 500 + half, 0.25, glyph(regular, both + "font-synthesis:nonsense"))
    }

    @Test
    fun the_value_is_a_set_of_words() {
        assertEquals(FontSynthesis.ALL, FontSynthesis.of("weight  style small-caps"))
        assertEquals(FontSynthesis(weight = true, style = false, smallCaps = false), FontSynthesis.of("Weight"))
        for (wrong in listOf("", "none weight", "weight weight", "bold")) assertNull(FontSynthesis.of(wrong), wrong)
    }

    @Test
    fun a_counter_narrows_when_the_stem_grows() {
        // An O of straight lines: clockwise outside, anticlockwise inside, each contour closed by a repeated point.
        val o = KitePath.Builder().apply {
            moveTo(0.0, 0.0); lineTo(0.0, 480.0); lineTo(480.0, 480.0); lineTo(480.0, 0.0); lineTo(0.0, 0.0); close()
            moveTo(96.0, 96.0); lineTo(384.0, 96.0); lineTo(384.0, 384.0); lineTo(96.0, 384.0); lineTo(96.0, 96.0); close()
        }.build()
        val thick = corners(SyntheticOutline.of(o, 960, bold = true, oblique = false))
        val xs = thick.map { it.first }.distinct().sorted()
        assertEquals(listOf(-20.0, 116.0, 364.0, 500.0), xs)
        // The same outline wound the other way grows as well.
        val reversed = KitePath.Builder().apply { moveTo(0.0, 0.0); lineTo(480.0, 0.0); lineTo(480.0, 480.0); lineTo(0.0, 480.0); close() }.build()
        assertEquals(listOf(-20.0, 500.0), corners(SyntheticOutline.of(reversed, 960, bold = true, oblique = false)).map { it.first }.distinct().sorted())
    }
}
