package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.archivekodec.Codecs
import io.github.yuroyami.archivekodec.archive.EntrySpec
import io.github.yuroyami.archivekodec.archive.lha.LhaWriter
import io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriteOptions
import io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriter
import io.github.yuroyami.archivekodec.archive.tar.TarWriter
import io.github.yuroyami.archivekodec.archive.zip.ZipEncryption
import io.github.yuroyami.archivekodec.archive.zip.ZipStreamWriter
import io.github.yuroyami.archivekodec.archive.zip.ZipWriteOptions
import io.github.yuroyami.archivekodec.archive.zip.ZipWriter
import io.github.yuroyami.kitepdf.cbz.ArchiveFixtures.ArraySource
import io.github.yuroyami.kitepdf.cbz.ArchiveFixtures.bmp
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFileParts
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.toRgbaBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Comics that are locked, split into several files, or packed in an old or a rare way (#1431, #1432, #1435, #1436, #1449). */
class ComicContainersTest {

    private val pictures = listOf("1.bmp" to bmp(9, 7, 40), "2.bmp" to bmp(5, 11, 144), "10.bmp" to bmp(16, 3, 200))
    private val specs = pictures.map { (name, data) -> EntrySpec.file(name, data) }

    private fun pixels(page: io.github.yuroyami.kitepdf.core.KitePage) =
        assertNotNull(RecordingCanvas().also { page.renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Image>().single().image.toRgbaBytes())

    /** Each page of [comic] has the size and the pixels of its picture. */
    private fun check(comic: CbzDocument, what: String) {
        assertEquals(pictures.map { it.first }, comic.entryNames, what)
        for ((i, page) in comic.pages.withIndex()) {
            val plain = CbzPage({ pictures[i].second }, "plain")
            assertEquals(plain.displayWidth to plain.displayHeight, page.displayWidth to page.displayHeight, "$what, size of page $i")
            assertContentEquals(pixels(plain), pixels(page), "$what, page $i")
        }
    }

    private fun lockedComics(): Map<String, ByteArray> = mapOf(
        "ZIP, AES-256" to ZipWriter.write(specs, ZipWriteOptions { encryption = ZipEncryption("sésame".toCharArray()) }),
        "ZIP, ZipCrypto" to ZipWriter.write(specs, ZipWriteOptions { encryption = ZipEncryption.insecureZipCrypto("sésame".toCharArray()) }),
        "7z" to SevenZipWriter.write(specs, SevenZipWriteOptions { password = "sésame".toCharArray(); keyDerivationPower = 6 }),
        "7z, locked names" to SevenZipWriter.write(specs, SevenZipWriteOptions { password = "sésame".toCharArray(); keyDerivationPower = 6; encryptHeaders = true }),
    )

    @Test
    fun a_locked_comic_opens_with_its_password_alone() {
        for ((what, bytes) in lockedComics()) {
            check(CbzDocument.open(bytes, "sésame"), what)
            check(CbzDocument.open(ArraySource(bytes), "sésame"), "$what, from a source")
            for (password in listOf("", "wrong")) {
                assertFailsWith<KiteWrongPasswordException>("$what with '$password'") { CbzDocument.open(bytes, password) }
                assertFailsWith<KiteWrongPasswordException>("$what with '$password'") { CbzDocument.open(ArraySource(bytes), password) }
            }
            assertEquals(KiteFailureReason.PasswordNeeded, assertFailsWith<KiteWrongPasswordException> { CbzDocument.open(bytes) }.reason)
        }
    }

    @Test
    fun a_zip_page_packed_with_bzip2_or_xz_reads() {
        for ((method, codec) in listOf(12 to Codecs.BZIP2, 95 to Codecs.XZ)) {
            check(CbzDocument.open(ArchiveFixtures.zipOf(method, 0, pictures, codec::compress)), "method $method")
        }
    }

    @Test
    fun a_password_does_not_hurt_a_comic_without_one() {
        check(CbzDocument.open(ZipWriter.write(specs), "any"), "ZIP")
        check(CbzDocument.open(SevenZipWriter.write(specs), "any"), "7z")
    }

    @Test
    fun a_comic_packed_with_an_old_zip_method_opens() {
        check(CbzDocument.open(ArchiveFixtures.zipOf(1, 0, pictures, ArchiveFixtures::shrink)), "Shrink")
        for (factor in 2..5) check(CbzDocument.open(ArchiveFixtures.zipOf(factor, 0, pictures, ArchiveFixtures::reduce)), "Reduce $factor")
        check(CbzDocument.open(ArchiveFixtures.zipOf(6, 0, pictures, ArchiveFixtures::implode)), "Implode")
    }

    @Test
    fun an_lha_comic_and_a_compressed_tar_open() {
        val tar = TarWriter.write(specs)
        val comics = mapOf(
            "LHA" to LhaWriter.write(specs), "gzip" to Codecs.GZIP.compress(tar), "bzip2" to Codecs.BZIP2.compress(tar),
            "xz" to Codecs.XZ.compress(tar), "zstd" to Codecs.ZSTD.compress(tar),
        )
        for ((what, bytes) in comics) {
            val kind = if (what == "LHA") "LHA" else "TAR"
            assertEquals(kind, CbzDocument.archiveKindOf(bytes), what)
            assertEquals(kind, CbzDocument.archiveKindOf(ArraySource(bytes)), what)
            check(CbzDocument.open(bytes), what)
            check(CbzDocument.open(ArraySource(bytes)), "$what, from a source")
        }
    }

    @Test
    fun a_file_of_another_kind_is_not_taken_for_a_zip() {
        val text = "-lh is how this text starts, and it goes on for a while".encodeToByteArray()
        for (bytes in listOf(text, Codecs.GZIP.compress(text), ByteArray(0))) {
            assertNull(CbzDocument.archiveKindOf(bytes))
            val e = assertFailsWith<KiteFormatException> { CbzDocument.open(bytes) }
            assertEquals(KiteFailureReason.Unsupported, e.reason)
            assertTrue("does not read this kind of archive" in e.message!!, e.message)
        }
    }

    /** The files of a split comic by name, and how a folder of an app gives them. */
    private class Folder(val files: Map<String, ByteArray>, val picked: String) {
        val opened = ArrayList<String>()
        fun parts(without: String? = null) = KiteFileParts(picked) { name -> files[name]?.takeIf { name != without }?.let { opened += name; ArraySource(it) } }
        val source: KiteByteSource get() = ArraySource(files.getValue(picked))
    }

    private fun splitComics(): Map<String, Folder> {
        val sevenZip = SevenZipWriter.write(specs)
        val third = sevenZip.size / 3 + 1
        val pieces = sevenZip.toList().chunked(third).map { it.toByteArray() }
        val (first, last) = ZipWriter.write(specs).let { ArchiveFixtures.splitZip(it, 90) }
        return mapOf(
            "7z" to Folder(pieces.withIndex().associate { "a.7z.00${it.index + 1}" to it.value }, "a.7z.001"),
            "7z by its second file" to Folder(pieces.withIndex().associate { "a.7z.00${it.index + 1}" to it.value }, "a.7z.002"),
            "ZIP" to Folder(mapOf("a.z01" to first, "a.cbz" to last), "a.cbz"),
            "ZIP by its first file" to Folder(mapOf("a.z01" to first, "a.zip" to last), "a.z01"),
        )
    }

    @Test
    fun a_split_comic_opens_from_any_of_its_files() {
        for ((what, folder) in splitComics()) {
            check(CbzDocument.open(folder.source, "", folder.parts()), what)
            check(CbzDocument.open(folder.files.getValue(folder.picked), "", folder.parts()), "$what, from bytes")
        }
    }

    @Test
    fun a_split_comic_names_the_part_that_is_missing() {
        for ((what, folder) in splitComics()) {
            for (missing in folder.files.keys - folder.picked) {
                val e = assertFailsWith<KiteFormatException>("$what without $missing") { CbzDocument.open(folder.source, "", folder.parts(without = missing)) }
                assertEquals(KiteFailureReason.PartMissing, e.reason, "$what without $missing: ${e.message}")
                assertTrue(missing in e.message!!, "$what without $missing: ${e.message}")
            }
        }
    }

    /** The same three pages as a ZIP that a program wrote in one pass, with the sizes behind the data. */
    private fun streamed(): ByteArray {
        val out = ArrayList<Byte>()
        ZipStreamWriter { bytes, from, length -> for (i in from until from + length) out += bytes[i] }.apply { for (spec in specs) put(spec); finish() }
        return out.toByteArray()
    }

    @Test
    fun a_cut_comic_opens_with_the_pages_that_are_whole() {
        val stored = ZipWriter.write(specs)
        val locked = ZipWriter.write(specs, ZipWriteOptions { encryption = ZipEncryption("p".toCharArray()) })
        for ((what, bytes) in mapOf("sizes in front" to stored, "sizes behind" to streamed(), "locked" to locked)) {
            assertFalse(CbzDocument.open(bytes, "p").isCutOff, what)
            // The end of each entry is the start of the next one, and the last one ends at the directory.
            val starts = (0..bytes.size - 4).filter { bytes[it] == 0x50.toByte() && bytes[it + 1] == 0x4B.toByte() && (bytes[it + 2].toInt() to bytes[it + 3].toInt()).let { s -> s == 3 to 4 || s == 1 to 2 } }.take(4)
            for (length in starts[1] + 1 until bytes.size step 7) {
                val comic = CbzDocument.open(bytes.copyOf(length), "p")
                assertTrue(comic.isCutOff, "$what at $length")
                val whole = starts.drop(1).count { it <= length }
                assertEquals(pictures.take(whole).map { it.first }, comic.entryNames, "$what at $length")
                for ((i, page) in comic.pages.withIndex()) assertContentEquals(pixels(CbzPage({ pictures[i].second }, "plain")), pixels(page), "$what at $length, page $i")
            }
            for (length in listOf(20, starts[1] - 20)) {
                assertEquals(KiteFailureReason.CutOff, assertFailsWith<KiteFormatException>("$what at $length") { CbzDocument.open(bytes.copyOf(length), "p") }.reason)
            }
            // Saved, it is a whole comic again.
            if (what != "locked") assertFalse(CbzDocument.open(CbzDocument.open(bytes.copyOf(starts[2] + 5)).edit().save()).isCutOff)
        }
    }

    @Test
    fun each_failure_gives_its_reason() {
        class Failing(private val size0: Long) : KiteByteSource {
            override val size: Long get() = size0
            override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int = throw IllegalStateException("the disk is gone")
        }
        val zip = ZipWriter.write(specs)
        val sevenZip = SevenZipWriter.write(specs)
        val damagedZip = zip.copyOf().also { bytes -> val end = bytes.size - 22; for (i in end + 16 until end + 20) bytes[i] = 0x7F }
        val damaged7z = sevenZip.copyOf().also { bytes -> for (i in bytes.size - 12 until bytes.size) bytes[i] = 0x55 }
        val cases = listOf(
            Triple("a damaged ZIP", KiteFailureReason.Damaged) { CbzDocument.open(damagedZip) },
            Triple("a damaged 7z", KiteFailureReason.Damaged) { CbzDocument.open(damaged7z) },
            Triple("half a 7z", KiteFailureReason.CutOff) { CbzDocument.open(sevenZip.copyOf(sevenZip.size / 2)) },
            Triple("a ZIP cut in its first file", KiteFailureReason.CutOff) { CbzDocument.open(zip.copyOf(60)) },
            Triple("text", KiteFailureReason.Unsupported) { CbzDocument.open("text".encodeToByteArray()) },
            Triple("the first file of a split ZIP", KiteFailureReason.PartMissing) { CbzDocument.open(byteArrayOf(0x50, 0x4B, 7, 8) + zip.copyOf(90)) },
            Triple("the last file of a split ZIP", KiteFailureReason.PartMissing) { CbzDocument.open(ArchiveFixtures.splitZip(zip, 90).second) },
            Triple("a page of over 128 MiB", KiteFailureReason.TooLarge) { CbzDocument.open(ArchiveFixtures.rar5("1.bmp" to bmp(2), claimed = 200L * 1024 * 1024)) },
            Triple("a source that fails", KiteFailureReason.ReadFailed) { CbzDocument.open(Failing(5000)) },
        )
        for ((what, reason, open) in cases) {
            val e = assertFailsWith<KiteFormatException>(what) { open() }
            assertEquals(reason, e.reason, "$what: ${e.message}")
        }
    }

    @Test
    fun bytes_after_a_whole_zip_change_nothing_with_and_without_parts() {
        val zip = ZipWriter.write(specs)
        val pages = CbzDocument.open(zip).pages.size
        for (extra in listOf(1, 2, 50)) for (parts in listOf(null, KiteFileParts("comic.cbz") { null })) {
            val comic = CbzDocument.open(zip + ByteArray(extra) { 10 }, "", parts)
            assertEquals(pages, comic.pages.size, "$extra")
            assertFalse(comic.isCutOff, "$extra")
        }
        for (other in listOf(ByteArray(0), "text".encodeToByteArray())) {
            val e = assertFailsWith<KiteFormatException> { CbzDocument.open(other, "", KiteFileParts("comic.cbz") { null }) }
            assertEquals(KiteFailureReason.Unsupported, e.reason, "${other.size}: ${e.message}")
        }
    }
}
