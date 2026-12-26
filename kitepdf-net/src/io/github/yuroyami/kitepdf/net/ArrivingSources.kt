package io.github.yuroyami.kitepdf.net

import io.github.yuroyami.kitepdf.cbz.CbzArrival
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.document.KiteDoc
import io.github.yuroyami.kitepdf.epub.EpubSettings
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * [openUrl] that gives a CBZ as soon as its first page has arrived, and goes on with the download in [scope]
 * (#1437). It needs nothing special of the server, and works on every target. A document of another format, and
 * a CBZ that cannot be read from its front, comes after the download, as [openUrl] gives it.
 *
 * ```kotlin
 * val comic = KiteDoc.openUrlArriving("https://example.com/comic.cbz", client, viewModelScope)
 * KiteDocView(comic, Modifier.fillMaxSize())      // follows the pages as they arrive
 * ```
 *
 * [KiteDocument.isComplete] is false until the download ends. When it fails after the first page, the comic keeps
 * the pages that arrived and [KiteDocument.arrivalFailure] says why. [KiteDocument.onRevision] tells of both.
 * Cancel [scope] to stop the download: the comic then keeps its pages too.
 *
 * @param scope where the download runs after this function returned. Give it the life of the document.
 * @param password for an encrypted PDF or a locked comic.
 * @param maxBytes the most that the body may hold. The whole file stays in memory.
 * @throws KiteFormatException when the first page does not arrive, or as [openUrl] does.
 * @throws io.github.yuroyami.kitepdf.core.KiteWrongPasswordException when [password] is wrong or missing.
 */
@Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class, kotlin.coroutines.cancellation.CancellationException::class)
public suspend fun KiteDoc.openUrlArriving(
    url: String,
    client: HttpClient,
    scope: CoroutineScope,
    password: String = "",
    epubSettings: EpubSettings = EpubSettings(),
    maxBytes: Int = DEFAULT_MAX_REMOTE_DOCUMENT_BYTES,
    configure: HttpRequestBuilder.() -> Unit = {},
): KiteDocument {
    require(maxBytes > 0) { "maxBytes must be > 0" }
    val opened = CompletableDeferred<KiteDocument>()
    val download = scope.launch(Dispatchers.Default) {
        val arrival = CbzArrival(password)
        try {
            receive(url, client, configure, maxBytes) { piece, length ->
                arrival.append(piece, 0, length)
                arrival.document?.let(opened::complete)
            }
            opened.complete(if (arrival.document != null) arrival.finish() else open(arrival.source(), password, epubSettings, maxBytes))
        } catch (cancelled: CancellationException) {
            arrival.fail(KiteFormatException("the download of ${urlForDiagnostics(url)} was cancelled", KiteFailureReason.ReadFailed))
            throw cancelled
        } catch (failure: Exception) {
            if (arrival.document != null) {
                arrival.fail(failure as? KiteFormatException ?: KiteFormatException(failure.message ?: "the download failed", KiteFailureReason.ReadFailed))
            }
            // Does nothing once the comic is out.
            opened.completeExceptionally(failure)
        }
    }
    download.invokeOnCompletion { opened.completeExceptionally(it ?: CancellationException("the download was cancelled")) }
    try {
        return opened.await()
    } catch (failure: Throwable) {
        download.cancel()
        throw failure
    }
}
