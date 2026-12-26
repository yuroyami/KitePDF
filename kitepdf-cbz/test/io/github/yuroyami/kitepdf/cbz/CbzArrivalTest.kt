package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.archivekodec.archive.EntrySpec
import io.github.yuroyami.archivekodec.archive.zip.ZipEncryption
import io.github.yuroyami.archivekodec.archive.zip.ZipStreamWriter
import io.github.yuroyami.archivekodec.archive.zip.ZipWriteOptions
import io.github.yuroyami.archivekodec.archive.zip.ZipWriter
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A comic that opens while its file arrives (#1437). */
class CbzArrivalTest {

    /** Six pages whose names do not have the order in which they lie in the file. */
    private val names = listOf("4.bmp", "2.bmp", "10.bmp", "1.bmp", "3.bmp", "20.bmp")
    private val info = "<ComicInfo><Title>Kite</Title><Pages><Page Image=\"1\" Type=\"FrontCover\" Bookmark=\"Two\"/></Pages></ComicInfo>"
    private val specs = listOf(EntrySpec.file("ComicInfo.xml", info.encodeToByteArray())) + names.map { EntrySpec.file(it, bmp(it.substringBefore('.').toInt())) }

    private fun bmp(width: Int) = ArchiveFixtures.bmp(width)

    private fun streamed(): ByteArray {
        val out = ArrayList<Byte>()
        ZipStreamWriter { bytes, from, length -> for (i in from until from + length) out += bytes[i] }.apply { for (spec in specs) put(spec); finish() }
        return out.toByteArray()
    }

    @Test
    fun the_pages_come_one_by_one_and_end_as_those_of_the_whole_file() {
        for ((what, bytes) in mapOf("sizes in front" to ZipWriter.write(specs), "sizes behind" to streamed())) for (step in listOf(1, 7, 1000)) {
            val whole = CbzDocument.open(bytes)
            val arrival = CbzArrival()
            val seen = ArrayList<List<String>>()
            var told = 0
            var first: CbzDocument? = null
            for (at in bytes.indices step step) {
                arrival.append(bytes, at, minOf(step, bytes.size - at))
                val document = arrival.document ?: continue
                if (first == null) {
                    first = document
                    document.onRevision { told++ }
                    if (step < 100) assertTrue(at < bytes.size / 2, "$what: the first page came at $at of ${bytes.size}")
                }
                assertSame(first, document)
                assertFalse(document.isComplete)
                assertEquals("Kite", document.comicMetadata?.title)
                assertEquals(emptyList(), document.outline, "$what: the places of pages are not known yet")
                if (seen.lastOrNull() != document.entryNames) seen += document.entryNames
                assertEquals(document.entryNames.map { it.substringBefore('.').toDouble() }, document.pages.map { it.displayWidth }, what)
            }
            val done = arrival.finish()
            if (first != null) assertSame(first, done)
            if (step < 100) {
                assertEquals((1..6).map { n -> names.take(n).sortedBy { it.substringBefore('.').toInt() } }, seen, what)
                assertEquals(6, told, "$what: five more pages and the end")
            }
            assertTrue(done.isComplete)
            assertNull(done.arrivalFailure)
            assertFalse(done.isCutOff)
            assertEquals(whole.entryNames, done.entryNames)
            assertEquals(whole.pages.map { it.displayWidth }, done.pages.map { it.displayWidth })
            assertEquals(listOf("Two" to 1), done.outline.map { it.title to it.pageIndex })
            assertEquals(1, done.coverIndex)
        }
    }

    @Test
    fun a_page_stays_the_same_object_and_its_new_place_is_known() {
        val bytes = ZipWriter.write(specs)
        val arrival = CbzArrival()
        var at = 0
        fun until(pages: Int) { while ((arrival.document?.pageCount ?: 0) < pages) arrival.append(bytes, at++, 1) }
        until(2)
        val document = arrival.document!!
        val (two, four) = document.pages
        val revision = document.chapterRevision
        until(4)
        assertEquals(listOf("1.bmp", "2.bmp", "4.bmp", "10.bmp"), document.entryNames)
        assertSame(two, document.pages[1])
        assertSame(four, document.pages[2])
        assertEquals(KiteLocation(0, 1), document.movedTo(KiteLocation(0, 0), revision))
        assertEquals(KiteLocation(0, 2), document.movedTo(KiteLocation(0, 1), revision))
        assertEquals(KiteLocation(0, 2), document.movedTo(KiteLocation(0, 2), document.chapterRevision))
        arrival.append(bytes, at)
        arrival.finish()
        assertSame(four, document.pages[3])
        assertEquals(KiteLocation(0, 3), document.movedTo(KiteLocation(0, 1), revision))
    }

    @Test
    fun the_list_of_files_decides_at_the_end() {
        // A tool that deletes or replaces a file by appending leaves the old one in front of the new one.
        val old = ZipWriter.write(listOf(EntrySpec.file("1.bmp", bmp(1)), EntrySpec.file("2.bmp", bmp(2)), EntrySpec.file("3.bmp", bmp(3))))
        val directory = (0..old.size - 4).first { old[it] == 0x50.toByte() && old[it + 1] == 0x4B.toByte() && old[it + 2].toInt() == 1 }
        val entry = (directory + 1..old.size - 4).first { old[it] == 0x50.toByte() && old[it + 1] == 0x4B.toByte() && old[it + 2].toInt() == 1 } - directory
        // The list without its first file: its records, the counts and the size of the list.
        val bytes = old.copyOf(directory) + old.copyOfRange(directory + entry, old.size)
        val end = bytes.size - 22
        bytes[end + 8] = 2; bytes[end + 10] = 2
        val size = (bytes[end + 12].toInt() and 0xFF or (bytes[end + 13].toInt() and 0xFF shl 8)) - entry
        bytes[end + 12] = size.toByte(); bytes[end + 13] = (size shr 8).toByte()
        val arrival = CbzArrival()
        for (b in bytes) arrival.append(byteArrayOf(b))
        val document = arrival.document!!
        assertEquals(listOf("1.bmp", "2.bmp", "3.bmp"), document.entryNames)
        val before = document.chapterRevision
        arrival.finish()
        assertEquals(CbzDocument.open(bytes).entryNames, document.entryNames)
        assertEquals(listOf("2.bmp", "3.bmp"), document.entryNames)
        assertEquals(KiteLocation(0, 0), document.movedTo(KiteLocation(0, 0), before), "the page after the one that is gone")
        assertEquals(KiteLocation(0, 1), document.movedTo(KiteLocation(0, 2), before))
    }

    @Test
    fun a_failed_download_keeps_its_pages() {
        val bytes = ZipWriter.write(specs)
        val arrival = CbzArrival()
        var at = 0
        while ((arrival.document?.pageCount ?: 0) < 3) arrival.append(bytes, at++, 1)
        val cause = KiteFormatException("the server is gone", KiteFailureReason.ReadFailed)
        arrival.fail(cause)
        val document = arrival.document!!
        assertSame(cause, document.arrivalFailure)
        assertTrue(document.isComplete && document.isCutOff)
        assertEquals(listOf("2.bmp", "4.bmp", "10.bmp"), document.entryNames)
        assertEquals(listOf(2.0, 4.0, 10.0), document.pages.map { it.displayWidth })
    }

    @Test
    fun a_locked_comic_needs_its_password_at_the_first_page() {
        val locked = ZipWriter.write(specs, ZipWriteOptions { encryption = ZipEncryption("p".toCharArray()) })
        assertFailsWith<KiteWrongPasswordException> { CbzArrival().append(locked) }
        val arrival = CbzArrival("p")
        arrival.append(locked)
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0, 10.0, 20.0), arrival.finish().pages.map { it.displayWidth })
    }

    @Test
    fun a_file_that_does_not_read_from_its_front_opens_at_the_end() {
        val bytes = ByteArray(100) { 1 } + ZipWriter.write(specs)
        val arrival = CbzArrival()
        arrival.append(bytes)
        assertNull(arrival.document)
        assertEquals(6, arrival.finish().pageCount)
        val sevenZip = io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriter.write(specs)
        assertEquals(6, CbzArrival().apply { append(sevenZip) }.finish().pageCount)
        assertEquals(KiteFailureReason.CutOff, assertFailsWith<KiteFormatException> { CbzArrival().apply { append(ZipWriter.write(specs.drop(1)).copyOf(40)) }.finish() }.reason)
    }

    @Test
    fun a_comic_of_very_many_files_does_not_list_them_all_for_each_one() {
        val bytes = ZipWriter.write(List(4_000) { EntrySpec.file("${it + 1}.bmp", bmp(1)) })
        val arrival = CbzArrival()
        var lists = 0
        for (at in bytes.indices step 100) {
            val known = arrival.document != null
            arrival.append(bytes, at, minOf(100, bytes.size - at))
            if (!known) arrival.document?.onRevision { lists++ }
        }
        assertTrue(lists in 200..800, "$lists lists of 4000 files")
        assertEquals(4_000, arrival.finish().pageCount)
    }
}
