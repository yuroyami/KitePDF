package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.archivekodec.archive.EntrySpec
import io.github.yuroyami.archivekodec.archive.zip.ZipWriter
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A book whose file lost its end opens with the chapters that are whole, and names the others (#1438). */
class CutOffBookTest {

    private fun chapter(n: Int) = "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>$n</title></head><body><p>Chapter $n</p></body></html>"

    private val entries = listOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\" version=\"1.0\"><rootfiles>" +
            "<rootfile full-path=\"OEBPS/book.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>",
        "OEBPS/book.opf" to "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>Cut</dc:title></metadata>" +
            "<manifest>" + (1..4).joinToString("") { "<item id=\"c$it\" href=\"c$it.xhtml\" media-type=\"application/xhtml+xml\"/>" } + "</manifest>" +
            "<spine>" + (1..4).joinToString("") { "<itemref idref=\"c$it\"/>" } + "</spine></package>",
    ) + (1..4).map { "OEBPS/c$it.xhtml" to chapter(it) }

    private val book = ZipWriter.write(entries.map { (name, text) -> EntrySpec.file(name, text.encodeToByteArray()) })

    /** Where the local header of entry [index] starts. */
    private fun startOf(index: Int): Int = (0..book.size - 4).filter { book[it] == 0x50.toByte() && book[it + 1] == 0x4B.toByte() && book[it + 2].toInt() == 3 }[index]

    @Test
    fun a_cut_book_has_its_whole_chapters_and_names_the_missing_ones() {
        val whole = EpubDocument.open(book)
        assertFalse(whole.isCutOff)
        assertEquals(emptyList(), whole.missingChapters)
        for (chapters in 1..3) {
            val cut = EpubDocument.open(book.copyOf(startOf(3 + chapters) + 10))
            assertTrue(cut.isCutOff)
            assertEquals(chapters, cut.chapterCount)
            assertEquals((chapters + 1..4).map { "OEBPS/c$it.xhtml" }, cut.missingChapters)
            assertTrue("Chapter $chapters" in cut.pages.last().extractText())
        }
    }

    @Test
    fun a_book_cut_before_its_first_chapter_says_so() {
        for (length in listOf(20, startOf(1) + 5, startOf(2) + 5, startOf(3) + 5)) {
            assertEquals(KiteFailureReason.CutOff, assertFailsWith<EpubFormatException>("at $length") { EpubDocument.open(book.copyOf(length)) }.reason)
        }
    }

    @Test
    fun a_book_under_drm_is_not_supported() {
        val drm = "<encryption xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\" xmlns:enc=\"http://www.w3.org/2001/04/xmlenc#\"><enc:EncryptedData>" +
            "<enc:EncryptionMethod Algorithm=\"http://www.w3.org/2001/04/xmlenc#aes128-cbc\"/><enc:CipherData><enc:CipherReference URI=\"OEBPS/c1.xhtml\"/></enc:CipherData></enc:EncryptedData></encryption>"
        val locked = ZipWriter.write((entries + ("META-INF/encryption.xml" to drm)).map { (name, text) -> EntrySpec.file(name, text.encodeToByteArray()) })
        assertEquals(KiteFailureReason.Unsupported, assertFailsWith<EpubFormatException> { EpubDocument.open(locked) }.reason)
    }
}
