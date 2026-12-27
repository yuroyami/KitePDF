package io.github.yuroyami.kitepdf.core.text

import io.github.yuroyami.kitefont.Bidi as Engine

/**
 * The Unicode Bidirectional Algorithm (UAX #9) of Unicode 17 (#320, #323): it resolves an
 * embedding level for each character of a paragraph and reorders a line from logical to
 * visual order, so that mixed Latin, Arabic, Hebrew and numbers display in the right order.
 * KiteFont resolves the levels, and [logicalOrder] and [logicalEdges] read a line of a page back into them.
 *
 * - [classify] reads the Bidi_Class of a code point.
 * - [baseLevel] finds the level of a paragraph (rules P2 and P3).
 * - [resolveLevels] applies the explicit rules X1 to X10, the weak rules W1 to W7, the paired
 *   brackets of N0, the neutral rules N1 and N2, the implicit rules I1 and I2, and rule L1 to
 *   each line.
 * - [reorderVisually] applies rule L2 to one line.
 */
public object Bidi {

    // The bidi classes, the values of the Bidi_Class property.
    public const val L: Int = 0
    public const val R: Int = 1
    public const val AL: Int = 2
    public const val EN: Int = 3
    public const val ES: Int = 4
    public const val ET: Int = 5
    public const val AN: Int = 6
    public const val CS: Int = 7
    public const val B: Int = 8
    public const val S: Int = 9
    public const val WS: Int = 10
    public const val ON: Int = 11
    public const val NSM: Int = 12
    public const val BN: Int = 13
    public const val LRE: Int = 14
    public const val LRO: Int = 15
    public const val RLE: Int = 16
    public const val RLO: Int = 17
    public const val PDF: Int = 18
    public const val LRI: Int = 19
    public const val RLI: Int = 20
    public const val FSI: Int = 21
    public const val PDI: Int = 22

    /** The Bidi_Class of [cp], from DerivedBidiClass.txt of Unicode 17 with its defaults for unassigned code points. */
    public fun classify(cp: Int): Int = Engine.classify(cp)

    /** Base paragraph level: [explicit] 0/1 if forced, else the first strong character outside an isolate (P2, P3). */
    public fun baseLevel(cps: IntArray, explicit: Int? = null): Int = Engine.baseLevel(cps, explicit)

    /**
     * Resolves an embedding level for each code point of one paragraph at [paraLevel], with rule L1
     * for the paragraph as one line. A character that rule X9 removes, such as ZWJ, takes the level
     * of the character before it. When the paragraph breaks into lines, [lineLevels] applies L1 to
     * each of them.
     */
    public fun resolveLevels(cps: IntArray, paraLevel: Int): IntArray = Engine.resolveLevels(cps, paraLevel)

    /**
     * Rule L1 for one line whose code points [cps] have the resolved [levels]: a segment or
     * paragraph separator, the whitespace before it and the whitespace at the end of the line
     * take [paraLevel]. Returns the new levels.
     */
    public fun lineLevels(cps: IntArray, levels: IntArray, paraLevel: Int): IntArray = Engine.lineLevels(cps, levels, paraLevel)

    /**
     * Reordering rule L2: given per-slot [levels] in logical order, return a
     * permutation `order` where `order[visualSlot]` is the logical index to place
     * there (left to right).
     */
    public fun reorderVisually(levels: IntArray): IntArray = Engine.reorderVisually(levels)

    /**
     * The logical order of a line of text in visual order, left to right as it stands on a page,
     * and the bidi level of each of its chars, or null when [visual] has no right-to-left letter
     * (#913, #933). `order[j]` is the index into [visual] of the char that reads at logical
     * position `j`. [paraLevel] is the line's paragraph level, 0 or 1; null takes 1 when the line
     * holds at least as many right-to-left letters as left-to-right ones.
     *
     * The levels of the visual sequence are resolved as if it were logical, and rule L2 is applied
     * to them, which undoes the reordering of L2: each run at an odd level comes out reversed, and
     * the numbers and Latin words inside it keep their own order. A run of combining marks before
     * a right-to-left letter takes that letter's class, since a shaper reverses a whole cluster,
     * and a surrogate pair moves as one.
     */
    public fun logicalOrder(visual: CharSequence, paraLevel: Int? = null): Pair<IntArray, IntArray>? {
        var anyRtl = false
        for (c in visual) {
            val t = classify(c.code)
            if (t == R || t == AL) { anyRtl = true; break }
        }
        if (!anyRtl) return null
        val starts = ArrayList<Int>(visual.length)
        val cps = ArrayList<Int>(visual.length)
        var i = 0
        while (i < visual.length) {
            val pair = visual[i].isHighSurrogate() && i + 1 < visual.length && visual[i + 1].isLowSurrogate()
            starts += i
            cps += if (pair) 0x10000 + ((visual[i].code - 0xD800) shl 10) + (visual[i + 1].code - 0xDC00) else visual[i].code
            i += if (pair) 2 else 1
        }
        val points = cps.toIntArray()
        var rtl = 0
        var ltr = 0
        for (cp in points) when (classify(cp)) {
            R, AL -> rtl++
            L -> ltr++
        }
        val classed = points.copyOf()
        var m = points.size - 1
        while (m >= 0) {
            val t = classify(points[m])
            if (t == R || t == AL) {
                var k = m - 1
                while (k >= 0 && classify(points[k]) == NSM) classed[k--] = points[m]
                m = k
            } else {
                m--
            }
        }
        val level = if (paraLevel == 0 || paraLevel == 1) paraLevel else if (rtl >= ltr) 1 else 0
        val levels = resolveLevels(classed, level)
        val order = reorderVisually(levels)
        val charOrder = IntArray(visual.length)
        val charLevels = IntArray(visual.length)
        var at = 0
        for (k in order) {
            val to = if (k + 1 < starts.size) starts[k + 1] else visual.length
            for (c in starts[k] until to) charOrder[at++] = c
        }
        for (k in starts.indices) {
            val to = if (k + 1 < starts.size) starts[k + 1] else visual.length
            for (c in starts[k] until to) charLevels[c] = levels[k]
        }
        return charOrder to charLevels
    }

    /**
     * The edges of a line in logical [order], from the ascending [visualEdges] of its chars in
     * visual order, one more than the chars: a char of a right-to-left run starts at its right
     * edge, so the edges descend inside such a run, as [io.github.yuroyami.kitepdf.core.KiteTextLine]
     * reads them.
     */
    public fun logicalEdges(visualEdges: DoubleArray, order: IntArray, levels: IntArray): DoubleArray {
        val out = DoubleArray(visualEdges.size)
        if (order.isEmpty()) return visualEdges.copyOf()
        for (j in order.indices) {
            val k = order[j]
            out[j] = if (levels[k] % 2 == 1) visualEdges[k + 1] else visualEdges[k]
        }
        val k = order.last()
        out[order.size] = if (levels[k] % 2 == 1) visualEdges[k] else visualEdges[k + 1]
        return out
    }
}
