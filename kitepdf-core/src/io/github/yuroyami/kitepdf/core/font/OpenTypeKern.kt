package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitefont.Gdef
import io.github.yuroyami.kitefont.KernTable
import io.github.yuroyami.kitefont.OpenTypeGpos

/**
 * Horizontal kerning for an SFNT font, from either the legacy `kern` table
 * (format 0) or OpenType `GPOS` pair adjustment (lookup type 2, the `kern` and
 * `dist` features). Returns the x-advance adjustment between two glyphs in font
 * design units. Callers normalise to 1/1000 em like every other advance.
 *
 * This reads one pair on its own. [OpenTypePositioning] places a whole run, with the
 * lookup flags, the placements and the second values that a pair can have.
 */
public class OpenTypeKern private constructor(private val table: KernTable?, private val gpos: OpenTypeGpos?) {
    /** Kerning adjustment (font units) applied to [left]'s advance before [right]. The values of the GPOS lookups add up (#1125). */
    public fun between(left: Int, right: Int): Int = table?.between(left, right)?.takeIf { it != 0 } ?: gpos?.kerning(left, right) ?: 0

    public val isEmpty: Boolean get() = table == null && gpos == null

    public companion object {
        public fun from(kernTable: ByteArray?, gposTable: ByteArray?): OpenTypeKern? {
            val table = KernTable.from(kernTable)
            val gpos = GposTable.from(gposTable, Gdef.NONE)?.takeIf { t -> t.plan(null, null).let { it.has("kern") || it.has("dist") } }
            return if (table == null && gpos == null) null else OpenTypeKern(table, gpos?.engine)
        }
    }
}
