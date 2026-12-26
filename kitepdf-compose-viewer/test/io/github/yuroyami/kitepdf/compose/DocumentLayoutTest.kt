package io.github.yuroyami.kitepdf.compose

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals

/** The layout that a PDF asks for with its `/PageLayout` (ISO 32000-1 table 28, #1239). */
class DocumentLayoutTest {

    /** A PDF of one empty page with [entries] in its catalog. */
    private fun pdf(entries: String): PdfDocument {
        val bodies = listOf(
            "<< /Type /Catalog /Pages 2 0 R $entries >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 100 200] >>",
            "<< /Type /Page /Parent 2 0 R /Resources << >> >>",
        )
        val data = StringBuilder("%PDF-1.7\n")
        val offsets = bodies.mapIndexed { index, body ->
            data.length.also { data.append("${index + 1} 0 obj\n$body\nendobj\n") }
        }
        val xref = data.length
        data.append("xref\n0 ${bodies.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) data.append("${offset.toString().padStart(10, '0')} 00000 n \n")
        data.append("trailer\n<< /Size ${bodies.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return PdfDocument.open(data.toString().encodeToByteArray())
    }

    @Test
    fun a_pdf_gets_the_layout_of_its_page_layout() {
        for (rightToLeft in listOf(false, true)) {
            val direction = if (rightToLeft) "/ViewerPreferences << /Direction /R2L >>" else ""
            val paged = KiteDocLayout.Paged(reverseLayout = rightToLeft)
            val spread = KiteDocLayout.Spread(reverseLayout = rightToLeft)
            val expected = listOf(
                "" to paged,
                "/PageLayout /SinglePage" to paged,
                "/PageLayout /Sideways" to paged,
                "/PageLayout /OneColumn" to KiteDocLayout.Continuous(),
                "/PageLayout /TwoPageLeft" to spread,
                "/PageLayout /TwoPageRight" to spread,
                "/PageLayout /TwoColumnLeft" to spread,
                "/PageLayout /TwoColumnRight" to spread,
            )
            for ((entry, layout) in expected) {
                assertEquals(layout, KiteDocLayout.forDocument(pdf("$entry $direction")), "$entry $direction")
            }
            assertEquals(spread, KiteDocLayout.spreadFor(pdf(direction)))
        }
    }
}
