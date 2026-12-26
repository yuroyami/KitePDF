package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteOutlineItem
import io.github.yuroyami.kitepdf.epub.EpubDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The outline and the language of a book made from one file come from the file, or there are none (#1229). */
class ConvertedOutlineTest {

    private fun html(markup: String) = EpubDocument.openHtml(markup.encodeToByteArray())

    /** The titles of [items] with their children in brackets. */
    private fun titles(items: List<KiteOutlineItem>): String =
        items.joinToString(", ") { it.title + if (it.children.isEmpty()) "" else " [${titles(it.children)}]" }

    @Test
    fun a_text_file_has_no_outline_and_no_language() {
        val book = EpubDocument.openText("One paragraph.\n\n".repeat(20_000).encodeToByteArray(), title = "My book")
        assertTrue(book.chapterCount > 1)
        assertEquals(emptyList(), book.outline)
        assertNull(book.epubMetadata.language)
        assertNull(book.metadata.language)
        assertEquals("My book", book.metadata.title)
    }

    @Test
    fun an_html_page_gives_its_headings_and_its_language() {
        val book = html(
            """<!DOCTYPE html><html lang="de"><head><title>Seite</title><style>/* <h1>no</h1> */</style>
            <script>var s = "<h1>no</h1>";</script></head><body>
            <!-- <h1>no</h1> --><h1>Erster &amp; <em>Teil</em></h1><p>Text</p><h2 id="own" class="a>b">Unter</h2><p>Text</p><h4>Tief</h4>
            <h2>Zweiter<h1>Neuer Teil</h1><h1> </h1></body></html>""",
        )
        assertEquals("de", book.metadata.language)
        assertEquals("Erster & Teil [Unter [Tief], Zweiter], Neuer Teil", titles(book.outline))
        val under = book.outline[0].children[0]
        assertEquals("own", (under.target as KiteBookmark.Flow).fragment)
        // Each entry goes to its heading.
        for ((item, word) in listOf(book.outline[0] to "Erster", under to "Unter", book.outline[1] to "Neuer")) {
            val hit = book.locate(item.target!!)
            assertTrue(word in book.page(hit).textContent().plainText, item.title)
        }
        // The script and the style kept their text.
        assertTrue("no" !in book.page(book.locate(book.outline[0].target!!)).textContent().plainText)
    }

    @Test
    fun a_heading_below_the_first_page_has_its_own_page() {
        val filler = "<p>Words of the page.</p>".repeat(200)
        val book = html("<html><body><h1>One</h1>$filler<h1>Two</h1>$filler</body></html>")
        book.pages.size
        val pages = book.outline.map { assertNotNull(it.pageIndex) }
        assertEquals(0, pages[0])
        assertTrue(pages[1] > 0)
        assertTrue("Two" in book.pages[pages[1]].textContent().plainText)
    }

    @Test
    fun an_html_page_with_neither_has_none() {
        val book = html("<!DOCTYPE html><html><body><p>Only text.</p></body></html>")
        assertEquals(emptyList(), book.outline)
        assertNull(book.metadata.language)
    }

    @Test
    fun an_xhtml_page_reads_the_same_way() {
        val book = html(
            """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml" xml:lang="fr"><head><title/><script src="a.js"/></head>
            <body><h1>Un</h1><p><![CDATA[<h1>no</h1>]]></p><h2>Deux</h2></body></html>""",
        )
        assertEquals("fr", book.metadata.language)
        assertEquals("Un [Deux]", titles(book.outline))
    }

    /** A page that names ids as this reader does keeps them, and its headings get others, in one pass over the text. */
    @Test
    fun a_made_id_is_new_to_the_page() {
        val page = HtmlHeadings.read("<h1>One</h1><h2 id=\"kite-heading-1\">Two</h2><p id=\"kite-heading-7\">x</p><h2>Three</h2>", xhtml = false)
        val ids = Regex("id=\"([^\"]+)\"").findAll(page.markup).map { it.groupValues[1] }.toList()
        assertEquals(listOf("kite-heading-8", "kite-heading-1", "kite-heading-7", "kite-heading-9"), ids)
        val start = TimeSource.Monotonic.markNow()
        val hostile = "<h1>a</h1>" + "kite-".repeat(40_000) + "heading-" + "kite-heading-".repeat(20_000) + "9".repeat(40_000)
        assertEquals(1, HtmlHeadings.read(hostile, xhtml = false).contents("a.xhtml").size)
        assertTrue(start.elapsedNow() < 10.seconds, "took ${start.elapsedNow()}")
    }

    /** One pass over the page, also over markup that never closes. */
    @Test
    fun broken_markup_takes_one_pass() {
        val start = TimeSource.Monotonic.markNow()
        for (part in listOf("<h1>", "<h1 ", "<", "<!--", "<script>", "<h1 a=\"", "</h1", "<h1 id=x>a", "<![CDATA[")) {
            for (xhtml in listOf(false, true)) HtmlHeadings.read(part.repeat(20_000), xhtml)
        }
        assertTrue(start.elapsedNow() < 60.seconds, "took ${start.elapsedNow()}")
    }
}
