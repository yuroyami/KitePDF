package io.github.yuroyami.kitepdf.net

import io.github.yuroyami.kitepdf.document.KiteDoc
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A server that closes the connection in the middle of the body, which CIO reports as the end of it. */
class CutConnectionTest {

    @Test
    fun a_connection_that_closes_early_is_no_whole_file(): Unit = runBlocking {
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    server.accept().use { socket ->
                        val request = socket.getInputStream().bufferedReader()
                        while (request.readLine().orEmpty().isNotEmpty()) Unit
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\nConnection: close\r\n\r\n".encodeToByteArray())
                            write(ByteArray(400) { 1 })
                            flush()
                        }
                    }
                }
            }
            HttpClient(CIO).use { client ->
                val failure = assertFailsWith<KiteFormatException> { KiteDoc.downloadBytes("http://127.0.0.1:${server.localPort}/a", client) }
                assertEquals(KiteFailureReason.ReadFailed, failure.reason)
            }
        }
    }
}
