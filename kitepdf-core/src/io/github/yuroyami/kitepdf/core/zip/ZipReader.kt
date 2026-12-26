package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.archivekodec.Codecs
import io.github.yuroyami.archivekodec.archive.ArchiveEntry
import io.github.yuroyami.archivekodec.archive.ArchiveNameDecoder
import io.github.yuroyami.archivekodec.archive.ArchiveOpenOptions
import io.github.yuroyami.archivekodec.archive.ByteArrayRandomAccessSource
import io.github.yuroyami.archivekodec.archive.CrcMismatchListener
import io.github.yuroyami.archivekodec.archive.CrcPolicy
import io.github.yuroyami.archivekodec.archive.RandomAccessSource
import io.github.yuroyami.archivekodec.archive.zip.ZipReader as ArchiveZipReader
import io.github.yuroyami.archivekodec.archive.VolumeResolver
import io.github.yuroyami.archivekodec.crypto.ArchivePasswordProvider
import io.github.yuroyami.archivekodec.security.ArchiveLimits
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFileParts
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteResourceSource
import io.github.yuroyami.kitepdf.core.KiteWatchedSource
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.withLock

/** What the central directory says about one entry. */
public class ZipEntryInfo internal constructor(
    /** Entry path inside the archive. */
    public val name: String,
    /** Compression method: 0 = stored, 8 = deflate. */
    public val method: Int,
    /** Bytes on disk, or -1 when only the trailing data descriptor knows. */
    public val compressedSize: Long,
    /** Bytes after decompression, or -1 when only the trailing data descriptor knows. */
    public val uncompressedSize: Long,
    /** The CRC-32 the archive claims, or -1 when only the data descriptor knows. */
    public val crc32: Long,
)

private data class ZipLimits(val maxEntryBytes: Int, val maxEntries: Int)

/**
 * ZIP reader for EPUB / OCF / CBZ containers. The ZIP reader of
 * [ArchiveKodec](https://github.com/yuroyami/ArchiveKodec) does the parsing and the decoding;
 * this class keeps KitePDF's lenient contract on top of it.
 *
 * What it handles: stored and DEFLATE entries (and the other methods ArchiveKodec decodes), ZIP64,
 * entries whose sizes live in a trailing data descriptor, and CRC-32 verification. Entry names
 * are UTF-8 when the archive says so or when they are valid UTF-8, else code page 437.
 *
 * A password opens entries of ZipCrypto and WinZip AES, and [KiteFileParts] gives the other files of
 * a split archive. What it does not read is PKWARE's strong encryption. A reader built on a `ByteArray` also
 * stops at 2 GB; one built on a [KiteByteSource] holds only the central directory and the entry
 * it is reading, so the archive can be larger than the heap.
 *
 * A name that no entry has finds the one entry whose name differs only in case, since books made on a
 * file system that ignores case get it wrong (EPUB 3.3, 4.2.3). Of two entries with one name the last
 * counts, as an archive that a tool appended to means it.
 *
 * An archive that is cut off opens with the entries that are whole in it, and says so in [isCutOff].
 * Any other damaged archive opens as an empty one, and an entry that cannot be read reads as null. Nothing
 * here throws after construction.
 *
 * CRC mismatches are lenient by default: [read] hands the bytes back and logs, because half a
 * broken book beats no book. Pass `strictCrc` to get null instead, or call [verify] to ask.
 * `maxEntryBytes` and `maxEntries` bound decompression and central-directory resource use.
 */
