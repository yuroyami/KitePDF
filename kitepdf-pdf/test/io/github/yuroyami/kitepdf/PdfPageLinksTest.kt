package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A PDF page gives the links that every format has, so that code for any page finds them (#1380). */
class PdfPageLinksTest {

    private fun document(links: List<String>, secondPage: String = ""): PdfDocument {
        val out = StringBuilder("%PDF-1.7\n")
        val offsets = ArrayList<Int>()
        fun add(body: String) { offsets += out.length; out.append("${offsets.size} 0 obj\n$body\nendobj\n") }
        add("<< /Type /Catalog /Pages 2 0 R /Names << /Dests << /Names [(end) [4 0 R /FitH 300]] >> >> >>")
        add("<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 600 800] >>")
        add("<< /Type /Page /Parent 2 0 R /Annots [${links.joinToString(" ") { "<< /Type /Annot /Subtype /Link $it >>" }}] >>")
        add("<< /Type /Page /Parent 2 0 R $secondPage >>")
        val xref = out.length
        out.append("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        for (o in offsets) out.append(o.toString().padStart(10, '0')).append(" 00000 n \n")
        out.append("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF")
        return PdfDocument.open(out.toString().encodeToByteArray())
    }

    private fun assertBox(expected: KiteRectangle, actual: KiteRectangle) {
        assertEquals(listOf(expected.left, expected.bottom, expected.right, expected.top), listOf(actual.left, actual.bottom, actual.right, actual.top))
    }

    @Test
    fun an_address_and_a_page_come_out_as_links() {
        val links = document(
            listOf(
                "/Rect [100 700 300 720] /A << /S /URI /URI (https://example.org/a) >>",
                "/Rect [10 20 30 60] /Dest [4 0 R /XYZ 0 500 null]",
                "/Rect [10 20 30 60] /A << /S /GoTo /D (end) >>",
                "/Rect [10 20 30 60] /Dest [4 0 R /Fit]",
            ),
        ).pages[0].hyperlinks
        assertEquals(listOf("https://example.org/a", null, null, null), links.map { it.uri })
        assertEquals(listOf(null, KiteBookmark.Page(1), KiteBookmark.Page(1), KiteBookmark.Page(1)), links.map { it.target })
        // Heights and boxes run down from the top of the page.
        assertEquals(listOf(null, 300.0, 500.0, null), links.map { it.targetY })
        assertBox(KiteRectangle(100.0, 80.0, 300.0, 100.0), links[0].rect)
        assertBox(KiteRectangle(10.0, 740.0, 30.0, 780.0), links[1].rect)
    }

    @Test
    fun a_link_that_does_something_else_stays_an_annotation() {
        val page = document(
            listOf(
                "/Rect [0 0 9 9] /A << /S /JavaScript /JS (app.beep()) >>",
                "/Rect [0 0 9 9] /A << /S /Named /N /NextPage >>",
                "/Rect [0 0 9 9] /Dest (nowhere)",
                "/Rect [0 0 9 9] /F 2 /A << /S /URI /URI (https://example.org/hidden) >>",
            ),
        ).pages[0]
        assertEquals(emptyList(), page.hyperlinks)
        assertEquals(4, page.annotations.size)
    }

    @Test
    fun a_link_follows_the_rotation_and_the_crop_box_of_both_pages() {
        val doc = document(listOf("/Rect [10 20 30 60] /Dest [3 0 R /XYZ 50 100 null]", "/Rect [10 20 30 60] /Dest [4 0 R /XYZ 50 100 null]"), "/Rotate 90 /CropBox [0 40 600 800]")
        val links = doc.pages[0].hyperlinks
        assertEquals(700.0, links[0].targetY)
        // Turned a quarter, the left edge of the page is its top.
        assertEquals(50.0, links[1].targetY)
        assertNull(links[1].uri)
    }
}
