package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.archivekodec.checksum.Crc32 as StreamCrc32
import io.github.yuroyami.archivekodec.codec.deflate.Deflate
import io.github.yuroyami.archivekodec.codec.deflate.DeflateOptions
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.CivilTime
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteByteTarget
import io.github.yuroyami.kitepdf.core.KiteRawApi

/**
 * The parts of a document that is a ZIP archive, in order, to build or to change: what an EPUB, a
 * comic and an XPS document are. It starts empty, or with the entries of an archive:
 *
 * ```kotlin
 * val pkg = ZipPackage(reader)
 * pkg.put("ComicInfo.xml", newInfo)
 * pkg.remove("advert.jpg")
 * val saved = pkg.toByteArray()
 * ```
 *
 * An entry of the archive that nobody changed goes into the new one with its compressed bytes, its
 * time and its attributes, so a change of one page of a 500 MB comic compresses one page, and an
 * entry that KitePDF cannot decode is not lost. Nothing is read or compressed before [write].
 *
 * What [put] adds has its sizes in the local header and no data descriptor, which the first entry
 * of an EPUB needs (OCF 3.3, 4.3) and a reader that streams the archive relies on. It carries the
 * time 1980-01-01 unless [write] is given another, so that the same parts give the same file.
 *
 * Not safe to change from two threads at once.
 */
@KiteRawApi
public class ZipPackage private constructor(private val base: ZipReader?, names: Collection<String>) {

    /** A package with no parts. */
    public constructor() : this(null, emptyList())

    /** A package with the entries of [base], in the order of its central directory. */
    public constructor(base: ZipReader) : this(base, base.names)

    /** Where the bytes of a part come from. */
    private sealed class Content {
        /** Entry [entry] of the archive that the package started from. */
        class Kept(val entry: String) : Content()
        class Bytes(val bytes: ByteArray, val compress: Boolean?) : Content()
        class Loaded(val load: () -> ByteArray, val compress: Boolean?) : Content()
        class Source(val source: KiteByteSource) : Content()
    }

    private class Part(var name: String, var content: Content)

    private val parts = ArrayList<Part>(names.size).apply { for (n in names) add(Part(n, Content.Kept(n))) }
    private val byName = HashMap<String, Part>(names.size * 2).apply { for (p in parts) put(p.name, p) }

    /** The names of the parts, in the order that [write] writes them. */
    public val names: List<String> get() = parts.map { it.name }

    /** How many parts there are. */
    public val size: Int get() = parts.size

    public operator fun contains(name: String): Boolean = name in byName

    /** The bytes of the part [name], or null when there is none or it does not decode. */
    public fun read(name: String): ByteArray? = when (val c = byName[name]?.content) {
        null -> null
        is Content.Kept -> base?.read(c.entry)
        is Content.Bytes -> c.bytes
        is Content.Loaded -> c.load()
        is Content.Source -> readAll(c.source)
    }

    /** The first [maxBytes] bytes of [name] or all of them when it is shorter, or null as [read] gives. */
    public fun readPrefix(name: String, maxBytes: Int): ByteArray? = when (val c = byName[name]?.content) {
        is Content.Kept -> base?.readPrefix(c.entry, maxBytes)
        is Content.Source -> ByteArray(minOf(maxBytes.toLong(), c.source.size).toInt()).also { readFully(c.source, 0, it) }
        else -> read(name)?.let { if (it.size > maxBytes) it.copyOf(maxBytes) else it }
    }

    /** Whether [name] is an entry of the archive that the package started from, with the bytes it had there. */
    public fun isKept(name: String): Boolean = byName[name]?.content is Content.Kept

    /**
     * Adds the part [name], or gives an existing part new [bytes] in its place. A new part goes
     * last, or to [index].
     *
     * [compress] says whether to deflate it. By default a part whose format is compressed already,
     * such as a JPEG or a WOFF2 font, is stored, and so is one that deflating does not make smaller.
     *
     * @throws IllegalArgumentException when [name] is not a relative path that every system can hold:
     *   empty, absolute, with a backslash, with a `.` or `..` step, or with a control character.
     */
    public fun put(name: String, bytes: ByteArray, compress: Boolean? = null, index: Int = -1) {
        put(name, Content.Bytes(bytes, compress), index)
    }

