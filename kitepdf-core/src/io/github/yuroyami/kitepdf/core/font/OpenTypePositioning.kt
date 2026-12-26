package io.github.yuroyami.kitepdf.core.font

/**
 * Where the glyphs of a run go: the GPOS table of a font (OpenType 1.9, "GPOS: Glyph Positioning
 * Table") and, in a font without a `kern` feature, its `kern` table. Every lookup type applies:
 * single adjustment (1), pair adjustment (2), cursive attachment (3), mark to base, to ligature
 * and to mark (4, 5 and 6), contextual and chained contextual positioning (7 and 8), and the
 * extension (9) that stands for one of them. Cursive attachment is what joins the letters of an
 * Urdu Nastaliq word on a slope; the contextual lookups move those letters before it (#877), and
 * they move two points apart that sit under one Hebrew letter (#1117).
 *
 * [position] works as HarfBuzz does for one run of glyphs in logical order:
 *
 *  - the lookups of the `curs`, `kern`, `dist`, `abvm`, `blwm`, `mark` and `mkmk` features of the
 *    text's language system apply in lookup list order, each over the whole run;
 *  - a lookup passes over the glyphs that its flag leaves out, by the glyph classes, the mark
 *    attachment classes and the mark sets of GDEF, and over the default ignorable characters;
 *  - within a lookup the first subtable that covers a glyph applies, though its values are zero,
 *    and the values of the lookups add up (#1125);
 *  - a contextual lookup that matches applies its nested lookups at their sequence indices, and the
 *    next match starts after the input it matched;
 *  - a cursive attachment sets the advance of the two glyphs so that the exit anchor of one meets
 *    the entry anchor of the next, and links the child to its parent: with the `RightToLeft` flag
 *    the earlier glyph hangs on the later one, else the later on the earlier;
 *  - a mark takes no advance (#1128), in the order that [MarkAdvance] names;
 *  - at the end each cursive child's vertical offset adds its parent's, so a chain rises from the
 *    glyph that the attachment leaves on the baseline, and each mark goes with the glyph it sits on
 *    (HarfBuzz's `propagate_attachment_offsets`).
 *
 * Device tables and variation deltas are not read, so the values are those of the default instance.
 */
