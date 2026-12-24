package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.text.WordBreaker
import io.github.yuroyami.kitepdf.core.text.WordBreakers
import io.github.yuroyami.kitepdf.core.text.WordScript
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Where a line of Thai ends, which puts no space between words (UAX #14, class SA; #1137). */
class PhraseBreakTest {

    private val words = listOf("ภาษา", "ไทย", "เป็น", "ภาษา", "ที่", "มี", "ระดับ", "เสียง", "ของ", "คำ", "แน่นอน", "เช่นเดียว", "กับ", "ภาษา", "จีน", "ใน", "ประเทศ", "ไทย")
    private val phrase = words.joinToString("")

    /** The longest word of the list at each place. */
    private val breaker = WordBreaker { text ->
        val out = ArrayList<Int>()
        var i = 0
        while (i < text.length) {
            i += words.filter { text.startsWith(it, i) }.maxOfOrNull { it.length } ?: 1
            out += i
        }
        out
    }

    private fun lines(text: String): List<String> =
        EpubDocument.open(EpubFixtures.epub("<p>$text</p>"), EpubSettings(pageWidth = 240.0, pageHeight = 640.0, margin = 20.0))
            .pages[0].textContent().blocks.single().lines.map { it.text }

    @AfterTest
    fun forget() = WordBreakers.register(null)

    @Test
    fun every_line_ends_at_a_word_of_the_breaker() {
        WordBreakers.register(breaker, WordScript.Thai)
        val text = phrase.repeat(4)
        val lines = lines(text)
        assertTrue(lines.size > 3, "$lines")
        assertEquals(text, lines.joinToString(""))
        val ends = breaker.boundaries(text)
        var at = 0
        for (line in lines) { at += line.length; assertTrue(at in ends, "'$line' ends inside a word") }
        // The words fill the line: the next one had no room.
        assertTrue(lines.dropLast(1).minOf { it.length } > 12, "$lines")
    }

    @Test
    fun without_a_breaker_a_line_ends_between_two_syllables() {
        val text = phrase.repeat(4)
        val lines = lines(text)
        assertEquals(text, lines.joinToString(""))
        val free = WordBreakers.syllableStarts(text)!!
        var at = 0
        for (line in lines.dropLast(1)) { at += line.length; assertTrue(free[at], "'$line' ends inside a syllable") }
    }
}
