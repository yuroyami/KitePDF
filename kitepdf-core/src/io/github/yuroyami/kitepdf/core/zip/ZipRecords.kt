package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.kitepdf.core.KiteByteSink

/**
 * One entry as the central directory of an archive has it (APPNOTE 6.3.10, 4.3.12), so that
 * [ZipPackage] can copy it into a new archive with its compressed bytes. [localOffset] is where its
 * local header starts, counted from the first byte of the file.
 */
internal class ZipRecord(
    val nameBytes: ByteArray,
    val madeBy: Int,
    val needed: Int,
    val flags: Int,
    val method: Int,
    val time: Int,
    val date: Int,
    val crc: Long,
    val compressedSize: Long,
    val size: Long,
    val internalAttributes: Int,
    val externalAttributes: Long,
    /** The extra field without its ZIP64 part, which each archive works out again. */
    val extra: ByteArray,
    val comment: ByteArray,
    val localOffset: Long,
)

/** The central directory of an archive, and the comment at its end. */
internal class ZipDirectory(val records: List<ZipRecord>, val comment: ByteArray)

/** Reads [length] bytes at a position, or null when the archive does not have them. */
internal fun interface RawRead {
    fun at(position: Long, length: Int): ByteArray?
}

/**
 * Reads the central directory of an archive of [size] bytes, or null when it is not there or not
 * whole. ArchiveKodec's reader finds the entries and decodes them; it does not say where the
 * compressed bytes of one are, which is all that this adds.
 */
internal fun readZipDirectory(size: Long, read: RawRead): ZipDirectory? {
    if (size < END_SIZE) return null
    // The end record is last, before a comment of up to 65535 bytes (4.3.16).
    val tailLength = minOf(size, END_SIZE + 0xFFFFL).toInt()
    val tail = read.at(size - tailLength, tailLength) ?: return null
    var at = tailLength - END_SIZE
    while (at >= 0) {
        if (tail.u32(at) == END_SIGNATURE && at + END_SIZE + tail.u16(at + 20) <= tailLength) break
        at--
    }
    if (at < 0) return null
    // The places in a split archive count from the start of one of its files, and this reads one file only (4.4.19).
    if (tail.u16(at + 4).let { it != 0 && it != 0xFFFF }) return null
    val endPosition = size - tailLength + at
    var count = tail.u16(at + 10).toLong()
    var directorySize = tail.u32(at + 12)
    var directoryOffset = tail.u32(at + 16)
    val comment = tail.copyOfRange(at + END_SIZE, at + END_SIZE + tail.u16(at + 20))
    var directoryEnd = endPosition
    if (count == 0xFFFFL || directorySize == MAX_32 || directoryOffset == MAX_32) {
        // 4.3.14 and 4.3.15: the ZIP64 end record, found through its locator.
        val locator = if (endPosition >= 20) read.at(endPosition - 20, 20) else null
        if (locator != null && locator.u32(0) == LOCATOR_64_SIGNATURE) {
            val offset = locator.u64(8)
            val end64 = read.at(offset, 56)
            if (end64 != null && end64.u32(0) == END_64_SIGNATURE) {
                count = end64.u64(32)
                directorySize = end64.u64(40)
                directoryOffset = end64.u64(48)
                directoryEnd = offset
            }
        }
    }
    if (directorySize < 0 || directorySize > Int.MAX_VALUE || directoryOffset < 0 || count < 0) return null
    // Bytes in front of the archive, such as a self-extracting stub, move every offset by the same amount.
    val shift = directoryEnd - directorySize - directoryOffset
    if (shift < 0) return null
    val directory = read.at(directoryOffset + shift, directorySize.toInt()) ?: return null
    val records = ArrayList<ZipRecord>()
    var p = 0
    while (records.size < count && p + CENTRAL_SIZE <= directory.size) {
        if (directory.u32(p) != CENTRAL_SIGNATURE) return null
        val nameLength = directory.u16(p + 28)
        val extraLength = directory.u16(p + 30)
        val commentLength = directory.u16(p + 32)
        val end = p + CENTRAL_SIZE + nameLength + extraLength + commentLength
        if (end > directory.size) return null
        val extraAt = p + CENTRAL_SIZE + nameLength
        var compressed = directory.u32(p + 20)
        var size64 = directory.u32(p + 24)
        var offset = directory.u32(p + 42)
        // 4.5.3: the ZIP64 field has only the values that the record marks as too large, in this order.
        zip64Field(directory, extraAt, extraLength)?.let { field ->
            var q = field.first
            fun next(): Long? = if (q + 8 <= field.last + 1) directory.u64(q).also { q += 8 } else null
            if (size64 == MAX_32) size64 = next() ?: return null
            if (compressed == MAX_32) compressed = next() ?: return null
            if (offset == MAX_32) offset = next() ?: return null
        }
        records += ZipRecord(
            nameBytes = directory.copyOfRange(p + CENTRAL_SIZE, extraAt),
            madeBy = directory.u16(p + 4),
            needed = directory.u16(p + 6),
            flags = directory.u16(p + 8),
            method = directory.u16(p + 10),
            time = directory.u16(p + 12),
            date = directory.u16(p + 14),
            crc = directory.u32(p + 16),
            compressedSize = compressed,
            size = size64,
            internalAttributes = directory.u16(p + 36),
            externalAttributes = directory.u32(p + 38),
            extra = withoutZip64(directory, extraAt, extraLength),
            comment = directory.copyOfRange(extraAt + extraLength, end),
            localOffset = offset + shift,
        )
        p = end
    }
    return if (records.size.toLong() == count) ZipDirectory(records, comment) else null
}

