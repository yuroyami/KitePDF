package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteWarnings
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.core.PdfFormatException
import io.github.yuroyami.kitepdf.core.font.Encodings
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.StandardFont
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/** How a typed password becomes bytes, and what a wrong one costs (ISO 32000-1, 7.6.3.3, Algorithm 2). */
class PasswordEncodingTest {

    @AfterTest
    fun tearDown() {
        KiteWarnings.sink = null
    }

    private fun file(password: ByteArray): ByteArray {
        val pdf = EncryptedPdf(2, 3, "", password)
        return pdf.build(EncryptedPdf.onePage + TestPdf.Stream("", pdf.rc4(4, "BT /F1 12 Tf 20 100 Td (PAGE1) Tj ET".encodeToByteArray())))
    }

    private fun pdfDoc(text: String) = ByteArray(text.length) { Encodings.pdfDocToUnicode.indexOf(text[it].code).toByte() }

    @Test
    fun an_old_file_takes_its_password_in_pdfdocencoding() {
        for (password in listOf("paéss", "pa€ss", "•pass’", "Šœ–—fi".replace("fi", "ﬁ"))) {
            val bytes = file(pdfDoc(password))
            assertEquals("PAGE1", PdfDocument.open(bytes, password).pages[0].extractText().trim(), password)
            assertEquals("PAGE1", PdfDocument.open(ArraySource(bytes), password).pages[0].extractText().trim(), password)
            assertEquals(true, PdfDocument.open(bytes, password, allowInvalidPassword = true).isAuthenticated, password)
        }
        assertEquals("PAGE1", PdfDocument.open(file("пароль".encodeToByteArray()), "пароль").pages[0].extractText().trim())
    }

    @Test
    fun a_character_that_the_encoding_lacks_opens_nothing() {
        assertFailsWith<KiteWrongPasswordException> { PdfDocument.open(file("pa?ss".encodeToByteArray()), "paжss") }
        assertFailsWith<KiteWrongPasswordException> { PdfDocument.open(file(pdfDoc("pa€ss")), "paess") }
    }

    /** 40 pages with noise, so a scan of the file shows in the bytes that the open reads. */
    private fun modern(objectStreams: Boolean): ByteArray {
        val builder = PdfBuilder()
        val noise = Random(5)
        repeat(40) { builder.page { text(StandardFont.Helvetica, 10.0, 10.0, 10.0, "PAGE$it"); drawImage(io.github.yuroyami.kitepdf.writer.PdfImage.rgb(noise.nextBytes(80 * 80 * 3), 80, 80), 0.0, 0.0, 9.0, 9.0) } }
        return PdfDocument.open(builder.build()).edit().apply { encrypt("secret", random = Random(6)) }.saveRewritten(objectStreams)
    }

    @Test
    fun a_wrong_password_reads_as_little_as_the_right_one() {
        val warned = ArrayList<String>()
        KiteWarnings.sink = { warned.add(it) }
        for (objectStreams in listOf(true, false)) {
            val bytes = modern(objectStreams)
            val right = ArraySource(bytes).also { PdfDocument.open(it, "secret") }.fetched
            for (password in listOf("", "wrong", "sécret")) {
                val source = ArraySource(bytes)
                assertFailsWith<KiteWrongPasswordException> { PdfDocument.open(source, password) }
                assertEquals(true, source.fetched <= right, "$password reads ${source.fetched} bytes, the right one $right")
            }
            val locked = PdfDocument.open(bytes, "wrong", allowInvalidPassword = true)
            assertFalse(locked.isAuthenticated)
            assertFalse(locked.isRepaired)
            // A catalog in an object stream needs the key, and then no page is there to count.
            if (objectStreams) assertFailsWith<PdfFormatException> { locked.pageCount } else locked.pageCount
            assertFalse(locked.isRepaired, "a lookup without the key is no damage")
        }
        assertEquals(emptyList(), warned.filter { "xref" in it || "repair" in it })
    }

    @Test
    fun a_damaged_table_with_a_password_still_repairs() {
        val text = modern(objectStreams = false)
        val at = (0..text.size - 9).last { i -> "startxref".indices.all { text[i + it] == "startxref"[it].code.toByte() } }
        "startxxxx".encodeToByteArray().copyInto(text, at)
        assertEquals("PAGE3", PdfDocument.open(text, "secret").pages[3].extractText().trim())
        assertFailsWith<KiteWrongPasswordException> { PdfDocument.open(text, "wrong") }
    }
}
