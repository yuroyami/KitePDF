@file:OptIn(KiteRawApi::class)

package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.archivekodec.archive.ArchiveEntry
import io.github.yuroyami.archivekodec.archive.EntrySinks
import io.github.yuroyami.archivekodec.codec.ByteSink
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.thumbnail
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.zip.archiveFailureReason

/**
 * The pages of a comic that share a compressed block, read in one run over it, in the order of the
 * archive (#1433). One page after the other would decode the block from its start each time.
 * A run has a reader of its own, so a page can draw while it goes on.
 */
internal class SolidPages(private val archive: OtherComicArchive, private val pages: List<String>) {
    private val run = KiteLock()
    private val results = KiteLock()
    private val sizes = HashMap<String, Pair<Int, Int>?>()

    private val thumbnails = HashMap<String, Thumbnail>()

    /**
     * The [image] of a page made to draw at up to [height] pixels, or null in it when the page does not decode.
     * A page that [isSkipped] may be whole, but the damage around it ended the runs, so it has to draw from its file.
     */
    class Thumbnail(val height: Int, val image: KiteImageData?, val isSkipped: Boolean = false)

    /** A little less than [height] will do, because a viewer rounds the width of a page and with it the scale. */
    fun thumbnail(name: String, height: Int): Thumbnail? = results.withLock { thumbnails[name] }?.takeIf { it.height + 1 + it.height / 16 >= height }

    /** Reads the size of every page that is not known, in one run. */
    fun readAllSizes() = run.withLock { readSizes() }

    /** Makes each thumbnail that is missing, in one run. Together they stay within [THUMBNAIL_BYTES]. */
    fun readThumbnails(height: Int, cancellation: KiteCancellation) = run.withLock {
        val share = (THUMBNAIL_BYTES / pages.size).toInt()
        fun keep(name: String, image: KiteImageData?) = results.withLock { thumbnails[name] = Thumbnail(height, image) }
        try {
            each(
                wanted = { thumbnail(it, height) == null },
                failed = { keep(it, null) },
                skipped = { name -> results.withLock { thumbnails[name] = Thumbnail(height, null, isSkipped = true) } },
            ) { name ->
                if (cancellation.isCancelled()) throw PassEnded()
                object : PageSink {
                    private val bytes = ByteArrayBuilder()
                    override fun write(bytes: ByteArray, offset: Int, length: Int) { this.bytes.append(bytes, offset, length) }
                    override fun done() {
                        val file = bytes.toByteArray()
                        if (!isKnown(name)) know(name, file)
                        // A decode that runs out of memory leaves the page without a thumbnail, as damage does.
                        keep(name, runCatching { KiteImageData.fromEncodedImage(file)?.thumbnail(height, share) }.getOrNull())
                    }
                }
            }
        } catch (_: PassEnded) {
        }
    }

    /** Notes the size of [name], whose [bytes] are here anyway. */
    fun know(name: String, bytes: ByteArray) = store(name, ImageDims.upright(bytes, whole = true) ?: decodedSize(bytes))

    /** Notes the size of [name] when the start of its [bytes] gives it, for a page that was decoded on the way to another one. */
    fun note(name: String, bytes: ByteArray) {
        if (name in this && !isKnown(name)) ImageDims.upright(bytes, whole = false)?.let { store(name, it) }
    }

    fun isKnown(name: String): Boolean = results.withLock { name in sizes }

    operator fun contains(name: String): Boolean = name in inBlocks
    private val inBlocks = pages.toHashSet()

    /**
     * The size of page [name], or null when its file gives none. The first call for a page whose size is not
     * known reads the sizes of all pages. Calls from other threads wait for that run.
     */
    fun sizeOf(name: String): Pair<Int, Int>? {
        if (isKnown(name)) return known(name)
        run.withLock { if (!isKnown(name)) readSizes() }
        return known(name)
    }

    private fun known(name: String) = results.withLock { sizes[name] }

    private fun store(name: String, size: Pair<Int, Int>?) = results.withLock { sizes[name] = size }

    private fun readSizes() = each({ !isKnown(it) }, { store(it, null) }, { store(it, null) }) { name -> Measure(name) }

    /** Takes the start of a page until it gives the size, and all of a page whose start does not. */
    private inner class Measure(private val name: String) : PageSink {
        private var head: ByteArrayBuilder? = ByteArrayBuilder()
        private var tried = false

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            val into = head ?: return
            into.append(bytes, offset, length)
            if (!tried && into.size() >= HEADER_BYTES) {
                tried = true
                ImageDims.upright(into.toByteArray(), whole = false)?.let { store(name, it); head = null }
            }
        }

        override fun done() {
            val all = head?.toByteArray() ?: return
            store(name, ImageDims.upright(all, whole = true) ?: decodedSize(all))
        }
    }

    /** What takes the bytes of one page. */
    internal interface PageSink {
        fun write(bytes: ByteArray, offset: Int, length: Int)
        fun done()
    }

    /**
     * Gives the bytes of each page that [wanted] names to the sink that [sink] opens for it, in one run. A
     * page that cannot be read is given to [failed], and the run starts again after it. After too many
     * of them the rest is given to [skipped]. A source that fails ends the run, so that the next call reads the rest.
     */
    internal fun each(wanted: (String) -> Boolean, failed: (String) -> Unit, skipped: (String) -> Unit, sink: (String) -> PageSink) {
        var left = pages.filter(wanted)
        var failures = 0
        while (left.isNotEmpty()) {
            var at: String? = null
            try {
                val reader = archive.openReader()
                try {
                    val listed = reader.entries().associateBy { it.name }
                    reader.readEach(left.mapNotNull(listed::get), object : EntrySinks {
                        private var page: PageSink? = null
                        override fun open(entry: ArchiveEntry): ByteSink {
                            at = entry.name
                            val opened = sink(entry.name)
                            page = opened
                            return ByteSink { bytes, offset, length -> opened.write(bytes, offset, length) }
                        }

                        override fun done(entry: ArchiveEntry, written: Long) { page?.done() }
                    })
                } finally {
                    reader.close()
                }
                return
            } catch (e: Exception) {
                if (e is PassEnded || e is kotlin.coroutines.cancellation.CancellationException) throw e
                if (archiveFailureReason(e) == KiteFailureReason.ReadFailed) return
                val broken = at ?: left.first()
                if (wanted(broken)) failed(broken)
                val next = pages.filter { it != broken && wanted(it) }
                // Each new start decodes the block again, so a comic full of damage ends the search.
                if (++failures > MAX_FAILURES || next.size >= left.size) {
                    next.forEach(skipped)
                    return
                }
                left = next
            }
        }
    }

    /** Ends a run that nobody waits for any more. */
    internal class PassEnded : RuntimeException()

    private fun decodedSize(bytes: ByteArray): Pair<Int, Int>? =
        runCatching { KiteImageData.fromEncodedImage(bytes) }.getOrNull()?.let { it.width to it.height }

    private companion object {
        const val MAX_FAILURES = 4

        /** What all thumbnails of a comic take at most. */
        const val THUMBNAIL_BYTES = 32L * 1024 * 1024
    }
}
