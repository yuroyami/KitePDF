package io.github.yuroyami.kitepdf

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Threads that all meet wrong offsets start one scan and read the same text (#1169). */
class WrongOffsetThreadsTest {

    @AfterTest
    fun tearDown() {
        io.github.yuroyami.kitepdf.core.KiteWarnings.sink = null
    }

    @Test
    fun eight_threads_repair_a_document_once() {
        val font = "/Resources << /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >>"
        val pages = 12
        val objects = listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [${(0 until pages).joinToString(" ") { "${3 + 2 * it} 0 R" }}] /Count $pages >>") +
            (0 until pages).flatMap { listOf("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] $font /Contents ${4 + 2 * it} 0 R >>", TestPdf.stream("BT /F1 12 Tf 20 100 Td (PAGE$it) Tj ET")) }
        val pdf = TestPdf.build(objects)
        val text = pdf.toString(Charsets.ISO_8859_1)
        val table = text.lastIndexOf("0000000000 65535 f")
        for (n in 3 until 3 + 2 * pages) {
            val at = table + 20 * n
            (text.substring(at, at + 10).toInt() + 7).toString().padStart(10, '0').toByteArray().copyInto(pdf, at)
        }
        val expected = (0 until pages).map { "PAGE$it" }

        repeat(20) {
            val warned = ConcurrentLinkedQueue<String>()
            io.github.yuroyami.kitepdf.core.KiteWarnings.sink = { warned.add(it) }
            val doc = PdfDocument.open(pdf)
            val start = CountDownLatch(1)
            val results = ConcurrentLinkedQueue<List<String>>()
            val threads = (0 until 8).map { t ->
                thread {
                    start.await()
                    results.add((0 until pages).map { i -> (i + t) % pages }.map { i -> i to doc.pages[i].extractText().trim() }.sortedBy { it.first }.map { it.second })
                }
            }
            start.countDown()
            threads.forEach { it.join() }
            assertEquals(List(8) { expected }, results.toList())
            assertEquals(1, warned.size, "$warned")
        }
    }
}
