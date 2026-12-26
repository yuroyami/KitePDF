@file:OptIn(KiteRawApi::class)

package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.archivekodec.ArchiveKodec
import io.github.yuroyami.archivekodec.archive.ArchiveEntry
import io.github.yuroyami.archivekodec.archive.ArchiveOpenOptions
import io.github.yuroyami.archivekodec.archive.ArchiveReader
import io.github.yuroyami.archivekodec.archive.DecodeGroups
import io.github.yuroyami.archivekodec.archive.EntrySinks
import io.github.yuroyami.archivekodec.archive.RandomAccessSource
import io.github.yuroyami.archivekodec.archive.VolumeResolver
import io.github.yuroyami.archivekodec.archive.readFully
import io.github.yuroyami.archivekodec.codec.ByteSink
import io.github.yuroyami.archivekodec.crypto.ArchivePasswordProvider
import io.github.yuroyami.archivekodec.security.ArchiveLimits
import io.github.yuroyami.archivekodec.spi.ArchiveKodecSpi
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFileParts
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.core.zip.archiveFailureReason

/**
 * A CBR, CB7, CBT or LHA comic, through the matching reader of ArchiveKodec. That reader is not
 * thread-safe, so every read goes through one lock.
 *
 * Pages that share one compressed block, as in a solid 7z, decode only after the pages before them.
 * [SolidPages] reads such pages in one run where it can, and [read] keeps what it had to decode anyway.
 */
