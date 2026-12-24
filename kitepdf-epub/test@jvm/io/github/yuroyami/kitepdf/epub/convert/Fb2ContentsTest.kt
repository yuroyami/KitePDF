package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.epub.EpubDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The contents of an FB2 book, whose sections mostly have no id of their own (#946). */
class Fb2ContentsTest {

    @Test
    fun an_entry_for_a_section_inside_a_chapter_goes_to_that_section() {
        val words = "<p>" + "word ".repeat(1500) + "</p>"
        val doc = EpubDocument.openFb2(
            """<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><description><title-info><book-title>B</book-title></title-info></description>
            <body><section><title><p>One</p></title>$words<section><title><p>Inner</p></title><p>here</p></section></section></body></FictionBook>""".encodeToByteArray(),
        )
        val inner = doc.tableOfContents.entries.single().children.single()
        val at = doc.locate(doc.bookmarkOf(inner.href + "#" + inner.fragment)!!)
        assertTrue(at.page > 0, "the section is pages into the chapter")
        assertEquals(true, "Inner" in doc.page(at).textContent().plainText)
    }
}