public class OpenTypePositioning private constructor(
    private val lookups: List<Lookup?>,
    private val scripts: Map<String, Pair<IntArray?, Map<String, IntArray>>>,
    private val features: List<Pair<String, IntArray>>,
    private val glyphClass: Map<Int, Int>,
    private val markAttach: Map<Int, Int>,
    private val markSets: List<Set<Int>>,
    private val kern: OpenTypeKern?,
    private val hasGpos: Boolean,
) {
    /**
     * The lookups that a text of one script and language takes, in lookup list order. [pairTable]
     * when the `kern` table kerns it, as it does where GPOS has no `kern` feature for the text.
     */
    public class Plan internal constructor(internal val lookups: IntArray, internal val pairTable: Boolean = false)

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

    private val everyFeature: Plan by lazy { planOf(features.indices.toList(), vertical = false) }

    private fun planOf(featureIndices: Iterable<Int>, vertical: Boolean): Plan {
        val taken = featureIndices.mapNotNull { features.getOrNull(it) }.filter { it.first in FEATURES && (!vertical || it.first in MARK_FEATURES) }
        val chosen = taken.flatMap { it.second.toList() }.distinct().filter { lookups.getOrNull(it) != null }.sorted().toIntArray()
        return Plan(chosen, pairTable = kern != null && !vertical && taken.none { it.first == "kern" })
    }

    /**
     * The plan for [script], an OpenType script tag such as `arab`, and [language], an OpenType
     * language system tag or a BCP 47 tag, as [OpenTypeMarks.plan] chooses one. A font with no
     * language system for either takes the lookups of those features in every language system.
     */
    public fun plan(script: String?, language: String?): Plan = plan(script, language, vertical = false)

    /** The plan for a run that goes down the page when [vertical]: its marks attach, and its pairs do not kern. */
    public fun plan(script: String?, language: String?, vertical: Boolean): Plan {
        val everyFeature = if (vertical) planOf(features.indices.toList(), vertical = true) else everyFeature
        val record = script?.let { scripts[it] } ?: scripts["DFLT"] ?: scripts["dflt"] ?: scripts["latn"] ?: return everyFeature
        val tag = language?.let { if (it.length == 4 && it.any { c -> c.isUpperCase() }) it else OpenTypeLanguage.tagOf(it) }
        val chosen = tag?.let { record.second[it] } ?: record.first ?: return everyFeature
        return planOf(chosen.toList(), vertical)
    }

    /** Whether [plan] has any lookup to apply, so a caller can skip a run that nothing moves. */
    public fun moves(plan: Plan?): Boolean = (plan ?: everyFeature).let { it.lookups.isNotEmpty() || it.pairTable }

    /**
     * Places the glyphs [gids] of one run, in logical order, whose `hmtx` advances are [advances].
     * [rightToLeft] is the run's direction, which decides the side a cursive attachment adjusts.
     * The marks keep their advances.
     */
    public fun position(gids: IntArray, advances: IntArray, rightToLeft: Boolean, plan: Plan? = null): Placement =
        position(List(gids.size) { Glyph(gids[it], advances[it]) }, rightToLeft, plan, MarkAdvance.KEPT)

    /** Places the [glyphs] of one run, in logical order, whose marks lose their advance as [marks] says. */
    public fun position(glyphs: List<Glyph>, rightToLeft: Boolean, plan: Plan?, marks: MarkAdvance): Placement {
        val run = Run(glyphs, rightToLeft, IntArray(glyphs.size) { classOf(glyphs[it]) })
        if (marks == MarkAdvance.ZERO_BEFORE) zeroMarks(run)
        val chosen = plan ?: everyFeature
        for (index in chosen.lookups) {
            val lookup = lookups[index] ?: continue
            var at = 0
            while (at < glyphs.size) {
                at = if (!glyphs[at].ignorable && !skips(lookup, run, at)) (applyAt(run, lookup, at, 0) ?: (at + 1)) else at + 1
            }
        }
        if (chosen.pairTable && kern != null) pairTable(run, kern)
        if (marks == MarkAdvance.ZERO_AFTER) zeroMarks(run)
        for (i in glyphs.indices) if (glyphs[i].ignorable) run.xAdvance[i] = 0
        for (i in glyphs.indices) propagate(run, i, 0)
        return Placement(run.xOffset, run.yOffset, run.xAdvance)
    }

    /** The GDEF class of [glyph]: 1 a base, 2 a ligature, 3 a mark. A font without classes takes them from GSUB and the character. */
    private fun classOf(glyph: Glyph): Int = when {
        glyphClass.isNotEmpty() -> glyphClass[glyph.gid] ?: 0
        glyph.components > 1 -> 2
        glyph.isMark -> 3
        else -> 1
    }

    /**
     * Takes the advance of every mark (HarfBuzz's `zero_mark_widths_by_gdef`; #1128). In a font
     * without GPOS a mark drew itself in its own cell, so left to right it moves back over the letter.
     */
    private fun zeroMarks(run: Run) {
        for (i in run.gids.indices) {
            if (run.classes[i] != MARK) continue
            if (!hasGpos && !run.rightToLeft) run.xOffset[i] -= run.xAdvance[i]
            run.xAdvance[i] = 0
        }
    }

    /** Kerns the pairs of the `kern` table past the marks between them; the pairs of right-to-left text are listed as they stand on the line. */
    private fun pairTable(run: Run, kern: OpenTypeKern) {
        var left = -1
        for (i in run.gids.indices) {
            if (run.classes[i] == MARK || run.glyphs[i].ignorable) continue
            if (left >= 0) {
                if (run.rightToLeft) run.xAdvance[i] += kern.tablePair(run.gids[i], run.gids[left])
                else run.xAdvance[left] += kern.tablePair(run.gids[left], run.gids[i])
            }
            left = i
        }
    }

    private class Run(val glyphs: List<Glyph>, val rightToLeft: Boolean, val classes: IntArray) {
        val gids = IntArray(glyphs.size) { glyphs[it].gid }
        val xAdvance = IntArray(glyphs.size) { glyphs[it].advance }
        val xOffset = IntArray(glyphs.size)
        val yOffset = IntArray(glyphs.size)
        /** The distance in the run from each attached glyph to the one it hangs on, 0 for none. */
        val chain = IntArray(glyphs.size)
        /** Whether the attachment is a mark's and not a cursive one. */
        val onMark = BooleanArray(glyphs.size)
    }

    /** Applies [lookup] at [at]; returns where the next glyph to try is, or null when it did not apply. */
    private fun applyAt(run: Run, lookup: Lookup, at: Int, depth: Int): Int? {
        for (sub in lookup.subtables) {
            val next = when (sub) {
                is Single -> sub.coverage[run.gids[at]]?.let { ci ->
                    val v = if (sub.values.size == 1) sub.values[0] else sub.values.getOrNull(ci) ?: return@let null
                    run.xOffset[at] += v[0]; run.yOffset[at] += v[1]; run.xAdvance[at] += v[2]
                    at + 1
                }
                is PairAdjustment -> pair(run, lookup, sub, at)
                is Cursive -> cursive(run, lookup, sub, at)
                is ToBase -> toBase(run, sub, at)
                is ToLigature -> toLigature(run, sub, at)
                is ToMark -> toMark(run, lookup, sub, at)
                is Context -> context(run, lookup, sub, at, depth)
            }
            if (next != null) return next
        }
        return null
    }

    private fun pair(run: Run, lookup: Lookup, sub: PairAdjustment, i: Int): Int? {
        val covered = sub.coverage[run.gids[i]] ?: return null
        val j = next(run, lookup, i, 1)
        if (j < 0) return null
        val record = sub.record(covered, run.gids[i], run.gids[j])
        if (record < 0) return null
        sub.add(run, i, sub.format1, record)
        if (sub.format2 == 0) return j
        sub.add(run, j, sub.format2, record + sub.size1)
        return j + 1
    }

    /** The glyph before [at] that a mark can sit on: the nearest that is no mark and no default ignorable. */
    private fun baseBefore(run: Run, at: Int, takes: (Int) -> Boolean): Int {
        for (j in at - 1 downTo 0) if (run.classes[j] != MARK && !run.glyphs[j].ignorable && takes(j)) return j
        return -1
    }

    private fun toBase(run: Run, sub: ToBase, at: Int): Int? {
        // Of the parts of a multiple substitution the first is the base, unless the font covers a later one.
        val base = baseBefore(run, at) { j ->
            val part = run.glyphs[j].component
            part == 0 || j == 0 || run.classes[j - 1] == MARK || part != run.glyphs[j - 1].component + 1 || sub.table.covers(run.gids[j])
        }
        if (base < 0) return null
        return attach(run, at, base, sub.table.offset(run.gids[base], run.gids[at]))
    }

    private fun toLigature(run: Run, sub: ToLigature, at: Int): Int? {
        val base = baseBefore(run, at) { true }
        if (base < 0) return null
        // The component that the mark was typed after, or else the last.
        val component = run.glyphs[at].component.takeIf { it > 0 && run.glyphs[base].components > 1 }?.let { it - 1 } ?: Int.MAX_VALUE
        return attach(run, at, base, sub.table.offset(run.gids[base], run.gids[at], component))
    }

    private fun toMark(run: Run, lookup: Lookup, sub: ToMark, at: Int): Int? {
        var below = at - 1
        while (below >= 0 && (run.glyphs[below].ignorable || skips(lookup.flag and IGNORE_FLAGS.inv(), lookup.markSet, run, below))) below--
        if (below < 0 || run.classes[below] != MARK) return null
        // Two marks on different components of a ligature do not stack. The parts of a multiple
        // substitution have a component too, and those stack, such as a vowel on the dots of a letter.
        val a = run.glyphs[at]
        val b = run.glyphs[below]
        if (a.component != b.component && a.components == 1 && b.components == 1) {
            val base = baseBefore(run, below) { true }
            if (base >= 0 && run.glyphs[base].components > 1) return null
        }
        return attach(run, at, below, sub.table.offset(b.gid, a.gid))
    }

    /** Puts the mark [at] on the glyph [base], [offset] from its origin; the advances between them are taken off at the end. */
    private fun attach(run: Run, at: Int, base: Int, offset: Pair<Double, Double>?): Int? {
        offset ?: return null
        run.xOffset[at] = offset.first.toInt()
        run.yOffset[at] = offset.second.toInt()
        run.chain[at] = base - at
        run.onMark[at] = true
        return at + 1
    }

    private fun cursive(run: Run, lookup: Lookup, sub: Cursive, j: Int): Int? {
        val entry = sub.coverage[run.gids[j]]?.let { sub.entry[it] } ?: return null
        val i = next(run, lookup, j, -1)
        if (i < 0) return null
        val exit = sub.coverage[run.gids[i]]?.let { sub.exit[it] } ?: return null
        if (run.rightToLeft) {
            val d = exit[0] + run.xOffset[i]
            run.xAdvance[i] -= d
            run.xOffset[i] -= d
            run.xAdvance[j] = entry[0] + run.xOffset[j]
        } else {
            run.xAdvance[i] = exit[0] + run.xOffset[i]
            val d = entry[0] + run.xOffset[j]
            run.xAdvance[j] -= d
            run.xOffset[j] -= d
        }
        var child = i
        var parent = j
        var y = entry[1] - exit[1]
        if (lookup.flag and RIGHT_TO_LEFT == 0) { child = j; parent = i; y = -y }
        reverseChain(run, child, parent, 0)
        run.chain[child] = parent - child
        run.onMark[child] = false
        run.yOffset[child] = y
        if (run.chain[parent] == -run.chain[child]) run.chain[parent] = 0
        return j + 1
    }

    /** A child attached before turns its old chain around, so that chain now hangs on the new parent (HarfBuzz's `reverse_cursive_minor_offset`). */
    private fun reverseChain(run: Run, i: Int, newParent: Int, depth: Int) {
        val chain = run.chain[i]
        if (chain == 0 || run.onMark[i] || depth > MAX_DEPTH) return
        run.chain[i] = 0
        val j = i + chain
        if (j == newParent || j !in run.gids.indices) return
        reverseChain(run, j, newParent, depth + 1)
        run.yOffset[j] = -run.yOffset[i]
        run.chain[j] = -chain
    }

    private fun propagate(run: Run, i: Int, depth: Int) {
        val chain = run.chain[i]
        if (chain == 0 || depth > MAX_DEPTH) return
        run.chain[i] = 0
        val j = i + chain
        if (j !in run.gids.indices) return
        propagate(run, j, depth + 1)
        run.yOffset[i] += run.yOffset[j]
        if (!run.onMark[i]) return
        run.xOffset[i] += run.xOffset[j]
        // From the origin of the base to the pen at the mark. Right to left, the mark is drawn first.
        if (run.rightToLeft) for (k in j + 1..i) run.xOffset[i] += run.xAdvance[k]
        else for (k in j until i) run.xOffset[i] -= run.xAdvance[k]
    }

    /** The next glyph of [run] from [from] in the direction of [step] that [lookup] does not pass over, or -1. */
    private fun next(run: Run, lookup: Lookup, from: Int, step: Int): Int = next(run, lookup, from, step) { !run.glyphs[it].ignorable }

    /** The same glyph when it matches [takes], else -1. A default ignorable that does not match is passed over. */
    private inline fun next(run: Run, lookup: Lookup, from: Int, step: Int, takes: (Int) -> Boolean): Int {
        var j = from + step
        while (j in run.gids.indices) {
            if (!skips(lookup, run, j)) {
                if (takes(j)) return j
                if (!run.glyphs[j].ignorable) return -1
            }
            j += step
        }
        return -1
    }

    private fun context(run: Run, lookup: Lookup, sub: Context, at: Int, depth: Int): Int? {
        val gids = run.gids
        if (depth > MAX_DEPTH) return null
        for (rule in sub.rulesFor(gids[at]) ?: return null) {
            val positions = IntArray(rule.input.size + 1)
            positions[0] = at
            var p = at
            for (k in rule.input.indices) {
                p = next(run, lookup, p, 1) { sub.matches(Context.INPUT, rule.input[k], gids[it]) }
                if (p < 0) break
                positions[k + 1] = p
            }
            if (p < 0) continue
            var b = at
            for (k in rule.backtrack.indices) {
                b = next(run, lookup, b, -1) { sub.matches(Context.BACKTRACK, rule.backtrack[k], gids[it]) }
                if (b < 0) break
            }
            if (b < 0) continue
            var a = p
            for (k in rule.lookahead.indices) {
                a = next(run, lookup, a, 1) { sub.matches(Context.LOOKAHEAD, rule.lookahead[k], gids[it]) }
                if (a < 0) break
            }
            if (a < 0) continue
            for ((sequence, nested) in rule.records) {
                val target = positions.getOrNull(sequence) ?: continue
                val inner = lookups.getOrNull(nested) ?: continue
                applyAt(run, inner, target, depth + 1)
            }
            return p + 1
        }
        return null
    }

    private fun skips(lookup: Lookup, run: Run, at: Int): Boolean = skips(lookup.flag, lookup.markSet, run, at)

    /** Whether a lookup with [flag] and [markSet] passes over the glyph [at] (OpenType 1.9, "Lookup Table"). */
    private fun skips(flag: Int, markSet: Int, run: Run, at: Int): Boolean {
        val gid = run.gids[at]
        return when (run.classes[at]) {
            1 -> flag and IGNORE_BASE_GLYPHS != 0
            2 -> flag and IGNORE_LIGATURES != 0
            MARK -> when {
                flag and IGNORE_MARKS != 0 -> true
                flag and USE_MARK_FILTERING_SET != 0 -> markSets.getOrNull(markSet)?.contains(gid) != true
                flag and MARK_ATTACHMENT_TYPE != 0 -> (markAttach[gid] ?: 0) != (flag ushr 8)
                else -> false
            }
            else -> false
        }
    }

    private class Lookup(val flag: Int, val markSet: Int, val subtables: List<Subtable>)

    private sealed class Subtable

    /** Type 1: x placement, y placement and x advance for each covered glyph, or one value for all. */
    private class Single(val coverage: Map<Int, Int>, val values: List<IntArray>) : Subtable()

    /**
     * Type 2: the pairs of a first glyph with their second ones (format 1), or a table of classes of
     * the two (format 2). A font has thousands of pairs, so the records stay in the table [b].
     */
    private class PairAdjustment(
        val b: ByteArray, val coverage: Map<Int, Int>, val format1: Int, val format2: Int,
        /** Format 1: where the pairs of each covered glyph start. */
        val sets: IntArray?,
        val classes1: Map<Int, Int>, val classes2: Map<Int, Int>, val count1: Int, val count2: Int, val recordsAt: Int,
    ) : Subtable() {
        val size1 = 2 * format1.countOneBits()
        private val size = size1 + 2 * format2.countOneBits()

        private fun u16(at: Int): Int = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

        /** Where the values of the pair start in [b], or -1 when the subtable does not have it. */
        fun record(covered: Int, first: Int, second: Int): Int {
            if (sets != null) {
                val set = sets.getOrNull(covered) ?: return -1
                if (set + 2 > b.size) return -1
                val stride = 2 + size
                var low = 0
                var high = minOf(u16(set), (b.size - set - 2) / stride) - 1
                while (low <= high) {
                    val mid = (low + high) / 2
                    val at = set + 2 + mid * stride
                    val gid = u16(at)
                    if (gid == second) return at + 2
                    if (gid < second) low = mid + 1 else high = mid - 1
                }
                return -1
            }
            val c1 = classes1[first] ?: 0
            val c2 = classes2[second] ?: 0
            if (c1 >= count1 || c2 >= count2) return -1
            val at = recordsAt + (c1.toLong() * count2 + c2) * size
            return if (at + size <= b.size) at.toInt() else -1
        }

        /** Adds the value record of [format] at [at] to the glyph [i]. */
        fun add(run: Run, i: Int, format: Int, at: Int) {
            var p = at
            if (format and 0x1 != 0) { run.xOffset[i] += u16(p).toShort(); p += 2 }
            if (format and 0x2 != 0) { run.yOffset[i] += u16(p).toShort(); p += 2 }
            if (format and 0x4 != 0) run.xAdvance[i] += u16(p).toShort()
        }
    }

    /** Types 4, 5 and 6: the anchors of the marks and of what they go on. */
    private class ToBase(val table: OpenTypeMarks.MarkBase) : Subtable()
    private class ToLigature(val table: OpenTypeMarks.MarkLigature) : Subtable()
    private class ToMark(val table: OpenTypeMarks.MarkBase) : Subtable()

    /** Type 3: the entry and exit anchors of each covered glyph. */
    private class Cursive(val coverage: Map<Int, Int>, val entry: Array<IntArray?>, val exit: Array<IntArray?>) : Subtable()

    private class Rule(val backtrack: IntArray, val input: IntArray, val lookahead: IntArray, val records: List<Pair<Int, Int>>)

    /**
     * Types 7 and 8 in their three formats: rules of glyph ids by the first glyph (format 1), of
     * classes by the first glyph's class (format 2), or one rule of coverages (format 3). Type 7 is
     * a chained rule with no backtrack and no lookahead.
     */
    private class Context(
        val format: Int,
        val coverage: Map<Int, Int>?,
        val byFirst: Map<Int, List<Rule>>,
        val classDefs: Array<Map<Int, Int>>,
        val coverages: Array<List<Map<Int, Int>>>,
        val rule: Rule?,
    ) : Subtable() {
        fun rulesFor(first: Int): List<Rule>? = when (format) {
            1 -> if (coverage?.containsKey(first) == true) byFirst[first] else null
            2 -> if (coverage?.containsKey(first) == true) byFirst[classDefs[INPUT][first] ?: 0] else null
            else -> if (coverages[INPUT].firstOrNull()?.containsKey(first) == true) listOfNotNull(rule) else null
        }

        /** Whether [gid] matches [value] of a rule on [side]: a glyph id, a class, or, in format 3, the index of a coverage. */
        fun matches(side: Int, value: Int, gid: Int): Boolean = when (format) {
            1 -> gid == value
            2 -> (classDefs[side][gid] ?: 0) == value
            else -> coverages[side].getOrNull(value)?.containsKey(gid) == true
        }

        companion object {
            const val BACKTRACK = 0
            const val INPUT = 1
            const val LOOKAHEAD = 2
        }
    }

    public companion object {
        private val FEATURES = setOf("curs", "kern", "dist", "abvm", "blwm", "mark", "mkmk")
        private val MARK_FEATURES = setOf("abvm", "blwm", "mark", "mkmk")
        /** The GDEF class of a mark. */
        private const val MARK = 3
        private const val RIGHT_TO_LEFT = 0x0001
        private const val IGNORE_BASE_GLYPHS = 0x0002
        private const val IGNORE_LIGATURES = 0x0004
        private const val IGNORE_MARKS = 0x0008
        private const val IGNORE_FLAGS = IGNORE_BASE_GLYPHS or IGNORE_LIGATURES or IGNORE_MARKS
        private const val USE_MARK_FILTERING_SET = 0x0010
        private const val MARK_ATTACHMENT_TYPE = 0xFF00
        /** How deep a contextual lookup may call another, and how long an attachment chain may run. */
        private const val MAX_DEPTH = 64
        /** The most glyphs the ranges of one coverage or class definition may cover (#984). */
        private const val MAX_RANGE_GLYPHS = 2L * 65536

        /** The positioning of a font with neither GPOS nor `kern`: its marks still take no advance. */
        public val NONE: OpenTypePositioning =
            OpenTypePositioning(emptyList(), emptyMap(), emptyList(), emptyMap(), emptyMap(), emptyList(), kern = null, hasGpos = false)

        /**
         * The positioning lookups of [gpos], with the glyph classes, mark classes and mark sets of
         * [gdef] for the lookup flags, or null when the table has none in the features that apply.
         */
        public fun from(gpos: ByteArray?, gdef: ByteArray? = null): OpenTypePositioning? = from(gpos, gdef, null).takeIf { it.moves(null) }

        /** The positioning of a font by its tables GPOS, GDEF and `kern`, any of which may be missing or damaged. */
        public fun from(gpos: ByteArray?, gdef: ByteArray?, kern: ByteArray?): OpenTypePositioning {
            val lookups = gpos?.let { runCatching { parseLookups(it) }.getOrNull() }.orEmpty()
            val (scripts, features) = gpos?.let { runCatching { layout(it) }.getOrNull() }
                ?: (emptyMap<String, Pair<IntArray?, Map<String, IntArray>>>() to emptyList())
            val classes = gdef?.let { runCatching { parseGdef(it) }.getOrNull() }
            return OpenTypePositioning(
                lookups, scripts, features,
                classes?.first.orEmpty(), classes?.second.orEmpty(), classes?.third.orEmpty(),
                OpenTypeKern.from(kern, null), hasGpos = lookups.isNotEmpty(),
            )
        }

        private fun layout(b: ByteArray): Pair<Map<String, Pair<IntArray?, Map<String, IntArray>>>, List<Pair<String, IntArray>>> {
            val r = R(b)
            r.u16(); r.u16()
            val scriptListOff = r.u16()
            val featureListOff = r.u16()
            fun tag(at: Int) = CharArray(4) { (b[at + it].toInt() and 0xFF).toChar() }.concatToString()
            fun langSys(off: Int): IntArray { val lr = R(b); lr.seek(off + 4); val n = lr.u16(); return IntArray(n) { lr.u16() } }
            val scripts = HashMap<String, Pair<IntArray?, Map<String, IntArray>>>()
            r.seek(scriptListOff)
            val scriptCount = r.u16()
            for (i in 0 until scriptCount) {
                val recordAt = scriptListOff + 2 + i * 6
                r.seek(recordAt + 4)
                val scriptOff = scriptListOff + r.u16()
                r.seek(scriptOff)
                val defaultOff = r.u16()
                val langCount = r.u16()
                val languages = HashMap<String, IntArray>()
                for (k in 0 until langCount) {
                    val at = scriptOff + 4 + k * 6
                    r.seek(at + 4)
                    languages[tag(at)] = langSys(scriptOff + r.u16())
                }
                scripts[tag(recordAt)] = (if (defaultOff != 0) langSys(scriptOff + defaultOff) else null) to languages
            }
            r.seek(featureListOff)
            val featureCount = r.u16()
            val features = ArrayList<Pair<String, IntArray>>(featureCount)
            for (i in 0 until featureCount) {
                val recordAt = featureListOff + 2 + i * 6
                r.seek(recordAt + 4)
                val featureOff = featureListOff + r.u16()
                r.seek(featureOff + 2)
                val n = r.u16()
                features += tag(recordAt) to IntArray(n) { r.u16() }
            }
            return scripts to features
        }

        /** The glyph classes, the mark attachment classes and the mark glyph sets of a GDEF table. */
        private fun parseGdef(b: ByteArray): Triple<Map<Int, Int>, Map<Int, Int>, List<Set<Int>>> {
            val r = R(b)
            r.u16()
            val minor = r.u16()
            val glyphClassOff = r.u16()
            r.u16(); r.u16()
            val markAttachOff = r.u16()
            val markSetsOff = if (minor >= 2) r.u16() else 0
            val sets = ArrayList<Set<Int>>()
            if (markSetsOff != 0) {
                r.seek(markSetsOff + 2)
                val n = r.u16()
                val offs = LongArray(n) { r.u32() }
                for (o in offs) sets += readCoverage(b, markSetsOff + o.toInt()).keys
            }
            return Triple(
                if (glyphClassOff != 0) readClassDef(b, glyphClassOff) else emptyMap(),
                if (markAttachOff != 0) readClassDef(b, markAttachOff) else emptyMap(),
                sets,
            )
        }

        private fun parseLookups(b: ByteArray): List<Lookup?> {
            val r = R(b)
            r.seek(8)
            val lookupListOff = r.u16()
            r.seek(lookupListOff)
            val count = r.u16()
            val offsets = IntArray(count) { r.u16() }
            return offsets.map { lo ->
                runCatching {
                    val base = lookupListOff + lo
                    r.seek(base)
                    val type = r.u16()
                    val flag = r.u16()
                    val subCount = r.u16()
                    val subOffsets = IntArray(subCount) { r.u16() }
                    val markSet = if (flag and USE_MARK_FILTERING_SET != 0) r.u16() else 0
                    val subtables = ArrayList<Subtable>()
                    for (so in subOffsets) {
                        var at = base + so
                        var effType = type
                        if (type == 9) {
                            val er = R(b); er.seek(at)
                            er.u16()
                            effType = er.u16()
                            at += er.u32().toInt()
                        }
                        // A damaged subtable leaves the others of its lookup.
                        runCatching { when (effType) {
                            1 -> parseSingle(b, at)
                            2 -> parsePair(b, at)
                            3 -> parseCursive(b, at)
                            4 -> OpenTypeMarks.parseMarkBase(b, at)?.let(::ToBase)
                            5 -> OpenTypeMarks.parseMarkLigature(b, at)?.let(::ToLigature)
                            6 -> OpenTypeMarks.parseMarkBase(b, at)?.let(::ToMark)
                            7 -> parseContext(b, at, chained = false)
                            8 -> parseContext(b, at, chained = true)
                            else -> null
                        } }.getOrNull()?.let { subtables += it }
                    }
                    if (subtables.isEmpty()) null else Lookup(flag, markSet, subtables)
                }.getOrNull()
            }
        }

        /** A value record's x placement, y placement and x advance; the y advance and device tables are read past. */
        private fun readValue(r: R, format: Int): IntArray {
            val v = IntArray(3)
            if (format and 0x1 != 0) v[0] = r.s16()
            if (format and 0x2 != 0) v[1] = r.s16()
            if (format and 0x4 != 0) v[2] = r.s16()
            for (bit in intArrayOf(0x8, 0x10, 0x20, 0x40, 0x80)) if (format and bit != 0) r.u16()
            return v
        }

        private fun parseSingle(b: ByteArray, at: Int): Single {
            val r = R(b); r.seek(at)
            val format = r.u16()
            val coverage = readCoverage(b, at + r.u16())
            val valueFormat = r.u16()
            val values = when (format) {
                1 -> listOf(readValue(r, valueFormat))
                2 -> { val n = r.u16(); List(n) { readValue(r, valueFormat) } }
                else -> error("single adjustment format $format")
            }
            return Single(coverage, values)
        }

        private fun parsePair(b: ByteArray, at: Int): PairAdjustment {
            val r = R(b); r.seek(at)
            val format = r.u16()
            val coverage = readCoverage(b, at + r.u16())
            val format1 = r.u16()
            val format2 = r.u16()
            return when (format) {
                1 -> PairAdjustment(b, coverage, format1, format2, IntArray(r.u16()) { at + r.u16() }, emptyMap(), emptyMap(), 0, 0, 0)
                2 -> {
                    val classes1 = readClassDef(b, at + r.u16())
                    val classes2 = readClassDef(b, at + r.u16())
                    PairAdjustment(b, coverage, format1, format2, null, classes1, classes2, r.u16(), r.u16(), at + 16)
                }
                else -> error("pair adjustment format $format")
            }
        }

        private fun readAnchor(b: ByteArray, off: Int): IntArray {
            val r = R(b); r.seek(off + 2)
            return intArrayOf(r.s16(), r.s16())
        }

        private fun parseCursive(b: ByteArray, at: Int): Cursive {
            val r = R(b); r.seek(at)
            require(r.u16() == 1) { "cursive attachment format" }
            val coverage = readCoverage(b, at + r.u16())
            val n = r.u16()
            val entry = arrayOfNulls<IntArray>(n)
            val exit = arrayOfNulls<IntArray>(n)
            for (i in 0 until n) {
                val e = r.u16(); val x = r.u16()
                if (e != 0) entry[i] = readAnchor(b, at + e)
                if (x != 0) exit[i] = readAnchor(b, at + x)
            }
            return Cursive(coverage, entry, exit)
        }

        private fun records(r: R, n: Int): List<Pair<Int, Int>> = List(n) { r.u16() to r.u16() }

        private fun parseContext(b: ByteArray, at: Int, chained: Boolean): Context {
            val r = R(b); r.seek(at)
            val format = r.u16()
            val none = IntArray(0)
            fun ruleSets(setsAt: IntArray, base: Int, read: (R) -> Rule): List<List<Rule>> = setsAt.map { so ->
                if (so == 0) emptyList() else {
                    val sr = R(b); sr.seek(base + so)
                    val n = sr.u16()
                    val ruleOffs = IntArray(n) { sr.u16() }
                    ruleOffs.map { ro -> val rr = R(b); rr.seek(base + so + ro); read(rr) }
                }
            }
            fun readRule(rr: R): Rule = if (chained) {
                val back = IntArray(rr.u16()) { rr.u16() }
                val input = IntArray(maxOf(0, rr.u16() - 1)) { rr.u16() }
                val ahead = IntArray(rr.u16()) { rr.u16() }
                Rule(back, input, ahead, records(rr, rr.u16()))
            } else {
                val glyphs = rr.u16()
                val n = rr.u16()
                val input = IntArray(maxOf(0, glyphs - 1)) { rr.u16() }
                Rule(none, input, none, records(rr, n))
            }
            return when (format) {
                1 -> {
                    val coverage = readCoverage(b, at + r.u16())
                    val sets = ruleSets(IntArray(r.u16()) { r.u16() }, at, ::readRule)
                    val byFirst = HashMap<Int, List<Rule>>()
                    for ((gid, ci) in coverage) sets.getOrNull(ci)?.let { byFirst[gid] = it }
                    Context(1, coverage, byFirst, emptyArray(), emptyArray(), null)
                }
                2 -> {
                    val coverage = readCoverage(b, at + r.u16())
                    val defs = if (chained) {
                        val back = r.u16(); val input = r.u16(); val ahead = r.u16()
                        arrayOf(classDefAt(b, at, back), classDefAt(b, at, input), classDefAt(b, at, ahead))
                    } else {
                        val input = classDefAt(b, at, r.u16())
                        arrayOf(input, input, input)
                    }
                    val sets = ruleSets(IntArray(r.u16()) { r.u16() }, at, ::readRule)
                    val byClass = HashMap<Int, List<Rule>>()
                    for ((cls, rules) in sets.withIndex()) if (rules.isNotEmpty()) byClass[cls] = rules
                    Context(2, coverage, byClass, defs, emptyArray(), null)
                }
                3 -> if (chained) {
                    fun coverages(): List<Map<Int, Int>> = List(r.u16()) { r.u16() }.map { readCoverage(b, at + it) }
                    val back = coverages(); val input = coverages(); val ahead = coverages()
                    val rule = Rule(IntArray(back.size) { it }, IntArray(maxOf(0, input.size - 1)) { it + 1 }, IntArray(ahead.size) { it }, records(r, r.u16()))
                    Context(3, null, emptyMap(), emptyArray(), arrayOf(back, input, ahead), rule)
                } else {
                    val glyphs = r.u16()
                    val n = r.u16()
                    val input = List(glyphs) { r.u16() }.map { readCoverage(b, at + it) }
                    val rule = Rule(none, IntArray(maxOf(0, glyphs - 1)) { it + 1 }, none, records(r, n))
                    Context(3, null, emptyMap(), emptyArray(), arrayOf(emptyList(), input, emptyList()), rule)
                }
                else -> error("contextual positioning format $format")
            }
        }

        private fun classDefAt(b: ByteArray, base: Int, off: Int): Map<Int, Int> = if (off == 0) emptyMap() else readClassDef(b, base + off)

        private fun readClassDef(b: ByteArray, off: Int): Map<Int, Int> {
            val r = R(b); r.seek(off)
            val out = HashMap<Int, Int>()
            when (r.u16()) {
                1 -> { val start = r.u16(); val n = r.u16(); for (i in 0 until n) out[start + i] = r.u16() }
                2 -> {
                    val n = r.u16()
                    var expanded = 0L
                    for (i in 0 until n) {
                        val s = r.u16(); val e = r.u16(); val c = r.u16()
                        expanded += maxOf(0, e - s + 1)
                        if (expanded > MAX_RANGE_GLYPHS) return out
                        for (g in s..e) out[g] = c
                    }
                }
            }
            return out
        }

        private fun readCoverage(b: ByteArray, off: Int): Map<Int, Int> {
            val r = R(b); r.seek(off)
            val out = HashMap<Int, Int>()
            when (r.u16()) {
                1 -> { val n = r.u16(); for (i in 0 until n) out[r.u16()] = i }
                2 -> {
                    val n = r.u16()
                    var expanded = 0L
                    for (i in 0 until n) {
                        val s = r.u16(); val e = r.u16(); val startIdx = r.u16()
                        expanded += maxOf(0, e - s + 1)
                        if (expanded > MAX_RANGE_GLYPHS) return emptyMap()
                        for (g in s..e) out[g] = startIdx + (g - s)
                    }
                }
            }
            return out
        }
    }

    private class R(val b: ByteArray) {
        var p = 0
        fun seek(o: Int) { p = o }
        fun u16(): Int { val v = ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF); p += 2; return v }
        fun s16(): Int { val v = u16(); return if (v >= 0x8000) v - 0x10000 else v }
        fun u32(): Long {
            val v = ((b[p].toLong() and 0xFF) shl 24) or ((b[p + 1].toLong() and 0xFF) shl 16) or
                ((b[p + 2].toLong() and 0xFF) shl 8) or (b[p + 3].toLong() and 0xFF)
            p += 4
            return v
        }
    }
}
