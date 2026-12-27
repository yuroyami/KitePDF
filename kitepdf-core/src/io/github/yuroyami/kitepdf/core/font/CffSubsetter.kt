package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitefont.CffSubsetter as Engine

/**
 * Cuts a CFF program down to the glyphs that a document draws, plus `.notdef`. The result is CID-keyed, and
 * the CID of each glyph is its number in the original, so a PDF with an Identity encoding keeps its codes.
 */
public object CffSubsetter {

    public class Subset(public val cff: ByteArray, public val oldToNew: Map<Int, Int>)

    /**
     * Subset [cff] to [usedGids] plus `.notdef`. [unitsPerEm] is the number of font units
     * in an em, such as the `head` value of an OpenType font. A bare CFF program has 1000
     * by default (Adobe Technical Note 5176, Table 9), so the subset records any other
     * value in its `FontMatrix`.
     */
    public fun subset(cff: CffFont, usedGids: Set<Int>, unitsPerEm: Int = 1000): Subset =
        readingCff { Engine.subset(cff.withUnits(unitsPerEm).engine, usedGids).let { Subset(it.cff, it.oldToNew) } }
}
