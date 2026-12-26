package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.zip.Crc32

/** Archives that ArchiveKodec does not write: RAR, and a ZIP that is split or uses an old method. */
object ArchiveFixtures {

    /** A source over an array that counts what it hands out. */
    class ArraySource(private val bytes: ByteArray) : KiteByteSource {
        var fetched: Long = 0
        override val size: Long get() = bytes.size.toLong()
        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val n = minOf(length.toLong(), bytes.size - position).toInt()
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
            fetched += n
            return n
        }
    }

    /** A BMP of [width] x [height] in one colour, so that each page of a test has its own bytes and size. */
    fun bmp(width: Int, height: Int = 1, shade: Int = 0): ByteArray {
        val row = (width * 3 + 3) / 4 * 4
        val b = ByteArray(54 + row * height)
        fun le(at: Int, v: Int, n: Int) { for (i in 0 until n) b[at + i] = (v ushr (8 * i)).toByte() }
        b[0] = 'B'.code.toByte(); b[1] = 'M'.code.toByte()
        le(2, b.size, 4); le(10, 54, 4); le(14, 40, 4); le(18, width, 4); le(22, height, 4)
        le(26, 1, 2); le(28, 24, 2); le(34, row * height, 4)
        for (i in 54 until b.size) b[i] = shade.toByte()
        return b
    }

    private class Out {
        val bytes = ArrayList<Byte>()
        fun u8(vararg v: Int) { for (x in v) bytes.add(x.toByte()) }
        fun le(v: Long, n: Int) { for (i in 0 until n) bytes.add((v ushr (8 * i)).toByte()) }
        fun raw(b: ByteArray) { for (x in b) bytes.add(x) }

        /** A RAR 5 number: seven bits a byte, the lowest first. */
        fun vint(v: Long) {
            var x = v
            while (x >= 0x80) { u8((x and 0x7F).toInt() or 0x80); x = x ushr 7 }
            u8(x.toInt())
        }

        fun toByteArray() = bytes.toByteArray()
    }

    /**
     * A RAR 5 archive (RAR 5.0 archive format, rarlab.com/technote.htm) whose files are stored.
     * The file [damaged] claims to be compressed, so its data does not decode. Each file claims [claimed] bytes.
     */
    fun rar5(vararg files: Pair<String, ByteArray>, damaged: String? = null, claimed: Long? = null): ByteArray {
        val out = Out()
        out.u8(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)
        fun block(data: ByteArray?, body: Out.() -> Unit) {
            val content = Out().apply(body).toByteArray()
            val sized = Out().apply { vint(content.size.toLong()); raw(content) }.toByteArray()
            out.le(Crc32.of(sized), 4)
            out.raw(sized)
            if (data != null) out.raw(data)
        }
        block(null) { vint(1); vint(0); vint(0) } // main archive header
        for ((name, data) in files) block(data) {
            vint(2); vint(2); vint(data.size.toLong()) // a file header with a data area
            vint(4); vint(claimed ?: data.size.toLong()); vint(0) // the CRC-32 is there; size; attributes
            le(Crc32.of(data), 4)
            vint(if (name == damaged || claimed != null) 3L shl 7 else 0L); vint(1) // method 0 is stored; made on Unix
            vint(name.encodeToByteArray().size.toLong()); raw(name.encodeToByteArray())
        }
        block(null) { vint(5); vint(0); vint(0) } // end of archive
        return out.toByteArray()
    }

    /**
     * A solid RAR 5 archive whose files are compressed. Each file is one block whose Huffman table gives every
     * literal a code of eight bits, so that the data after the table is the file itself.
     */
    fun solidRar5(vararg files: Pair<String, ByteArray>): ByteArray {
        val out = Out()
        out.u8(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)
        fun block(data: ByteArray?, body: Out.() -> Unit) {
            val content = Out().apply(body).toByteArray()
            val sized = Out().apply { vint(content.size.toLong()); raw(content) }.toByteArray()
            out.le(Crc32.of(sized), 4)
            out.raw(sized)
            if (data != null) out.raw(data)
        }
        // The table of code lengths, 306 + 64 + 16 + 44 of them: symbol 8 has the code 0 and symbol 19, a run
        // of 11 zeros and up to 127 more in seven bits, has the code 1. 256 times 8, then 138 and 36 zeros.
        val bits = StringBuilder()
        for (symbol in 0 until 20) bits.append(if (symbol == 8 || symbol == 19) "0001" else "0000")
        repeat(256) { bits.append('0') }
        bits.append('1').append("1111111").append('1').append("0011001")
        val table = ByteArray(bits.length / 8) { bits.substring(it * 8, it * 8 + 8).toInt(2).toByte() }
        block(null) { vint(1); vint(0); vint(4) } // main archive header: solid
        for ((i, file) in files.withIndex()) {
            val (name, data) = file
            val packed = Out().apply {
                val size = table.size + data.size
                val flags = 0x80 or 0x40 or (2 shl 3) or 7 // a table, the last block, three bytes of size, a full last byte
                u8(flags, 0x5A xor flags xor (size and 0xFF) xor (size ushr 8 and 0xFF) xor (size ushr 16 and 0xFF))
                le(size.toLong(), 3); raw(table); raw(data)
            }.toByteArray()
            block(packed) {
                vint(2); vint(2); vint(packed.size.toLong())
                vint(4); vint(data.size.toLong()); vint(0); le(Crc32.of(data), 4)
                vint((3L shl 7) or (5L shl 10) or if (i > 0) 0x40L else 0L); vint(1) // method 3, a window of 4 MB, solid after the first
                vint(name.encodeToByteArray().size.toLong()); raw(name.encodeToByteArray())
            }
        }
        block(null) { vint(5); vint(0); vint(0) }
        return out.toByteArray()
    }

    /** A ZIP whose files are packed with [method], and the bytes that [pack] gives for each. */
    fun zipOf(method: Int, flags: Int, files: List<Pair<String, ByteArray>>, pack: (ByteArray) -> ByteArray): ByteArray {
        val out = Out()
        val directory = Out()
        for ((name, data) in files) {
            val packed = pack(data)
            val at = out.bytes.size
            fun Out.common() {
                le(20, 2); le(flags.toLong(), 2); le(method.toLong(), 2); le(0, 4); le(Crc32.of(data), 4)
                le(packed.size.toLong(), 4); le(data.size.toLong(), 4); le(name.length.toLong(), 2); le(0, 2)
            }
            out.apply { u8(0x50, 0x4B, 3, 4); common(); raw(name.encodeToByteArray()); raw(packed) }
            directory.apply { u8(0x50, 0x4B, 1, 2); le(20, 2); common(); le(0, 2); le(0, 2); le(0, 2); le(0, 4); le(at.toLong(), 4); raw(name.encodeToByteArray()) }
        }
        val at = out.bytes.size
        out.raw(directory.toByteArray())
        out.apply { u8(0x50, 0x4B, 5, 6, 0, 0, 0, 0); le(files.size.toLong(), 2); le(files.size.toLong(), 2); le(directory.bytes.size.toLong(), 4); le(at.toLong(), 4); le(0, 2) }
        return out.toByteArray()
    }

    private class LowBits {
        val out = Out()
        private var held = 0
        private var count = 0
        fun put(value: Int, bits: Int) { for (i in 0 until bits) { held = held or ((value ushr i and 1) shl count); if (++count == 8) { out.u8(held); held = 0; count = 0 } } }
        fun end(): ByteArray { if (count > 0) out.u8(held); return out.toByteArray() }
    }

    /** Shrink (APPNOTE 6.3.10, 5.1): each literal as its code of nine bits. */
    fun shrink(data: ByteArray): ByteArray = LowBits().apply { for (b in data) put(b.toInt() and 0xFF, 9) }.end()

    /** Reduce (5.2) with empty follower sets, so that each byte is eight bits, and a literal 144 is 144 and 0. */
    fun reduce(data: ByteArray): ByteArray = LowBits().apply {
        repeat(256) { put(0, 6) }
        for (b in data) { put(b.toInt() and 0xFF, 8); if (b == 144.toByte()) put(0, 8) }
    }.end()

    /** Implode (5.3) without a literal tree: a length tree and a distance tree of 64 codes of six bits, then a 1 and eight bits for each byte. */
    fun implode(data: ByteArray): ByteArray = LowBits().apply {
        repeat(2) { put(3, 8); repeat(4) { put(0xF5, 8) } }
        for (b in data) { put(1, 1); put(b.toInt() and 0xFF, 8) }
    }.end()

    /** [zip], which holds no comment, as two files cut at [cut], where the second one holds the directory (APPNOTE 6.3.10, 8.5). */
    fun splitZip(zip: ByteArray, cut: Int): Pair<ByteArray, ByteArray> {
        val out = zip.copyOf()
        fun le(at: Int, n: Int): Int = (0 until n).sumOf { (out[at + it].toInt() and 0xFF) shl (8 * it) }
        fun set(at: Int, v: Int, n: Int) { for (i in 0 until n) out[at + i] = (v ushr (8 * i)).toByte() }
        val end = out.size - 22
        val directory = le(end + 16, 4)
        var at = directory
        while (at < end) {
            val offset = le(at + 42, 4)
            if (offset >= cut) { set(at + 34, 1, 2); set(at + 42, offset - cut, 4) }
            at += 46 + le(at + 28, 2) + le(at + 30, 2) + le(at + 32, 2)
        }
        set(end + 4, 1, 2); set(end + 6, 1, 2); set(end + 16, directory - cut, 4)
        return out.copyOf(cut) to out.copyOfRange(cut, out.size)
    }

    /** A 7z archive (7zFormat.txt of the LZMA SDK) with one folder of stored files, which makes it solid. */
    fun sevenZip(vararg files: Pair<String, ByteArray>): ByteArray {
        // Numbers up to 0x3FFF are enough here: 0xxxxxxx, or 10xxxxxx and one more byte.
        fun Out.number(v: Int) = if (v < 0x80) u8(v) else { require(v < 0x4000); u8(0x80 or (v ushr 8), v and 0xFF) }
        val packed = Out().apply { for ((_, data) in files) raw(data) }.toByteArray()
        val header = Out().apply {
            u8(1, 4) // header, main streams info
            u8(6); number(0); number(1); u8(9); number(packed.size); u8(0) // pack info
            u8(7, 11); number(1); u8(0, 1, 1, 0); u8(12); number(packed.size); u8(0) // one folder with the copy coder
            u8(8, 13); number(files.size) // substreams
            u8(9); for ((_, data) in files.dropLast(1)) number(data.size)
            u8(10, 1); for ((_, data) in files) le(Crc32.of(data), 4)
            u8(0, 0)
            u8(5); number(files.size) // files info
            val names = Out().apply { u8(0); for ((name, _) in files) { for (c in name) le(c.code.toLong(), 2); le(0, 2) } }.toByteArray()
            u8(17); number(names.size); raw(names)
            u8(0, 0)
        }.toByteArray()
        val start = Out().apply { le(packed.size.toLong(), 8); le(header.size.toLong(), 8); le(Crc32.of(header), 4) }.toByteArray()
        return Out().apply {
            u8(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C, 0, 4)
            le(Crc32.of(start), 4)
            raw(start); raw(packed); raw(header)
        }.toByteArray()
    }
}
