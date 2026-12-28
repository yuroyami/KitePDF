package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

/**
 * Fetches a resource that a book names by an absolute `https` URL instead of a file in its
 * container, such as a font or an image on a web server (EPUB 3.3, 3.6). Reading systems should
 * support such remote resources, and should load them over `https` only (EPUB Reading Systems
 * 3.3, 3.3), so the book never passes another scheme here: an `http` URL is refused before it
 * reaches the fetcher (#38).
 *
 * Set one on [EpubSettings.resourceFetcher]. `kitepdf-net` ships one on a Ktor client. A fetch
 * tells the URL's server that the book was opened, and the book's author chose that server, so
 * fetching is opt-in: without a fetcher, a remote image takes its manifest fallback, else keeps
 * the room its width and height give, and a remote font takes the next source of its rule.
 *
 * The book calls [fetch] once per URL, on [Dispatchers.Default], however many documents and
 * chapters name it, and keeps the bytes it returns for its whole life, so a chapter that lays
 * out again finds what it found the first time.
 */
public fun interface EpubResourceFetcher {
    /**
     * The bytes at [url], an absolute `https` URL, or null when they cannot be had. A throw counts
     * as null. Cap the size: the book holds every resource in memory.
     */
    public suspend fun fetch(url: String): ByteArray?
}

/** True for an absolute `http` or `https` URL: a resource outside the container (EPUB 3.3, 3.6). */
internal fun isRemoteUrl(href: String): Boolean =
    href.startsWith("https://", ignoreCase = true) || href.startsWith("http://", ignoreCase = true)

/** True for an `https` URL, the only scheme a remote resource is fetched over (EPUB Reading Systems 3.3, 3.3). */
internal fun isHttpsUrl(href: String): Boolean = href.startsWith("https://", ignoreCase = true)

/**
 * True when [path] names an SVG file: a remote URL by its path without its query, as it is fetched
 * with one, and a data URL by the media type it declares (#514).
 */
internal fun namesSvg(path: String): Boolean =
    KiteDataUrl.essenceOf(path)?.let { it == "image/svg+xml" }
        ?: (if (isRemoteUrl(path)) path.substringBefore('?') else path).endsWith(".svg", ignoreCase = true)

/** The remote URLs that one chapter names (#38): [layout] holds those its layout needs, and [all] every one. */
internal class RemoteRefs(val layout: List<String>, val all: List<String>)

/**
 * The bytes of a book's remote resources, by URL, shared by every [EpubDocument] over one parse
 * (#38). Bytes are never dropped once they land: a chapter laid out again after the layout budget
 * dropped it must find what its first layout found. The store holds [MAX_REMOTE_BYTES] at most,
 * and a resource past that counts as failed, as does one the fetcher returns no bytes for. A
 * failed URL is not fetched again.
 *
 * Fetches run in the store's own scope, so a caller that stops waiting, as a viewer does at its
 * time limit, does not cancel them, and their bytes land for the next paint.
 */
internal class RemoteResources(chapters: Int) {

    private val lock = KiteLock()
    private val landedBytes = HashMap<String, ByteArray>()
    private val failed = HashSet<String>()
    private val inFlight = HashMap<String, Deferred<ByteArray?>>()
    private var held = 0L

    /** The URLs that a layout gave up waiting for while they were in flight, which no layout waits for again (#492). */
    private val waitedOut = HashSet<String>()

    /** The addresses that only a script named, which are not fetched, and who hears of a new one. */
    private val refused = HashSet<String>()
    private var refusalListeners: List<(String) -> Unit> = emptyList()

    /** Notes that [url] is not fetched, since only a script named it, and tells the listeners the first time. */
    fun refuse(url: String) {
        val tell = lock.withLock {
            if (refused.size >= MAX_REFUSED || !refused.add(url)) return
            refusalListeners
        }
        for (listener in tell) listener(url)
    }

    /** Calls [listener] with each address that [refuse] notes, on the thread that asked for it, until the answer is called. */
    fun onRefused(listener: (String) -> Unit): () -> Unit {
        lock.withLock { refusalListeners = refusalListeners + listener }
        return { lock.withLock { refusalListeners = refusalListeners - listener } }
    }

    /** The chapters that painted each URL before it landed, which paint again once it has. */
    private val painters = HashMap<String, HashSet<Int>>()
    private val versions = IntArray(chapters)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val landed = MutableStateFlow(0)

    /** How many open documents share this store; the last to close cancels its fetches (#887). */
    private var users = 0
    private var closed = false