internal class OtherComicArchive(
    private val file: ComicFile,
    private val kind: String,
    private val password: String = "",
    private val parts: KiteFileParts? = null,
) : ComicArchive {
    private val lock = KiteLock()

    /** The reads of all readers over the source and the parts, which may be one object. */
    private val sourceLock = KiteLock()

    private val volumes = Volumes()
    private val reader: ArchiveReader
    private val entries: Map<String, ArchiveEntry>

    /** For each entry that shares a block, the number of the block. */
    private val blocks: Map<String, Int>

    /** The decoded size of each block. */
    private val blockSizes: Map<Int, Long>

    /** Pages decoded on the way to another one, the one used longest ago first. */
    private val ahead = LinkedHashMap<String, ByteArray>()
    private var aheadBytes = 0L

    init {
        try {
            reader = openReader()
            entries = reader.entries().filter { !it.isDirectory }.associateBy { it.name }
        } catch (e: Exception) {
            throw failure("not a readable $kind archive", e)
        }
        // A RAR reader lists the parts it has and leaves the rest out without a word.
        volumes.missing?.takeIf { kind == "RAR" && volumes.saysMore() }?.let { throw partMissing(it) }
        blocks = blocksOf(entries.values)
        blockSizes = HashMap<Int, Long>().also { sizes -> for ((name, block) in blocks) sizes[block] = (sizes[block] ?: 0) + entries.getValue(name).size.coerceAtLeast(0) }
    }

    override val names: Collection<String> get() = entries.keys

    override var solid: SolidPages? = null
        private set

    /** A reader of its own over the same file, for a run that must not hold up the pages. */
    fun openReader(): ArchiveReader = ArchiveKodec.open(
        file.open(sourceLock),
        ArchiveOpenOptions {
            limits = LIMITS
            // Names are looked up, never written to disk.
            rejectUnsafeNames = false
            this.volumes = this@OtherComicArchive.volumes
            if (this@OtherComicArchive.password.isNotEmpty()) password = ArchivePasswordProvider.of(this@OtherComicArchive.password)
        },
    )

    @OptIn(ArchiveKodecSpi::class)
    private fun blocksOf(entries: Collection<ArchiveEntry>): Map<String, Int> {
        // A TAR inside a compressor is one block, and a small one is held in memory.
        if (ComicFile.compressionOf(file.head(ComicFile.KIND_HEAD_BYTES)) != null) return entries.associate { it.name to 0 }
        val groups = reader as? DecodeGroups ?: return emptyMap()
        val of = entries.associate { it.name to (runCatching { groups.decodeGroup(it) }.getOrDefault(-1)) }
        val counts = of.values.groupingBy { it }.eachCount()
        return of.filterValues { it >= 0 && counts.getValue(it) > 1 }
    }

    override fun read(name: String): ByteArray? {
        val e = entries[name] ?: return null
        return lock.withLock { runCatching { readEntry(e) }.getOrNull() }
    }

    override fun readPrefix(name: String, maxBytes: Int): ByteArray? {
        val e = entries[name] ?: return null
        return lock.withLock {
            ahead[name]?.let { return@withLock it.copyOf(minOf(it.size, maxBytes)) }
            runCatching { reader.readPrefix(e, maxBytes) }.getOrNull()
        }
    }

    override fun sizeOf(name: String): Long? = entries[name]?.size?.takeIf { it >= 0 }

    /** Under [lock]. */
    private fun readEntry(e: ArchiveEntry): ByteArray {
        val block = blocks[e.name] ?: return reader.read(e)
        ahead.remove(e.name)?.let { bytes ->
            ahead[e.name] = bytes
            return bytes
        }
        // The 7z reader keeps a small block whole, and the RAR and TAR readers go on from the entry they read last.
        if (kind != "7z" || blockSizes.getValue(block) <= SMALL_BLOCK) return reader.read(e).also { keep(e.name, it) }
        return readRun(e, block)
    }

    /**
     * [wanted] of a large 7z block, and the entries after it as far as they fit into [AHEAD_BYTES]. A read of
     * one entry decodes the block from its start, so without them each turn of the page would do so (#1433).
     */
    private fun readRun(wanted: ArchiveEntry, block: Int): ByteArray {
        val all = entries.values.toList()
        val run = all.subList(all.indexOf(wanted), all.size).filter { blocks[it.name] == block }
        var found: ByteArray? = null
        var room = AHEAD_BYTES
        val sinks = object : EntrySinks {
            private var into = ByteArrayBuilder()

            override fun open(entry: ArchiveEntry): ByteSink {
                if (found != null) {
                    room -= entry.size
                    if (room < 0) throw RunComplete()
                }
                into = ByteArrayBuilder()
                return ByteSink { bytes, offset, length -> into.append(bytes, offset, length) }
            }

            override fun done(entry: ArchiveEntry, written: Long) {
                val bytes = into.toByteArray()
                if (found == null) found = bytes
                keep(entry.name, bytes)
            }
        }
        try {
            reader.readEach(run, sinks)
        } catch (e: Exception) {
            // A page after the wanted one can be damaged, or the run has what it came for.
            found ?: throw e
        }
        return found ?: reader.read(wanted)
    }

    private fun keep(name: String, bytes: ByteArray) {
        // The sizes of these pages need no run of their own then (#1430).
        solid?.note(name, bytes)
        if (bytes.size > AHEAD_BYTES) return
        ahead.remove(name)?.let { aheadBytes -= it.size }
        ahead[name] = bytes
        aheadBytes += bytes.size
        val oldest = ahead.entries.iterator()
        while (aheadBytes > AHEAD_BYTES && oldest.hasNext()) {
            aheadBytes -= oldest.next().value.size
            oldest.remove()
        }
    }

    /**
     * Reads the first page, and the first locked one, in full, because an archive can list pages that it
     * cannot decode: say so now, not with blank pages.
     */
    override fun requireReadable(pages: List<String>) {
        val first = pages.first()
        val locked = pages.firstOrNull { entries[it]?.isEncrypted == true }
        for (name in listOfNotNull(locked, first).distinct()) {
            val bytes = try {
                lock.withLock { readEntry(entries.getValue(name)) }
            } catch (e: Exception) {
                throw failure("cannot read the pages of this $kind archive", e)
            }
            if (name == first && pages.count { it in blocks } > 1) solid = SolidPages(this, pages.filter { it in blocks }).also { solid ->
                solid.know(first, bytes)
                lock.withLock {
                    for ((page, file) in ahead) solid.note(page, file)
                    // The reader holds the small block that it decoded for the first page, so its other pages are at hand.
                    val block = blocks[first]
                    if (kind == "7z" && block != null && blockSizes.getValue(block) <= SMALL_BLOCK) {
                        for (page in pages) if (blocks[page] == block && !solid.isKnown(page)) runCatching { solid.note(page, reader.readPrefix(entries.getValue(page), HEADER_BYTES)) }
                    }
                }
            }
        }
    }

    fun entryOf(name: String): ArchiveEntry? = entries[name]

    private fun partMissing(name: String, cause: Throwable? = null) =
        KiteFormatException("the $kind archive is split into several files, and $name is missing", KiteFailureReason.PartMissing, cause)

    /** [error] as the exceptions of KitePDF, with its reason (#1449). */
    private fun failure(what: String, error: Throwable): RuntimeException {
        if (error is KiteFormatException || error is KiteWrongPasswordException) return error
        val reason = archiveFailureReason(error)
        if (reason == KiteFailureReason.PasswordNeeded) return KiteWrongPasswordException("this $kind archive is locked: ${error.message}", error)
        if ((reason == KiteFailureReason.Damaged || reason == KiteFailureReason.Unsupported) && RAN_OUT.any { it in error.message.orEmpty() }) {
            val missing = volumes.missing
            // A 7z does not say that it is a part, so only a name of the app can.
            if (missing != null && (parts?.nameOf(1) != null || kind == "RAR")) return partMissing(missing, error)
            return KiteFormatException("$what: the file is cut off, or is one part of several (${error.message})", KiteFailureReason.CutOff, error)
        }
        return KiteFormatException("$what: ${error.message}", reason, error)
    }

    /** The other files of a split archive, by the names of [parts]. It is there without [parts] too, to notice that one is missing. */
    private inner class Volumes : VolumeResolver {
        /** The first part that a reader asked for and did not get. */
        var missing: String? = null
            private set

        private var last: RandomAccessSource? = null

        override fun volume(index: Int): RandomAccessSource? {
            val part = parts?.nameOf(index)?.let { parts.part(it) }
            if (part == null) {
                if (missing == null) missing = name(index)
                return null
            }
            return ComicFile.SharedSource(part, sourceLock).also { last = it }
        }

        override fun name(index: Int): String = parts?.nameOf(index) ?: "part ${index + 1}"

        /**
         * Whether the last part here says that another one follows. RAR 1.5 and 2.0 end a set without a word,
         * so the reader asks for one more part than there is. Encrypted headers hide it, and then only a
         * page that goes on in the missing part tells.
         */
        fun saysMore(): Boolean = runCatching {
            val source = last ?: file.open(sourceLock)
            val start = source.readFully(0, 14)
            // RAR 5, where the reader asks for a part that the end record announces. Type 4 locks the other headers.
            if (start[6].toInt() == 1) return@runCatching start[13].toInt() != 4
            if (start[10].toInt() and 0x80 != 0) return@runCatching false
            // The headers of RAR 1.5 to 4 (technote.txt of RAR 3): a file with the flag 0x02 goes on in the
            // next part, and so does the set when the end record, type 0x7B, has the flag 0x01.
            var at = 7L
            var more = false
            while (at + 11 <= source.size) {
                val head = source.readFully(at, 11)
                fun le(from: Int, bytes: Int) = (0 until bytes).sumOf { (head[from + it].toLong() and 0xFF) shl (8 * it) }
                val flags = le(3, 2).toInt()
                when (head[2].toInt()) {
                    0x74 -> more = flags and 0x02 != 0
                    0x7B -> return@runCatching flags and 0x01 != 0
                }
                if (le(5, 2) < 7) break
                at += le(5, 2) + if (flags and 0x8000 != 0) le(7, 4) else 0
            }
            more
        }.getOrDefault(false)
    }

    private class RunComplete : RuntimeException()

    internal companion object {
        /** Per-entry ceiling, the same as the ZIP reader's default (128 MiB). It counts one page, not the block that holds it (#1434). The count of files has a limit too, since a kilobyte can list a million. */
        val LIMITS: ArchiveLimits = ArchiveLimits {
            maxUncompressedBytes = ZipReader.DEFAULT_MAX_ENTRY_BYTES.toLong()
            maxEntries = ZipReader.DEFAULT_MAX_ENTRIES
        }

        /** The largest 7z block that is held decoded. */
        private const val SMALL_BLOCK = 32L * 1024 * 1024

        /** How many bytes of pages of a block are kept, the pages after the wanted one included. */
        private const val AHEAD_BYTES = 32L * 1024 * 1024

        /** How ArchiveKodec says that a file ends too early. Its kind is FORMAT, as for any damage. */
        private val RAN_OUT = listOf("past the end", "past its end", "missing (volume", "in the next volume", "truncated", "unexpected end", "exceeds source size")
    }
}
