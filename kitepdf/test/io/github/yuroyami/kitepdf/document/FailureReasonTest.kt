package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.archivekodec.archive.EntrySpec
import io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriteOptions
import io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriter
import io.github.yuroyami.archivekodec.archive.zip.ZipEncryption
import io.github.yuroyami.archivekodec.archive.zip.ZipWriteOptions
import io.github.yuroyami.archivekodec.archive.zip.ZipWriter
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFileParts
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What [KiteDoc] says of a document that does not open, and the locked, split and cut comics that do (#1431, #1432, #1438, #1449). */
class FailureReasonTest {

    private class Source(val bytes: ByteArray, val failsFrom: Long = Long.MAX_VALUE, override val size: Long = bytes.size.toLong()) : KiteByteSource {
        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (position + length > failsFrom) throw IllegalStateException("the disk is gone")
            if (position >= bytes.size) return -1
            val n = minOf(length.toLong(), bytes.size - position).toInt()
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
            return n
        }
    }

    private fun bmp(width: Int): ByteArray {
        val row = (width * 3 + 3) / 4 * 4
        val b = ByteArray(54 + row)
        fun le(at: Int, v: Int, n: Int) { for (i in 0 until n) b[at + i] = (v ushr (8 * i)).toByte() }
        b[0] = 'B'.code.toByte(); b[1] = 'M'.code.toByte()
        le(2, b.size, 4); le(10, 54, 4); le(14, 40, 4); le(18, width, 4); le(22, 1, 4); le(26, 1, 2); le(28, 24, 2); le(34, row, 4)
        return b
    }

    private val pages = List(3) { EntrySpec.file("$it.bmp", bmp(10 + it)) }
    private val comic = ZipWriter.write(pages)
    private val pdf = PdfBuilder().page { }.build()

    /** The reason that both ways to open [bytes] give. */
    private fun reasonOf(bytes: ByteArray): KiteFailureReason {
        val fromBytes = assertFailsWith<KiteFormatException> { KiteDoc.open(bytes) }
        val fromSource = assertFailsWith<KiteFormatException> { KiteDoc.open(Source(bytes)) }
        assertEquals(fromBytes.reason, fromSource.reason, "${fromBytes.message} / ${fromSource.message}")
        return fromBytes.reason
    }

    @Test
    fun each_reason_comes_from_a_file() {
        val damaged = pdf.decodeToString().replace("/Type", "/Typo").replace("/Pages", "/Pagez").replace("/Root", "/Boot").encodeToByteArray()
        assertEquals(KiteFailureReason.Damaged, reasonOf(damaged))
        assertEquals(KiteFailureReason.CutOff, reasonOf(pdf.copyOf(40)))
        assertEquals(KiteFailureReason.CutOff, reasonOf(comic.copyOf(50)))
        assertEquals(KiteFailureReason.Unsupported, reasonOf("neither one nor the other".encodeToByteArray()))
        assertEquals(KiteFailureReason.Unsupported, reasonOf(ZipWriter.write(listOf(EntrySpec.file("a.txt", ByteArray(3))))))
        assertEquals(KiteFailureReason.TooLarge, assertFailsWith<KiteFormatException> { KiteDoc.open(Source(ByteArray(2000)), maxWholeBytes = 1000) }.reason)
        assertEquals(KiteFailureReason.ReadFailed, assertFailsWith<KiteFormatException> { KiteDoc.open(Source(comic, failsFrom = 0)) }.reason)
        assertEquals(KiteFailureReason.ReadFailed, assertFailsWith<KiteFormatException> { KiteDoc.open(Source(comic, failsFrom = comic.size - 5L)) }.reason)
        val locked = SevenZipWriter.write(pages, SevenZipWriteOptions { password = "p".toCharArray(); keyDerivationPower = 6 })
        assertEquals(KiteFailureReason.PasswordNeeded, assertFailsWith<KiteWrongPasswordException> { KiteDoc.open(locked) }.reason)
        val parts = KiteFileParts("a.7z.001") { null }
        val part = SevenZipWriter.write(pages).let { it.copyOf(it.size / 2) }
        val missing = assertFailsWith<KiteFormatException> { KiteDoc.open(Source(part), parts) }
        assertEquals(KiteFailureReason.PartMissing, missing.reason)
        assertTrue("a.7z.002" in missing.message!!, missing.message)
    }

    @Test
    fun a_pdf_whose_source_fails_says_so() {
        // Padded, so that the start of the file reads and the rest does not.
        val long = pdf.copyOf(9) + ("%" + "x".repeat(200_000) + "\n").encodeToByteArray() + pdf.copyOfRange(9, pdf.size)
        for (from in listOf(5_000L, 150_000L, long.size - 100L)) {
            assertEquals(KiteFailureReason.ReadFailed, assertFailsWith<KiteFormatException>("from $from") { KiteDoc.open(Source(long, failsFrom = from)) }.reason, "from $from")
        }
    }

    @Test
    fun an_app_can_give_parts_for_every_file() {
        val none = { _: String -> null }
        // Only an archive is cut into numbered files.
        assertEquals(1, KiteDoc.open(Source(pdf), KiteFileParts("report.2024", none)).pageCount)
        assertEquals(3, KiteDoc.open(Source(comic), KiteFileParts("Saga.02", none)).pageCount)
        // A comic without its end is cut off, and asks for no part.
        val cut = comic.copyOf(comic.size - 10)
        for (name in listOf("comic.cbz", "comic.zip")) assertEquals(3, KiteDoc.open(Source(cut), KiteFileParts(name, none)).pageCount, name)
    }

    private fun widths(document: KiteDocument) = document.pages.map { it.displayWidth }

    @Test
    fun a_locked_comic_opens_with_the_password() {
        val zip = ZipWriter.write(pages, ZipWriteOptions { encryption = ZipEncryption("p".toCharArray()) })
        val sevenZip = SevenZipWriter.write(pages, SevenZipWriteOptions { password = "p".toCharArray(); keyDerivationPower = 6 })
        for (bytes in listOf(zip, sevenZip)) {
            assertEquals(listOf(10.0, 11.0, 12.0), widths(KiteDoc.open(bytes, "p")))
            assertEquals(listOf(10.0, 11.0, 12.0), widths(KiteDoc.open(Source(bytes), "p")))
            assertFailsWith<KiteWrongPasswordException> { KiteDoc.open(bytes, "q") }
            assertFailsWith<KiteWrongPasswordException> { KiteDoc.open(Source(bytes)) }
        }
    }

    @Test
    fun a_document_opens_with_the_files_beside_it() {
        val sevenZip = SevenZipWriter.write(pages)
        val files = mapOf("a.7z.001" to sevenZip.copyOf(60), "a.7z.002" to sevenZip.copyOfRange(60, sevenZip.size), "b.cbz" to comic, "c.pdf" to pdf)
        for (name in files.keys) {
            val document = KiteDoc.open(Source(files.getValue(name)), KiteFileParts(name) { other -> files[other]?.let(::Source) })
            if (name == "c.pdf") assertEquals(1, document.pageCount) else assertEquals(listOf(10.0, 11.0, 12.0), widths(document), name)
        }
    }

    @Test
    fun a_cut_comic_opens_and_says_that_it_is_cut() {
        assertFalse(KiteDoc.open(comic).isCutOff)
        val second = (4 until comic.size).filter { comic[it - 4] == 0x50.toByte() && comic[it - 3] == 0x4B.toByte() && comic[it - 2].toInt() == 3 }[1]
        for (document in listOf(KiteDoc.open(comic.copyOf(second + 10)), KiteDoc.open(Source(comic.copyOf(second + 10))))) {
            assertTrue(document.isCutOff)
            assertEquals(listOf(10.0), widths(document))
        }
    }
}