    /** Counts one more open document over the book. */
    fun retain() {
        lock.withLock { users++ }
    }

    /**
     * Counts one document fewer. When none is left open, the fetches in flight are cancelled, and
     * no fetch starts again: the bytes that landed stay for a document that still reads them.
     */
    fun release() {
        val last = lock.withLock {
            users--
            if (users > 0 || closed) false else { closed = true; true }
        }
        if (last) scope.cancel()
    }

    /** How many resources have landed. */
    val arrivals: StateFlow<Int> = landed.asStateFlow()

    /** The bytes of [url], or null until they land. */
    fun bytes(url: String): ByteArray? = lock.withLock { landedBytes[url] }

    /** True when [url] may still land: it is https, and has neither landed nor failed. */
    fun mayLand(url: String): Boolean = isHttpsUrl(url) && lock.withLock { url !in landedBytes && url !in failed }

    /**
     * Starts the fetch of [url] through [fetcher] unless it has landed, failed or started, and
     * returns what to await for its bytes. Null for a URL that is not https or has failed.
     */
    fun request(url: String, fetcher: EpubResourceFetcher): Deferred<ByteArray?>? {
        if (!isHttpsUrl(url)) return null
        val fetch = lock.withLock {
            // Every document over the book has closed, so nothing fetches for it again (#887).
            if (closed) return null
            inFlight[url]?.let { return it }
            landedBytes[url]?.let { return CompletableDeferred(it) }
            if (url in failed) return null
            // Started lazily, so it is in the table before it can finish and leave it.
            scope.async(start = CoroutineStart.LAZY) { fetchOne(url, fetcher) }.also { inFlight[url] = it }
        }
        fetch.start()
        return fetch
    }

    /**
     * Fetches each of [urls] through [fetcher], as [request] does, and waits at most [wait] for
     * them all to land or fail. A URL that such a wait already gave up on is left out, and the
     * URLs still in flight when this wait runs out are left out of every later one: a server that
     * hangs costs one layout the wait, not every chapter that names it (#492). Their fetches go
     * on. A wait that is not positive starts the fetches and gives up on none of them.
     */
    suspend fun awaitLayout(urls: List<String>, fetcher: EpubResourceFetcher, wait: Duration) {
        val pending = urls.filter { url -> lock.withLock { url !in waitedOut } }
            .mapNotNull { url -> request(url, fetcher)?.let { url to it } }
        if (pending.isEmpty() || !wait.isPositive()) return
        withTimeoutOrNull(wait) { for ((_, fetch) in pending) fetch.await() }
            ?: lock.withLock { for ((url, fetch) in pending) if (!fetch.isCompleted) waitedOut += url }
    }

    private suspend fun fetchOne(url: String, fetcher: EpubResourceFetcher): ByteArray? {
        var got: ByteArray? = null
        try {
            got = try {
                fetcher.fetch(url)
            } catch (failure: Throwable) {
                // The fetcher's own cancellation, such as its timeout, is a failed fetch; the store's is not.
                if (failure is CancellationException) currentCoroutineContext().ensureActive()
                null
            }
        } finally {
            lock.withLock {
                val bytes = got
                if (bytes == null || bytes.isEmpty() || held + bytes.size > MAX_REMOTE_BYTES) {
                    failed += url
                    got = null
                } else {
                    landedBytes[url] = bytes
                    held += bytes.size
                    painters.remove(url)?.forEach { versions[it]++ }
                }
            }
            if (got != null) landed.update { it + 1 }
            // The fetch leaves the table only once it is counted, so a request in between gets
            // this fetch to await, not landed bytes ahead of their count (#567).
            lock.withLock { inFlight.remove(url) }
        }
        return got
    }

    /** Records that [chapter] painted [url], so that [versionOf] it moves when [url] lands. */
    fun notePainter(url: String, chapter: Int) {
        if (chapter !in versions.indices) return
        lock.withLock { if (url !in landedBytes) painters.getOrPut(url) { HashSet() }.add(chapter) }
    }

    /** How many of the resources that [chapter] painted before they landed have landed since. */
    fun versionOf(chapter: Int): Int = lock.withLock { versions.getOrElse(chapter) { 0 } }

    companion object {
        /** How many refused addresses are told apart. A script can make any number of them. */
        private const val MAX_REFUSED = 100

        /** What the remote resources of one book may hold in memory together, in bytes. */
        const val MAX_REMOTE_BYTES: Long = 32L * 1024 * 1024
    }
}
