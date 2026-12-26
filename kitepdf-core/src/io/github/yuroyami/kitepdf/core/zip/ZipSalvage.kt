package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.archivekodec.archive.RandomAccessSource

/**
 * Lists the entries of a ZIP from their local headers (APPNOTE 6.3.10, 4.3.7), front to back, for a file whose
 * end is missing (#1438) or still arrives (#1437). [read] gives bytes of the file, or null past what is there.
 */
internal class ZipSalvage(private val read: RawRead) {
    private val directory = ArrayList<ByteArray>()
    private val writer = ZipRecordWriter { bytes, from, length -> directory += bytes.copyOfRange(from, from + length) }

    /** Where the next local header starts. */
    private var at = 0L

    /** Where the search for the data descriptor of the entry at [at] goes on, so that no byte is searched twice. */
    private var searched = 0L

    /** The compressed size of an entry that ends at [at] and whose data descriptor is not there yet, or -1. */
    private var owed = -1L

    /**
     * Where the last list of files that is whole ends, with its end record, or 0 without one. A save in place
     * puts new entries and another list behind it, and a crash can cut those off (#1441).
     */
    var listed = 0L
        private set

    /** How many entries are whole so far. */
    var entries = 0
        private set

    /** Lists the entries that are whole in the first [size] bytes. A later call with more bytes goes on. */
    fun scan(size: Long) {
        while (entries < ZipReader.DEFAULT_MAX_ENTRIES) {
            if (owed >= 0) {
                at = passDescriptor(owed, size) ?: return
                owed = -1
            }
            val head = readWithin(at, LOCAL_SIZE, size) ?: return
            if (head.u32(0) == CENTRAL_SIGNATURE) {
                at = passList(at, size) ?: return
                listed = at
                continue
            }
            if (head.u32(0) != LOCAL_SIGNATURE) return
            val nameLength = head.u16(26)
            val extraLength = head.u16(28)
            val data = at + LOCAL_SIZE + nameLength + extraLength
            val fields = readWithin(at + LOCAL_SIZE, nameLength + extraLength, size) ?: return
            val flags = head.u16(6)
            var crc = head.u32(14)
            var sizes = zip64Sizes(fields, nameLength, extraLength, head.u32(18), head.u32(22))
            if (sizes.first < 0 || sizes.first > size - data) return
            var end = data + sizes.first
            if (flags and FLAG_DESCRIPTOR != 0) {
                val tail = if (sizes.first == 0L) descriptorAfter(data, size) else descriptorAt(end, sizes.first, size)
                if (tail == null && sizes.first == 0L) return
                if (tail != null) {
                    crc = tail.crc
                    sizes = tail.compressed to tail.size
                    end = tail.end
                } else {
                    owed = sizes.first
                }
            }
            writer.list(
                ZipRecord(
                    fields.copyOf(nameLength), madeBy = 20, needed = head.u16(4), flags = flags, method = head.u16(8), time = head.u16(10), date = head.u16(12),
                    crc = crc, compressedSize = sizes.first, size = sizes.second, internalAttributes = 0, externalAttributes = 0,
                    extra = withoutZip64(fields, nameLength, extraLength), comment = ByteArray(0), localOffset = at,
                ),
            )
            entries++
            at = end
        }
    }

    /** [file], whose first bytes were scanned, with a list of the entries that are whole behind it. */
    fun archiveOf(file: RandomAccessSource): RandomAccessSource {
        directory.clear()
        writer.finish(ByteArray(0), at = file.size)
        val list = ByteArray(directory.sumOf { it.size })
        var filled = 0
        for (piece in directory) { piece.copyInto(list, filled); filled += piece.size }
        directory.clear()
        return ListedFile(file, list)
    }

    /** Where the list of files at [start] and its end records end, or null when they are not all there. */
    private fun passList(start: Long, size: Long): Long? {
        var p = start
        while (true) {
            val signature = readWithin(p, 4, size)?.u32(0)
            p += when (signature) {
                CENTRAL_SIGNATURE -> readWithin(p, CENTRAL_SIZE, size)?.let { CENTRAL_SIZE + it.u16(28) + it.u16(30) + it.u16(32) } ?: return null
                END_64_SIGNATURE -> readWithin(p, 12, size)?.u64(4)?.takeIf { it in 0..size }?.plus(12) ?: return null
                LOCATOR_64_SIGNATURE -> 20
                END_SIGNATURE -> return readWithin(p, END_SIZE, size)?.let { p + END_SIZE + it.u16(20) }?.takeIf { it <= size }
                else -> return null
            }.toLong()
        }
    }

