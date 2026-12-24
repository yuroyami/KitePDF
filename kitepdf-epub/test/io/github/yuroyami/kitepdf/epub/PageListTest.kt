package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pages of the print edition and the landmarks of a book (#1219). */
class PageListTest {

    private val words = (1..900).joinToString(" ") { "word$it" }

    /** Two chapters. The mark of page 2 stands inside a paragraph over several screens, before `target`. */
    private val one = """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><style>.hide{display:none}</style></head><body>
        <span id="p1" epub:type="pagebreak"></span><p>$words <span id="p2" epub:type="pagebreak"></span>target $words</p>
        <p>Then <span id="p3" class="hide" role="doc-pagebreak">3</span>hidden $words</p></body></html>"""
    private val two = """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1 id="top">Two</h1><p>$words</p></body></html>"""

    private fun book(version: String, manifest: String, spine: String, after: String, vararg files: Pair<String, String>): EpubDocument {
        val opf = """<package xmlns="http://www.idpf.org/2007/opf" version="$version" unique-identifier="uid">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">x</dc:identifier><dc:title>T</dc:title><dc:language>en</dc:language></metadata>
            <manifest><item id="a" href="text/a.xhtml" media-type="application/xhtml+xml"/><item id="b" href="text/b.xhtml" media-type="application/xhtml+xml"/>$manifest</manifest>
            <spine$spine><itemref idref="a"/><itemref idref="b"/></spine>$after</package>"""
        val container = """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="E/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        return EpubDocument.open(
            EpubFixtures.storedZip(
                (listOf("META-INF/container.xml" to container, "E/content.opf" to opf, "E/text/a.xhtml" to one, "E/text/b.xhtml" to two) + files)
                    .map { it.first to it.second.encodeToByteArray() },
            ),
        )
    }

    private fun check(doc: EpubDocument) {
        assertEquals(listOf("i", "2", "3", "4"), doc.pageList.map { it.label })
        assertEquals(listOf(0, 0, 0, 1), doc.pageList.map { it.spineIndex })
        assertEquals("E/text/a.xhtml", doc.pageList[1].href)
        assertEquals("p2", doc.pageList[1].fragment)

        fun go(k: Int): KiteLocation = doc.pageList[k].let { doc.locate(doc.bookmarkOf(it.href!! + (it.fragment?.let { f -> "#$f" } ?: ""))!!) }
        fun text(at: KiteLocation) = doc.page(at).textContent().plainText
        val second = go(1)
        assertTrue(second.page > 0, "the mark is inside a long paragraph, not at its top")
        assertTrue("target" in text(second), "the page that shows the mark")
        assertTrue("hidden" in text(go(2)), "a mark that shows nothing has a place")

        assertEquals("i", doc.printPageOf(KiteLocation(0, 0)))
        assertEquals("i", doc.printPageOf(KiteLocation(0, second.page - 1)))
        assertEquals("2", doc.printPageOf(second))
        assertEquals("3", doc.printPageOf(KiteLocation(0, doc.pageCountIn(0) - 1)))
        assertEquals("4", doc.printPageOf(KiteLocation(1, 0)))
        assertEquals("4", doc.printPageOf(KiteLocation(1, 1)))
        assertEquals(doc.pageOf("E/text/a.xhtml#p2"), second.page)
    }

    @Test
    fun an_epub_3_book_gives_the_page_list_and_the_landmarks_of_its_navigation() {
        val nav = """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body>
            <nav epub:type="toc"><ol><li><a href="text/a.xhtml">One</a></li></ol></nav>
            <nav epub:type="page-list"><ol><li><a href="text/a.xhtml#p1">i</a></li><li><a href="text/a.xhtml#p2">2</a></li><li><a href="text/a.xhtml#p3">3</a></li><li><a href="text/b.xhtml">4</a></li></ol></nav>
            <nav epub:type="landmarks"><ol><li><a epub:type="cover" href="text/a.xhtml">Cover</a></li><li><a epub:type="bodymatter" href="text/b.xhtml#top">Start here</a></li></ol></nav></body></html>"""
        val doc = book("3.0", """<item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/>""", "", "", "E/nav.xhtml" to nav)
        check(doc)
        assertEquals(listOf("One"), doc.tableOfContents.entries.map { it.label })
        assertEquals(listOf("cover", "bodymatter"), doc.landmarks.map { it.type })
        val start = doc.landmarks[1]
        assertEquals("Start here", start.label)
        assertEquals("E/text/b.xhtml", start.href)
        assertEquals(1, start.spineIndex)
        assertEquals("top", start.fragment)
    }

    @Test
    fun an_epub_2_book_gives_the_page_list_of_its_ncx_and_the_guide_as_landmarks() {
        val ncx = """<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><navMap><navPoint id="n1" playOrder="1"><navLabel><text>One</text></navLabel><content src="text/a.xhtml"/></navPoint></navMap>
            <pageList><navLabel><text>Pages</text></navLabel>
            <pageTarget id="t1" type="front" value="1" playOrder="1"><navLabel><text>i</text></navLabel><content src="text/a.xhtml#p1"/></pageTarget>
            <pageTarget id="t2" type="normal" value="2" playOrder="2"><navLabel><text>2</text></navLabel><content src="text/a.xhtml#p2"/></pageTarget>
            <pageTarget id="t3" type="normal" value="3" playOrder="3"><navLabel><text/></navLabel><content src="text/a.xhtml#p3"/></pageTarget>
            <pageTarget id="t4" type="normal" value="4" playOrder="4"><navLabel><text>4</text></navLabel><content src="text/b.xhtml"/></pageTarget></pageList></ncx>"""
        val guide = """<guide><reference type="cover" title="Cover" href="text/a.xhtml"/><reference type="text" title="Start" href="text/b.xhtml#top"/></guide>"""
        val doc = book("2.0", """<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""", """ toc="ncx"""", guide, "E/toc.ncx" to ncx)
        check(doc)
        assertEquals(listOf("cover", "bodymatter"), doc.landmarks.map { it.type })
        assertEquals(listOf("Cover", "Start"), doc.landmarks.map { it.label })
        assertEquals("top", doc.landmarks[1].fragment)
    }

    @Test
    fun a_book_without_marks_has_no_page_list() {
        val doc = EpubDocument.open(EpubFixtures.epubWithToc())
        assertEquals(emptyList(), doc.pageList)
        assertEquals(emptyList(), doc.landmarks)
        assertNull(doc.printPageOf(KiteLocation(0, 0)))
    }
}
