package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals

/** A `<` that opens no tag shows, with the words after it, in an XHTML chapter and in an HTML one (HTML, 13.2.5.6; #1207). */
class LessThanTextTest {

    private fun lines(book: EpubDocument) = book.pages.flatMap { page -> page.textContent().blocks.map { b -> b.lines.joinToString(" ") { it.text }.trim() } }

    @Test
    fun the_words_after_it_stay_on_the_page() {
        for (text in listOf("if x < y then z", "i<3 you", "a <- b", "a <> b", "p<0.05")) {
            val body = "<p>$text</p><p>next</p>"
            assertEquals(listOf(text, "next"), lines(EpubDocument.open(EpubFixtures.epub(body))), "XHTML")
            assertEquals(listOf(text, "next"), lines(EpubDocument.openHtml("<!DOCTYPE html><html><body>$body</body></html>".encodeToByteArray())), "HTML")
        }
    }
}
