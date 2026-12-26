package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.zip.Crc32

/** RAR and 7z archives with stored files, built by hand, because ArchiveKodec only reads the two. */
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
     * The file [damaged] claims to be compressed, so its data does not decode.
     */
    fun rar5(vararg files: Pair<String, ByteArray>, damaged: String? = null): ByteArray {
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
            vint(4); vint(data.size.toLong()); vint(0) // the CRC-32 is there; size; attributes
            le(Crc32.of(data), 4)
            vint(if (name == damaged) 3L shl 7 else 0L); vint(1) // method 0 is stored; made on Unix
            vint(name.encodeToByteArray().size.toLong()); raw(name.encodeToByteArray())
        }
        block(null) { vint(5); vint(0); vint(0) } // end of archive
        return out.toByteArray()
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