    /** As above, with bytes that [load] gives when the package is written or read, and that it does not keep. */
    public fun put(name: String, compress: Boolean? = null, index: Int = -1, load: () -> ByteArray) {
        put(name, Content.Loaded(load, compress), index)
    }

    /**
     * As above, with the bytes of [source], stored as they are and copied in pieces, for a part that
     * is larger than the heap such as a video. [source] stays open until the package is written.
     */
    public fun put(name: String, source: KiteByteSource, index: Int = -1) {
        put(name, Content.Source(source), index)
    }

    private fun put(name: String, content: Content, index: Int) {
        val existing = byName[name]
        if (existing != null) {
            existing.content = content
            if (index >= 0) move(name, index)
            return
        }
        requireSafeName(name)
        val part = Part(name, content)
        if (index < 0) parts.add(part) else parts.add(index.coerceAtMost(parts.size), part)
        byName[name] = part
    }

    /** Takes the part [name] out. False when there is none. */
    public fun remove(name: String): Boolean {
        val part = byName.remove(name) ?: return false
        parts.remove(part)
        return true
    }

    /**
     * Gives the part [from] the name [to], in the same place and with the same bytes.
     *
     * @throws IllegalArgumentException when there is no part [from], when there is one called [to], or
     *   when [to] is a name that [put] refuses.
     */
    public fun rename(from: String, to: String) {
        val part = requireNotNull(byName[from]) { "There is no part called $from" }
        if (from == to) return
        require(to !in byName) { "There is a part called $to already" }
        requireSafeName(to)
        byName.remove(from)
        part.name = to
        byName[to] = part
    }

    /** Moves the part [name] so that it is number [index], counted from 0. Past the end means last. */
    public fun move(name: String, index: Int) {
        val part = requireNotNull(byName[name]) { "There is no part called $name" }
        parts.remove(part)
        parts.add(index.coerceIn(0, parts.size), part)
    }

    /**
     * Writes the archive to [sink]. [modified] is the time that new and changed parts carry, in
     * seconds since 1970 UTC, and 1980-01-01, the first time a ZIP can hold, when it is null. Parts
     * of the archive that the package started from keep theirs.
     *
     * The package can be changed and written again.
     *
     * Two entries of an archive can share their bytes, and then each is written with bytes of its own.
     * In a zip bomb thousands share them, which would make gigabytes out of megabytes, so the entries
     * that are kept may take no more than twice the size of the archive that they come from, and 1 MiB.
     *
     * @throws IllegalStateException when they take more, or when a part cannot be read. [remove] takes
     *   such parts out, and the rest can be written.
     */
    public fun write(sink: KiteByteSink, modified: Long? = null) {
        val out = ZipRecordWriter(sink)
        val directory = base?.rawDirectory()
        val records = directory?.records?.associateBy { it.nameBytes.latin1() }.orEmpty()
        val (time, date) = dosTime(modified)
        fun recordOf(part: Part) = (part.content as? Content.Kept)?.let { records[base?.rawName(it.entry)?.latin1()] }
        // What the directory alone gives away stops the save before anything is written.
        val archiveSize = base?.rawSize ?: 0L
        val claimed = Allowance(archiveSize)
        for (part in parts) recordOf(part)?.let { if (it.localOffset + LOCAL_SIZE + it.compressedSize <= archiveSize) claimed.take(it.compressedSize) }
        val allowance = Allowance(archiveSize)
        for (part in parts) {
            val kept = part.content as? Content.Kept
            val record = recordOf(part)
            if (kept != null && record != null && copyRaw(out, part, kept, record, allowance)) continue
            writeNew(out, part, time, date, allowance)
        }
        out.finish(directory?.comment ?: ByteArray(0))
    }

