package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitefont.Gdef
import io.github.yuroyami.kitefont.KernTable
import io.github.yuroyami.kitefont.GsubGlyph as EngineGlyph

/**
 * Where the glyphs of a run go: the GPOS table of a font (OpenType 1.9, "GPOS: Glyph Positioning
 * Table") and, in a font without a `kern` feature, its `kern` table. KiteFont applies the lookups as
 * HarfBuzz does: kerning, marks on their letters (#1128), the attachment that joins an Urdu Nastaliq
 * word on its slope, and the contextual rules that move those letters before it (#877, #1117).
 *
 * This class adds the `kern` table, the advances that marks lose, and text of no known script.
 */
public class OpenTypePositioning private constructor(private val gpos: GposTable?, private val gdef: Gdef, private val kern: KernTable?) {
    /** The features that a text of one script and language takes. [pairTable] when the `kern` table kerns it, as it does where GPOS has no `kern` feature for the text. */
    public class Plan internal constructor(internal val gpos: GposTable.Plan?, internal val vertical: Boolean, internal val pairTable: Boolean)

    /**
     * One glyph of a run before it is placed: its `hmtx` [advance] in font units, and what GSUB
     * knows of it. [isMark] says that its character is a combining mark, for a font whose GDEF
     * classes no glyph. [components] and [component] are those of [GsubGlyph]. [ignorable] is a
     * default ignorable character that nothing replaced: it takes no advance.
     */
    public class Glyph(
        public val gid: Int, public val advance: Int, public val isMark: Boolean = false,
        public val components: Int = 1, public val component: Int = 0, public val ignorable: Boolean = false,
    )

    /**
     * When the marks of a run lose their advance, as HarfBuzz's `zero_width_marks` of a shaper has
     * it: never for the Indic, Khmer and Hangul shapers, before the lookups for the Myanmar
     * and Universal shapers, and after them for the rest.
     */
    public enum class MarkAdvance { KEPT, ZERO_BEFORE, ZERO_AFTER }

    /**
     * Where [position] puts each glyph of a run, in font units and in the run's logical order: the
     * offsets of its drawing from the pen, and the advance that moves the pen past it.
     */
    public class Placement(public val xOffset: IntArray, public val yOffset: IntArray, public val xAdvance: IntArray)

    private val everyFeature: Plan by lazy { plan(null, null) }

    /**
     * The plan for [script], an OpenType script tag such as `arab`, and [language], an OpenType
     * language system tag or a BCP 47 tag. A font with no language system for either, or a null
     * [script], takes the lookups of those features in every language system.
     */
    public fun plan(script: String?, language: String?): Plan = plan(script, language, vertical = false)

    /** The plan for a run that goes down the page when [vertical]: its marks attach, and its pairs do not kern. */
    public fun plan(script: String?, language: String?, vertical: Boolean): Plan {
        val chosen = gpos?.plan(script, language)
        return Plan(chosen, vertical, pairTable = kern != null && !vertical && chosen?.has("kern") != true)
    }

    /** Whether [plan] has any lookup to apply, so a caller can skip a run that nothing moves. */
    public fun moves(plan: Plan?): Boolean = (plan ?: everyFeature).let { p ->
        p.pairTable || (if (p.vertical) GposTable.MARK_FEATURES else GposTable.FEATURES).any { p.gpos?.has(it) == true }
    }

    /**
     * Places the glyphs [gids] of one run, in logical order, whose `hmtx` advances are [advances].
     * [rightToLeft] is the run's direction, which decides the side a cursive attachment adjusts.
     * The marks keep their advances.
     */
    public fun position(gids: IntArray, advances: IntArray, rightToLeft: Boolean, plan: Plan? = null): Placement =
        position(List(gids.size) { Glyph(gids[it], advances[it]) }, rightToLeft, plan, MarkAdvance.KEPT)

    /** Places the [glyphs] of one run, in logical order, whose marks lose their advance as [marks] says. */
    public fun position(glyphs: List<Glyph>, rightToLeft: Boolean, plan: Plan?, marks: MarkAdvance): Placement {
        val chosen = plan ?: everyFeature
        val run = engineGlyphs(glyphs)
        val classes = IntArray(run.size) { gdef.classOf(run[it]) }
        val at = Placement(IntArray(run.size), IntArray(run.size), IntArray(run.size) { glyphs[it].advance })
        fun zeroMarks() {
            for (i in run.indices) {
                if (classes[i] != Gdef.MARK) continue
                // In a font without GPOS a mark drew itself in its own cell, so left to right it moves back over the letter.
                if (gpos == null && !rightToLeft) at.xOffset[i] -= at.xAdvance[i]
                at.xAdvance[i] = 0
            }
        }
        fun finish() {
            if (chosen.pairTable && kern != null) pairTable(glyphs, classes, at.xAdvance, kern, rightToLeft)
            if (marks == MarkAdvance.ZERO_AFTER) zeroMarks()
            for (i in glyphs.indices) if (glyphs[i].ignorable) at.xAdvance[i] = 0
        }
        if (marks == MarkAdvance.ZERO_BEFORE) zeroMarks()
        when {
            chosen.gpos == null -> finish()
            chosen.vertical -> { finish(); attachMarks(chosen.gpos, run, at, rightToLeft) }
            else -> chosen.gpos.position(run, at, rightToLeft, vertical = false, ::finish)
        }
        return at
    }