/** Writes the records of a new archive to [sink], in the order of APPNOTE 6.3.10, 4.3.6. [offset] is where in the archive the first byte goes. */
internal class ZipRecordWriter(private val sink: KiteByteSink, private var offset: Long) {
    constructor(sink: KiteByteSink) : this(sink, 0L)

    private val central = ArrayList<ByteArray>()

    /**
     * An entry whose [data] writes its compressed bytes. [record] has its sizes and its CRC-32, so
     * they stand in the local header and a reader that streams the archive knows where the entry
     * ends. An encrypted entry that came with a data descriptor keeps it, because the first bytes
     * of its data are checked against the time instead of the CRC-32 when that flag is set (6.1.6).
     */
    fun entry(record: ZipRecord, localExtra: ByteArray, data: (KiteByteSink) -> Unit) {
        val start = offset
        val descriptor = record.flags and FLAG_ENCRYPTED != 0 && record.flags and FLAG_DESCRIPTOR != 0
        val flags = if (descriptor) record.flags else record.flags and FLAG_DESCRIPTOR.inv()
        val large = record.size >= MAX_32 || record.compressedSize >= MAX_32
        val needed = if (large || start >= MAX_32) maxOf(record.needed, 45) else record.needed

        val local = Le(LOCAL_SIZE + record.nameBytes.size + localExtra.size + 20)
        local.u32(LOCAL_SIGNATURE)
        local.u16(needed); local.u16(flags); local.u16(record.method); local.u16(record.time); local.u16(record.date)
        local.u32(record.crc)
        local.u32(if (large) MAX_32 else record.compressedSize)
        local.u32(if (large) MAX_32 else record.size)
        local.u16(record.nameBytes.size)
        local.u16(localExtra.size + if (large) 20 else 0)
        local.bytes(record.nameBytes)
        if (large) { local.u16(ZIP64_ID); local.u16(16); local.u64(record.size); local.u64(record.compressedSize) }
        local.bytes(localExtra)
        put(local.toByteArray())

        val dataStart = offset
        data { bytes, from, length -> put(bytes, from, length) }
        check(offset - dataStart == record.compressedSize) { "zip: an entry wrote ${offset - dataStart} bytes, not ${record.compressedSize}" }
        if (descriptor) {
            val tail = Le(24)
            tail.u32(DESCRIPTOR_SIGNATURE); tail.u32(record.crc)
            if (large) { tail.u64(record.compressedSize); tail.u64(record.size) } else { tail.u32(record.compressedSize); tail.u32(record.size) }
            put(tail.toByteArray())
        }

        list(record, start, needed, flags)
    }

    /** Lists the file of [record], whose local header is at [start], without writing it. */
    fun list(record: ZipRecord, start: Long = record.localOffset, needed: Int = record.needed, flags: Int = record.flags) {
        val large = record.size >= MAX_32 || record.compressedSize >= MAX_32
        val far = start >= MAX_32
        val extra64 = Le(28)
        if (large) { extra64.u64(record.size); extra64.u64(record.compressedSize) }
        if (far) extra64.u64(start)
        val field64 = extra64.toByteArray()
        val extraSize = record.extra.size + if (field64.isEmpty()) 0 else 4 + field64.size
        val c = Le(CENTRAL_SIZE + record.nameBytes.size + extraSize + record.comment.size)
        c.u32(CENTRAL_SIGNATURE)
        c.u16(record.madeBy); c.u16(needed); c.u16(flags); c.u16(record.method); c.u16(record.time); c.u16(record.date)
        c.u32(record.crc)
        c.u32(if (large) MAX_32 else record.compressedSize)
        c.u32(if (large) MAX_32 else record.size)
        c.u16(record.nameBytes.size); c.u16(extraSize); c.u16(record.comment.size)
        c.u16(0) // the disk it starts on
        c.u16(record.internalAttributes); c.u32(record.externalAttributes)
        c.u32(if (far) MAX_32 else start)
        c.bytes(record.nameBytes)
        if (field64.isNotEmpty()) { c.u16(ZIP64_ID); c.u16(field64.size); c.bytes(field64) }
        c.bytes(record.extra)
        c.bytes(record.comment)
        central += c.toByteArray()
    }

