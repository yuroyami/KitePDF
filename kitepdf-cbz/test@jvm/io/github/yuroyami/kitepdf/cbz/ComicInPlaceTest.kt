package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.archivekodec.archive.EntrySpec
import io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriter
import io.github.yuroyami.kitepdf.core.KiteByteTarget
import io.github.yuroyami.kitepdf.core.KiteFileSource
import io.github.yuroyami.kitepdf.core.KiteFileTarget
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A new title of a large comic, written into the comic itself (#1441). */
class ComicInPlaceTest {

    /** A comic of [pages] stored pages of [each] bytes. */
    private fun comic(file: File, pages: Int, each: Int): File {
        val picture = ArchiveFixtures.bmp(10) + Random(3).nextBytes(each)
        val crc = CRC32().apply { update(picture) }.value
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            for (i in 0 until pages) {
                zip.putNextEntry(ZipEntry("%03d.bmp".format(i)).apply { method = ZipEntry.STORED; size = picture.size.toLong(); this.crc = crc })
                zip.write(picture)
                zip.closeEntry()
            }
        }
        return file
    }

    private class Counting(private val target: KiteByteTarget) : KiteByteTarget by target {
        var written = 0L
        override fun write(position: Long, bytes: ByteArray, offset: Int, length: Int) {
            target.write(position, bytes, offset, length)
            written += length
        }
    }

    @Test
    fun a_new_title_of_a_comic_of_200_mb_writes_less_than_1_mb() {
        val file = File.createTempFile("comic", ".cbz")
        try {
            comic(file, 200, 1 shl 20)
            val before = file.length()
            assertTrue(before > 200L shl 20)
            val head = CRC32().apply { file.inputStream().use { eachPiece(it, before) { b, n -> update(b, 0, n) } } }.value
            KiteFileSource(file).use { source ->
                val document = CbzDocument.open(source)
                val editor = document.edit()
                editor.metadata { title = "A new title" }
                KiteFileTarget(file).use { target ->
                    val counting = Counting(target)
                    editor.saveInPlace(counting)
                    println("in place: ${counting.written} bytes for a comic of $before")
                    assertTrue(counting.written < 1 shl 20, "${counting.written} bytes written")
                    assertEquals(before + counting.written, file.length())
                }
                // The document that is open reads on.
                assertEquals(10.0, document.pages[150].displayWidth)
            }
            assertEquals(head, CRC32().apply { file.inputStream().use { eachPiece(it, before) { b, n -> update(b, 0, n) } } }.value, "the bytes that were there")
            KiteFileSource(file).use { source ->
                val saved = CbzDocument.open(source)
                assertEquals("A new title", saved.metadata.title)
                assertEquals(200, saved.pageCount)
            }
            // Another reader sees the same.
            ZipFile(file).use { zip ->
                assertEquals(201, zip.size())
                assertTrue("A new title" in zip.getInputStream(zip.getEntry("ComicInfo.xml")).readBytes().decodeToString())
            }
        } finally {
            file.delete()
        }
    }

    private fun eachPiece(stream: java.io.InputStream, length: Long, use: (ByteArray, Int) -> Unit) {
        val piece = ByteArray(1 shl 16)
        var left = length
        while (left > 0) {
            val n = stream.read(piece, 0, minOf(left, piece.size.toLong()).toInt())
            check(n > 0)
            use(piece, n)
            left -= n
        }
    }

    @Test
    fun a_failed_write_leaves_the_file_as_it_was() {
        val file = File.createTempFile("comic", ".cbz")
        try {
            val before = comic(file, 3, 1000).readBytes()
            for (steps in 0..6) KiteFileSource(file).use { source ->
                val editor = CbzDocument.open(source).edit()
                editor.metadata { title = "A new title" }
                KiteFileTarget(file).use { target ->
                    var left = steps
                    assertFailsWith<java.io.IOException> {
                        editor.saveInPlace(object : KiteByteTarget by target {
                            override fun write(position: Long, bytes: ByteArray, offset: Int, length: Int) {
                                if (left-- == 0) throw java.io.IOException("No space left on device")
                                target.write(position, bytes, offset, length)
                            }
                        })
                    }
                }
                assertContentEquals(before, file.readBytes(), "after $steps writes")
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun a_comic_that_is_no_zip_is_refused() {
        val bytes = SevenZipWriter.write(listOf(EntrySpec.file("1.bmp", ArchiveFixtures.bmp(1))))
        val file = File.createTempFile("comic", ".cb7").apply { writeBytes(bytes) }
        try {
            KiteFileTarget(file).use { target -> assertFailsWith<IllegalStateException> { CbzDocument.open(bytes).edit().saveInPlace(target) } }
            assertContentEquals(bytes, file.readBytes())
            assertFailsWith<java.io.IOException> { KiteFileTarget(File(file.path + ".missing")) }
        } finally {
            file.delete()
        }
    }
}
