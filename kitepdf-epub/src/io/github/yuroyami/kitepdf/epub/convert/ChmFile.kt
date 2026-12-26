package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.archivekodec.codec.cabwim.CabWimCodecs
import io.github.yuroyami.archivekodec.codec.lzx.LzxOptions
import io.github.yuroyami.archivekodec.security.ArchiveLimits
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.epub.EpubFormatException

/**
 * The container of a Windows help file, ITSF, with the files in it (#1448). Microsoft did not publish the
 * format. This follows the "Unofficial (Preliminary) HTML Help Specification" of the chmspec project, and
 * libchm is the oracle of the test.
 */
internal class ChmFile(private val b: ByteArray) {

    private class Entry(val name: String, val isPacked: Boolean, val offset: Long, val length: Long)

    /** The files by their names in lower case, because the names of a help file ignore case. */
    private val entries = LinkedHashMap<String, Entry>()

    /** Where the files that are not packed start. */
    private val dataAt: Long

    /** The Windows language that made the file, an LCID. */
    val language: Int

    init {
        if (!isChm(b) || b.size < 0x58) broken("it has no whole header")
        language = u32(0x14).toInt()
        val directoryAt = u64(0x48)
        val directoryLength = u64(0x50)
        // Version 2 has no field for it: the files follow the directory.
        dataAt = if (u32(4) >= 3 && u32(8) >= 0x60) u64(0x58) else directoryAt + directoryLength
        readDirectory(directoryAt)
        if (dataAt !in 0..b.size) cutOff()
    }

    /** The names of the files as the directory writes them, without the slash in front. */
    val names: List<String> get() = entries.values.map { it.name }

    /** The name of the file at [path] as the directory writes it, or null when there is none. */
    fun nameOf(path: String): String? = entries[path.asciiLower()]?.name

    /** The bytes of the file at [path], in any case, or null when there is none or it is damaged. */
    fun read(path: String): ByteArray? {
        val entry = entries[path.asciiLower()] ?: return null
        val (from, at) = if (entry.isPacked) packed to entry.offset else b to dataAt + entry.offset
        if (entry.length > from.size || at < 0 || at > from.size - entry.length) {
            kiteWarn { "chm: the data of '${entry.name}' is not whole, so the file is left out" }
            return null
        }
        return from.copyOfRange(at.toInt(), (at + entry.length).toInt())
    }

    /* ── the directory ───────────────────────────────────────────────── */

    private fun readDirectory(at: Long) {
        if (at < 0 || at > b.size - 0x54) cutOff()
        val head = at.toInt()
        if (!isAt(head, "ITSP")) broken("it has no directory")
        val headLength = u32(head + 8)
        val chunk = u32(head + 0x10).toInt()
        val count = u32(head + 0x2C)
        if (chunk !in 0x20..(1 shl 20) || headLength > b.size) broken("the chunks of its directory have $chunk bytes")
        val first = at + headLength
        for (i in 0 until count) {
            val start = first + i * chunk
            if (start > b.size - chunk) cutOff()
            // The other chunks, PMGI, are an index into these.
            if (isAt(start.toInt(), "PMGL")) readChunk(start.toInt(), chunk)
            if (entries.size > MAX_FILES) throw EpubFormatException("the help file lists more than $MAX_FILES files", KiteFailureReason.TooLarge)
        }
        if (entries.isEmpty()) broken("its directory lists no files")
    }

    private fun readChunk(start: Int, size: Int) {
        val free = u32(start + 4)
        if (free > size - 0x14) return
        val end = start + size - free.toInt()
        var p = start + 0x14
        /** A number of 7 bits in each byte, the highest first. The top bit says that another byte follows. */
        fun number(): Long {
            var n = 0L
            while (p < end) {
                val byte = b[p++].toInt()
                n = (n shl 7) or (byte and 0x7F).toLong()
                if (byte >= 0) return if (n < 0) -1 else n
            }
            return -1
        }
        while (p < end) {
            val length = number()
            if (length < 0 || length > end - p) return
            val name = b.decodeToString(p, p + length.toInt())
            p += length.toInt()
            val section = number()
            val offset = number()
            val bytes = number()
            if (section !in 0..1 || offset < 0 || bytes < 0 || name.endsWith("/")) continue
            val path = name.removePrefix("/")
            entries.getOrPut(path.asciiLower()) { Entry(path, section == 1L, offset, bytes) }
        }
    }

    /* ── the packed files ────────────────────────────────────────────── */

    /** All packed files, one after the other. They are one LZX stream that starts anew at fixed distances. */
    private val packed: ByteArray by lazy { runCatching { unpack() }.getOrElse { if (it is EpubFormatException) throw it else broken("its packed files do not decode: ${it.message}") } }

