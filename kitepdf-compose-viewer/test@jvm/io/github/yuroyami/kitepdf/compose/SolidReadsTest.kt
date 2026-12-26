package io.github.yuroyami.kitepdf.compose

import io.github.yuroyami.archivekodec.archive.EntrySpec
import io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriteOptions
import io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriter
import io.github.yuroyami.kitepdf.cbz.CbzDocument
import io.github.yuroyami.kitepdf.core.KiteByteSource
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** The sizes of the pages of a comic whose pages share compressed data (#1433). */
class SolidReadsTest {

    private fun png(width: Int) = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, 30, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

    @Test
    fun a_page_alone_in_its_block_gets_its_size_too() {
        // Three pages in one block and the fourth in one of its own, as a tool that adds a page writes it.
        val bytes = SevenZipWriter.write(List(4) { EntrySpec.file("$it.png", png(20 + it)) }, SevenZipWriteOptions { solidBlockFiles = 3 })
        val comic = CbzDocument.open(object : KiteByteSource {
            override val size: Long get() = bytes.size.toLong()
            override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
                if (position >= bytes.size) return -1
                val n = minOf(length.toLong(), bytes.size - position).toInt()
                bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
                return n
            }
        })
        val state = KiteDocViewState(comic)
        runBlocking {
            for (i in listOf(3, 2)) assertNotNull(withTimeoutOrNull(30_000) { state.readPageSize(i) }, "page $i")
        }
        assertEquals(listOf(22.0, 23.0), listOf(2, 3).map { state.pageAt(it)?.displayWidth })
    }
}
