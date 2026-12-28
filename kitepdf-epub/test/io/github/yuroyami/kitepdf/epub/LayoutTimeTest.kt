package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.TimeSource

/** The time to lay a chapter out grows with its length, however deep its boxes nest and however long its words are. */
class LayoutTimeTest {

    private fun layout(body: String): Pair<EpubDocument, Duration> {
        val start = TimeSource.Monotonic.markNow()
        val book = EpubDocument.open(EpubFixtures.epub(body), EpubSettings(pageWidth = 400.0, pageHeight = 600.0))
        assertTrue(book.pages.size > 0)
        return book to start.elapsedNow()
    }

    @Test
    fun nested_inline_blocks_do_not_double_the_time_with_each_level() {
        val open = """<div style="display:inline-block">"""
        val (book, took) = layout(open.repeat(28) + "<p>text here</p>" + "</div>".repeat(28))
        assertTrue(took.inWholeMilliseconds < 3_000, "$took")
        assertTrue("text here" in book.pages[0].extractText())
    }

    @Test
    fun one_long_word_takes_no_more_than_its_length() {
        layout("<p>${"a".repeat(20_000)}</p>")
        val letters = 400_000
        val (book, took) = layout("<p>${"abcdefgh".repeat(letters / 8)}</p>")
        assertTrue(took.inWholeMilliseconds < 20_000, "$took")
        assertEquals(letters, book.pages.sumOf { page -> page.extractText().count { it in 'a'..'h' } })
    }
}
