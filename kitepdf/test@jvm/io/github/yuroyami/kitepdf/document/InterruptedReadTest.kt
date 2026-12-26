package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteFileSource
import java.io.File
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A read on an interrupted thread leaves the file of a document open for every other reader (#1052). */
class InterruptedReadTest {

    private fun texts(doc: KiteDocument): List<String?> = doc.pages.map { it.textContent()?.plainText }

    private fun check(bytes: ByteArray, suffix: String) {
        val file = File.createTempFile("interrupted", suffix).apply { deleteOnExit(); writeBytes(bytes) }
        KiteFileSource(file).use { source ->
            val into = ByteArray(16)
            var read = 0
            var interrupted = false
            thread {
                Thread.currentThread().interrupt()
                read = source.read(0, into, 0, 16)
                interrupted = Thread.currentThread().isInterrupted
            }.join()
            assertEquals(16, read, suffix)
            assertTrue(interrupted, "the read cleared the interrupt")

            val doc = KiteDoc.open(source)
            var first: String? = null
            thread {
                Thread.currentThread().interrupt()
                first = doc.pages.first().textContent()?.plainText
            }.join()
            val expected = texts(KiteDoc.open(bytes))
            assertEquals(expected.first(), first, suffix)
            assertEquals(expected, texts(doc), suffix)
        }
    }

    @Test
    fun a_pdf_reads_on() = check(samplePdf(), ".pdf")

    @Test
    fun an_epub_reads_on() = check(sampleEpub(), ".epub")

    @Test
    fun a_comic_reads_on() {
        val bmp = ByteArray(62).also {
            it[0] = 'B'.code.toByte(); it[1] = 'M'.code.toByte(); it[2] = 62; it[10] = 54; it[14] = 40; it[18] = 2; it[22] = 1; it[26] = 1; it[28] = 24; it[34] = 8
        }
        val bytes = storedZip(List(4) { "p$it.bmp" to bmp })
        val file = File.createTempFile("interrupted", ".cbz").apply { deleteOnExit(); writeBytes(bytes) }
        KiteFileSource(file).use { source ->
            val doc = KiteDoc.open(source)
            thread { Thread.currentThread().interrupt(); doc.pages[0].displayWidth }.join()
            assertEquals(List(4) { 2.0 }, doc.pages.map { it.displayWidth })
        }
    }
}
