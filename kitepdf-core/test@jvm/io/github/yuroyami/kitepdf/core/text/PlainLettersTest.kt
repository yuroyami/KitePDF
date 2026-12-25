package io.github.yuroyami.kitepdf.core.text

import java.text.Normalizer
import kotlin.test.Test
import kotlin.test.assertEquals

class PlainLettersTest {

    /** Every form is what the compatibility mapping of the JDK says, apart from the space or the tatweel that carries a mark. */
    @Test
    fun a_form_of_a_letter_becomes_the_letter_as_unicode_has_it() {
        val forms = ('\uFB50'..'\uFBB1') + ('\uFBD3'..'\uFBFF') + ('\uFE10'..'\uFE19') + ('\uFE30'..'\uFE44') + ('\uFE47'..'\uFE48') + ('\uFE76'..'\uFEFC')
        for (c in forms) {
            val expected = Normalizer.normalize("$c", Normalizer.Form.NFKC).trimStart(' ', '\u0640')
            // Some letters of the mapping have a mapping of their own, such as U+2026, which the JDK takes too.
            assertEquals(expected, Normalizer.normalize(plainLetters("$c"), Normalizer.Form.NFKC), "U+" + c.code.toString(16))
        }
        assertEquals("\u0633\u0644\u0627\u0645", plainLetters("\uFEB3\uFEFC\uFEE1"))
        assertEquals("fi \uFB01 \u0633", plainLetters("fi \uFB01 \u0633"))
    }
}
