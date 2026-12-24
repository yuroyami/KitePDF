package sample

import io.github.yuroyami.kitepdf.cbz.CbzDocument
import io.github.yuroyami.kitepdf.document.KiteDoc
import io.github.yuroyami.kitepdf.svg.SvgDocument
import io.github.yuroyami.kitepdf.xps.XpsDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The documents that the sample makes for the other formats open as what they are. */
class DemoFormatsTest {

    @Test
    fun the_svg_moves() {
        val doc = assertIs<SvgDocument>(KiteDoc.open(DemoFormats.svg))
        assertNotNull(doc.pages.single().motion, "the kite should sway")
    }

    @Test
    fun the_comic_has_three_pages_and_a_bookmark_for_each() {
        val doc = assertIs<CbzDocument>(KiteDoc.open(DemoFormats.comic))
        assertEquals(3, doc.pageCount)
        assertEquals("The Kite", doc.metadata.title)
        assertEquals(listOf("Cover", "The wind", "The end"), doc.outline.map { it.title })
        assertEquals(400.0 / 300.0, doc.pages[0].let { it.displayWidth / it.displayHeight }, 0.01)
    }

    @Test
    fun the_xps_has_the_words_of_the_pdf() {
        val pdf = KiteDoc.open(DemoPdf.multipleFonts).pages[0].textContent()!!.plainText
        val doc = assertIs<XpsDocument>(KiteDoc.open(DemoFormats.xps))
        val words = doc.pages.single().textContent().plainText
        for (word in pdf.split(Regex("\\s+")).filter { it.isNotEmpty() }) assertTrue(word in words, "$word is missing in: $words")
    }
}
