package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteWarnings
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One entry of the cross-reference table that does not lead to its object starts one scan of the file,
 * and the object is found, as MuPDF and Poppler find it (#1169).
 */
@OptIn(KiteRawApi::class)
class WrongOffsetTest {

    @AfterTest
    fun tearDown() {
        KiteWarnings.sink = null
    }

    private val font = "/MediaBox [0 0 200 200] /Resources << /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >>"

    private fun content(n: Int) = "BT /F1 12 Tf 20 100 Td (PAGE$n) Tj ET"

    private val objects: List<Any> = listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R 5 0 R 7 0 R] /Count 3 >>") +
        (1..3).flatMap { listOf("<< /Type /Page /Parent 2 0 R $font /Contents ${2 * it + 2} 0 R >>", TestPdf.stream(content(it))) }

    /** [pdf] with 7 added to the table's offset of each of [numbers]. */
    private fun shift(pdf: ByteArray, vararg numbers: Int): ByteArray {
        val text = pdf.map { (it.toInt() and 0xFF).toChar() }.toCharArray().concatToString()
        val table = text.lastIndexOf("0000000000 65535 f")
        val out = pdf.copyOf()
        for (n in numbers) {
            val at = table + 20 * n
            (text.substring(at, at + 10).toInt() + 7).toString().padStart(10, '0').encodeToByteArray().copyInto(out, at)
        }
        return out
    }

    private fun lastIndexOf(bytes: ByteArray, needle: String): Int =
        (0..bytes.size - needle.length).last { i -> needle.indices.all { bytes[i + it] == needle[it].code.toByte() } }

    private val expected = listOf("PAGE1", "PAGE2", "PAGE3")

    private fun texts(doc: PdfDocument) = doc.pages.map { it.extractText().trim() }

    @Test
    fun an_object_at_a_wrong_offset_is_found() {
        val pdf = TestPdf.build(objects)
        for (numbers in listOf(intArrayOf(), intArrayOf(6), intArrayOf(5), intArrayOf(3, 4, 5, 6, 7, 8))) {
            val warned = ArrayList<String>()
            KiteWarnings.sink = { warned.add(it) }
            val doc = PdfDocument.open(shift(pdf, *numbers))
            assertFalse(doc.isRepaired)
            assertEquals(expected, texts(doc), numbers.toList().toString())
            assertEquals(numbers.isNotEmpty(), doc.isRepaired)
            assertEquals(if (numbers.isEmpty()) 0 else 1, warned.size, "$warned")
        }
    }

    @Test
    fun a_source_is_scanned_once_and_a_missing_object_scans_no_more() {
        val pdf = shift(TestPdf.build(objects + TestPdf.Stream("", ByteArray(400_000) { 32 }) + "(ten)" + "(eleven)"), 6, 10)
        // Object 11 has no header any more, so the file does not hold it.
        "xx".encodeToByteArray().copyInto(pdf, lastIndexOf(pdf, "11 0 obj"))
        val source = ArraySource(pdf)
        val doc = PdfDocument.open(source)
        assertEquals(expected, texts(doc))
        val once = source.fetched
        assertNull(doc.resolve(PdfReference(11, 0)))
        assertNull(doc.resolve(PdfReference(11, 0)))
        assertTrue(source.fetched - once < 100_000, "${source.fetched - once} bytes read again")
    }

    @Test
    fun an_incremental_save_writes_the_corrected_table() {
        val doc = PdfDocument.open(shift(TestPdf.build(objects), 6))
        assertEquals(expected, texts(doc))
        val saved = PdfDocument.open(doc.edit().apply { setInfo(title = "t") }.saveIncremental())
        assertEquals(expected, texts(saved))
        assertFalse(saved.isRepaired)
    }

    private fun encrypted(): ByteArray {
        val pdf = EncryptedPdf(4, 4, "/CF << /StdCF << /CFM /AESV2 >> >> /StmF /StdCF /StrF /StdCF")
        val body = objects.mapIndexed { i, o -> if (o is TestPdf.Stream) TestPdf.Stream("/Filter /FlateDecode", pdf.aes(i + 1, Zlib.encode(o.data))) else o }
        return pdf.build(body + "<< /Title <${EncryptedPdf.hex(pdf.aes(9, "Secret title".encodeToByteArray()))}> >>", info = "/Info 9 0 R")
    }

    @Test
    fun an_encrypted_file_stays_encrypted() {
        for (numbers in listOf(intArrayOf(10), intArrayOf(6), intArrayOf(9))) {
            val doc = PdfDocument.open(shift(encrypted(), *numbers))
            assertTrue(doc.isEncrypted)
            assertEquals(expected, texts(doc), numbers.toList().toString())
            assertEquals("Secret title", doc.info.title)
        }
        // The dictionary is gone from the file, so nothing can read it.
        val text = encrypted()
        "xx".encodeToByteArray().copyInto(text, lastIndexOf(text, "10 0 obj"))
        assertFailsWith<io.github.yuroyami.kitepdf.core.PdfFormatException> { PdfDocument.open(text) }
    }

    /** MuPDF, PDFium and Poppler read these files, whose streams are not encrypted. */
    @Test
    fun an_encrypt_entry_that_leads_to_no_object_means_no_encryption() {
        for (entry in listOf("99 0 R", "0 0 R", "5", "null")) {
            for (broken in listOf(false, true)) {
                val pdf = TestPdf.build(objects).decodeToString().replace("trailer\n<<", "trailer\n<< /Encrypt $entry")
                assertTrue("/Encrypt $entry" in pdf)
                val doc = PdfDocument.open((if (broken) pdf.replace("startxref\n", "startxref\n9") else pdf).encodeToByteArray())
                assertFalse(doc.isEncrypted, entry)
                assertEquals(expected, texts(doc), entry)
                assertEquals(broken, doc.isRepaired, entry)
            }
        }
        // The table lacks the dictionary, and the file has it.
        val lacking = encrypted()
        val at = lastIndexOf(lacking, "0000000000 65535 f") - "0 11\n".length
        "0 10".encodeToByteArray().copyInto(lacking, at)
        val doc = PdfDocument.open(lacking)
        assertTrue(doc.isEncrypted)
        assertEquals(expected, texts(doc))
    }
}
