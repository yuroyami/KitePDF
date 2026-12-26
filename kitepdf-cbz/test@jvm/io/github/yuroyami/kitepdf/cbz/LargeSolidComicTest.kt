package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.archivekodec.archive.EntrySpec
import io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriteOptions
import io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriter
import io.github.yuroyami.kitepdf.core.KiteFileSource
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A CB7 whose pages are one block that is larger than the heap (#1434). */
class LargeSolidComicTest {

    /** A page of 5 MiB that packs well. */
    private fun page(index: Int): ByteArray = ArchiveFixtures.bmp(1000 + index, 1750).also { for (i in 54 until it.size) it[i] = (i / 997 * (index + 3)).toByte() }

    @Test
    fun a_block_larger_than_the_heap_opens_and_draws() {
        val file = File.createTempFile("solid", ".cb7")
        try {
            val specs = List(28) { EntrySpec.file("p${it + 10}.bmp", page(it)) }
            file.writeBytes(SevenZipWriter.write(specs, SevenZipWriteOptions { solidBlockSize = Long.MAX_VALUE }))
            val java = File(System.getProperty("java.home"), "bin/java").path
            val run = ProcessBuilder(java, "-Xmx112m", "-cp", System.getProperty("java.class.path"), "io.github.yuroyami.kitepdf.cbz.LargeSolidComic", file.path)
                .redirectErrorStream(true).start()
            val said = run.inputStream.bufferedReader().readText()
            assertEquals(0, run.waitFor(), said)
            assertEquals("28 pages, 1000 x 1750 and 1027 x 1750", said.trim().lines().last())
        } finally {
            file.delete()
        }
    }

    @Test
    fun one_page_of_over_128_mib_is_refused() {
        val huge = SevenZipWriter.write(listOf(EntrySpec.file("1.bmp", ByteArray(130 * 1024 * 1024)), EntrySpec.file("2.bmp", ArchiveFixtures.bmp(2))))
        assertFailsWith<KiteFormatException> { CbzDocument.open(huge) }
    }
}

/** Draws the first and the last page of the comic in the file that the argument names, in a JVM with a small heap. */
object LargeSolidComic {
    @JvmStatic
    fun main(args: Array<String>) {
        KiteFileSource(File(args[0])).use { source ->
            val comic = CbzDocument.open(source)
            val drawn = listOf(comic.pages.first(), comic.pages.last()).map { page ->
                RecordingCanvas().also { page.renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Image>().single().image.let { "${it.width} x ${it.height}" }
            }
            println("${comic.pageCount} pages, ${drawn[0]} and ${drawn[1]}")
        }
    }
}
