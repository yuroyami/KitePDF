package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.archivekodec.codec.cabwim.CabWimCodecs
import io.github.yuroyami.archivekodec.codec.lzx.LzxOptions
import io.github.yuroyami.archivekodec.security.ArchiveLimits
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.epub.EpubFormatException

/**
 * The container of a Windows help file, ITSF, with the files in it (#1448). Microsoft did not publish the
 * format. This follows the "Unofficial (Preliminary) HTML Help Specification" of the chmspec project, and
 * libchm is the oracle of the test.
 */
internal class ChmFile(private val b: ByteArray) {

    /** A file. [raw] has the bytes of a name that is not ASCII. */
    private class Entry(val name: String, val isPacked: Boolean, val offset: Long, val length: Long, val raw: ByteArray? = null)

    /** The files by their names in lower case, because the names of a help file ignore case. */
    private val entries = LinkedHashMap<String, Entry>()

    /** Whether every name is UTF-8. */
    private var isUtf8 = true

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
        requireOwnBytes(isPacked = false, b.size.toLong())
    }

    /**
     * Reads the names with [decode] when they are not UTF-8. A tool may write them in the code page of the file, which
     * the file itself says. A short name in a code page can look like UTF-8, so one that does not speaks for all.
     */
    fun rename(decode: (ByteArray) -> String) {
        if (isUtf8) return
        val all = entries.values.toList()
        entries.clear()
        for (e in all) {
            val name = e.raw?.let(decode) ?: e.name
            entries.getOrPut(name.asciiLower()) { Entry(name, e.isPacked, e.offset, e.length) }
        }
    }

    /** The names of the files as the directory writes them, without the slash in front. */
    val names: List<String> get() = entries.values.map { it.name }

    /** The name of the file at [path] as the directory writes it, or null when there is none. */
    fun nameOf(path: String): String? = entries[path.asciiLower()]?.name

    /** The bytes of the file at [path], in any case, or null when there is none or it is damaged. */
    fun read(path: String): ByteArray? {
        val entry = entries[path.asciiLower()] ?: return null
        val size = if (entry.isPacked) packed.size else b.size.toLong()
        val at = if (entry.isPacked) entry.offset else dataAt + entry.offset
        val data = when {
            entry.length > size || at < 0 || at > size - entry.length -> null
            entry.isPacked -> packed.read(at, entry.length)
            else -> b.copyOfRange(at.toInt(), (at + entry.length).toInt())
        }
        if (data == null) kiteWarn { "chm: the data of '${entry.name}' is not whole, so the file is left out" }
        return data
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
            val name = runCatching { b.decodeToString(p, p + length.toInt(), throwOnInvalidSequence = true) }.getOrNull()
            isUtf8 = isUtf8 && name != null
            val raw = if (name == null || name.any { it > '\u007F' }) b.copyOfRange(p, p + length.toInt()).let { if (it[0] == '/'.code.toByte()) it.copyOfRange(1, it.size) else it } else null
            p += length.toInt()
            val section = number()
            val offset = number()
            val bytes = number()
            if (section !in 0..1 || offset < 0 || bytes < 0) continue
            val path = name?.removePrefix("/") ?: raw!!.joinToString("") { (it.toInt() and 0xFF).toChar().toString() }
            if (path.endsWith("/")) continue
            entries.getOrPut(path.asciiLower()) { Entry(path, section == 1L, offset, bytes, raw) }
        }
    }

    /* ── the packed files ────────────────────────────────────────────── */

    /** All packed files, one after the other. They are one LZX stream that starts anew at fixed distances. */
    private val packed: Packed by lazy { Packed() }

    /** The LZX stream. Each run of it, from one new start to the next, is unpacked when a file asks for it, so that a large help file never lies in memory whole. */
    private inner class Packed {
        private val windowBits: Int
        private val framesPerRun: Long
        private val frames: Long
        private val table: ByteArray
        private val tableAt: Long
        private val start: Long
        private val end: Long
        val size: Long

        init {
            val control = stored("ControlData") ?: broken("it does not say how its files are packed")
            table = stored("Transform/$LZX/InstanceData/ResetTable") ?: broken("it has no table of its packed blocks")
            val content = entries[(STORAGE + "Content").asciiLower()]?.takeIf { !it.isPacked } ?: broken("its packed files are missing")
            if (control.size < 24 || !isAt(4, "LZXC", control) || table.size < 0x28) broken("the description of its packed files is damaged")
            // Version 2 counts in frames of 32 KiB, version 1 in bytes.
            val unit = if (u32(8, control) == 2L) FRAME else 1L
            windowBits = (15..21).firstOrNull { 1L shl it == u32(16, control) * unit } ?: broken("its window has ${u32(16, control)} units")
            framesPerRun = u32(12, control) * unit / FRAME
            frames = u32(4, table)
            tableAt = u32(12, table)
            size = u64(0x10, table)
            if (framesPerRun * FRAME > MAX_RUN && size > MAX_RUN) throw EpubFormatException("the help file unpacks its files in pieces of over $MAX_RUN bytes", KiteFailureReason.TooLarge)
            if (framesPerRun <= 0 || size < 0 || frames < (size + FRAME - 1) / FRAME || tableAt > table.size || frames > (table.size - tableAt) / 8) broken("the table of its packed blocks is damaged")
            if (size > MAX_UNPACKED) throw EpubFormatException("the files of the help file have $size bytes, more than $MAX_UNPACKED", KiteFailureReason.TooLarge)
            start = dataAt + content.offset
            if (start < 0 || start > b.size) cutOff()
            end = minOf(b.size.toLong(), start + content.length)
            requireOwnBytes(isPacked = true, size)
        }

        /** What describes the packed files cannot be one of them. */
        private fun stored(name: String): ByteArray? = if (entries[(STORAGE + name).asciiLower()]?.isPacked != false) null else read(STORAGE + name)

        private fun placeOf(frame: Long): Long = start + u64((tableAt + frame * 8).toInt(), table)

        /** The runs that were read last, the newest at the end. A page is small and a run holds several. */
        private val recent = ArrayList<Pair<Long, ByteArray>>()

        /** The [length] bytes from [offset], or null when a run that has some of them does not decode so far. */
        fun read(offset: Long, length: Long): ByteArray? {
            if (length == 0L) return ByteArray(0)
            val runLength = framesPerRun * FRAME
            var out: ByteArrayBuilder? = null
            var at = offset
            while (at < offset + length) {
                val run = run(at / runLength)
                val from = at % runLength
                val to = minOf(runLength, from + (offset + length - at))
                if (run.size < to) return null
                if (to - from == length) return run.copyOfRange(from.toInt(), to.toInt())
                // The size can lie, so memory grows with what really decodes.
                val o = out ?: ByteArrayBuilder().also { out = it }
                o.append(run, from.toInt(), (to - from).toInt())
                at += to - from
            }
            return out?.toByteArray()
        }

        /** What was unpacked so far. A file whose pages come from many large runs in turn would have each unpacked for every page. */
        private var work = 0L

        /** The bytes of run [index], fewer when it is damaged. */
        private fun run(index: Long): ByteArray {
            recent.indexOfFirst { it.first == index }.let { if (it >= 0) return recent.removeAt(it).also(recent::add).second }
            val run = unpack(index)
            recent += index to run
            var held = recent.sumOf { it.second.size.toLong() }
            while (held > RECENT_BYTES && recent.size > 1) held -= recent.removeAt(0).second.size
            return run
        }

        private fun unpack(index: Long): ByteArray {
            val frame = index * framesPerRun
            val next = frame + framesPerRun
            val base = frame * FRAME
            val want = minOf(framesPerRun * FRAME, size - base)
            val from = placeOf(frame)
            val to = if (next < frames) placeOf(next) else end
            if (from !in start..end || to !in from..end) return ByteArray(0)
            work += to - from + want
            if (work > size * 16 + MAX_EXTRA_WORK) throw EpubFormatException("the files of the help file share too much packed data", KiteFailureReason.TooLarge)
            val out = ByteArrayBuilder()
            try {
                val decoder = CabWimCodecs.decoder(LzxOptions { this.windowBits = this@Packed.windowBits })
                decoder.decompress(b.copyOfRange(from.toInt(), to.toInt()), { bytes, offset, length ->
                    out.append(bytes, offset, minOf(length.toLong(), want - out.size()).toInt())
                }, ArchiveLimits { maxUncompressedBytes = framesPerRun * FRAME + FRAME })
            } catch (e: Exception) {
                // Bytes past the last file can be anything.
                if (out.size() < want) kiteWarn { "chm: the packed files are damaged at $base: ${e.message}" }
            }
            return out.toByteArray()
        }
    }

    /** Files have bytes of their own. A small file that lists one place many times over would fill the memory. */
    private fun requireOwnBytes(isPacked: Boolean, there: Long) {
        var sum = 0L
        for (e in entries.values) if (e.isPacked == isPacked && e.length <= there) sum += e.length
        if (sum > there * 2 + (1 shl 20)) throw EpubFormatException("the files of the help file have $sum bytes in a space of $there", KiteFailureReason.TooLarge)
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
        /** How many bytes of unpacked runs stay in memory for the files that come next. */
        private const val RECENT_BYTES = 32L * 1024 * 1024

        /** The longest run, which has to be in memory whole. Help files start anew every 64 KiB. */
        private const val MAX_RUN = 64L * 1024 * 1024
        private const val MAX_EXTRA_WORK = 256L * 1024 * 1024
        private const val MAX_FILES = 100_000

        /** What a help file may unpack to. The largest that Microsoft shipped have some hundred megabytes. */
        private const val MAX_UNPACKED = 512L * 1024 * 1024
    }
}
