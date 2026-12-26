package io.github.yuroyami.kitepdf.media

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubSettings
import io.github.yuroyami.kitepdf.media.MediaBooks.firstPage
import io.github.yuroyami.kitepdf.media.MediaBooks.fixture
import io.github.yuroyami.kiteplayer.PlaybackStatus
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** A video plays from the archive of its book, read piece by piece, however long it is (#1439). */
class LargeVideoTest {

    /** Parts of a file one after the other. No part is copied, and the filler is made as it is read. */
    private class Parts(private val parts: List<Part>) : KiteByteSource {
        override val size: Long = parts.sumOf { it.size }
        var fetched = 0L

        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            var start = 0L
            for (part in parts) {
                if (position < start + part.size) {
                    val n = minOf(length.toLong(), start + part.size - position).toInt()
                    part.copy(position - start, into, offset, n)
                    fetched += n
                    return n
                }
                start += part.size
            }
            return -1
        }
    }

    private class Part(val size: Long, val copy: (from: Long, into: ByteArray, offset: Int, length: Int) -> Unit)

    private fun bytes(b: ByteArray) = Part(b.size.toLong()) { from, into, offset, length -> b.copyInto(into, offset, from.toInt(), from.toInt() + length) }

    /** [size] bytes that repeat [PATTERN], whose length is a prime, so that a wrong place shows. */
    private fun filler(size: Long) = Part(size) { from, into, offset, length ->
        var done = 0
        while (done < length) {
            val at = ((from + done) % PATTERN.size).toInt()
            val n = minOf(length - done, PATTERN.size - at)
            PATTERN.copyInto(into, offset + done, at, at + n)
            done += n
        }
    }

    /** A book of one chapter, whose video `clip.mp4` is [video], stored in the archive as it is. */
    private fun book(video: List<Part>): Pair<EpubDocument, Parts> {
        val name = "OEBPS/clip.mp4"
        // The small files come from a book without the video, whose directory gets one record more.
        val small = MediaBooks.storedZip(
            mapOf(
                "mimetype" to "application/epub+zip",
                "META-INF/container.xml" to """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
                "OEBPS/content.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">large</dc:identifier></metadata>""" +
                    """<manifest><item id="c1" href="chapter1.xhtml" media-type="application/xhtml+xml"/><item id="v" href="clip.mp4" media-type="video/mp4"/></manifest><spine><itemref idref="c1"/></spine></package>""",
                "OEBPS/chapter1.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body><video controls="controls" src="clip.mp4" width="64" height="48"></video></body></html>""",
            ).mapValues { it.value.encodeToByteArray() },
        )
        fun little(size: Int, fill: ByteBuffer.() -> Unit) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()
        val end = ByteBuffer.wrap(small).order(ByteOrder.LITTLE_ENDIAN)
        val endAt = small.size - 22
        val count = end.getShort(endAt + 10)
        val directoryAt = end.getInt(endAt + 16)
        val size = video.sumOf { it.size }
        val zip64 = little(20) { putShort(1); putShort(16); putLong(size); putLong(size) }
        // APPNOTE 6.3.10, 4.3.7 and 4.3.12, with the sizes in the ZIP64 extra field (4.5.3).
        val local = little(30) { putInt(0x04034B50); putShort(45); position(18); putInt(-1); putInt(-1); putShort(name.length.toShort()); putShort(20) }
        val central = little(46) {
            putInt(0x02014B50); putShort(45); putShort(45); position(20); putInt(-1); putInt(-1)
            putShort(name.length.toShort()); putShort(20); position(42); putInt(directoryAt)
        }
        val directory = small.copyOfRange(directoryAt, endAt) + central + name.encodeToByteArray() + zip64
        val newDirectoryAt = directoryAt + local.size + name.length + zip64.size + size
        val tail = little(56 + 20 + 22) {
            putInt(0x06064B50); putLong(44); putShort(45); putShort(45); putInt(0); putInt(0)
            putLong(count + 1L); putLong(count + 1L); putLong(directory.size.toLong()); putLong(newDirectoryAt)
            putInt(0x07064B50); putInt(0); putLong(newDirectoryAt + directory.size); putInt(1)
            putInt(0x06054B50); putInt(0); putShort(-1); putShort(-1); putInt(-1); putInt(-1); putShort(0)
        }
        val source = Parts(
            listOf(bytes(small.copyOf(directoryAt) + local + name.encodeToByteArray() + zip64)) + video + bytes(directory + tail),
        )
        return EpubDocument.open(source, EpubSettings()) to source
    }

    @Test
    fun a_video_larger_than_the_heap_reads_from_start_to_end_and_at_any_place() = runBlocking {
        val size = Runtime.getRuntime().maxMemory() + 64L * 1024 * 1024 + 7
        val (doc, _) = book(listOf(filler(size)))
        val item = mediaItems(firstPage(doc).media.single(), doc, allowRemote = false).single()
        assertNotNull(item.io).open().use { io ->
            assertEquals(size, io.size)
            val buffer = ByteArray(1 shl 20)
            var at = 0L
            fun check(n: Int) {
                var done = 0
                while (done < n) {
                    val from = ((at + done) % PATTERN.size).toInt()
                    val part = minOf(n - done, PATTERN.size - from)
                    assertTrue(Arrays.equals(buffer, done, done + part, PATTERN, from, from + part), "wrong bytes near ${at + done}")
                    done += part
                }
            }
            while (true) {
                val n = io.read(buffer, 0, buffer.size)
                if (n < 0) break
                check(n)
                at += n
            }
            assertEquals(size, at, "the whole video was read")
            for (place in listOf(0L, size - 100, size / 2, size / 2 - 1, 12_345L, size - 1)) {
                at = place
                io.seek(place)
                check(io.read(buffer, 0, 4096))
            }
        }
    }

    /** An MP4 of 200 MB: the clip of the tests, with the place where its frames start moved behind a filler box. */
    @Test
    fun a_video_of_200_mb_plays_to_its_end() = runBlocking {
        val clip = fixture("clip.mp4")
        val filled = 200L * 1024 * 1024
        val text = String(clip, Charsets.ISO_8859_1)
        val media = text.indexOf("mdat") - 4
        val whole = ByteBuffer.wrap(clip)
        var table = text.indexOf("stco")
        while (table >= 0) {
            for (i in 0 until whole.getInt(table + 8)) (table + 12 + 4 * i).let { whole.putInt(it, whole.getInt(it) + filled.toInt()) }
            table = text.indexOf("stco", table + 1)
        }
        val box = ByteBuffer.allocate(8).putInt(filled.toInt()).put("free".toByteArray()).array()
        val (doc, source) = book(listOf(bytes(clip.copyOf(media) + box), filler(filled - 8), bytes(clip.copyOfRange(media, clip.size))))
        val player = SilentPlayers.realTime()
        try {
            withTimeout(60.seconds) {
                assertNotNull(player.openFirstPlayable(mediaItems(firstPage(doc).media.single(), doc, allowRemote = false)), "the player opened no source")
                player.play()
                val last = player.state.first { it.status == PlaybackStatus.Ended || it.status == PlaybackStatus.Failed }
                assertEquals(PlaybackStatus.Ended, last.status)
            }
        } finally {
            player.closeAndAwait()
        }
        assertTrue(source.fetched < 40L * 1024 * 1024, "the player fetched ${source.fetched} bytes")
    }

    private companion object {
        val PATTERN = ByteArray(1_000_003) { (it * 31 + (it shr 8)).toByte() }
    }
}