public class ZipReader private constructor(
    private val file: RandomAccessSource,
    private val strictCrc: Boolean,
    limits: ZipLimits,
    password: String = "",
    private val parts: KiteFileParts? = null,
    /** What listed the entries of a file that still arrives, or null. */
    arriving: ZipSalvage? = null,
) {

    /** Open [bytes] with default resource ceilings. */
    public constructor(bytes: ByteArray, strictCrc: Boolean = false) : this(
        ByteArrayRandomAccessSource(bytes),
        strictCrc,
        ZipLimits(DEFAULT_MAX_ENTRY_BYTES, DEFAULT_MAX_ENTRIES),
    )

    /** Open [bytes] with explicit decompressed-entry and record-count ceilings. */
    public constructor(
        bytes: ByteArray,
        strictCrc: Boolean = false,
        maxEntryBytes: Int = DEFAULT_MAX_ENTRY_BYTES,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
    ) : this(ByteArrayRandomAccessSource(bytes), strictCrc, ZipLimits(maxEntryBytes, maxEntries))

    /**
     * Open the archive in [source], reading entries from it as they are asked for. The caller
     * keeps [source] open while this reader lives. A failed read of the source makes the entry
     * unreadable, or the archive empty when it hits the central directory, as a damaged archive
     * would.
     */
    public constructor(
        source: KiteByteSource,
        strictCrc: Boolean = false,
        maxEntryBytes: Int = DEFAULT_MAX_ENTRY_BYTES,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
    ) : this(ZipBytes(source), strictCrc, ZipLimits(maxEntryBytes, maxEntries))

    /**
     * Open [bytes] with the [password] of its encrypted entries (ZipCrypto or WinZip AES; "" for none),
     * and with the other files of a split archive (#1431, #1432). A split ZIP opens on its last part, and
     * one that was cut into `.001`, `.002` and so on opens on the first.
     */
    public constructor(bytes: ByteArray, password: String, parts: KiteFileParts? = null) :
        this(ByteArrayRandomAccessSource(bytes), false, ZipLimits(DEFAULT_MAX_ENTRY_BYTES, DEFAULT_MAX_ENTRIES), password, parts)

    /** Open the archive in [source] with a [password] and [parts], as the constructor over an array does. */
    public constructor(source: KiteByteSource, password: String, parts: KiteFileParts? = null) :
        this(ZipBytes(source), false, ZipLimits(DEFAULT_MAX_ENTRY_BYTES, DEFAULT_MAX_ENTRIES), password, parts)

    /**
     * The source that this reader was opened on when it counts its failed reads, else null. A document
     * over this archive goes by it to read again what a failed read left out (#1053).
     */
    @KiteRawApi
    public val watched: KiteWatchedSource? get() = (file as? ZipBytes)?.source as? KiteWatchedSource

    private val maxEntryBytes: Int = limits.maxEntryBytes
    private val maxEntries: Int = limits.maxEntries

    init {
        require(maxEntryBytes > 0) { "maxEntryBytes must be > 0" }
        require(maxEntryBytes <= FilterChain.MAX_DECODED_STREAM) {
            "maxEntryBytes must be <= ${FilterChain.MAX_DECODED_STREAM}"
        }
        require(maxEntries > 0) { "maxEntries must be > 0" }
    }

    /** ArchiveKodec's reader is not thread-safe, so every call goes through this lock. */
    private val lock = KiteLock()

    /** Set by the CRC listener during a read; read and cleared under [lock]. */
    private var crcMismatch = false

    /** The first part that the archive asked for and did not get. */
    private var missingPart: String? = null

    /** The [file], or, when its end is missing, the file with a list of the files that are whole in it. */
    private var source: RandomAccessSource = arriving?.archiveOf(file) ?: file

    private var reader = readerOf(source, password)

    private fun readerOf(source: RandomAccessSource, password: String) = ArchiveZipReader(
        source,
        ArchiveOpenOptions {
            this.limits = ArchiveLimits {
                maxUncompressedBytes = maxEntryBytes.toLong()
                maxEntries = this@ZipReader.maxEntries
            }
            // Names are looked up, never written to disk, so an odd name is no danger here.
            rejectUnsafeNames = false
            rejectDuplicateNames = false
            nameDecoder = ArchiveNameDecoder.UTF8_OR_CP437
            // Without it the reader takes stored, DEFLATE and Deflate64 entries only.
            codecs = Codecs.REGISTRY
            if (password.isNotEmpty()) this.password = ArchivePasswordProvider.of(password)
            if (parts != null) volumes = partsOf(parts)
            crcPolicy = CrcPolicy.LENIENT
            crcMismatchListener = CrcMismatchListener { _, _, _ -> crcMismatch = true }
        },
    )

    /**
     * The names that more than one entry has. [read] gives the last of them, and another program may
     * show the first, so what is checked of such a file need not be what is shown.
     */
    public var repeatedNames: Set<String> = emptySet()
        private set

    /**
     * Why the archive lists nothing, or null when its list of files was read. This reader takes a file it
     * cannot read for an empty archive, so a caller that has to say what is wrong asks here (#1449).
     */
    @KiteRawApi
    public var failure: KiteFormatException? = null
        private set

    /**
     * Whether the end of the archive is missing, as in a download that stopped early. The archive then lists the
     * entries whose data is whole, which this reader found from the front (#1438).
     */
    public var isCutOff: Boolean = false
        private set

    // A source that fails mid-read leaves the archive as unreadable as a truncated file would.
    private val entries: Map<String, ArchiveEntry> = lock.withLock {
        runCatching { list() }.getOrElse { error ->
            val why = explain(error)
            runCatching { if (why.reason == KiteFailureReason.CutOff || why.reason == KiteFailureReason.Damaged) salvage(password, why.reason) else null }.getOrNull() ?: emptyMap<String, ArchiveEntry>().also { failure = why }
        }
    }

    private fun list(): Map<String, ArchiveEntry> {
        val all = reader.entries()
        return all.associateBy { it.name }.also { byName ->
            if (byName.size < all.size) {
                val twice = all.groupBy { it.name }.filterValues { it.size > 1 }.keys
                repeatedNames = twice
                kiteWarn { "zip: the archive lists '${diagnosticName(twice.first())}' more than once" + (if (twice.size > 1) " and ${twice.size - 1} other names too" else "") + "; the last entry counts" }
            }
        }
    }

    /**
     * The entries that are whole in a file without its end, or null when there is none. A file that was changed in
     * place and lost the end of the change opens as it was before that change (#1441).
     */
    private fun salvage(password: String, reason: KiteFailureReason): Map<String, ArchiveEntry>? {
        val salvage = ZipSalvage { position, length -> bytesAt(file, position, length) }
        salvage.scan(file.size)
        val listed = salvage.listed
        // A list of files that is there and does not read is damaged, not cut off.
        if (salvage.entries == 0 || (reason == KiteFailureReason.Damaged && listed == 0L) || listed == file.size) return null
        source = if (listed > 0) FirstBytes(file, listed) else salvage.archiveOf(file)
        reader = readerOf(source, password)
        return list().also {
            // What follows a whole archive is the start of a change that did not get its end, or something else, such as a line break.
            val next = if (listed > 0) bytesAt(file, listed, minOf(4, file.size - listed).toInt()) ?: ByteArray(0) else ByteArray(0)
            isCutOff = next.indices.all { next[it] == LOCAL_HEADER[it] }
            kiteWarn { if (isCutOff) "zip: the end of the archive is missing; ${salvage.entries} entries are whole" else "zip: ${file.size - listed} bytes follow the archive" }
        }
    }

    /** The first [size] bytes of [file]. */
    private class FirstBytes(private val file: RandomAccessSource, override val size: Long) : RandomAccessSource {
        override fun read(offset: Long, into: ByteArray, intoOffset: Int, length: Int): Int =
            if (length > 0 && offset >= size) -1 else file.read(offset, into, intoOffset, minOf(length.toLong(), size - offset).toInt())
    }

    private fun partsOf(parts: KiteFileParts) = object : VolumeResolver {
        override fun volume(index: Int): RandomAccessSource? {
            val name = parts.nameOf(index) ?: return null
            return parts.part(name)?.let(::ZipBytes) ?: null.also { if (missingPart == null) missingPart = name }
        }

        override fun name(index: Int): String = parts.nameOf(index) ?: "part ${index + 1} of ${parts.fileName}"
    }

    /** What [error] says of an archive whose list of files cannot be read. */
    private fun explain(error: Throwable): KiteFormatException {
        fun failed(reason: KiteFailureReason, message: String) = KiteFormatException(message, reason, error)
        when (val reason = archiveFailureReason(error)) {
            KiteFailureReason.ReadFailed -> return failed(reason, "the ZIP archive could not be read: ${error.message}")
            KiteFailureReason.TooLarge -> return failed(reason, "the ZIP archive is over a limit: ${error.message}")
            else -> {}
        }
        val start = readQuietly(0, 4)
        val tail = readQuietly((source.size - END_SEARCH).coerceAtLeast(0), minOf(source.size, END_SEARCH).toInt())
        fun isPk(at: Int, third: Int, fourth: Int) = tail.isPk(at, third, fourth)
        val end = (tail.size - 22 downTo 0).firstOrNull { isPk(it, 5, 6) }
        val isSplit = if (end != null) tail[end + 4].toInt() != 0 || tail[end + 5].toInt() != 0 else start.isPk(0, 7, 8) || start.isPk(0, 0x30, 0x30)
        // The reader asks for a part of any file that it cannot read, and only a split one has parts.
        if (isSplit) missingPart?.let { return failed(KiteFailureReason.PartMissing, "the ZIP archive is split, and its part $it is missing") }
        return when {
            end != null && isSplit ->
                failed(KiteFailureReason.PartMissing, "the ZIP archive is split into several files, and only its last part is here")
            end != null -> failed(KiteFailureReason.Damaged, "the list of files of the ZIP archive is damaged: ${error.message}")
            start.isPk(0, 3, 4) -> failed(KiteFailureReason.CutOff, "the ZIP archive is cut off: its end, which holds the list of files, is missing")
            isSplit ->
                failed(KiteFailureReason.PartMissing, "this is the first part of a split ZIP archive, which opens on its last part, the .zip file")
            else -> failed(KiteFailureReason.Unsupported, "this is not a ZIP archive")
        }
    }

    private fun ByteArray.isPk(at: Int, third: Int, fourth: Int): Boolean =
        at + 4 <= size && this[at] == 0x50.toByte() && this[at + 1] == 0x4B.toByte() && this[at + 2] == third.toByte() && this[at + 3] == fourth.toByte()

    /** Up to [length] bytes of the archive from [position]; fewer, or none, where the source fails. */
    private fun readQuietly(position: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        var done = 0
        while (done < length) {
            val n = runCatching { source.read(position + done, out, done, length - done) }.getOrDefault(-1)
            if (n <= 0) break
            done += n
        }
        return if (done == length) out else out.copyOf(done)
    }

    /** True when entry [name] is encrypted. */
    @KiteRawApi
    public fun isLocked(name: String): Boolean = find(name)?.isEncrypted == true

    /**
     * Why entry [name] does not read, which [read] answers with null: a [KiteWrongPasswordException] for a
     * password that is missing or wrong, else a [KiteFormatException]. Null when it reads, or is absent.
     */
    @KiteRawApi
    public fun whyUnreadable(name: String): RuntimeException? {
        val e = find(name) ?: return null
        val error = lock.withLock { runCatching { reader.read(e) }.exceptionOrNull() } ?: return null
        return when (val reason = archiveFailureReason(error)) {
            KiteFailureReason.PasswordNeeded -> KiteWrongPasswordException("the file ${diagnosticName(name)} is locked: ${error.message}", error)
            else -> KiteFormatException("cannot read the file ${diagnosticName(name)}: ${error.message}", reason, error)
        }
    }

    /** The one name of [entries] for each name in lower case, or null for several. */
    private val byLowerCase: Map<String, String?> by lazy {
        val out = HashMap<String, String?>()
        for (name in entries.keys) name.lowercase().let { out[it] = if (it in out) null else name }
        out
    }

    private fun find(name: String): ArchiveEntry? = entries[name] ?: byLowerCase[name.lowercase()]?.let(entries::get)

    /** Entry names, in central-directory order. */
    public val names: Set<String> get() = entries.keys

    /** Header facts about [name], with the name as the archive spells it, or null if absent. */
    public fun entry(name: String): ZipEntryInfo? {
        val e = find(name) ?: return null
        return ZipEntryInfo(e.name, e.zipMethod ?: 0, e.compressedSize, e.size, e.crc32 ?: -1L)
    }

    /** Decompressed bytes of [name], or null if absent / unreadable. */
    public fun read(name: String): ByteArray? {
        val body = readBody(name) ?: return null
        if (body.crcOk == false) {
            if (strictCrc) return null
            kiteWarn { "zip: CRC mismatch on '${diagnosticName(name)}'; using the bytes anyway" }
        }
        return body.data
    }

    /**
     * The first [maxBytes] bytes of [name], or all of them when the entry is shorter, or null
     * when it is absent or unreadable. It inflates only as far as it needs and checks no
     * CRC-32, so it reads a file's header without the rest of it.
     */
    public fun readPrefix(name: String, maxBytes: Int): ByteArray? {
        val e = find(name) ?: return null
        if (maxBytes <= 0) return null
        val prefix = lock.withLock {
            runCatching { reader.readPrefix(e, minOf(maxBytes, maxEntryBytes)) }.getOrNull()
        } ?: return null
        // A DEFLATE entry that gives nothing reads as unreadable, as it always has.
        return prefix.takeIf { it.isNotEmpty() || e.zipMethod == 0 }
    }

    /**
     * The decompressed bytes of [name] as a source that reads them piece by piece, or null if absent
     * or unreadable. The entry can be of any size, `maxEntryBytes` included, and its CRC-32 is not
     * checked. A read of an entry that is stored without compression costs the same at any place. A
     * compressed one decodes from its start, so there a read behind the last one is slow.
     */
    public fun open(name: String): KiteResourceSource? {
        val e = find(name) ?: return null
        storedAt(e)?.let { start ->
            return StoredEntrySource(e.size) { position, into, offset, length ->
                lock.withLock { source.read(start + position, into, offset, length) }
            }
        }
        val size = if (e.size >= 0) e.size else measured(e) ?: return null
        val opened = DecodedEntrySource(size, lock) { reader.open(e, STREAM_LIMITS) }
        // An entry that does not decode at all reads as null here too, and not at the first read.
        if (size > 0 && runCatching { opened.read(0, ByteArray(1), 0, 1) }.isFailure) {
            opened.close()
            return null
        }
        return opened
    }

    /** The size of [e] when only a data descriptor behind its data has it, by decoding the entry once. */
    private fun measured(e: ArchiveEntry): Long? = lock.withLock {
        runCatching {
            reader.open(e, STREAM_LIMITS).use { from ->
                val dropped = ByteArray(64 * 1024)
                var size = 0L
                while (true) {
                    val n = from.read(dropped, 0, dropped.size)
                    if (n < 0) break
                    size += n
                }
                size
            }
        }.getOrNull()
    }

    /** Where the bytes of the stored entry [e] start in the archive, or null when they do not lie there as they are. */
    private fun storedAt(e: ArchiveEntry): Long? {
        if (e.zipMethod != 0 || e.isEncrypted) return null
        val record = places?.lastOrNull { it.nameBytes.contentEquals(e.nameBytes) } ?: return null
        if (record.method != 0 || record.flags and 1 != 0 || record.size != e.size || record.compressedSize != e.size) return null
        // The name and the extra field of the local header can be longer than those of the directory (4.3.7).
        val header = rawRead(record.localOffset, LOCAL_SIZE)?.takeIf { it.u32(0) == LOCAL_SIGNATURE } ?: return null
        val start = record.localOffset + LOCAL_SIZE + header.u16(26) + header.u16(28)
        return start.takeIf { it + e.size <= source.size }
    }

    /** The records of [rawDirectory], kept for [open]. */
    private val places: List<ZipRecord>? by lazy { rawDirectory()?.records }

    /**
     * True when [name]'s bytes match the CRC-32 the archive claims, false when
     * they do not, null when the entry is absent or unreadable.
     */
    public fun verify(name: String): Boolean? = readBody(name)?.crcOk

    /**
     * Text of [name], or null. The encoding is sniffed rather than assumed:
     * see [TextEncoding]. Pass [encodingHint] when something outside the file
     * knows better, e.g. an HTTP `Content-Type`.
     */
    public fun readText(name: String, encodingHint: String? = null): String? =
        read(name)?.let { TextEncoding.decode(it, encodingHint) }

    // What ZipPackage needs to copy an entry with its compressed bytes.

    /** The length of the archive in bytes. */
    internal val rawSize: Long get() = source.size

    /** The name of entry [name] as the archive writes it, before its characters were decoded. */
    internal fun rawName(name: String): ByteArray? = entries[name]?.nameBytes

    /** The central directory with the place of each entry, or null when it cannot be read as one. */
    internal fun rawDirectory(): ZipDirectory? = readZipDirectory(source.size) { position, length -> rawRead(position, length) }

    /** [length] bytes of the archive from [position], or null when it does not have them. */
    internal fun rawRead(position: Long, length: Int): ByteArray? {
        if (position < 0 || length < 0 || position + length > source.size) return null
        return lock.withLock { runCatching { bytesAt(source, position, length) }.getOrNull() }
    }

    /** [length] bytes of [source] from [position], or null when it ends before. */
    private fun bytesAt(source: RandomAccessSource, position: Long, length: Int): ByteArray? {
        if (position + length > source.size) return null
        val out = ByteArray(length)
        var done = 0
        while (done < length) {
            val n = source.read(position + done, out, done, length - done)
            if (n <= 0) return null
            done += n
        }
        return out
    }

    private class Body(val data: ByteArray, val crcOk: Boolean)

    private fun readBody(name: String): Body? {
        val e = find(name) ?: return null
        return lock.withLock {
            crcMismatch = false
            val data = runCatching { reader.read(e) }.getOrNull()
            val ok = !crcMismatch
            crcMismatch = false
            data?.let { Body(it, ok) }
        }
    }

    private fun diagnosticName(name: String): String = buildString(minOf(name.length, 160)) {
        for (c in name) {
            if (length >= 160) break
            append(if (c.isISOControl()) '�' else c)
        }
        if (name.length > 160) append('…')
    }

    public companion object {
        private val LOCAL_HEADER = byteArrayOf(0x50, 0x4B, 3, 4)

        /** A reader of the entries that [salvage] found whole in [source] so far. */
        internal fun arriving(source: KiteByteSource, password: String, salvage: ZipSalvage): ZipReader =
            ZipReader(ZipBytes(source), false, ZipLimits(DEFAULT_MAX_ENTRY_BYTES, DEFAULT_MAX_ENTRIES), password, null, salvage)

        /** Where the end record can start: 22 bytes and a comment of up to 65,535 (APPNOTE 6.3.10, 4.3.16). */
        private const val END_SEARCH = 22L + 0xFFFF

        /** Default per-entry post-decompression ceiling (128 MiB). */
        public const val DEFAULT_MAX_ENTRY_BYTES: Int = 128 * 1024 * 1024

        /** Default maximum number of records accepted from a central directory. */
        public const val DEFAULT_MAX_ENTRIES: Int = 100_000

        /** An entry that is read piece by piece takes no more memory the longer it is. */
        private val STREAM_LIMITS = ArchiveLimits { maxUncompressedBytes = Long.MAX_VALUE }
    }
}
