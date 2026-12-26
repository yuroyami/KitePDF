package io.github.yuroyami.kitepdf.core.font

import kotlin.test.Test
import kotlin.test.assertEquals

/** A format 4 table whose last segment ends below 0xFFFF, as the fonts of the Annotated OpenType tests have (#1116). */
class CmapFormat4Test {

    private fun u16(vararg values: Int) = ByteArray(values.size * 2) { i -> (values[i / 2] shr (if (i % 2 == 0) 8 else 0)).toByte() }

    @Test
    fun a_character_past_the_last_segment_has_no_glyph() {
        // One (3,1) subtable at offset 12 with the segment 0xC8 to 0xD2 and a delta of 56.
        val table = u16(0, 1, 3, 1, 0, 12) + u16(4, 24, 0, 2, 0, 0, 0, 0xD2, 0, 0xC8, 56, 0)
        val cmap = TtfCMap.parse(TtfReader(table), Table("cmap", 0, table.size))
        assertEquals(listOf(0, 256, 266, 0, 0), listOf(0xC7, 0xC8, 0xD2, 0xD3, 0xFFFF).map { cmap.glyphIdFor(it) })
    }
}
