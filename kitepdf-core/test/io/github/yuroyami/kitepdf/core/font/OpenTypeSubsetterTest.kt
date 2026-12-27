package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitecanvas.vector.KitePath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OpenTypeSubsetterTest {

    private fun box(size: Double) = KitePath.Builder().apply { rectangle(10.0, 0.0, size, size) }.build()

    /** A font of 60 letters, where the box of each has its own size, and one letter past the first plane. */
    private fun source(): TrueTypeFont {
        val font = OutlineFont(1000, "Boxes")
        for (i in 0 until 60) font.glyph(box(100.0 + i), 500.0 + i, ('A' + i).toString())
        font.glyph(box(700.0), 900.0, "\uD83D\uDE00")
        return TrueTypeFont.parse(font.toOpenType())
    }

    @Test
    fun a_font_without_outlines_gives_empty_glyphs() {
        val font = TrueTypeFont.parse(TestSfnt.bitmaps())
        for (bytes in listOf(OpenTypeSubsetter.subset(font, setOf(1), mapOf(0x1F600 to 1)).fontBytes, TrueTypeSubsetter.subset(font, setOf(1)).fontBytes)) {
            val cut = TrueTypeFont.parse(bytes)
            assertEquals(2, cut.numGlyphs)
            assertEquals(500, cut.advanceWidth(1))
            assertEquals(null, cut.outlinePath(1))
        }
    }

    @Test
    fun keeps_the_shape_the_advance_and_the_character_of_each_glyph() {
        val font = source()
        val codes = listOf('C'.code, 'z'.code, 0x1F600).associateWith { font.glyphIdForCodePoint(it) }
        val subset = OpenTypeSubsetter.subset(font, emptySet(), codes)
        val cut = TrueTypeFont.parse(subset.fontBytes)
        assertEquals(4, cut.numGlyphs)
        val outlines = CffFont.parse(assertNotNull(cut.rawTable("CFF ")))
        val before = CffFont.parse(assertNotNull(font.rawTable("CFF ")))
        for ((code, old) in codes) {
            val gid = cut.glyphIdForCodePoint(code)
            assertEquals(subset.oldToNew[old], gid)
            assertEquals(font.advanceWidth(old), cut.advanceWidth(gid))
            assertEquals(before.outline(old), outlines.outline(gid))
        }
        assertEquals(0, cut.glyphIdForCodePoint('A'.code))
    }

    @Test
    fun glyphs_without_a_character_are_kept_too_and_the_same_input_gives_the_same_bytes() {
        val font = source()
        val one = OpenTypeSubsetter.subset(font, setOf(7, 9), emptyMap())
        assertEquals(setOf(0, 7, 9), one.oldToNew.keys)
        assertTrue(one.fontBytes.contentEquals(OpenTypeSubsetter.subset(font, setOf(9, 7), emptyMap()).fontBytes))
        for (table in listOf("cmap", "head", "hhea", "hmtx", "maxp", "name", "OS/2", "post")) assertNotNull(TrueTypeFont.parse(one.fontBytes).rawTable(table), table)
    }
}
