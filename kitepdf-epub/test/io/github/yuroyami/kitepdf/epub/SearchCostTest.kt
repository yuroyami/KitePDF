package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteSearchOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a search does beyond what it has to (#1050). */
class SearchCostTest {

    /** Six chapters of some pages each, with "whale" in the first and the fourth, and room for the pages of one. */
    private fun book(): EpubDocument = EpubDocument.open(
        EpubFixtures.epubMultiSpine(
            List(6) { c -> (1..60).joinToString("") { "<p>Chapter $c paragraph $it of plain text${if (it == 50 && c % 3 == 0) " with a white whale" else ""}.</p>" } },
        ),
        EpubSettings(pageWidth = 200.0, pageHeight = 200.0, margin = 10.0, layoutCacheBytes = 1L),
    )

    @Test
    fun a_word_that_is_not_in_the_book_lays_nothing_out_again() {
        val doc = book()
        assertEquals(0, doc.search("unicorn").count())
        assertEquals(6, doc.chapterLayouts)
        assertEquals(0, doc.search("unicorn").count())
        assertEquals(0, doc.search("Chapter 0 paragraph 1 of plain text. Chapter 0").count(), "a match stays in its block")
        assertEquals(6, doc.chapterLayouts)
        assertEquals(2, doc.search("WHITE whale").count())
        assertEquals(8, doc.chapterLayouts, "only the chapters with a hit")
        assertEquals(0, doc.search("WHITE", KiteSearchOptions(ignoreCase = false)).count())
        assertEquals(8, doc.chapterLayouts)
    }

    @Test
    fun the_first_hit_comes_before_the_second_chapter() {
        val doc = book()
        val first = doc.search("whale").first()
        assertTrue(doc.isChapterReady(0))
        assertFalse(doc.isChapterReady(1))
        assertEquals(0, first.location?.chapter)
    }

    @Test
    fun the_hits_are_those_of_the_pages() {
        val doc = book()
        val expected = doc.pages.flatMapIndexed { i, p -> p.textContent().search("whale", pageIndex = i, location = p.location) }
        repeat(2) {
            val hits = doc.search("whale").toList()
            assertEquals(expected.map { Triple(it.pageIndex, it.location, it.text) }, hits.map { Triple(it.pageIndex, it.location, it.text) })
            assertEquals(expected.map { h -> h.quads.map { it.toString() } }, hits.map { h -> h.quads.map { it.toString() } })
        }
    }
}
