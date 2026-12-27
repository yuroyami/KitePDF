package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitefont.Gdef
import io.github.yuroyami.kitefont.GsubGlyph
import io.github.yuroyami.kitefont.OpenTypeGpos

/**
 * Where one mark goes on one glyph, by the GPOS lookups that place marks: on a letter (type 4), on a letter of a
 * ligature (type 5) and on another mark (type 6). The offsets are in font design units, from the origin of the
 * glyph below, and the caller applies them without touching the pen. [OpenTypePositioning] places a whole run.
 *
 * A [Plan] picks the lookups of the text's script and language (#915). Without a plan every lookup counts.
 */
public class OpenTypeMarks private constructor(private val gpos: OpenTypeGpos, private val gdef: Gdef) {
    /** Whether GDEF classes [gid] as a mark (class 3), so it is not the base of the marks after it (#877). */
    public fun isMark(gid: Int): Boolean = gdef.classOf(GsubGlyph(gid, 0)) == Gdef.MARK

    /** The script and the language of a text. */
    public class Plan internal constructor(internal val script: String?, internal val language: String?)

    /**
     * The plan for [script], an OpenType script tag such as `latn`, and [language], an OpenType
     * language system tag such as `VIT `, or a BCP 47 tag such as `vi`, which [OpenTypeLanguage]
     * maps. The default language system of the script stands for a language the font lacks, and
     * `DFLT` for a script it lacks.
     */
    public fun plan(script: String?, language: String?): Plan =
        Plan(script ?: "DFLT", language?.let { if (it.length == 4 && it.any { c -> c.isUpperCase() }) it else OpenTypeLanguage.tagOf(it) })

    private fun OpenTypeGpos.Offset.toPair() = x.toDouble() to y.toDouble()

    /** Attachment offset (font units) placing [markGid] on [baseGid], or null. */
    public fun offset(baseGid: Int, markGid: Int, plan: Plan? = null): Pair<Double, Double>? =
        gpos.baseOffset(baseGid, markGid, plan?.script, plan?.language)?.toPair()

    /**
     * Offset placing [markGid] on top of [belowGid], another mark, relative to
     * that mark's own drawn origin. This is what stacks diacritics.
     */
    public fun stackOffset(belowGid: Int, markGid: Int): Pair<Double, Double>? = gpos.stackOffset(belowGid, markGid)?.toPair()

    /**
     * The mark-to-mark offset of [markGid] and the index in [below] of the mark it goes on: [below]
     * holds the marks before it since the base, the nearest first.
     */
    public fun stackOffset(below: IntArray, markGid: Int, plan: Plan?): Pair<Pair<Double, Double>, Int>? {
        for ((at, gid) in below.withIndex()) gpos.stackOffset(gid, markGid, plan?.script, plan?.language)?.let { return it.toPair() to at }
        return null
    }

    /** Offset placing [markGid] on [component] of the ligature [ligGid], counted from 0, or null. */
    public fun ligatureOffset(ligGid: Int, markGid: Int, component: Int, plan: Plan? = null): Pair<Double, Double>? =
        gpos.ligatureOffset(ligGid, markGid, component.coerceIn(0, 0xFFFE) + 1, plan?.script, plan?.language)?.toPair()

    public companion object {
        /** The marks of [gpos], with the mark classes and mark sets of [gdef] for the lookup flags, or null when it places none. */
        public fun from(gpos: ByteArray?, gdef: ByteArray? = null): OpenTypeMarks? {
            val classes = Gdef.from(gdef)
            val table = GposTable.from(gpos, classes) ?: return null
            return if (table.placesMarks) OpenTypeMarks(table.engine, classes) else null
        }
    }
}
