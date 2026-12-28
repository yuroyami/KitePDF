package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitepdf.core.font.OpenTypePositioning.Glyph
import io.github.yuroyami.kitepdf.core.font.OpenTypePositioning.MarkAdvance
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The lookups of GPOS in one pass over a run (OpenType 1.9, GPOS): pairs, marks, and the contextual
 * rules that call them. The tables are built with fontTools' feaLib for the glyphs a to e (1 to 5,
 * 500 wide) and the marks m and n (6 and 7), with GDEF classes.
 */
@OptIn(ExperimentalEncodingApi::class)
class OpenTypePositioningTest {

    private val gdef = Base64.decode("AAEAAAAMAAAAAAAAAAIAAgABAAUAAQAGAAcAAw==")
    /** `lookup P { pos a <10 20 -30 0> b <5 0 -7 0>; }`, which only `pos c a' lookup P b' d;` calls. */
    private val context = Base64.decode("AAEAAAAKAB4ALAABREZMVAAIAAQAAAAA//8AAQAAAAFrZXJuAAgAAAABAAEAAgAGACgAAgAAAAEACAABACoABwAFAAEADAABAAIACgAU/+IABf/5AAgAAAABAAgAAQAIAAEADgABAAEAAQABAAQAAQADAAIAAgABAAQAAQAAAAA=")
    /** m and n go on a at (200, 300), and `pos a m' lookup S n' lookup S;` moves m by -40 and n by 60. */
    private val marksInContext = Base64.decode("AAEAAAAKAB4ALgABREZMVAAIAAQAAAAA//8AAQAAAAFtYXJrAAgAAAACAAEAAgADAAgAHABYAAEAAAABAAgAAgAgAAEAAv/YADwABAAAAAEACAABAAwAFAABABoAKgABAAIABgAHAAEAAQABAAIAAAAKAAAACgABAAAAAAABAAQAAQDIASwACAAAAAEACAABAAgAAQAOAAEAAQAGAAEABAABAAEAAgAHAAAAAgAAAAAAAQAA")
    /** `feature dist { pos a b -43; }`, and no `kern`. */
    private val dist = Base64.decode("AAEAAAAKAB4ALAABREZMVAAIAAQAAAAA//8AAQAAAAFkaXN0AAgAAAABAAAAAQAEAAIAAAABAAgAAQAMAAQAAAABABIAAQABAAEAAQAC/9U=")
    /** With IgnoreMarks: `pos a b 0; pos a c -20;`, then a subtable of classes, `pos [a d] [b c] -80;`. */
    private val exception = Base64.decode("AAEAAAAKAB4ALAABREZMVAAIAAQAAAAA//8AAQAAAAFrZXJuAAgAAAABAAAAAQAEAAIACAACAAoAJgABAAwABAAAAAEAEgABAAEAAQACAAIAAAAD/+wAAgAUAAQAAAAcACAAAQACAAD/sAABAAIAAQAEAAIAAAABAAIAAgABAAE=")
    /** Two lookups of `kern`: -20 and -5 for a b. */
    private val twoLookups = Base64.decode("AAEAAAAKAB4ALgABREZMVAAIAAQAAAAA//8AAQAAAAFrZXJuAAgAAAACAAAAAQACAAYAIAACAAAAAQAIAAEAJgAEAAAAAQAMAAEAAv/sAAIAAAABAAgAAQAMAAQAAAABABIAAQABAAEAAQAC//s=")
    /** `pos a <-20 0 -20 0> b;`, as a right-to-left font writes a pair. */
    private val leftwards = Base64.decode("AAEAAAAKAB4ALAABREZMVAAIAAQAAAAA//8AAQAAAAFrZXJuAAgAAAABAAAAAQAEAAIAAAABAAgAAQAMAAUAAAABABIAAQABAAEAAQAC/+z/7A==")

    private fun advance(gid: Int) = if (gid >= 6) 0 else 500

    private fun place(gpos: ByteArray, vararg gids: Int, rightToLeft: Boolean = false): OpenTypePositioning.Placement {
        val positioning = assertNotNull(OpenTypePositioning.from(gpos, gdef))
        return positioning.position(gids.map { Glyph(it, advance(it)) }, rightToLeft, positioning.plan("latn", null), MarkAdvance.ZERO_AFTER)
    }

