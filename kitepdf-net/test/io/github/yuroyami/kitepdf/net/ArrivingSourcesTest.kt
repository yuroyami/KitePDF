package io.github.yuroyami.kitepdf.net

import io.github.yuroyami.kitepdf.cbz.CbzBuilder
import io.github.yuroyami.kitepdf.cbz.CbzDocument
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.document.KiteDoc
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A CBZ that shows its first pages while the server still sends the rest (#1437). */
class ArrivingSourcesTest {

    private fun bmp(width: Int): ByteArray {
        val row = (width * 3 + 3) / 4 * 4
        val b = ByteArray(54 + row)
        fun le(at: Int, v: Int, n: Int) { for (i in 0 until n) b[at + i] = (v ushr (8 * i)).toByte() }
        b[0] = 'B'.code.toByte(); b[1] = 'M'.code.toByte()
        le(2, b.size, 4); le(10, 54, 4); le(14, 40, 4); le(18, width, 4); le(22, 1, 4); le(26, 1, 2); le(28, 24, 2); le(34, row, 4)
        return b
    }

    private val comic = CbzBuilder().apply { for (i in 0 until 4) page(bmp(10 + i)) }.build()

    /** Where the second page starts, after ComicInfo.xml and the first page. */
    private val second = (4 until comic.size).filter { comic[it - 4] == 0x50.toByte() && comic[it - 3] == 0x4B.toByte() && comic[it - 2].toInt() == 3 }[2]

    private fun clientOf(channel: ByteChannel) = HttpClient(MockEngine { respond(channel) })

    /** Waits until [document] is complete, which it says itself. */
    private suspend fun CbzDocument.end() {
        val done = CompletableDeferred<Unit>()
        val stop = onRevision { if (isComplete) done.complete(Unit) }
        if (!isComplete) done.await()
        stop()
    }

    @Test
    fun the_first_page_is_there_before_the_last_byte() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val channel = ByteChannel(autoFlush = true)
        channel.writeFully(comic, 0, second + 20)
        val open = assertIs<CbzDocument>(KiteDoc.openUrlArriving("https://example.org/a.cbz", clientOf(channel), scope))
        assertFalse(open.isComplete)
        assertEquals(10.0, open.pages[0].displayWidth)
        channel.writeFully(comic, second + 20, comic.size)
        channel.flushAndClose()
        open.end()
        assertEquals(listOf(10.0, 11.0, 12.0, 13.0), open.pages.map { it.displayWidth })
        assertNull(open.arrivalFailure)
        assertFalse(open.isCutOff)
        scope.cancel()
    }

    @Test
    fun a_download_that_fails_keeps_the_pages_and_reports_the_error() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val channel = ByteChannel(autoFlush = true)
        channel.writeFully(comic, 0, second + 20)
        val open = assertIs<CbzDocument>(KiteDoc.openUrlArriving("https://example.org/a.cbz?token=secret", clientOf(channel), scope))
        channel.cancel(IllegalStateException("connection reset"))
        open.end()
        assertEquals(listOf(10.0), open.pages.map { it.displayWidth })
        val failure = open.arrivalFailure!!
        assertEquals(KiteFailureReason.ReadFailed, failure.reason)
        assertTrue("secret" !in failure.message!!, failure.message)
        assertTrue(open.isCutOff)
        scope.cancel()
    }

    /** A channel that fails between two reads says that it ended, and only its cause tells that it broke. */
    @Test
    fun a_connection_that_breaks_between_two_reads_is_no_end_of_the_file() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val whole = ByteChannel(autoFlush = true)
        whole.writeFully(comic, 0, second + 20)
        val broken = object : ByteReadChannel by whole {
            override val closedCause: Throwable? get() = if (whole.isClosedForRead) IllegalStateException("connection reset") else null
        }
        val open = assertIs<CbzDocument>(KiteDoc.openUrlArriving("https://example.org/a.cbz", HttpClient(MockEngine { respond(broken) }), scope))
        whole.close()
        open.end()
        assertEquals(KiteFailureReason.ReadFailed, open.arrivalFailure?.reason)
        scope.cancel()
    }

    @Test
    fun a_cancelled_scope_ends_the_download_and_keeps_the_pages() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val channel = ByteChannel(autoFlush = true)
        channel.writeFully(comic, 0, second + 20)
        val open = assertIs<CbzDocument>(KiteDoc.openUrlArriving("https://example.org/a.cbz", clientOf(channel), scope))
        scope.cancel()
        open.end()
        assertEquals(1, open.pageCount)
        assertEquals(KiteFailureReason.ReadFailed, open.arrivalFailure?.reason)
    }

    @Test
    fun other_documents_and_failures_come_as_from_openUrl() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        assertIs<EpubDocument>(KiteDoc.openUrlArriving("https://example.org/a.epub", NetFixtures.clientServing(NetFixtures.sampleEpub()), scope))
        assertEquals(2, KiteDoc.openUrlArriving("https://example.org/a.pdf", NetFixtures.clientServing(NetFixtures.samplePdf()), scope).pageCount)
        assertFailsWith<KiteFormatException> { KiteDoc.openUrlArriving("https://example.org/a", HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }), scope) }
        assertEquals(
            KiteFailureReason.TooLarge,
            assertFailsWith<KiteFormatException> { KiteDoc.openUrlArriving("https://example.org/a.pdf", NetFixtures.clientServing(NetFixtures.samplePdf()), scope, maxBytes = 100) }.reason,
        )
        scope.cancel()
        assertFailsWith<kotlinx.coroutines.CancellationException> { KiteDoc.openUrlArriving("https://example.org/a.cbz", NetFixtures.clientServing(comic), scope) }
    }
}
