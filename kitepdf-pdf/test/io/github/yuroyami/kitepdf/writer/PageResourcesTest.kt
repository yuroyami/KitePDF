package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A page names the resources of its own content (ISO 32000-1, 7.8.3; #1090). */
class PageResourcesTest {

    private fun album(pages: Int): ByteArray {
        val builder = PdfBuilder()
        for (i in 0 until pages) {
            val image = PdfImage.rgb(ByteArray(12) { (i * 7 + it).toByte() }, 2, 2)
            builder.page { drawImage(image, 10.0, 10.0, 100.0, 100.0) }
        }
        return builder.build()
    }

    private fun names(document: PdfDocument, page: Int, kind: String): Set<String> =
        document.pages[page].resources?.getDict(kind, document)?.map?.keys.orEmpty()

    @Test
    fun a_document_grows_with_its_pages() {
        val hundred = album(100).size
        val twoHundred = album(200).size
        assertTrue(twoHundred < 2.2 * hundred, "$hundred and $twoHundred bytes")
    }

    @Test
    fun a_page_holds_what_it_draws() {
        val document = PdfDocument.open(
            PdfBuilder()
                .page { text(StandardFont.Helvetica, 12.0, 10.0, 10.0, "one"); setAlpha(0.5) }
                .page { text(StandardFont.Courier, 12.0, 10.0, 10.0, "two") }
                .page { raw("BT /F1 12 Tf (three) Tj ET") }
                .build(),
        )
        assertEquals(listOf(setOf("F1"), setOf("F2"), setOf("F1")), (0..2).map { names(document, it, "Font") })
        assertEquals(listOf(1, 0, 0), (0..2).map { names(document, it, "ExtGState").size })
        assertEquals("two", document.pages[1].extractText().trim())
        assertEquals("three", document.pages[2].extractText().trim(), "raw content may name a font of the document")
    }

    @Test
    fun a_copy_of_a_page_takes_its_one_image_along() {
        val album = PdfDocument.open(album(100))
        assertEquals(setOf("Im1"), names(album, 0, "XObject"))
        val other = PdfDocument.open(PdfBuilder().page { }.build())
        val copy = PdfDocument.open(other.edit().apply { appendPage(album, 0) }.saveRewritten())
        val text = copy.edit().saveRewritten().decodeToString()
        assertEquals(1, Regex("/Subtype */Image").findAll(text).count())
    }
}