    /** The central directory and the end records, which stand [at] this place of the archive. Nothing can follow. */
    fun finish(comment: ByteArray, at: Long = offset) {
        offset = at
        val start = offset
        for (record in central) put(record)
        val size = offset - start
        val count = central.size
        if (count >= 0xFFFF || size >= MAX_32 || start >= MAX_32) {
            val end64 = offset
            val out = Le(76)
            out.u32(END_64_SIGNATURE); out.u64(44); out.u16(45); out.u16(45); out.u32(0); out.u32(0)
            out.u64(count.toLong()); out.u64(count.toLong()); out.u64(size); out.u64(start)
            out.u32(LOCATOR_64_SIGNATURE); out.u32(0); out.u64(end64); out.u32(1)
            put(out.toByteArray())
        }
        val end = Le(END_SIZE + comment.size)
        end.u32(END_SIGNATURE); end.u16(0); end.u16(0)
        end.u16(minOf(count, 0xFFFF)); end.u16(minOf(count, 0xFFFF))
        end.u32(minOf(size, MAX_32)); end.u32(minOf(start, MAX_32))
        end.u16(comment.size); end.bytes(comment)
        put(end.toByteArray())
    }

    private fun put(bytes: ByteArray, from: Int = 0, length: Int = bytes.size) {
        if (length == 0) return
        sink.write(bytes, from, length)
        offset += length
    }
}

/** A little-endian record under construction, with room for [capacity] bytes. */
private class Le(capacity: Int) {
    private val b = ByteArray(capacity)
    private var n = 0

    fun u16(v: Int) { b[n++] = v.toByte(); b[n++] = (v ushr 8).toByte() }
    fun u32(v: Long) { u16((v and 0xFFFF).toInt()); u16((v ushr 16 and 0xFFFF).toInt()) }
    fun u64(v: Long) { u32(v and MAX_32); u32(v ushr 32) }
    fun bytes(v: ByteArray) { v.copyInto(b, n); n += v.size }
    fun toByteArray(): ByteArray = if (n == b.size) b else b.copyOf(n)
}

internal fun ByteArray.u16(at: Int): Int = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)
internal fun ByteArray.u32(at: Int): Long = u16(at).toLong() or (u16(at + 2).toLong() shl 16)
internal fun ByteArray.u64(at: Int): Long = u32(at) or (u32(at + 4) shl 32)

/** The place of the data of the ZIP64 field among the extra fields at [from], or null without one. */
private fun zip64Field(b: ByteArray, from: Int, length: Int): IntRange? {
    var p = from
    while (p + 4 <= from + length) {
        val size = b.u16(p + 2)
        if (p + 4 + size > from + length) return null
        if (b.u16(p) == ZIP64_ID) return p + 4 until p + 4 + size
        p += 4 + size
    }
    return null
}

/** The compressed and the plain size of a local header, from the ZIP64 field in [extra] where the header has no room for them (4.5.3). */
internal fun zip64Sizes(extra: ByteArray, from: Int, length: Int, compressed: Long, size: Long): Pair<Long, Long> {
    if (compressed != MAX_32 && size != MAX_32) return compressed to size
    val field = zip64Field(extra, from, length) ?: return compressed to size
    if (field.last - field.first + 1 < 16) return compressed to size
    return extra.u64(field.first + 8) to extra.u64(field.first)
}

/** The extra fields at [from] but for the ZIP64 one, and but for a tail that is no field. */
internal fun withoutZip64(b: ByteArray, from: Int, length: Int): ByteArray {
    val out = ByteArray(length)
    var n = 0
    var p = from
    while (p + 4 <= from + length) {
        val end = p + 4 + b.u16(p + 2)
        if (end > from + length) break
        if (b.u16(p) != ZIP64_ID) { b.copyInto(out, n, p, end); n += end - p }
        p = end
    }
    return out.copyOf(n)
}

internal const val MAX_32 = 0xFFFFFFFFL
internal const val LOCAL_SIGNATURE = 0x04034B50L
internal const val LOCAL_SIZE = 30
internal const val FLAG_ENCRYPTED = 0x0001
internal const val FLAG_DESCRIPTOR = 0x0008
internal const val FLAG_UTF8 = 0x0800
internal const val DESCRIPTOR_SIGNATURE = 0x08074B50L
internal const val CENTRAL_SIGNATURE = 0x02014B50L
internal const val CENTRAL_SIZE = 46
internal const val END_SIGNATURE = 0x06054B50L
internal const val END_SIZE = 22
internal const val END_64_SIGNATURE = 0x06064B50L
internal const val LOCATOR_64_SIGNATURE = 0x07064B50L
private const val ZIP64_ID = 0x0001
