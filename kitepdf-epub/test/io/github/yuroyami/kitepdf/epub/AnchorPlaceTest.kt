package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Where a link goes: the page that shows its element (#1202), also when the link writes the id percent-encoded (#1220). */
class AnchorPlaceTest {

    private fun words(n: Int) = (1..n).joinToString(" ") { "word$it" }
    private val path = "OEBPS/chapter1.xhtml"

    private fun open(body: String) = EpubDocument.open(EpubFixtures.epub(body, listOf("OEBPS/pic.bmp" to EpubFixtures.bmp2x1())))

    @Test
    fun an_anchor_inside_a_long_paragraph_is_on_its_own_page() {
        val rows = listOf(
            """<a id="pg12">MARK</a>""", """<span id="pg12"/>MARK""", """<span id="pg12"></span> MARK""", """<a name="pg12"></a>MARK""",
            """<i>so <b id="pg12">MARK</b></i>""", """<img id="pg12" src="pic.bmp"/> MARK""", """<a href="x.xhtml"><img id="pg12" src="pic.bmp"/></a>MARK""",
        )
        for (mark in rows) {
            val doc = open("<p>${words(1500)} $mark ${words(900)}</p>")
            val page = doc.pageOf("$path#pg12")!!
            assertTrue(page >= 2, "$mark: page $page")
            assertTrue("MARK" in doc.page(KiteLocation(0, page)).textContent().plainText, "$mark: page $page shows it")
            assertEquals(page, doc.locate(doc.bookmarkOf("$path#pg12")!!).page, mark)
            assertEquals(page, assertNotNull(doc.locateFragment("$path#pg12")).location.page, mark)
        }
    }

    @Test
    fun an_entry_of_the_contents_goes_to_the_page_of_its_anchor() {
        for (mark in listOf("""<a id="head0">MARK</a>""", """<span id="head0"/>MARK""")) {
            val doc = EpubDocument.open(EpubFixtures.epubWithToc(1, listOf("<p>${words(1500)} $mark ${words(900)}</p>")))
            val page = doc.pageOf("$path#head0")!!
            // The contents have their pages once the book is laid out, as it is now.
            val entry = doc.outline.single()
            assertTrue(page >= 2 && "MARK" in doc.pages[page].textContent().plainText, "$mark: page $page")
            assertEquals(page, entry.pageIndex, mark)
            assertEquals(page, doc.locate(entry.target!!).page, mark)
        }
    }

    @Test
    fun an_anchor_at_the_end_of_a_paragraph_is_on_its_last_line() {
        val doc = open("""<p>${words(1500)} LAST<a id="end"/></p><p>next</p>""")
        val page = doc.pageOf("$path#end")!!
        assertTrue(page >= 2 && "LAST" in doc.page(KiteLocation(0, page)).textContent().plainText)
    }

    @Test
    fun an_anchor_before_a_block_is_on_the_block() {
        val doc = open("""<div>${words(1500)} <a id="n"></a><p style="page-break-before:always">NOTE</p></div>""")
        assertTrue("NOTE" in doc.page(KiteLocation(0, doc.pageOf("$path#n")!!)).textContent().plainText)
        val around = open("""<div>${words(1500)} <span id="n"><div style="page-break-before:always">NOTE</div></span></div>""")
        assertTrue("NOTE" in around.page(KiteLocation(0, around.pageOf("$path#n")!!)).textContent().plainText)
    }

    @Test
    fun a_percent_encoded_anchor_finds_its_element() {
        val fill = "<p>${words(900)}</p>"
        val doc = open("""$fill<p id="é1">target</p><p><a href="#%C3%A91">go</a></p><p id="𝄞">clef</p>""")
        val href = doc.pages.flatMap { it.links }.single().href
        val page = doc.pageOf(href)!!
        assertTrue(page > 0 && "target" in doc.pages[page].textContent().plainText)
        assertEquals("target", doc.linkTarget(href)?.text)
        assertEquals(page, doc.locate(doc.bookmarkOf(href)!!).page)
        assertEquals(1, doc.locateFragment(href)!!.rects.size)
        assertEquals(listOf("target"), doc.readingOrderOf(href).map { it.text })
        assertTrue(doc.pageOf("$path#%F0%9D%84%9E")!! > 0)
        assertNull(doc.linkTarget("$path#%C3%A92"))
    }

    @Test
    fun an_id_that_is_the_anchor_as_written_comes_first() {
        val doc = open("""<p id="A">decoded</p><p id="%41">written</p>""")
        assertEquals("written", doc.linkTarget("$path#%41")?.text)
        assertEquals(listOf("written"), doc.readingOrderOf("$path#%41").map { it.text })
    }
}