    /**
     * Changes the archive that the package started from in place (#1441). [target] is the file that it was read
     * from. The new and the changed parts go behind the end of the file, and a new list of files after them. No byte
     * that is there now changes, so a write that fails can be taken back, and a reader that has the old file open
     * goes on reading it. What was replaced or removed stays in the file too, where no list names it, until the
     * next [write].
     *
     * A part with a new name is copied, because its name also stands in front of its bytes.
     *
     * @throws IllegalStateException when [target] has not the size of the archive, or when the archive cannot be
     *   changed in place: it is split or cut off, or its list of files is damaged. Nothing is written then.
     */
    public fun writeInPlace(target: KiteByteTarget, modified: Long? = null) {
        val archive = checkNotNull(base) { "The package did not start from an archive, so there is none to change in place" }
        val size = target.size
        check(size == archive.rawSize && !archive.isCutOff) { "The target has $size bytes, and the archive was read from ${archive.rawSize}. Only a whole save can write this one" }
        val directory = checkNotNull(archive.rawDirectory()) { "The archive is split, or its list of files is damaged, so only a whole save can write it" }
        val records = directory.records.associateBy { it.nameBytes.latin1() }
        val (time, date) = dosTime(modified)
        var end = size
        try {
            val out = ZipRecordWriter({ bytes, offset, length ->
                target.write(end, bytes, offset, length)
                end += length
            }, size)
            val allowance = Allowance(size)
            for (part in parts) {
                val content = part.content
                val entry = if (content is Content.Kept) content.entry else part.name
                val record = archive.rawName(entry)?.latin1()?.let(records::get)
                if (record != null && part.name == entry && (content is Content.Kept || isSame(content, record))) {
                    out.list(record)
                } else if (content !is Content.Kept || record == null || !copyRaw(out, part, content, record, allowance)) {
                    writeNew(out, part, time, date, allowance)
                }
            }
            out.finish(directory.comment)
        } catch (failure: Throwable) {
            // The end of the file is its old one again, so it opens as before.
            runCatching { if (end > size || target.size > size) target.truncate(size) }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    /** Whether [content] has the bytes that the entry of [record] has, such as the `mimetype` of an EPUB, which each save puts. */
    private fun isSame(content: Content, record: ZipRecord): Boolean =
        content is Content.Bytes && content.bytes.size.toLong() == record.size && Crc32.of(content.bytes) == record.crc

    /** [write] into an array. */
    public fun toByteArray(modified: Long? = null): ByteArray {
        val out = ByteArrayBuilder(64 * 1024)
        write({ bytes, offset, length -> out.append(bytes, offset, length) }, modified)
        return out.toByteArray()
    }

    /** The bytes that the entries kept from an archive of [archiveSize] bytes may still take. */
    private class Allowance(private val archiveSize: Long) {
        private var left = 2 * archiveSize + OVERLAP_FLOOR

        fun take(bytes: Long) {
            left -= bytes
            check(left >= 0) { "The entries of the archive overlap, and a copy of each would take more than twice its $archiveSize bytes, as in a zip bomb" }
        }
    }

    /** Copies an entry of [base] with its compressed bytes. False when its local header is not where the directory says. */
    private fun copyRaw(out: ZipRecordWriter, part: Part, kept: Content.Kept, record: ZipRecord, allowance: Allowance): Boolean {
        val archive = base ?: return false
        // A writer that streamed can leave the sizes out of the directory as well, and the reader then
        // finds the end of the entry by decoding it. Copied by its size, such an entry would be empty.
        if (record.compressedSize == 0L && archive.read(kept.entry)?.isNotEmpty() == true) return false
        val header = archive.rawRead(record.localOffset, LOCAL_SIZE) ?: return false
        if (header.u32(0) != LOCAL_SIGNATURE) return false
        val nameLength = header.u16(26)
        val extraLength = header.u16(28)
        val dataAt = record.localOffset + LOCAL_SIZE + nameLength + extraLength
        if (dataAt + record.compressedSize > archive.rawSize) return false
        val localExtra = if (extraLength == 0) ByteArray(0) else {
            val raw = archive.rawRead(record.localOffset + LOCAL_SIZE + nameLength, extraLength) ?: return false
            withoutZip64(raw, 0, raw.size)
        }
        allowance.take(extraLength + record.compressedSize)
        val renamed = part.name != kept.entry
        val named = if (!renamed) record else {
            val name = part.name.encodeToByteArray()
            ZipRecord(
                name, record.madeBy, record.needed, utf8Flag(record.flags, name), record.method, record.time, record.date, record.crc,
                record.compressedSize, record.size, record.internalAttributes, record.externalAttributes,
                record.extra.withoutUnicodePath(), record.comment, record.localOffset,
            )
        }
        out.entry(named, if (renamed) localExtra.withoutUnicodePath() else localExtra) { sink ->
            var at = dataAt
            var left = record.compressedSize
            while (left > 0) {
                val chunk = archive.rawRead(at, minOf(left, COPY_CHUNK.toLong()).toInt())
                    ?: throw IllegalStateException("The archive could not be read while it was copied")
                sink.write(chunk, 0, chunk.size)
                at += chunk.size
                left -= chunk.size
            }
        }
        return true
    }

    private fun writeNew(out: ZipRecordWriter, part: Part, time: Int, date: Int, allowance: Allowance) {
        val content = part.content
        if (content is Content.Source) {
            // Two passes: the local header needs the CRC-32 before the bytes.
            val crc = StreamCrc32()
            eachChunk(content.source) { chunk, n -> crc.update(chunk, 0, n) }
            val size = content.source.size
            out.entry(newRecord(part.name, STORED, time, date, crc.value(), size, size), ByteArray(0)) { sink ->
                eachChunk(content.source) { chunk, n -> sink.write(chunk, 0, n) }
            }
            return
        }
        val bytes = when (content) {
            is Content.Bytes -> content.bytes
            is Content.Loaded -> content.load()
            // The raw copy did not work, so the entry goes through its decoded bytes.
            is Content.Kept -> base?.read(content.entry)
                ?: throw IllegalStateException("The part ${part.name} cannot be read, and its compressed bytes cannot be found")
            is Content.Source -> return
        }
        val wanted = when (content) {
            is Content.Bytes -> content.compress
            is Content.Loaded -> content.compress
            else -> null
        }
        val written = newEntry(out, part.name, bytes, wanted, time, date)
        if (content is Content.Kept) allowance.take(written)
    }

    internal companion object {
        private const val STORED = 0
        private const val DEFLATED = 8
        private const val COPY_CHUNK = 64 * 1024

        /** Deflating a small entry again can take more than another method did, and that is no zip bomb. */
        private const val OVERLAP_FLOOR = 1024 * 1024L

        private fun newRecord(name: String, method: Int, time: Int, date: Int, crc: Long, compressed: Long, size: Long): ZipRecord {
            val encoded = name.encodeToByteArray()
            return ZipRecord(
                nameBytes = encoded, madeBy = 20, needed = if (method == DEFLATED || '/' in name) 20 else 10, flags = utf8Flag(0, encoded),
                method = method, time = time, date = date, crc = crc, compressedSize = compressed, size = size,
                internalAttributes = 0, externalAttributes = 0, extra = ByteArray(0), comment = ByteArray(0), localOffset = 0,
            )
        }

        /** Writes a part with [bytes], deflated as [ZipPackage.put] says for [compress], and says how many bytes that took. */
        internal fun newEntry(out: ZipRecordWriter, name: String, bytes: ByteArray, compress: Boolean?, time: Int, date: Int): Long {
            val deflated = if (compress == false || (compress == null && isCompressedFormat(bytes))) null else {
                Deflate.encode(bytes, DeflateOptions { level = 6; usePlatformDeflater = true }).takeIf { compress == true || it.size < bytes.size }
            }
            val data = deflated ?: bytes
            val method = if (deflated != null) DEFLATED else STORED
            out.entry(newRecord(name, method, time, date, Crc32.of(bytes), data.size.toLong(), bytes.size.toLong()), ByteArray(0)) { it.write(data, 0, data.size) }
            return data.size.toLong()
        }

        private fun utf8Flag(flags: Int, name: ByteArray): Int = if (name.any { it < 0 }) flags or FLAG_UTF8 else flags and FLAG_UTF8.inv()

        /** The bytes as a map key. Every byte is one character, so two names never meet. */
        private fun ByteArray.latin1(): String = CharArray(size) { (this[it].toInt() and 0xFF).toChar() }.concatToString()

        fun requireSafeName(name: String) {
            require(name.isNotEmpty()) { "A part needs a name" }
            require(name[0] != '/' && '\\' !in name && ':' !in name.substringBefore('/')) { "The part name $name is not a relative path" }
            require(name.none { it.isISOControl() }) { "A part name has a control character" }
            require(name.split('/').none { it == "." || it == ".." }) { "The part name $name has a . or .. step" }
            require(name.encodeToByteArray().size <= 0xFFFF) { "A part name is longer than a ZIP can hold" }
        }

        private fun readAll(source: KiteByteSource): ByteArray? {
            if (source.size > Int.MAX_VALUE - 16) return null
            return ByteArray(source.size.toInt()).also { readFully(source, 0, it) }
        }

        private fun readFully(source: KiteByteSource, position: Long, into: ByteArray, length: Int = into.size) {
            var done = 0
            while (done < length) {
                val n = source.read(position + done, into, done, length - done)
                check(n > 0) { "A source ended ${length - done} bytes before its size" }
                done += n
            }
        }

        private inline fun eachChunk(source: KiteByteSource, use: (ByteArray, Int) -> Unit) {
            val chunk = ByteArray(COPY_CHUNK)
            var at = 0L
            while (at < source.size) {
                val n = minOf(source.size - at, COPY_CHUNK.toLong()).toInt()
                readFully(source, at, chunk, n)
                use(chunk, n)
                at += n
            }
        }

        /** The extra fields but for the Info-ZIP Unicode path (4.6.9), which holds the old name of a renamed entry. */
        private fun ByteArray.withoutUnicodePath(): ByteArray {
            val out = ByteArray(size)
            var n = 0
            var p = 0
            while (p + 4 <= size) {
                val end = p + 4 + u16(p + 2)
                if (end > size) break
                if (u16(p) != 0x7075) { copyInto(out, n, p, end); n += end - p }
                p = end
            }
            return out.copyOf(n)
        }

        /** The MS-DOS time and date of [epochSeconds] UTC (4.4.6), held between 1980 and 2107. */
        fun dosTime(epochSeconds: Long?): Pair<Int, Int> {
            val first = 0 to ((1 shl 5) or 1)
            if (epochSeconds == null) return first
            val t = CivilTime.of(epochSeconds)
            if (t.year < 1980) return first
            if (t.year > 2107) return ((23 shl 11) or (59 shl 5) or 29) to ((127 shl 9) or (12 shl 5) or 31)
            return ((t.hour shl 11) or (t.minute shl 5) or (t.second / 2)) to (((t.year - 1980) shl 9) or (t.month shl 5) or t.day)
        }
    }
}

/** Whether [b] starts like a format that is compressed inside, so that deflating it again only costs time. */
internal fun isCompressedFormat(b: ByteArray): Boolean {
    if (b.size < 12) return false
    fun at(i: Int) = b[i].toInt() and 0xFF
    fun ascii(from: Int, text: String) = text.indices.all { at(from + it) == text[it].code }
    return when (at(0)) {
        0xFF -> (at(1) == 0xD8 && at(2) == 0xFF) || at(1) == 0x0A || at(1) and 0xE6 == 0xE2 // JPEG, JPEG XL, MP3
        0x89 -> ascii(1, "PNG")
        0x1F -> at(1) == 0x8B // gzip
        0x1A -> at(1) == 0x45 && at(2) == 0xDF && at(3) == 0xA3 // WebM
        0x00 -> ascii(4, "ftyp") || ascii(4, "JXL ") || ascii(4, "jP  ") // AVIF, HEIC and MP4, JPEG XL, JPEG 2000
        'G'.code -> ascii(0, "GIF8")
        'R'.code -> ascii(0, "RIFF") && ascii(8, "WEBP")
        'O'.code -> ascii(0, "OggS")
        'I'.code -> ascii(0, "ID3")
        'w'.code -> ascii(0, "wOF")
        'f'.code -> ascii(0, "fLaC")
        'P'.code -> at(1) == 'K'.code && at(2) == 3 && at(3) == 4
        else -> false
    }
}