    private fun unpack(): ByteArray {
        val control = read(STORAGE + "ControlData") ?: broken("it does not say how its files are packed")
        val table = read(STORAGE + "Transform/$LZX/InstanceData/ResetTable") ?: broken("it has no table of its packed blocks")
        val content = entries[(STORAGE + "Content").asciiLower()]?.takeIf { !it.isPacked } ?: broken("its packed files are missing")
        if (control.size < 24 || !isAt(4, "LZXC", control) || table.size < 0x28) broken("the description of its packed files is damaged")
        // Version 2 counts in frames of 32 KiB, version 1 in bytes.
        val unit = if (u32(8, control) == 2L) FRAME else 1L
        val windowBits = (15..21).firstOrNull { 1L shl it == u32(16, control) * unit } ?: broken("its window has ${u32(16, control)} units")
        val framesPerRun = u32(12, control) * unit / FRAME
        val frames = u32(4, table)
        val tableAt = u32(12, table)
        val size = u64(0x10, table)
        if (framesPerRun <= 0 || size < 0 || frames < (size + FRAME - 1) / FRAME || tableAt > table.size || frames > (table.size - tableAt) / 8) broken("the table of its packed blocks is damaged")
        if (size > MAX_UNPACKED) throw EpubFormatException("the files of the help file have $size bytes, more than $MAX_UNPACKED", KiteFailureReason.TooLarge)
        // The size can lie, so memory grows with what really decodes.
        val start = dataAt + content.offset
        if (start < 0 || start > b.size) cutOff()
        val end = minOf(b.size.toLong(), start + content.length)
        fun placeOf(frame: Long): Long = start + u64((tableAt + frame * 8).toInt(), table)
        val decoder = CabWimCodecs.decoder(LzxOptions { this.windowBits = windowBits })
        var out = ByteArray(0)
        var frame = 0L
        while (frame * FRAME < size) {
            val next = frame + framesPerRun
            val from = placeOf(frame)
            val to = if (next < frames) placeOf(next) else end
            val base = (frame * FRAME).toInt()
            val want = minOf(framesPerRun * FRAME, size - base).toInt()
            var done = 0
            if (from in start..end && to in from..end) {
                val room = ByteArray(want)
                try {
                    decoder.decompress(b.copyOfRange(from.toInt(), to.toInt()), { bytes, offset, length ->
                        val n = minOf(length, want - done)
                        bytes.copyInto(room, done, offset, offset + n)
                        done += n
                    }, ArchiveLimits { maxUncompressedBytes = framesPerRun * FRAME + FRAME })
                } catch (e: Exception) {
                    // Bytes past the last file can be anything.
                    if (done < want) kiteWarn { "chm: the packed files are damaged at $base: ${e.message}" }
                }
                if (out.size < base + want) out = out.copyOf(minOf(size, maxOf(out.size * 2L, (base + want).toLong())).toInt())
                room.copyInto(out, base, 0, done)
            }
            // What follows a run that does not decode has places of its own, so it still reads.
            if (done == 0 && out.size <= base) break
            frame = next
        }
        return if (out.size.toLong() == size) out else out.copyOf(minOf(size, out.size.toLong()).toInt())
    }

    /* ── numbers ─────────────────────────────────────────────────────── */

    private fun u32(at: Int, from: ByteArray = b): Long {
        if (at < 0 || at > from.size - 4) cutOff()
        var n = 0L
        for (i in 3 downTo 0) n = (n shl 8) or (from[at + i].toLong() and 0xFF)
        return n
    }

    private fun u64(at: Int, from: ByteArray = b): Long = u32(at, from) or (u32(at + 4, from) shl 32)

    private fun isAt(at: Int, mark: String, from: ByteArray = b): Boolean = at + 4 <= from.size && mark.indices.all { from[at + it] == mark[it].code.toByte() }

    private fun broken(what: String): Nothing = throw EpubFormatException("the help file is damaged: $what", KiteFailureReason.Damaged)
    private fun cutOff(): Nothing = throw EpubFormatException("the help file is cut off", KiteFailureReason.CutOff)

    companion object {
        fun isChm(b: ByteArray): Boolean = b.size >= 4 && b[0] == 'I'.code.toByte() && b[1] == 'T'.code.toByte() && b[2] == 'S'.code.toByte() && b[3] == 'F'.code.toByte()

        /** [this] with only A to Z in lower case, as Windows compares the names of a help file. */
        fun String.asciiLower(): String = if (none { it in 'A'..'Z' }) this else buildString(length) { for (c in this@asciiLower) append(if (c in 'A'..'Z') c + 32 else c) }

        private const val STORAGE = "::DataSpace/Storage/MSCompressed/"
        private const val LZX = "{7FC28940-9D31-11D0-9B27-00A0C91E9C7C}"
        private const val FRAME = 0x8000L
        private const val MAX_FILES = 100_000

        /** What a help file may unpack to. The largest that Microsoft shipped have some hundred megabytes. */
        private const val MAX_UNPACKED = 512L * 1024 * 1024
    }
}
