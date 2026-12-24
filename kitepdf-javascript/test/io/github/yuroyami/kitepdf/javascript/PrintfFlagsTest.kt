package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** The flags of `util.printf` work as the Acrobat JavaScript reference and C give them (#1266). */
class PrintfFlagsTest {

    @Test
    fun the_sign_and_the_prefix_come_before_the_zeros(): TestResult = scriptTest {
        for ((call, expected) in listOf(
            "'%05d', -42" to "-0042", "'%+05d', 5" to "+0005", "'%08.2f', -1.5" to "-0001.50",
            "'% d', 5" to " 5", "'% d', -5" to "-5", "'% 05d', 5" to " 0005", "'%+ d', 5" to "+5",
            "'%#x', 255" to "0xff", "'%#X', 255" to "0XFF", "'%#x', 0" to "0", "'%#08x', 255" to "0x0000ff",
            "'%05d', 42" to "00042", "'%6d', -42" to "   -42", "'%x', 255" to "ff",
            "'%,009d', -1234" to "-0001,234", "'%05s', 'ab'" to "000ab",
        )) assertEquals(expected, evalInDocument("util.printf($call)"), "util.printf($call)")
    }
}
