package io.github.yuroyami.kitepdf.core.font

import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * A glyph program runs within a budget, so a corrupt font becomes an empty glyph and the rest of
 * the page draws (#981, #982).
 */
class CharstringBudgetTest {

    /** One small Type 1 or Type 2 integer operand, -107 to 107. */
    private fun n(v: Int): Byte = (v + 139).toByte()

    /** Subroutine k calls subroutine k + 1 ten times; the last draws one line. [bias] maps an index to its operand. */
    private fun fanOut(levels: Int, bias: Int, call: Byte = 10, back: Byte = 11): List<ByteArray> = List(levels) { k ->
        if (k == levels - 1) byteArrayOf(n(10), n(0), 5, back)
        else ByteArray(21) { i -> if (i == 20) back else if (i % 2 == 0) n(k + 1 - bias) else call }
    }

    private fun main(bias: Int, vararg head: Byte, call: Byte = 10): ByteArray =
        head + ByteArray(20) { i -> if (i % 2 == 0) n(0 - bias) else call } + byteArrayOf(14)

    /** The glyph of a CFF font whose global subroutines fan out. */
    private fun type2(levels: Int) =
        CffFont.parse(TestCff.simple(glyph = main(107, n(0), n(0), 21, call = 29), globalSubrs = fanOut(levels, 107, call = 29))).outline(1)

    @Test
    fun aType1SeacThatNamesItsOwnGlyphDrawsOnceAndStops() {
        // 0 500 hsbw 0 0 0 65 65 seac, where code 65 resolves to this same glyph.
        val cs = byteArrayOf(n(0), 248.toByte(), 136.toByte(), 13, n(0), n(0), n(0), 204.toByte(), 204.toByte(), 12, 6)
        Type1CharstringInterpreter(cs, emptyList()) { cs }.interpret()
    }

    @Test
    fun subroutinesThatFanOutEndAsAnEmptyGlyph() {
        val start = TimeSource.Monotonic.markNow()
        // Nine levels of ten calls would be 10^9 lines.
        val type1 = Type1CharstringInterpreter(main(0, n(0), 248.toByte(), 136.toByte(), 13), fanOut(9, 0)).interpret()
        assertTrue(type1.segments.isEmpty(), "Type 1: ${type1.segments.size} segments")
        val type2 = type2(9)
        assertNull(type2, "Type 2: ${type2?.segments?.size} segments")
        assertTrue(start.elapsedNow().inWholeSeconds < 10, "took ${start.elapsedNow()}")
    }

    @Test
    fun aProgramWithinTheBudgetStillDraws() {
        // Three levels: 1,000 lines.
        val type1 = Type1CharstringInterpreter(main(0, n(0), 248.toByte(), 136.toByte(), 13), fanOut(3, 0)).interpret()
        assertTrue(type1.segments.size >= 1000, "Type 1: ${type1.segments.size} segments")
        val type2 = type2(3)
        assertTrue(type2!!.segments.size >= 1000, "Type 2: ${type2.segments.size} segments")
    }

    @Test
    fun aCountPastTheStackCostsNoMoreThanTheStack() {
        val start = TimeSource.Monotonic.markNow()
        // 2147483647 3 callothersubr, and the same with a negative count.
        val call = byteArrayOf(255.toByte(), 0x7F, -1, -1, -1, n(3), 12, 16, 255.toByte(), -1, -1, -1, 0, n(3), 12, 16)
        val cs = byteArrayOf(n(0), 248.toByte(), 136.toByte(), 13) + ByteArray(call.size * 1000) { call[it % call.size] } + byteArrayOf(14)
        assertTrue(Type1CharstringInterpreter(cs, emptyList()).interpret().segments.isEmpty())
        assertTrue(start.elapsedNow().inWholeSeconds < 5, "took ${start.elapsedNow()}")
    }
}
