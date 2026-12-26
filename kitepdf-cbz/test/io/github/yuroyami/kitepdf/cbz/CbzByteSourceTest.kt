package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A comic opened from a [KiteByteSource] reads as the same comic opened from its bytes, and
 * fetches only the directory, the image headers and the pages it draws, so a comic larger than
 * the heap opens (#906).
 */
class CbzByteSourceTest {

    private class CountingSource(private val bytes: ByteArray) : KiteByteSource {
        var fetched = 0L

        /** Fails the reads while it is set, as a lost connection does. */
        var down = false
        override val size: Long get() = bytes.size.toLong()

        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (down) throw IllegalStateException("connection reset")
            if (position >= bytes.size) return -1
            val n = minOf(length.toLong(), bytes.size - position).toInt()
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
            fetched += n
            return n
        }
    }

    @Test
    fun a_comic_from_a_source_draws_its_first_page_without_fetching_the_others() {
        // A large second page, a PNG header and then its data, that the first page's render never needs.
        val big = CbzFixtures.pngHeader320x200() + ByteArray(16 * 1024 * 1024) { (it * 7).toByte() }
        val comic = CbzFixtures.comic("01.bmp" to CbzFixtures.bmp2x1(), "02.png" to big)
        val source = CountingSource(comic)

        val doc = CbzDocument.open(source)
        val canvas = RecordingCanvas().also { doc.pages[0].renderTo(it) }

        val fromBytes = CbzDocument.open(comic)
        assertEquals(fromBytes.pageCount, doc.pageCount)
        assertEquals(2.0, doc.pages[0].displayWidth)
        assertEquals(320.0, doc.pages[1].displayWidth)
        assertEquals(1, canvas.calls.filterIsInstance<RecordingCanvas.Call.Image>().size)
        assertTrue(source.fetched < 1024 * 1024, "fetched ${source.fetched} bytes of ${comic.size}")
    }

    /** The fallback size stayed for the life of the document (#1053). */
    @Test
    fun a_page_whose_read_failed_takes_its_size_from_the_next_one() {
        // Opening the archive reads each local header, and the entries after the page push its block out of the few that stay.
        val source = CountingSource(CbzFixtures.comic("notes.txt" to ByteArray(40_000), "01.bmp" to CbzFixtures.bmp2x1(), *Array(8) { "after$it.txt" to ByteArray(40_000) }))
        val page = CbzDocument.open(source).pages[0]
        source.down = true
        assertEquals(800.0, page.displayWidth)
        source.down = false
        assertEquals(2.0, page.displayWidth)
        assertEquals(1.0, page.displayHeight)
    }

    @Test
    fun a_damaged_rar_source_says_which_archive_it_is() {
        val rar = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00) + ByteArray(64)
        val e = assertFailsWith<KiteFormatException> { CbzDocument.open(CountingSource(rar)) }
        assertTrue(e.message!!.startsWith("not a readable RAR archive"), e.message)
        assertNull(CbzDocument.openOrNull(CountingSource(ByteArray(3))))
    }

    /** #1287: the size of an AVIF and of a JPEG XL page comes from the start of its entry, with no decode. */
    @Test
    fun an_avif_and_a_jpeg_xl_page_tell_their_sizes_from_their_headers() {
        val picture = KiteBitmap(96, 64, IntArray(96 * 64) { 0xFF000000.toInt() or (it * 40503) })
        // The rest of a large picture, which only a decode would reach.
        val rest = ByteArray(4 * 1024 * 1024)
        val comic = CbzFixtures.comic("1.avif" to ImageKodec.encodeAvif(picture) + rest, "2.jxl" to ImageKodec.encodeJxl(picture) + rest)
        val source = CountingSource(comic)
        val doc = CbzDocument.open(source)
        for (page in doc.pages) {
            val before = source.fetched
            assertEquals(96.0 to 64.0, page.displayWidth to page.displayHeight)
            assertTrue(source.fetched - before < 256 * 1024, "fetched ${source.fetched - before} bytes for a size")
        }
    }
}
