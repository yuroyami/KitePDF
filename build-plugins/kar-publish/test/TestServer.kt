package karpublish

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections

internal class Request(val method: String, val pathAndQuery: String, val headers: Map<String, String>, val body: ByteArray)

/** Answers HTTP requests on this machine with a status and a body, and remembers them. */
internal class TestServer(private val answer: (Request) -> Pair<Int, ByteArray>) : AutoCloseable {
    val requests: MutableList<Request> = Collections.synchronizedList(mutableListOf())

    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { exchange ->
            val request = Request(
                method = exchange.requestMethod,
                pathAndQuery = exchange.requestURI.toString(),
                headers = exchange.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() },
                body = exchange.requestBody.readBytes(),
            )
            requests += request
            val (status, body) = answer(request)
            if (status == 401) exchange.responseHeaders.add("WWW-Authenticate", "Basic realm=\"test\"")
            exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        start()
    }

    val url: String = "http://localhost:${server.address.port}"

    override fun close() = server.stop(0)
}
