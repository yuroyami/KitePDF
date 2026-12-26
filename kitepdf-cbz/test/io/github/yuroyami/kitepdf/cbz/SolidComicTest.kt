package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.archivekodec.Codecs
import io.github.yuroyami.archivekodec.archive.EntrySpec
import io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriteOptions
import io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriter
import io.github.yuroyami.archivekodec.archive.tar.TarWriter
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.cbz.ArchiveFixtures.ArraySource
import io.github.yuroyami.kitepdf.cbz.ArchiveFixtures.bmp
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Comics whose pages share compressed data: one run over the data gives the sizes of all pages, and one their thumbnails (#1433). */
class SolidComicTest {

    /** A picture that no compressor makes smaller, so that the bytes read from the file are the bytes decoded. */
    private fun noise(index: Int): ByteArray = bmp(100 + index, 700).also { Random(index).nextBytes(it, 54, it.size) }

    private val pictures = List(14) { "p${it + 10}.bmp" to noise(it) }
    private val specs = pictures.map { (name, data) -> EntrySpec.file(name, data) }

    private fun comics(): Map<String, ByteArray> = mapOf(
        "7z" to SevenZipWriter.write(specs),
        "7z in two blocks" to SevenZipWriter.write(specs, SevenZipWriteOptions { solidBlockFiles = 7 }),
        "RAR" to ArchiveFixtures.solidRar5(*pictures.toTypedArray()),
        "TAR in xz" to Codecs.XZ.compress(TarWriter.write(specs)),
    )

    @Test
    fun the_sizes_of_all_pages_come_from_one_run() {
        for ((what, bytes) in comics()) {
            val source = ArraySource(bytes)
            val comic = CbzDocument.open(source)
            assertTrue(comic.hasSharedPages, what)
            assertTrue(comic.pages[0].isSizeKnown, "$what: the first page waits for no run")
            // Opening a 7z decodes the block of the first page whole, and the sizes of its pages come with it (#1430).
            assertEquals(what.startsWith("7z"), comic.pages[1].isSizeKnown, what)
            source.fetched = 0
            assertEquals(List(14) { 100.0 + it to 700.0 }, comic.pages.map { it.displayWidth to it.displayHeight }, what)
            assertTrue(source.fetched <= bytes.size * 11L / 10, "$what: ${source.fetched} bytes read of a file of ${bytes.size}")
            if (what == "7z") assertEquals(0, source.fetched, "no second run")
            assertTrue(comic.pages.all { it.isSizeKnown }, what)
        }
    }

    @Test
    fun the_thumbnails_come_from_one_run_and_draw_without_the_archive() {
        for ((what, bytes) in comics()) {
            val source = ArraySource(bytes)
            val comic = CbzDocument.open(source)
            assertFalse(comic.hasThumbnail(5, 100), what)
            source.fetched = 0
            comic.readThumbnails(100) { false }
            assertTrue(source.fetched <= bytes.size * 11L / 10, "$what: ${source.fetched} bytes read of a file of ${bytes.size}")
            source.fetched = 0
            for ((i, page) in comic.pages.withIndex()) {
                assertTrue(comic.hasThumbnail(i, 100), "$what, page $i")
                val canvas = RecordingCanvas()
                page.renderTo(canvas, KiteMatrix(1.0 / 7, 0.0, 0.0, 1.0 / 7, 0.0, 0.0))
                val image = canvas.calls.filterIsInstance<RecordingCanvas.Call.Image>().single().image
                assertTrue(image.height in 100..200, "$what, page $i: ${image.height}")
            }
            assertEquals(0, source.fetched, what)
            // Drawn large, the page is the scan itself.
            val large = RecordingCanvas().also { comic.pages[3].renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Image>().single().image
            assertEquals(700, large.height, what)
        }
    }

    @Test
    fun a_thumbnail_serves_a_scale_that_a_rounded_width_made_a_little_larger() {
        val comic = CbzDocument.open(comics().getValue("7z"))
        comic.readThumbnails(200) { false }
        for (page in comic.pages) {
            // A strip gives the page a whole number of pixels in width, and the scale follows from it.
            val scale = kotlin.math.ceil(200 * page.displayWidth / page.displayHeight) / page.displayWidth
            val canvas = RecordingCanvas().also { page.renderTo(it, KiteMatrix(scale, 0.0, 0.0, scale, 0.0, 0.0)) }
            assertTrue(canvas.calls.filterIsInstance<RecordingCanvas.Call.Image>().single().image.height < 700)
        }
    }

    @Test
    fun a_page_alone_in_its_block_is_not_shared() {
        val comic = CbzDocument.open(ArraySource(SevenZipWriter.write(specs, SevenZipWriteOptions { solidBlockFiles = 13 })))
        assertEquals(List(13) { true } + false, List(14) { comic.isShared(it) })
        // The runs do not read it, so a viewer must not wait for them.
        comic.readSizes()
        assertEquals(List(13) { true } + false, comic.pages.map { it.isSizeKnown })
        assertEquals(113.0, comic.pages[13].displayWidth)
    }

    @Test
    fun damaged_pages_end_no_run_and_grey_no_other_page() {
        val bytes = comics().getValue("RAR")
        for (broken in listOf(listOf(3), listOf(3, 6), listOf(1, 3, 5, 7, 9, 11))) {
            // One byte of the picture, which its checksum finds.
            val damaged = bytes.copyOf().also { for (i in broken) { val at = (bytes.size * (2L * i + 1) / 28).toInt(); it[at] = (it[at].toInt() xor 1).toByte() } }
            val source = ArraySource(damaged)
            val comic = CbzDocument.open(source)
            comic.readSizes()
            comic.readThumbnails(100) { false }
            assertTrue(comic.pages.indices.all { comic.hasThumbnail(it, 100) }, "$broken")
            source.fetched = 0
            comic.readThumbnails(100) { false }
            assertEquals(0, source.fetched, "$broken: nothing is left to read")
            for ((i, page) in comic.pages.withIndex()) if (i !in broken) {
                val canvas = RecordingCanvas().also { page.renderTo(it, KiteMatrix(1.0 / 7, 0.0, 0.0, 1.0 / 7, 0.0, 0.0)) }
                assertEquals(1, canvas.calls.filterIsInstance<RecordingCanvas.Call.Image>().size, "$broken: page $i is whole")
            }
        }
    }

    @Test
    fun a_run_for_thumbnails_stops_and_the_next_one_goes_on() {
        val comic = CbzDocument.open(comics().getValue("7z"))
        var asked = 0
        comic.readThumbnails(100) { ++asked > 4 }
        assertEquals(4, comic.pages.indices.count { comic.hasThumbnail(it, 100) })
        comic.readThumbnails(100) { false }
        assertTrue(comic.pages.indices.all { comic.hasThumbnail(it, 100) })
    }

    @Test
    fun pages_drawn_one_after_the_other_do_not_unpack_the_block_each_time() {
        for ((what, bytes) in comics()) {
            val source = ArraySource(bytes)
            val comic = CbzDocument.open(source)
            source.fetched = 0
            for (page in comic.pages) assertEquals(1, RecordingCanvas().also { page.renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Image>().size, what)
            // One run for the sizes, and one or two for the pages.
            assertTrue(source.fetched <= bytes.size * 32L / 10, "$what: ${source.fetched} bytes read of a file of ${bytes.size}")
        }
    }

    @Test
    fun a_failed_read_leaves_the_sizes_to_the_next_run() {
        val bytes = comics().getValue("RAR")
        val source = object : KiteByteSource {
            var broken = false
            override val size: Long get() = bytes.size.toLong()
            override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
                // Inside the ninth page, so that the headers of all pages can be read.
                if (broken && position in bytes.size * 83L / 140..bytes.size * 86L / 140) throw IllegalStateException("the disk is gone")
                val n = minOf(length.toLong(), bytes.size - position).toInt()
                bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
                return n
            }
        }
        val comic = CbzDocument.open(source)
        source.broken = true
        comic.pages[13].displayWidth
        assertTrue(comic.pages[3].isSizeKnown)
        assertFalse(comic.pages[13].isSizeKnown)
        source.broken = false
        assertEquals(113.0, comic.pages[13].displayWidth)
    }

    @Test
    fun a_comic_with_a_page_of_its_own_data_reads_only_that_page() {
        val source = ArraySource(SevenZipWriter.write(specs, SevenZipWriteOptions { solid = false }))
        val comic = CbzDocument.open(source)
        assertFalse(comic.hasSharedPages)
        source.fetched = 0
        assertEquals(113.0, comic.pages[13].displayWidth)
        assertTrue(source.fetched <= pictures[13].second.size * 12L / 10, "${source.fetched} bytes")
    }

    @Test
    fun an_archive_that_lists_too_many_files_is_refused() {
        // Listing them alone took all memory of a small device.
        val many = SevenZipWriter.write(List(100_001) { EntrySpec.file("$it.png", ByteArray(0)) })
        assertEquals(KiteFailureReason.TooLarge, assertFailsWith<KiteFormatException> { CbzDocument.open(many) }.reason)
    }
}
