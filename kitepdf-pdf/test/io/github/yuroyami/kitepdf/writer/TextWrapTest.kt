package io.github.yuroyami.kitepdf.writer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Where the lines of a form field and of a free text annotation end. */
class TextWrapTest {

    /** The lines of [text] in a room of [room] characters, each one wide, and a mark of width 0. */
    private fun lines(text: String, room: Int) = TextWrap.lines(text, room.toDouble()) { s -> s.count { it !in "\u0301\uDC0B" }.toDouble() }

    @Test
    fun a_line_ends_after_a_space() {
        assertEquals(listOf("one two", "three", "four"), lines("one two three four", 7))
        assertEquals(emptyList(), lines("", 7))
        assertEquals(listOf("one"), lines("one    ", 3), "spaces hang past the edge")
    }

    @Test
    fun a_word_wider_than_the_room_is_cut_on_a_line_of_its_own() {
        assertEquals(listOf("a", "bcdefg", "hij k"), lines("a bcdefghij k", 6))
        assertEquals(listOf("abc", "def", "g h"), lines("abcdefg h", 3))
        assertEquals(listOf("a", "b"), lines("ab", 0), "a line holds one character at least")
    }

    @Test
    fun a_line_ends_between_ideographs_but_not_before_a_full_stop_or_after_a_bracket() {
        assertEquals(listOf("\u4F60\u597D\u4E16", "\u754C"), lines("\u4F60\u597D\u4E16\u754C", 3))
        assertEquals(listOf("\u4F60\u597D", "\u4E16\u3002\u754C"), lines("\u4F60\u597D\u4E16\u3002\u754C", 3))
        assertEquals(listOf("\u4F60\u597D", "\u300C\u4E16\u754C"), lines("\u4F60\u597D\u300C\u4E16\u754C", 3))
        assertEquals(listOf("abc\u4F60", "\u597Ddef"), lines("abc\u4F60\u597Ddef", 4))
    }

    @Test
    fun a_pair_of_surrogates_and_a_letter_with_its_mark_stay_together() {
        val ideograph = charArrayOf('\uD840', '\uDC0B').concatToString()
        assertEquals(listOf(ideograph.repeat(2), ideograph), lines(ideograph.repeat(3), 2))
        assertEquals(listOf("e\u0301e\u0301", "e\u0301"), lines("e\u0301".repeat(3), 2))
    }

    @Test
    fun the_work_grows_with_the_text_and_not_with_its_square() {
        for (unit in listOf("\u4E16", "a", "ab ")) {
            val text = unit.repeat(20_000 / unit.length)
            var measured = 0L
            val lines = TextWrap.lines(text, 20.0) { s -> measured += s.length; s.length.toDouble() }
            assertEquals(text.filter { it != ' ' }, lines.joinToString("").filter { it != ' ' })
            assertTrue(measured < 40L * text.length, "$measured characters measured for ${text.length}")
        }
    }
}
