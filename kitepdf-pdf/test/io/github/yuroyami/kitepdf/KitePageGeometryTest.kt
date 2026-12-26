package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.rasterGeometry
import kotlin.test.Test
import kotlin.test.assertEquals

/** A PDF page held as a [KitePage] keeps what the page says of itself (#1387). */
class KitePageGeometryTest {

    private fun page(entries: String): PdfPage {
        val content = "BT /F1 12 Tf 10 20 Td (second) Tj 0 50 Td (first) Tj ET"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [10 20 210.4 120] $entries /Resources << /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >> /Contents 4 0 R >>",
            "<< /Length ${content.length} >>\nstream\n$content\nendstream",
        )
        val body = objects.withIndex().joinToString("") { (i, o) -> "${i + 1} 0 obj\n$o\nendobj\n" }
        return PdfDocument.open("%PDF-1.7\n${body}trailer\n<< /Size 5 /Root 1 0 R >>\n".encodeToByteArray()).pages[0]
    }

    @Test
    fun the_image_has_the_size_and_the_matrix_of_the_pdf_call() {
        for (unit in listOf("", "/UserUnit 2.5", "/UserUnit 0", "/UserUnit -1")) {
            for (rest in listOf("", "/Rotate 90", "/Rotate 270 /CropBox [30 40 100 90.5]")) {
                val pdf = page("$unit $rest")
                val any: KitePage = pdf
                for (scale in listOf(1.0, 2.0, 1.37)) {
                    val expected = pdf.rasterGeometry(scale)
                    val actual = any.rasterGeometry(scale)
                    assertEquals(
                        Triple(expected.widthPx, expected.heightPx, expected.deviceCtm),
                        Triple(actual.widthPx, actual.heightPx, actual.deviceCtm), "$unit $rest at $scale",
                    )
                }
            }
        }
    }

    @Test
    fun the_text_is_the_one_of_the_pdf_call() {
        val pdf = page("")
        val any: KitePage = pdf
        assertEquals(pdf.extractText(), any.extractText())
        assertEquals(listOf("second", "first"), any.extractText().split(Regex("\\s+")).filter { it.isNotEmpty() })
    }
}
