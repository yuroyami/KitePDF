package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.parser.Parser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Spaces between `stream` and the line end belong to the line, not to the data (ISO 32000-1, 7.3.8.1; #1163). */
class StreamKeywordSpaceTest {

    @Test
    fun a_page_reads_whatever_ends_the_stream_line() {
        val data = Zlib.encode("BT /F1 12 Tf 20 100 Td (PAGE1) Tj ET".encodeToByteArray())
        for (end in listOf("\n", "\r", "\r\n", " \n", " \r\n", "   \n")) {
            val head = "%PDF-1.4\n1 0 obj ${EncryptedPdf.onePage[0]} endobj 2 0 obj ${EncryptedPdf.onePage[1]} endobj 3 0 obj ${EncryptedPdf.onePage[2]} endobj\n" +
                "4 0 obj << /Filter /FlateDecode /Length ${data.size} >> stream$end"
            val pdf = head.encodeToByteArray() + data + "\nendstream endobj\ntrailer << /Root 1 0 R >>\n".encodeToByteArray()
            assertEquals("PAGE1", PdfDocument.open(pdf).pages[0].extractText().trim(), end.map { it.code }.toString())
        }
    }

    private fun body(source: String): String = assertIs<PdfStream>(Parser(source.encodeToByteArray()).readObject()).rawBytes.decodeToString()

    @Test
    fun spaces_that_are_data_stay() {
        assertEquals("  abc", body("<< /Length 5 >> stream\n  abc\nendstream"))
        assertEquals("  abc", body("<< /Length 5 >> stream  abc\nendstream"))
    }
}
