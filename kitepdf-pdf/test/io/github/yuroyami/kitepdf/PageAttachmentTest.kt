package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The file of a paper clip on a page (ISO 32000-1, 12.5.6.15; #1152). */
class PageAttachmentTest {

    private fun document(names: Boolean) = PdfDocument.open(
        TestPdf.onePage(
            "", pageEntries = "/Annots [5 0 R 8 0 R 9 0 R 10 0 R 11 0 R]",
            catalogEntries = if (names) "/Names << /EmbeddedFiles << /Names [(key) 6 0 R] >> >>" else "",
            extra = listOf(
                "<< /Type /Annot /Subtype /FileAttachment /Rect [10 10 30 30] /Name /Paperclip /FS 6 0 R >>",
                "<< /Type /Filespec /F (invoice.txt) /UF (invoice.txt) /Desc (An invoice) /EF << /F 7 0 R >> >>",
                TestPdf.Stream("/Type /EmbeddedFile /Subtype /text#2Fplain", "hello".encodeToByteArray()),
                "<< /Type /Annot /Subtype /FileAttachment /Rect [10 40 30 60] >>",
                "<< /Type /Annot /Subtype /FileAttachment /Rect [10 70 30 90] /FS (outside.txt) >>",
                "<< /Type /Annot /Subtype /FileAttachment /Rect [10 70 30 90] /FS << /Type /Filespec /F (also outside.txt) >> >>",
                "<< /Type /Annot /Subtype /Text /Rect [10 70 30 90] /FS 6 0 R >>",
            ),
        ),
    )

    @Test
    fun an_annotation_gives_its_file() {
        val doc = document(names = false)
        val (clip, empty, outside, alsoOutside, note) = doc.pages[0].annotations.map { it.attachment }
        assertEquals("invoice.txt", clip!!.filename)
        assertEquals("invoice.txt", clip.name)
        assertEquals("An invoice", clip.description)
        assertEquals("text/plain", clip.mimeType)
        assertContentEquals("hello".encodeToByteArray(), clip.bytes)
        assertNull(empty)
        assertEquals("outside.txt", outside!!.filename)
        assertEquals(0, outside.bytes.size)
        assertEquals("also outside.txt", alsoOutside!!.filename)
        assertEquals(0, alsoOutside.bytes.size)
        assertNull(note)
        assertEquals(emptyList(), doc.attachments)
    }

    @Test
    fun a_file_in_both_places_is_in_each_list_once() {
        val doc = document(names = true)
        assertEquals(listOf("invoice.txt"), doc.attachments.map { it.filename })
        assertEquals(listOf("invoice.txt", "outside.txt", "also outside.txt"), doc.pageAttachments().map { it.filename })
    }
}
