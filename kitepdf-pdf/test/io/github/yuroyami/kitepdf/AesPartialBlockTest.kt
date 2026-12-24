package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.crypto.Aes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * AES works on blocks of 16 bytes. Data that does not end with a whole block gives what its whole
 * blocks hold, as MuPDF, Poppler and PDFium read it: one line end that a writer counted in /Length
 * lost the whole page (#1146).
 */
class AesPartialBlockTest {

    private val content = Zlib.encode("BT /F1 12 Tf 20 100 Td (PAGE1) Tj ET % ${"some more text to compress ".repeat(3)}".encodeToByteArray())

    private fun file(r: Int, damage: (ByteArray) -> ByteArray): ByteArray {
        val pdf = EncryptedPdf(if (r == 6) 5 else 4, r, "/CF << /StdCF << /CFM /${if (r == 6) "AESV3" else "AESV2"} /AuthEvent /DocOpen >> >> /StmF /StdCF /StrF /StdCF")
        return pdf.build(EncryptedPdf.onePage + TestPdf.Stream("/Filter /FlateDecode", damage(pdf.aes(4, content))))
    }

    @Test
    fun a_stream_with_bytes_past_its_last_block_keeps_its_page() {
        val damages = mapOf<String, (ByteArray) -> ByteArray>(
            "whole blocks" to { it },
            "a line feed too many" to { it + 10 },
            "CR and LF too many" to { it + byteArrayOf(13, 10) },
            "last 5 bytes missing" to { it.copyOf(it.size - 5) },
            "last 16 bytes missing" to { it.copyOf(it.size - 16) },
        )
        for (r in listOf(4, 6)) for ((what, damage) in damages) {
            val bytes = file(r, damage)
            assertEquals("PAGE1", PdfDocument.open(bytes).pages[0].extractText().trim(), "R$r, $what")
            assertEquals("PAGE1", PdfDocument.open(ArraySource(bytes)).pages[0].extractText().trim(), "R$r, $what, from a source")
        }
    }

    @Test
    fun short_and_odd_strings_decrypt_as_far_as_they_go() {
        val key = ByteArray(16) { it.toByte() }
        val text = "a title".encodeToByteArray()
        val encrypted = Aes.encryptCbc(key, ByteArray(16) { 9 }, text)
        assertContentEquals(text, Aes.decryptCbc(key, encrypted))
        assertContentEquals(text, Aes.decryptCbc(key, encrypted + 10))
        assertEquals(0, Aes.decryptCbc(key, ByteArray(0)).size)
        assertEquals(0, Aes.decryptCbc(key, encrypted.copyOf(15)).size)
        assertEquals(0, Aes.decryptCbc(key, encrypted.copyOf(20)).size)
    }
}
