package io.github.yuroyami.kitepdf.net

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.document.KiteDoc
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.PdfImage
import io.github.yuroyami.kitepdf.writer.StandardFont
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * [KiteDoc.openUrlRanged] opens a document by range requests and fetches only what the reader
 * needs, counted by the server; a server without ranges still serves the whole file (#906).
 */
@OptIn(ExperimentalAtomicApi::class)
class RangedSourcesTest {

    /** A server of [file] that answers ranges as RFC 9110, 14 does, or ignores them, and counts what it sends. */
    private class Server(private val file: ByteArray, private val ranges: Boolean = true) {
        var served = 0L
        var requests = 0

        val client = HttpClient(
            MockEngine { request ->
                requests++
                val range = request.headers[HttpHeaders.Range]
                if (ranges && range != null) {
                    val (a, b) = range.removePrefix("bytes=").split('-').map { it.toLong() }
                    val last = minOf(b, file.size - 1L)
                    val body = file.copyOfRange(a.toInt(), last.toInt() + 1)
                    served += body.size
                    respond(
                        ByteReadChannel(body), HttpStatusCode.PartialContent,
                        headersOf(HttpHeaders.ContentRange, "bytes $a-$last/${file.size}"),
                    )
                } else {
                    served += file.size
                    respond(ByteReadChannel(file), HttpStatusCode.OK)
                }
            },
        )
    }

    @OptIn(KiteRawApi::class)
    private fun pdfWithUnusedStream(): ByteArray {
        val editor = PdfDocument.open(NetFixtures.samplePdf()).edit()
        editor.addObject(PdfStream(PdfDictionary(emptyMap()), ByteArray(8 * 1024 * 1024) { (it * 13).toByte() }))
        return editor.saveIncremental()
    }

    @Test
    fun a_pdf_shows_its_first_page_after_a_fraction_of_the_file() = runTest {
        val file = pdfWithUnusedStream()
        val server = Server(file)

        val doc = assertIs<PdfDocument>(KiteDoc.openUrlRanged("https://example.org/big.pdf", server.client))

        assertEquals(2, doc.pageCount)
        assertTrue("page one" in doc.pages[0].extractText(), doc.pages[0].extractText())
        assertTrue(server.served < 1024 * 1024, "served ${server.served} bytes of ${file.size}")
    }

    @Test
    fun an_epub_opens_by_ranges() = runTest {
        val server = Server(NetFixtures.sampleEpub())
        assertIs<EpubDocument>(KiteDoc.openUrlRanged("https://example.org/b.epub", server.client))
    }

    @Test
    fun a_server_that_ignores_ranges_serves_the_whole_file() = runTest {
        val file = NetFixtures.samplePdf()
        val server = Server(file, ranges = false)
        val doc = assertIs<PdfDocument>(KiteDoc.openUrlRanged("https://example.org/a.pdf", server.client))
        assertEquals(2, doc.pageCount)
        assertEquals(2, server.requests, "the probe and the whole download")
    }

    /** RFC 9110, 14.4 lets a server send `*` for a size that it does not know (#1059). */
    @Test
    fun a_server_that_does_not_know_the_size_serves_the_whole_file() = runTest {
        val file = NetFixtures.samplePdf()
        val client = HttpClient(
            MockEngine { request ->
                if (request.headers[HttpHeaders.Range] == null) respond(ByteReadChannel(file), HttpStatusCode.OK)
                else respond(ByteReadChannel(file), HttpStatusCode.PartialContent, headersOf(HttpHeaders.ContentRange, "bytes 0-${file.size - 1}/*"))
            },
        )
        val whole = KiteDoc.openUrl("https://example.org/a.pdf", client)
        assertEquals(whole.pageCount, KiteDoc.openUrlRanged("https://example.org/a.pdf", client).pageCount)
    }

    @Test
    fun a_range_at_another_offset_is_a_format_exception() = runTest {
        for (size in listOf("*", "100000")) {
            val client = HttpClient(
                MockEngine { respond(ByteArray(10), HttpStatusCode.PartialContent, headersOf(HttpHeaders.ContentRange, "bytes 5-14/$size")) },
            )
            assertFailsWith<KiteFormatException> { KiteDoc.openUrlRanged("https://example.org/a.pdf", client) }
        }
    }

    /** The parser waits in a read when the cancel comes, on a thread of its own (#1048). */
    @Test
    fun a_cancel_ends_the_running_request_and_the_call() = runBlocking {
        val file = pdfWithUnusedStream()
        val held = CompletableDeferred<Unit>()
        val requests = AtomicInt(0)
        val client = HttpClient(
            MockEngine { request ->
                if (requests.incrementAndFetch() > 1) {
                    held.complete(Unit)
                    awaitCancellation()
                }
                val (a, b) = request.headers[HttpHeaders.Range]!!.removePrefix("bytes=").split('-').map { it.toInt() }
                respond(file.copyOfRange(a, b + 1), HttpStatusCode.PartialContent, headersOf(HttpHeaders.ContentRange, "bytes $a-$b/${file.size}"))
            },
        )
        val call = async(Dispatchers.Default + SupervisorJob()) { KiteDoc.openUrlRanged("https://example.org/a.pdf", client) }
        withTimeout(30_000) { held.await() }
        call.cancel()
        assertTrue(withTimeoutOrNull(1_000) { call.join(); true } == true, "the call went on after the cancel")
        assertFailsWith<CancellationException> { call.await() }
        delay(200)
        assertEquals(2, requests.load(), "no request after the cancel")
    }

    /** The server is healthy after one 503, so the page must not stay blank (#1053). */
    @Test
    fun a_page_whose_request_failed_once_reads_the_next_time() = runTest {
        val noise = Random(9)
        val image = PdfImage.rgb(noise.nextBytes(300 * 300 * 3), 300, 300)
        val file = PdfBuilder()
            .page { drawImage(image, 0.0, 0.0, 300.0, 300.0) }
            .page { repeat(12_000) { text(StandardFont.Helvetica, 4.0, 10.0, 700.0 - it % 100, "row $it ${noise.nextLong()}") } }
            .build()
        val expected = PdfDocument.open(file).pages.map { it.extractText() }
        var failing = false
        var failed = 0
        val client = HttpClient(
            MockEngine { request ->
                if (failing) {
                    failing = false
                    failed++
                    return@MockEngine respond("busy", HttpStatusCode.ServiceUnavailable)
                }
                val (a, b) = request.headers[HttpHeaders.Range]!!.removePrefix("bytes=").split('-').map { it.toInt() }
                val last = minOf(b, file.size - 1)
                respond(file.copyOfRange(a, last + 1), HttpStatusCode.PartialContent, headersOf(HttpHeaders.ContentRange, "bytes $a-$last/${file.size}"))
            },
        )
        val doc = assertIs<PdfDocument>(KiteDoc.openUrlRanged("https://example.org/a.pdf", client))
        failing = true
        val first = doc.pages[1].extractText()
        assertEquals(1, failed, "a request failed")
        assertTrue(first != expected[1], "the failed request damaged nothing, so the test shows nothing")
        assertEquals(expected[1], doc.pages[1].extractText())
    }

    @Test
    fun another_status_is_a_format_exception() = runTest {
        val client = HttpClient(MockEngine { respond("gone", HttpStatusCode.NotFound) })
        assertFailsWith<KiteFormatException> { KiteDoc.openUrlRanged("https://user:secret@example.org/a.pdf", client) }
    }
}
