package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteLinkKind
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KitePageSide
import io.github.yuroyami.kitepdf.core.KiteReadingFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A book answers the members of `KiteDocument` and `KitePage` that the viewer reads without kitepdf-epub (#693). */
class EpubViewerMembersTest {

    /** A book of XHTML chapters, each given as its body markup, with [metadata] in its package. */
    private fun book(vararg chapters: Pair<String, String>, metadata: String = "", itemrefAttributes: String = ""): EpubDocument {
        val container = """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">""" +
            """<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        val items = chapters.indices.joinToString("") { """<item id="c$it" href="${chapters[it].first}" media-type="application/xhtml+xml"/>""" }
        val refs = chapters.indices.joinToString("") { """<itemref idref="c$it" $itemrefAttributes/>""" }
        val opf = """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">""" +
            """<metadata>$metadata</metadata><manifest>$items</manifest><spine>$refs</spine></package>"""
        val files = chapters.map { (name, body) ->
            "OEBPS/$name" to ("""<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml" """ +
                """xmlns:epub="http://www.idpf.org/2007/ops"><head></head><body>$body</body></html>""").encodeToByteArray()
        }
        return EpubDocument.open(
            EpubFixtures.storedZip(
                listOf(
                    "mimetype" to "application/epub+zip".encodeToByteArray(),
                    "META-INF/container.xml" to container.encodeToByteArray(),
                    "OEBPS/content.opf" to opf.encodeToByteArray(),
                ) + files,
            ),
        )
    }

    @Test
    fun a_page_gives_its_links_as_hyperlinks_with_href_and_kind() {
        val doc = book(
            "one.xhtml" to """<p>Text<a epub:type="noteref" href="#fn1">1</a> and <a href="https://example.com/a">out</a>.</p>
                <aside epub:type="footnote" id="fn1"><p>The note.</p></aside>""",
        )
        val page = doc.pages[0]
        val links = page.links
        val hyperlinks = page.hyperlinks
        assertEquals(links.map { it.href }, hyperlinks.map { it.href })
        assertEquals(links.map { it.rect }, hyperlinks.map { it.rect })
        val note = hyperlinks.single { it.href!!.endsWith("#fn1") }
        assertEquals(KiteLinkKind.NOTE_REFERENCE, note.kind)
        assertNull(note.uri, "a link inside the book is no address")
        val out = hyperlinks.single { it.href == "https://example.com/a" }
        assertEquals(KiteLinkKind.LINK, out.kind)
        assertEquals("https://example.com/a", out.uri)
    }

    @Test
    fun the_document_resolves_an_href_through_the_core_interface() {
        val doc = book("one.xhtml" to "<p>One</p>", "two.xhtml" to """<p id="x">Two</p>""")
        val core: KiteDocument = doc
        assertTrue(core.resolvesHrefs)
        assertEquals(doc.bookmarkOf("OEBPS/two.xhtml#x"), core.bookmarkOf("OEBPS/two.xhtml#x"))
        assertEquals(1, core.locate(core.bookmarkOf("OEBPS/two.xhtml#x")!!).chapter)
        assertEquals(0, core.chapterRevision)
        assertEquals(0, core.resourceRevision)
        assertEquals(0, doc.pages[0].contentVersion)
    }

    @Test
    fun the_reading_flow_follows_the_rendition_and_the_settings() {
        val plain = book("one.xhtml" to "<p>One</p>")
        assertEquals(KiteReadingFlow.PAGED, plain.readingFlow)
        val scrolled = """<meta property="rendition:flow">scrolled-continuous</meta>"""
        assertEquals(KiteReadingFlow.SCROLLED_CONTINUOUS, book("one.xhtml" to "<p>One</p>", metadata = scrolled).readingFlow)
        val doc = """<meta property="rendition:flow">scrolled-doc</meta>"""
        assertEquals(KiteReadingFlow.SCROLLED_DOC, book("one.xhtml" to "<p>One</p>", metadata = doc).readingFlow)
        // A reader that asked for pages keeps a scrolled book in pages.
        val paged = book("one.xhtml" to "<p>One</p>", metadata = scrolled)
        assertEquals(KiteReadingFlow.PAGED, paged.withSettings(paged.settings.copy(scrolled = false)).readingFlow)
    }

    @Test
    fun a_chapter_that_asks_for_no_spread_shows_alone_and_a_non_linear_chapter_says_so() {
        val doc = book(
            "one.xhtml" to "<p>One</p>",
            metadata = """<meta property="rendition:spread">none</meta>""",
            itemrefAttributes = """linear="no"""",
        )
        assertEquals(KitePageSide.ALONE, doc.spreadSideOf(KiteLocation(0, 0), landscape = true))
        assertEquals(false, doc.isLinear(0))
        assertNull(book("one.xhtml" to "<p>One</p>").spreadSideOf(KiteLocation(0, 0), landscape = true))
    }
}