    private fun readWithin(position: Long, length: Int, size: Long): ByteArray? =
        if (position + length > size) null else read.at(position, length)

    private class Descriptor(val crc: Long, val compressed: Long, val size: Long, val end: Long)

    /**
     * The data descriptor (4.3.9) of the entry whose data starts at [data]: the first place that has its
     * signature and a compressed size equal to the distance from [data], or the first header of another entry
     * with such a descriptor in front of it and no signature. Null when it is not in the first [size] bytes.
     */
    private fun descriptorAfter(data: Long, size: Long): Descriptor? {
        var from = maxOf(data, searched)
        while (from < size) {
            val length = minOf(WINDOW.toLong(), size - from).toInt()
            val window = readWithin(from, length, size) ?: return null
            for (i in 0..length - 4) {
                if (window[i] != 0x50.toByte() || window[i + 1] != 0x4B.toByte()) continue
                val position = from + i
                val found = when (window.u32(i)) {
                    DESCRIPTOR_SIGNATURE -> fieldsAt(position + 4, position - data, size)
                    LOCAL_SIGNATURE, CENTRAL_SIGNATURE ->
                        fieldsBefore(position, 12, data, size) ?: fieldsBefore(position, 20, data, size)
                    else -> null
                }
                if (found != null) return found
            }
            if (from + length >= size) break
            from += length - 3
        }
        // A descriptor in the last bytes can lack a part of its fields, or of the header that tells its length.
        searched = maxOf(data, size - 32)
        return null
    }

    /** The fields of [length] bytes that end at the header at [position], when their size is that of the data from [data]. */
    private fun fieldsBefore(position: Long, length: Int, data: Long, size: Long): Descriptor? {
        val at = position - length
        if (at < data) return null
        val fields = readWithin(at, length, size) ?: return null
        val compressed = if (length == 12) fields.u32(4) else fields.u64(4)
        return if (compressed == at - data) Descriptor(fields.u32(0), compressed, if (length == 12) fields.u32(8) else fields.u64(12), position) else null
    }

    /** The CRC-32 and the sizes at [at], of four or of eight bytes each, when the first size is [compressed]. */
    private fun fieldsAt(at: Long, compressed: Long, size: Long): Descriptor? {
        val short = readWithin(at, 12, size)?.takeIf { it.u32(4) == (compressed and MAX_32) } ?: return null
        val long = readWithin(at, 20, size)?.takeIf { it.u64(4) == compressed }
        // An empty file reads either way. What follows the short form is then a header.
        val follows = readWithin(at + 12, 4, size)?.u32(0)
        val isShort = compressed <= MAX_32 && (long == null || follows == LOCAL_SIGNATURE || follows == CENTRAL_SIGNATURE)
        return when {
            !isShort -> long?.let { Descriptor(it.u32(0), compressed, it.u64(12), at + 20) }
            // Zeros after the size are the upper half of a long one whose end is not there yet.
            long == null && compressed != 0L && short.u32(8) == 0L -> null
            else -> Descriptor(short.u32(0), compressed, short.u32(8), at + 12)
        }
    }

    /** Where the entry after [at] starts, past the descriptor of an entry of [compressed] bytes, or null when that is not there yet. */
    private fun passDescriptor(compressed: Long, size: Long): Long? {
        val head = readWithin(at, 4, size)?.u32(0) ?: return null
        if (head == LOCAL_SIGNATURE || head == CENTRAL_SIGNATURE) return at
        return fieldsAt(if (head == DESCRIPTOR_SIGNATURE) at + 4 else at, compressed, size)?.end
    }

    /** The descriptor behind an entry whose size the header gives, or null without one. */
    private fun descriptorAt(end: Long, compressed: Long, size: Long): Descriptor? =
        readWithin(end, 4, size)?.takeIf { it.u32(0) == DESCRIPTOR_SIGNATURE }?.let { fieldsAt(end + 4, compressed, size) }

    /** The bytes of [file], and [list] after them. */
    private class ListedFile(private val file: RandomAccessSource, private val list: ByteArray) : RandomAccessSource {
        override val size: Long = file.size + list.size

        override fun read(offset: Long, into: ByteArray, intoOffset: Int, length: Int): Int {
            if (offset < file.size) return file.read(offset, into, intoOffset, minOf(length.toLong(), file.size - offset).toInt())
            if (length == 0) return 0
            val at = (offset - file.size).toInt()
            if (at >= list.size) return -1
            val n = minOf(length, list.size - at)
            list.copyInto(into, intoOffset, at, at + n)
            return n
        }
    }

    private companion object {
        const val WINDOW = 64 * 1024
    }
}
