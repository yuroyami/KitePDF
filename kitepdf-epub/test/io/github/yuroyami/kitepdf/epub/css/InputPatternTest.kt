package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.epub.css.InputPattern.Answer
import kotlin.test.Test
import kotlin.test.assertEquals

/** The matcher of the `pattern` of an input, whose work has a limit (#1255). */
class InputPatternTest {

    private fun check(expected: Answer, pattern: String, vararg values: String) {
        for (v in values) assertEquals(expected, InputPattern.match(pattern, v), "$pattern on ${v.take(40)}")
    }

    @Test
    fun a_pattern_matches_the_whole_value() {
        check(Answer.OK, "[A-Z]{3}[0-9]+", "ABC1", "XYZ123")
        check(Answer.OFF, "[A-Z]{3}[0-9]+", "ABC", "ABC1x", "xABC1")
        check(Answer.OK, "a|ab", "a", "ab")
        check(Answer.OFF, "(?=a)", "a")
        check(Answer.OK, "(a)|b\\1", "a", "b")
        // A look keeps the groups it matched, and one that must not match keeps none.
        check(Answer.OK, "(?=(a+))\\1", "aaa")
        check(Answer.OK, "(?!(a)b)a?\\1c?", "ac", "a")
        // A group in a loop is empty again at each round.
        check(Answer.OFF, "(?:(a)|b)*\\1c", "abac")
    }

    @Test
    fun a_pattern_that_does_not_parse_asks_for_nothing() {
        for (p in listOf("[", "a)(b", "(", "*", "a{2,1}", "\\", "(?<a", "\\2(a)", "[b-a]", "\\u{110000}")) check(Answer.OK, p, "zzz")
    }

    @Test
    fun a_pattern_that_only_a_script_knows_is_unknown() {
        check(Answer.UNKNOWN, "\\p{Script=Greek}", "x")
        check(Answer.UNKNOWN, "(?i:a)", "x")
        check(Answer.UNKNOWN, "\\p{L}", "\uD835\uDC00")
    }

    @Test
    fun a_pattern_that_takes_too_much_work_asks_for_nothing() {
        val many = "a".repeat(3000)
        check(Answer.OK, "(.*a){20}b", many, many.take(50))
        check(Answer.OK, "(a|b)*", "ab".repeat(1_000_000))
        check(Answer.OFF, "(a|b)*", "ab".repeat(50_000) + "c")
        check(Answer.OK, "(".repeat(20_000) + ")".repeat(20_000), "a")
        check(Answer.OK, "[".repeat(20_000) + "]".repeat(20_000), "a")
        check(Answer.OK, "(?:".repeat(50) + "a" + "{1000})".repeat(50), "a")
        check(Answer.OK, "(?:".repeat(50) + "{100000})".repeat(50), "a")
        check(Answer.OK, "(?:){100000000}", "a")
        check(Answer.OK, "((((a*)*)*)*)*b", many)
        check(Answer.OK, "(?=".repeat(90) + "(.*a){20}b" + ")".repeat(90), many)
        check(Answer.OK, "[" + "a-c".repeat(30_000) + "]*x", many)
        check(Answer.OK, "(a*)\\1\\1\\1\\1x", many)
        val parts = List(50_000) { "a@b" }
        assertEquals(Answer.OFF, InputPattern.match("(a|b)*x", parts.joinToString(","), parts))
        for (i in 0 until 2_000) InputPattern.match("(.*a){20}b$i", many)
    }
}
