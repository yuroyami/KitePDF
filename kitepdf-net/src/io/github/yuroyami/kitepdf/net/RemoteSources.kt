package io.github.yuroyami.kitepdf.net

import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.document.KiteDoc
import io.github.yuroyami.kitepdf.epub.EpubResourceFetcher
import io.github.yuroyami.kitepdf.epub.EpubSettings
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException

/**
 * Default post-decoding response-body ceiling for remote documents (128 MiB).
 * KitePDF holds the download and parsed document in memory at once, so an
 * unbounded body can otherwise terminate a mobile or browser host process.
 */
public const val DEFAULT_MAX_REMOTE_DOCUMENT_BYTES: Int = 128 * 1024 * 1024

/**
 * Default response-body ceiling for one resource that a book names by URL (16 MiB). A book keeps
 * every remote resource in memory for its life, and holds 32 MiB of them at most.
 */
public const val DEFAULT_MAX_REMOTE_RESOURCE_BYTES: Int = 16 * 1024 * 1024

/**
 * A fetcher for the resources that a book names by an absolute `https` URL, such as a font or an
 * image on a web server (EPUB 3.3, 3.6), on your [client] (#38). Set it on the book's settings:
 *
 * ```kotlin
 * val settings = EpubSettings(resourceFetcher = EpubResourceFetcher(client))
 * val doc = KiteDoc.openUrl("https://example.com/book.epub", client, epubSettings = settings)
 * ```
 *
 * It fetches `https` only, as EPUB Reading Systems 3.3, 3.3 asks: any other URL gets null
 * without a request. A failure of any kind, a non-2xx status or a body over [maxBytes] included,
 * gets null too, and the book shows the resource's fallback. As with [openUrl], the client is
 * yours, and [configure] applies to each GET.
 *
 * A fetch tells the URL's server that the book was opened, and the book's author chose that
 * server, so a book fetches nothing unless its settings carry a fetcher.
 */
