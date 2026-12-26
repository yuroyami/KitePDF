package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import kotlin.test.Test
import kotlin.test.assertEquals

/** The search over a document of any format (#1387). */
class KiteDocumentSearchTest {

    private class Page(private val words: String?) : KitePage {
        override val displayWidth = 100.0
        override val displayHeight = 100.0
        override fun displayToDeviceBase() = KiteMatrix.IDENTITY
        override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) {}
        override fun textContent(): KiteStructuredText? = words?.let {
            val line = KiteTextLine(it, KiteRectangle(0.0, 0.0, 10.0 * it.length, 10.0), DoubleArray(it.length + 1) { i -> i * 10.0 })
            KiteStructuredText(listOf(KiteTextBlock(listOf(line))))
        }
    }

    /** Chapters of pages. [counted] holds the chapters that were laid out, in order. */
    private class Book(private val chapters: List<List<Page>>) : KiteDocument {
        val counted = ArrayList<Int>()
        override val pageCount: Int get() = error("lays out the whole book")
        override val pages: List<KitePage> get() = error("lays out the whole book")
        override val chapterCount: Int get() = chapters.size
        override fun pageCountIn(chapter: Int): Int { counted += chapter; return chapters[chapter].size }
        override fun page(location: KiteLocation): KitePage = chapters[location.chapter][location.page]
    }

    @Test
    fun hits_carry_their_place_and_a_chapter_is_laid_out_only_when_the_search_gets_there() {
        val book = Book(listOf(listOf(Page("a Whale"), Page(null)), emptyList(), listOf(Page("none"), Page("whale, whale")), listOf(Page("whale"))))
        val hits = book.search("whale")
        assertEquals(emptyList(), book.counted)
        val iterator = hits.iterator()
        assertEquals(KiteLocation(0, 0), iterator.next().location)
        assertEquals(listOf(0), book.counted)
        val rest = List(2) { iterator.next() }
        assertEquals(listOf(0, 1, 2), book.counted)
        assertEquals(listOf(3 to KiteLocation(2, 1), 3 to KiteLocation(2, 1)), rest.map { it.pageIndex to it.location })
        assertEquals(4 to KiteLocation(3, 0), iterator.next().let { it.pageIndex to it.location })
        assertEquals(false, iterator.hasNext())
    }

    @Test
    fun the_options_count_and_an_empty_needle_finds_nothing() {
        val book = Book(listOf(listOf(Page("Whale whales"))))
        assertEquals(2, book.search("whale").count())
        assertEquals(1, book.search("whale", KiteSearchOptions(wholeWord = true)).count())
        assertEquals(1, book.search("whale", KiteSearchOptions(ignoreCase = false)).count())
        assertEquals(0, book.search("").count())
    }
}
