package io.github.yuroyami.kitepdf.core.parser

import kotlin.test.Test
import kotlin.test.assertEquals

/** The encodings and the language codes of a text string (ISO 32000-1, 7.9.2.2; #1167). */
class TextStringTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun be(text: String) = bytes(0xFE, 0xFF) + ByteArray(text.length * 2) { i -> (text[i / 2].code shr if (i % 2 == 0) 8 else 0).toByte() }

    private fun le(text: String) = bytes(0xFF, 0xFE) + ByteArray(text.length * 2) { i -> (text[i / 2].code shr if (i % 2 == 0) 0 else 8).toByte() }

    private fun utf8(text: String) = bytes(0xEF, 0xBB, 0xBF) + text.encodeToByteArray()

    private fun text(b: ByteArray) = PdfString(b).asText()

    @Test
    fun utf16_reads_in_both_byte_orders() {
        val clef = charArrayOf('\uD834', '\uDD1E').concatToString()
        for (s in listOf("Überschrift", "日本語", "a${clef}b", "")) {
            assertEquals(s, text(be(s)))
            assertEquals(s, text(le(s)))
            assertEquals(s, text(utf8(s)))
        }
        // A last byte without its other half is dropped.
        assertEquals("ab", text(le("ab") + bytes(0x41)))
        assertEquals("ab", text(be("ab") + bytes(0x00)))
        assertEquals("", text(bytes(0xFF, 0xFE, 0x41)))
        assertEquals("é€", text(bytes(0xE9, 0xA0)))
    }

    @Test
    fun a_language_code_is_no_text() {
        val e = '\u001B'
        for (encode in listOf(::be, ::le, ::utf8)) {
            assertEquals("Hello", text(encode("${e}en-US${e}Hello")))
            assertEquals("Hello Welt", text(encode("${e}en${e}Hello ${e}deDE${e}Welt")))
            assertEquals("Hello", text(encode("Hello${e}fr$e")))
        }
        // Without its end nothing says what is code, so the text stays and the escape goes.
        assertEquals("en Hello", text(be("${e}en Hello")))
        assertEquals("one two", text(be("one$e two$e")))
        assertEquals("", text(be("$e")))
    }
}