    private fun assertPlaces(expected: List<Triple<Int, Int, Int>>, p: OpenTypePositioning.Placement) =
        assertEquals(expected, p.xOffset.indices.map { Triple(p.xOffset[it], p.yOffset[it], p.xAdvance[it]) })

    @Test
    fun a_contextual_rule_applies_a_pair_lookup() {
        val still = Triple(0, 0, 500)
        assertPlaces(listOf(still, Triple(10, 20, 470), Triple(5, 0, 493), still), place(context, 3, 1, 2, 4))
        assertPlaces(listOf(still, still, still), place(context, 3, 1, 2))
        assertPlaces(listOf(still, still, still), place(context, 1, 2, 4))
    }

    @Test
    fun a_contextual_rule_moves_marks_apart() {
        assertPlaces(listOf(Triple(0, 0, 500), Triple(-340, 300, 0), Triple(-240, 300, 0)), place(marksInContext, 1, 6, 7))
        assertPlaces(listOf(Triple(0, 0, 500), Triple(-300, 300, 0)), place(marksInContext, 1, 6))
    }

    @Test
    fun a_pair_of_dist_counts_like_one_of_kern() {
        assertEquals(listOf(457, 500), place(dist, 1, 2).xAdvance.toList())
    }

    @Test
    fun a_pair_of_zero_is_an_exception_to_its_class() {
        assertEquals(listOf(500, 500), place(exception, 1, 2).xAdvance.toList())
        assertEquals(listOf(420, 500), place(exception, 4, 2).xAdvance.toList())
    }

    @Test
    fun a_pair_is_found_past_a_mark_when_the_flag_says_so() {
        assertEquals(listOf(480, 0, 500), place(exception, 1, 6, 3).xAdvance.toList())
        assertEquals(listOf(500, 0, 500), place(twoLookups, 1, 6, 2).xAdvance.toList(), "this lookup sees the mark")
    }

    @Test
    fun the_values_of_two_lookups_add_up() {
        assertEquals(listOf(475, 500), place(twoLookups, 1, 2).xAdvance.toList())
    }

    @Test
    fun a_pair_moves_the_first_letter_right_to_left() {
        assertPlaces(listOf(Triple(-20, 0, 480), Triple(0, 0, 500)), place(leftwards, 1, 2, rightToLeft = true))
    }

    @Test
    fun a_mark_loses_its_advance() {
        val run = listOf(Glyph(1, 500), Glyph(2, 400, isMark = true), Glyph(3, 500))
        fun placed(rightToLeft: Boolean, marks: MarkAdvance) = OpenTypePositioning.NONE.position(run, rightToLeft, null, marks)
        // Without GPOS the mark drew itself in its own cell, so left to right it goes back over the letter.
        assertPlaces(listOf(Triple(0, 0, 500), Triple(-400, 0, 0), Triple(0, 0, 500)), placed(false, MarkAdvance.ZERO_AFTER))
        assertPlaces(listOf(Triple(0, 0, 500), Triple(0, 0, 0), Triple(0, 0, 500)), placed(true, MarkAdvance.ZERO_AFTER))
        assertPlaces(listOf(Triple(0, 0, 500), Triple(0, 0, 400), Triple(0, 0, 500)), placed(false, MarkAdvance.KEPT))
    }

    /** A `kern` table of format 0 with the pairs 1 2 (-30) and 2 1 (-70). */
    private val kern = listOf(0, 1, 0, 14 + 12, 1, 2, 12, 1, 0, 1, 2, -30, 2, 1, -70).flatMap { listOf((it shr 8).toByte(), it.toByte()) }.toByteArray()

    @Test
    fun a_mark_after_a_letter_in_two_parts_goes_on_the_first() {
        fun u16(vararg v: Int) = ByteArray(v.size * 2) { (v[it / 2] ushr (if (it % 2 == 0) 8 else 0)).toByte() }
        // Mark to base: mark 7 stands on letter 3 at 250, 600, and no other glyph takes a mark.
        val gpos = u16(1, 0, 10, 30, 44) +
            u16(1) + "DFLT".encodeToByteArray() + u16(8, 4, 0, 0, 0xFFFF, 1, 0) +
            u16(1) + "mark".encodeToByteArray() + u16(8, 0, 1, 0) +
            u16(1, 4, 4, 0, 1, 8) + u16(1, 12, 18, 1, 24, 36, 1, 1, 7, 1, 1, 3, 1, 0, 6, 1, 0, 0, 1, 4, 1, 250, 600)
        val run = listOf(OpenTypePositioning.Glyph(3, 500), OpenTypePositioning.Glyph(4, 500, component = 1), OpenTypePositioning.Glyph(7, 0, isMark = true))
        val p = assertNotNull(OpenTypePositioning.from(gpos)).position(run, false, null, MarkAdvance.ZERO_AFTER)
        assertEquals(-750 to 600, p.xOffset[2] to p.yOffset[2])
    }

