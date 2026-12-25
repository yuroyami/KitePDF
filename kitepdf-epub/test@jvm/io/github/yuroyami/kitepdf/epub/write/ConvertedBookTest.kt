package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubSeries
import io.github.yuroyami.kitepdf.epub.TocEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** FB2, Kindle and HTML books saved as EPUB say what they said (#1375). */
class ConvertedBookTest {

    private fun EpubDocument.words(): String = (0 until chapterCount).joinToString(" ") { c ->
        (0 until pageCountIn(c)).joinToString(" ") { page(KiteLocation(c, it)).textContent().plainText }
    }.replace(Regex("\\s+"), " ").trim()

    private fun labels(e: List<TocEntry>): List<String> = e.flatMap { listOf(it.label) + labels(it.children) }

    private fun compare(was: EpubDocument, bytes: ByteArray): EpubDocument {
        val now = EpubDocument.open(bytes)
        assertEquals(was.chapterCount, now.chapterCount)
        assertEquals(was.words(), now.words())
        assertEquals(labels(was.tableOfContents.entries), labels(now.tableOfContents.entries))
        assertEquals(was.epubMetadata.title, now.epubMetadata.title)
        assertEquals(was.epubMetadata.creators, now.epubMetadata.creators)
        assertEquals(was.epubMetadata.description, now.epubMetadata.description)
        val zip = ZipReader(bytes)
        for (name in zip.names) if (name.endsWith("html") || name.endsWith(".opf") || name.endsWith(".ncx")) {
            assertEquals(emptyList(), KiteXml.wellFormednessErrors(zip.read(name)!!.decodeToString()), name)
        }
        return now
    }

    @Test
    fun an_fb2_book_keeps_its_text_and_its_metadata() {
        val now = EpubDocument.openFb2(EpubCheckTest.FB2.encodeToByteArray()).let { compare(it, it.edit().save()) }
        assertEquals("FB & Two", now.epubMetadata.title)
        assertEquals(EpubSeries("Winds", 2.0), now.epubMetadata.series)
        assertEquals("House", now.epubMetadata.publisher)
        assertEquals(listOf("9780000000002"), now.epubMetadata.identifiers.map { it.value })
        assertNotNull(now.resource(now.epubMetadata.coverImagePath!!))
    }

    @Test
    fun a_kindle_book_keeps_its_text_and_its_contents() {
        for (name in listOf("mobi/gutenberg-11-alice.mobi", "mobi/gutenberg-11-alice.azw3")) {
            val was = EpubDocument.openMobi(EpubCheckTest.corpus(name))
            val now = compare(was, was.edit().save())
            assertTrue(now.epubMetadata.coverImagePath != null, "$name has a cover")
            assertEquals(was.pageCount, now.pageCount, "$name lays out as it did")
        }
    }

    @Test
    fun tag_soup_keeps_its_words() {
        val was = EpubDocument.openHtml(EpubCheckTest.UGLY.encodeToByteArray())
        val now = EpubDocument.open(was.edit().save())
        // Words touch in other places when a line ends elsewhere, so this counts letters.
        // Words touch in other places when a line ends elsewhere, so this counts letters. A picture
        // that the page does not have leaves its alternative text, a reading outside of a ruby shows
        // now, and the one choice of a list, "o", is a part of a form, which goes.
        fun letters(text: String) = text.filter { it.isLetter() }.toList().sorted()
        assertEquals(letters(was.words() + "missing" + "q\"q" + "loose"), letters(now.words() + "o"))
    }
}