    /**
     * The marks of a column whose places count from a pen that goes to the side, as the caller of [plan] places them.
     * KiteFont counts them from a pen that goes down. With no advance, that leaves the offset from the letter, and an
     * advance of 1 for each glyph tells how far back the letter stands.
     */
    private fun attachMarks(gpos: GposTable.Plan, run: List<EngineGlyph>, at: Placement, rightToLeft: Boolean) {
        fun placed(advance: Int) = Placement(IntArray(run.size), IntArray(run.size), IntArray(run.size) { advance })
            .also { gpos.position(run, it, rightToLeft, vertical = true) {} }
        val offsets = placed(0)
        val counted = placed(1)
        val pen = IntArray(run.size + 1)
        for (i in run.indices) pen[i + 1] = pen[i] + at.xAdvance[i]
        for (i in run.indices) {
            val letter = i - (counted.yOffset[i] - offsets.yOffset[i])
            if (letter == i || letter !in run.indices) continue
            at.xOffset[i] = offsets.xOffset[i] + if (rightToLeft) pen[i + 1] - pen[letter + 1] else pen[letter] - pen[i]
            at.yOffset[i] = offsets.yOffset[i]
        }
    }

    /** [glyphs] as KiteFont takes them, each mark on its letter of the ligature before it. */
    private fun engineGlyphs(glyphs: List<Glyph>): List<EngineGlyph> {
        var id = 0
        var onLigature = false
        var part = 0
        return glyphs.mapIndexed { i, g ->
            EngineGlyph(g.gid, i, isMark = g.isMark, ignorable = if (g.ignorable) EngineGlyph.Ignorable.OTHER else null).also { e ->
                val mark = gdef.classOf(e) == Gdef.MARK
                when {
                    // A mark on no letter ends the marks of the ligature. The numbers after it count the parts of a mark
                    // that a multiple substitution split, and such parts attach as free marks do (#1474).
                    mark && g.component == 0 -> if (!g.ignorable) onLigature = false
                    // A ligature of marks alone stays on the letter of its first mark.
                    mark -> if (onLigature) e.setLigatureComponent(id, g.component)
                    g.components > 1 -> { e.setLigature(++id, g.components); onLigature = true; part = 0 }
                    g.ignorable -> {}
                    else -> {
                        onLigature = false
                        // The first part has no number of its own, and marks go on it.
                        val next = glyphs.getOrNull(i + 1)
                        if (g.component == 0 && next?.component == 1 && next.components == 1 && !next.isMark) {
                            e.setLigature(++id, 1)
                            e.multiplied = true
                        }
                        // A part of a multiple substitution: the parts of one letter share a number.
                        if (g.component > 0) {
                            if (g.component != part + 1 || id == 0) id++
                            e.setLigatureComponent(id, g.component)
                            e.multiplied = true
                        }
                        part = g.component
                    }
                }
            }
        }
    }

    /** Kerns the pairs of the `kern` table past the marks between them; the pairs of right-to-left text are listed as they stand on the line. */
    private fun pairTable(glyphs: List<Glyph>, classes: IntArray, advances: IntArray, kern: KernTable, rightToLeft: Boolean) {
        var left = -1
        for (i in glyphs.indices) {
            if (classes[i] == Gdef.MARK || glyphs[i].ignorable) continue
            if (left >= 0) {
                if (rightToLeft) advances[i] += kern.between(glyphs[i].gid, glyphs[left].gid)
                else advances[left] += kern.between(glyphs[left].gid, glyphs[i].gid)
            }
            left = i
        }
    }

    public companion object {
        /** The positioning of a font with neither GPOS nor `kern`: its marks still take no advance. */
        public val NONE: OpenTypePositioning = OpenTypePositioning(null, Gdef.NONE, null)

        /**
         * The positioning lookups of [gpos], with the glyph classes, mark classes and mark sets of
         * [gdef] for the lookup flags, or null when the table has none in the features that apply.
         */
        public fun from(gpos: ByteArray?, gdef: ByteArray? = null): OpenTypePositioning? = from(gpos, gdef, null).takeIf { it.moves(null) }

        /** The positioning of a font by its tables GPOS, GDEF and `kern`, any of which may be missing or damaged. */
        public fun from(gpos: ByteArray?, gdef: ByteArray?, kern: ByteArray?): OpenTypePositioning {
            val classes = Gdef.from(gdef)
            return OpenTypePositioning(GposTable.from(gpos, classes), classes, KernTable.from(kern))
        }
    }
}
