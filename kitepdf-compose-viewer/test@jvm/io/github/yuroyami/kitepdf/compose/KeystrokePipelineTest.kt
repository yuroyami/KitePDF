package io.github.yuroyami.kitepdf.compose

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The keys of one field between the reader and its keystroke script (#363). */
class KeystrokePipelineTest {

    @Test
    fun a_refused_letter_in_the_middle_does_not_move_the_digit_typed_after_it() {
        val keys = KeystrokePipeline("123")
        keys.typed(editOf("123", "1x23"))
        keys.typed(editOf("1x23", "1x923"))
        assertEquals("1x923", keys.screen)
        keys.answered(null)
        assertEquals("1923", keys.screen, "the refused x is gone, and the 9 stays where it was typed")
        keys.answered("1923")
        assertEquals("1923", keys.confirmed)
        assertNull(keys.next())
    }

    @Test
    fun a_rewritten_key_moves_the_keys_typed_after_it() {
        val keys = KeystrokePipeline("")
        keys.typed(editOf("", "a"))
        keys.typed(editOf("a", "ab"))
        keys.answered("A")
        assertEquals("Ab", keys.screen)
        keys.answered("AB")
        assertEquals("AB", keys.confirmed)
    }

    @Test
    fun a_deletion_of_a_refused_key_does_nothing() {
        val keys = KeystrokePipeline("12")
        keys.typed(editOf("12", "1x2"))
        keys.typed(editOf("1x2", "12"))
        keys.answered(null)
        assertEquals("12", keys.screen)
        keys.answered("12")
        assertEquals("12", keys.confirmed)
    }

    @Test
    fun each_key_is_asked_against_the_value_the_script_kept() {
        val keys = KeystrokePipeline("123")
        keys.typed(editOf("123", "1x23"))
        keys.typed(editOf("1x23", "1x923"))
        keys.answered(null)
        val next = keys.next()!!
        assertEquals("9", next.change)
        assertEquals(1, next.start, "the 9 goes after the 1 of the kept value")
    }

    /** A script can take the first keys and move the focus before the input draws again, and the input still holds them (#1422). */
    @Test
    fun a_key_after_the_focus_moved_does_not_bring_the_older_ones_along() {
        fun held(given: String, drawn: String) = HeldText("").apply { drew(drawn); gave(given, taken = true) }
        assertEquals("z", held("xy", "x").added("", "xyz"), "the input holds the keys it gave last")
        assertEquals("z", held("xy", "x").added("", "xz"), "the input was set back to the text it showed")
        assertEquals("z", held("xy", "x").added("", "z"), "the input is empty")
        assertEquals("yz", held("", "").added("", "yz"), "two keys at once")
        assertEquals("", held("ab", "ab").added("ab", "a"), "a deletion adds nothing")
        // An input that loses the focus gives its text once more, which put that key into the next field too.
        assertEquals("", held("x", "").added("", "x"), "the same text again adds nothing")
        assertEquals("", HeldText("").apply { gave("x", taken = true); drew("x") }.added("", "x"), "nor after it drew")
        assertEquals("x", HeldText("").apply { gave("x", taken = true); drew("") }.added("", "x"), "the same key after the input was emptied is new")
        assertEquals("y", HeldText("x").apply { gave("xy", taken = false) }.added("", "xy"), "the same key after one that the limit refused is new")
    }
}
