package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Where a link goes that writes the id of its element percent-encoded (#1220). */
class AnchorPlaceTest {

    private fun words(n: Int) = (1..n).joinToString(" ") { "word$it" }
    private val path = "OEBPS/chapter1.xhtml"

    private fun open(body: String) = EpubDocument.open(EpubFixtures.epub(body, listOf("OEBPS/pic.bmp" to EpubFixtures.bmp2x1())))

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