public fun EpubResourceFetcher(
    client: HttpClient,
    maxBytes: Int = DEFAULT_MAX_REMOTE_RESOURCE_BYTES,
    configure: HttpRequestBuilder.() -> Unit = {},
): EpubResourceFetcher {
    require(maxBytes > 0) { "maxBytes must be > 0" }
    return EpubResourceFetcher { url ->
        if (!url.startsWith("https://", ignoreCase = true)) return@EpubResourceFetcher null
        try {
            fetch(url, client, configure, maxBytes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Downloads [url] and opens it as whichever format it turns out to be.
 *
 * The whole document is held in memory: this is a download followed by
 * [KiteDoc.open]. `openUrlRanged` reads the parts by range requests instead,
 * where a thread can wait for one. Nothing is cached; call it once and keep the document.
 *
 * ```kotlin
 * val client = HttpClient()               // your engine, your config
 * val doc = KiteDoc.openUrl("https://example.com/book.epub", client)
 * KiteDocView(doc, Modifier.fillMaxSize())
 * ```
 *
 * The [client] is yours: KitePDF neither creates nor closes it, so timeouts,
 * auth headers, retries and logging stay under your control. Add per-request
 * headers through [configure]:
 *
 * ```kotlin
 * KiteDoc.openUrl(url, client) { header("Authorization", "Bearer $token") }
 * ```
 *
 * @param password for an encrypted PDF; ignored for EPUB.
 * @param epubSettings page size, font size and margins for an EPUB; ignored
 *   for PDF.
 * @param configure applied to the GET before it is sent.
 * @throws KiteFormatException when the server answers with a non-2xx status,
 *   or the body is neither a PDF nor an EPUB.
 * @throws io.github.yuroyami.kitepdf.core.KiteWrongPasswordException when a
 *   downloaded PDF is encrypted and [password] does not authenticate.
 */
@Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class, kotlin.coroutines.cancellation.CancellationException::class)
public suspend fun KiteDoc.openUrl(
    url: String,
    client: HttpClient,
    password: String = "",
    epubSettings: EpubSettings = EpubSettings(),
    configure: HttpRequestBuilder.() -> Unit = {},
): KiteDocument = parseOffMain(fetch(url, client, configure), password, epubSettings)

/**
 * [openUrl] with an explicit [maxBytes] ceiling. Raise the default only when
 * the caller has an independent trust boundary and enough process memory.
 */
@Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class, kotlin.coroutines.cancellation.CancellationException::class)
public suspend fun KiteDoc.openUrl(
    url: String,
    client: HttpClient,
    maxBytes: Int,
    password: String = "",
    epubSettings: EpubSettings = EpubSettings(),
    configure: HttpRequestBuilder.() -> Unit = {},
): KiteDocument = parseOffMain(fetch(url, client, configure, maxBytes), password, epubSettings)

/**
 * [KiteDoc.open] of the downloaded [bytes] on [Dispatchers.Default][kotlinx.coroutines.Dispatchers.Default],
 * so a call from the main thread, as a composable's `LaunchedEffect` makes, does not parse there:
 * a damaged PDF's repair or a large book's package can take seconds (#827).
 */
private suspend fun KiteDoc.parseOffMain(bytes: ByteArray, password: String, epubSettings: EpubSettings): KiteDocument =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { open(bytes, password, epubSettings) }

/** [openUrl], but null instead of an exception on any failure, network included. */
public suspend fun KiteDoc.openUrlOrNull(
    url: String,
    client: HttpClient,
    password: String = "",
    epubSettings: EpubSettings = EpubSettings(),
    configure: HttpRequestBuilder.() -> Unit = {},
): KiteDocument? = try {
    openUrl(url, client, password, epubSettings, configure)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

/** [openUrlOrNull] with an explicit response-body [maxBytes] ceiling. */
public suspend fun KiteDoc.openUrlOrNull(
    url: String,
    client: HttpClient,
    maxBytes: Int,
    password: String = "",
    epubSettings: EpubSettings = EpubSettings(),
    configure: HttpRequestBuilder.() -> Unit = {},
): KiteDocument? = try {
    openUrl(url, client, maxBytes, password, epubSettings, configure)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

/**
 * Downloads [url] and returns the raw bytes, without opening anything.
 *
 * For the cases where you want the bytes themselves: writing a cache file,
 * hashing, handing them to [KiteDoc.formatOf] before deciding what to do.
 *
 * @throws KiteFormatException when the server answers with a non-2xx status.
 */
@Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, kotlin.coroutines.cancellation.CancellationException::class)
public suspend fun KiteDoc.downloadBytes(
    url: String,
    client: HttpClient,
    configure: HttpRequestBuilder.() -> Unit = {},
): ByteArray = fetch(url, client, configure)

/** [downloadBytes] with an explicit response-body [maxBytes] ceiling. */
@Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, kotlin.coroutines.cancellation.CancellationException::class)
public suspend fun KiteDoc.downloadBytes(
    url: String,
    client: HttpClient,
    maxBytes: Int,
    configure: HttpRequestBuilder.() -> Unit = {},
): ByteArray = fetch(url, client, configure, maxBytes)

private suspend fun fetch(
    url: String,
    client: HttpClient,
    configure: HttpRequestBuilder.() -> Unit,
    maxBytes: Int = DEFAULT_MAX_REMOTE_DOCUMENT_BYTES,
): ByteArray {
    var out = ByteArrayBuilder(minOf(8 * 1024, maxBytes))
    receive(url, client, configure, maxBytes, { declared -> out = ByteArrayBuilder(minOf(declared, 64L * 1024L).toInt()) }) { chunk, length ->
        out.append(chunk, 0, length)
    }
    return out.toByteArray()
}

/**
 * Gets [url] and hands each piece of the body to [take] as it arrives, [started] first being told a length that the
 * server declares. The array of a piece is used again for the next one.
 */
internal suspend fun receive(
    url: String,
    client: HttpClient,
    configure: HttpRequestBuilder.() -> Unit,
    maxBytes: Int,
    started: (Long) -> Unit = {},
    take: (ByteArray, Int) -> Unit,
) {
    require(maxBytes > 0) { "maxBytes must be > 0" }
    val displayUrl = urlForDiagnostics(url)
    try {
        // prepareGet + execute streams: ktor's default SaveBody plugin would
        // otherwise buffer the complete response in memory before this code
        // runs, making maxBytes decorative. The block form also cancels any
        // unread remainder when it exits, on failure paths included.
        client.prepareGet(url) { configure() }.execute { response ->
            if (!response.status.isSuccess()) {
                throw KiteFormatException("GET $displayUrl answered ${response.status}", KiteFailureReason.ReadFailed)
            }
            val declared = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            if (declared != null && declared > maxBytes.toLong()) {
                throw KiteFormatException(
                    "GET $displayUrl body exceeds $maxBytes bytes (Content-Length $declared)",
                    KiteFailureReason.TooLarge,
                )
            }
            if (declared != null && declared > 0) started(declared)
            var received = 0
            val chunk = ByteArray(minOf(64 * 1024, maxBytes))
            val channel = response.bodyAsChannel()
            while (true) {
                val read = channel.readAvailable(chunk)
                if (read < 0) {
                    // A connection that fails between two reads reads as the end of the body.
                    channel.closedCause?.let { throw it }
                    break
                }
                if (read == 0) continue
                if (received > maxBytes - read) {
                    throw KiteFormatException("GET $displayUrl body exceeds $maxBytes bytes", KiteFailureReason.TooLarge)
                }
                received += read
                take(chunk, read)
            }
            if (received == 0) throw KiteFormatException("GET $displayUrl answered an empty body", KiteFailureReason.ReadFailed)
            // Some engines end the body without an error when the connection closes early. An engine that unpacks
            // the body can leave the length of the packed one in the header.
            if (declared != null && received < declared && response.headers[HttpHeaders.ContentEncoding] == null) {
                throw KiteFormatException("GET $displayUrl ended after $received of $declared bytes", KiteFailureReason.ReadFailed)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: KiteFormatException) {
        throw failure
    } catch (failure: io.github.yuroyami.kitepdf.core.KiteWrongPasswordException) {
        throw failure
    } catch (failure: Exception) {
        // Deliberately don't retain the original exception as a cause: Ktor
        // transport errors can embed the complete credential-bearing URL in
        // both their message and nested stack trace.
        throw KiteFormatException(
            "GET $displayUrl failed (${failure::class.simpleName ?: "network error"})",
            KiteFailureReason.ReadFailed,
        )
    }
}

/** Drop URL user-info, query and fragment before a failure reaches logs/UI. */
internal fun urlForDiagnostics(url: String): String {
    val query = url.indexOf('?').let { if (it < 0) url.length else it }
    val fragment = url.indexOf('#').let { if (it < 0) url.length else it }
    var safe = url.substring(0, minOf(query, fragment))
    val scheme = safe.indexOf("://")
    if (scheme >= 0) {
        val authorityStart = scheme + 3
        val authorityEnd = safe.indexOf('/', authorityStart).let { if (it < 0) safe.length else it }
        val at = safe.lastIndexOf('@', authorityEnd - 1)
        if (at >= authorityStart) safe = safe.replaceRange(authorityStart, at + 1, "***@")
    }
    return if (safe.length <= 512) safe else safe.take(511) + "…"
}