    @Test
    fun the_kern_table_kerns_a_font_without_the_feature() {
        val table = OpenTypePositioning.from(null, null, kern)
        val run = listOf(Glyph(1, 500), Glyph(6, 0, isMark = true), Glyph(2, 500))
        fun advances(p: OpenTypePositioning, rightToLeft: Boolean) = p.position(run, rightToLeft, p.plan("latn", null), MarkAdvance.ZERO_AFTER).xAdvance.toList()
        assertEquals(listOf(470, 0, 500), advances(table, false))
        // On the line the later letter stands first, and the space after it closes.
        assertEquals(listOf(500, 0, 430), advances(table, true))
        // A font whose GPOS kerns the text is kerned by that alone.
        assertEquals(listOf(500, 0, 500), advances(OpenTypePositioning.from(twoLookups, gdef, kern), false))
        assertTrue(OpenTypePositioning.from(dist, gdef, kern).let { advances(it, false) } == listOf(470, 0, 500))
    }

    @Test
    fun one_pair_reads_by_the_same_rules() {
        fun between(gpos: ByteArray, a: Int, b: Int) = assertNotNull(OpenTypeKern.from(null, gpos)).between(a, b)
        assertEquals(0, between(exception, 1, 2))
        assertEquals(-80, between(exception, 4, 2))
        assertEquals(-25, between(twoLookups, 1, 2))
        assertEquals(-43, between(dist, 1, 2))
    }

    @Test
    fun a_damaged_table_never_throws() {
        for (table in listOf(context, marksInContext, dist, exception, twoLookups, leftwards)) {
            for (size in table.indices) OpenTypePositioning.from(table.copyOf(size), gdef, null).position(List(4) { Glyph(it + 1, 500) }, false, null, MarkAdvance.ZERO_AFTER)
            for (at in table.indices) {
                val damaged = table.copyOf().also { it[at] = 0x7F }
                OpenTypePositioning.from(damaged, gdef, kern).position(listOf(1, 6, 7, 2, 3, 4).map { Glyph(it, 500) }, true, null, MarkAdvance.ZERO_BEFORE)
            }
        }
    }

    /** A `kern` whose lookup 0, for glyph 1, applies each of [calls] at it, and whose lookup 1 applies lookup 0 twice. */
    private fun selfCalling(calls: List<Int>): ByteArray {
        fun u16(vararg v: Int) = ByteArray(v.size * 2) { (v[it / 2] ushr (if (it % 2 == 0) 8 else 0)).toByte() }
        /** Type 7, format 3: one input glyph, whose coverage follows the records. */
        fun lookup(records: List<Int>) =
            u16(7, 0, 1, 8) + u16(3, 1, records.size, 8 + 4 * records.size) + records.fold(ByteArray(0)) { all, r -> all + u16(0, r) } + u16(1, 1, 1)
        val first = lookup(calls)
        val head = u16(1, 0, 10, 30, 44) // Version, then the script, feature and lookup lists.
        val scripts = u16(1, 0x4446, 0x4C54, 8, 4, 0, 0, 0xFFFF, 1, 0)
        val features = u16(1, 0x6B65, 0x726E, 8, 0, 1, 0)
        return head + scripts + features + u16(2, 6, 6 + first.size) + first + lookup(listOf(0, 0))
    }

    @Test
    fun a_rule_that_calls_itself_ends() {
        for (calls in listOf(listOf(0), listOf(0, 0), listOf(1, 1), listOf(0, 0, 0, 0, 1, 1))) {
            val positioning = OpenTypePositioning.from(selfCalling(calls), gdef)
            assertNotNull(positioning, "$calls")
            val start = kotlin.time.TimeSource.Monotonic.markNow()
            repeat(20) { positioning.position(listOf(Glyph(1, 500)), false, positioning.plan("DFLT", null), MarkAdvance.ZERO_AFTER) }
            assertTrue(start.elapsedNow().inWholeSeconds < 10, "$calls took ${start.elapsedNow()}")
        }
    }
}
