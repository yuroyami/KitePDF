package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.archivekodec.Codecs
import io.github.yuroyami.archivekodec.codec.brotli.BrotliOptions
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder

/**
 * TrueType and OpenType fonts as WOFF2 files (WOFF File Format 2.0), the reverse of [Woff2].
 *
 * Each table goes into the one Brotli stream as it is. The standard also has a transform of `glyf` and
 * `loca` that saves some more, and lets an encoder leave it out (5.1, transform version 3).
 */
internal object Woff2Encoder {

    private class Table(val tag: String, val data: ByteArray)

    /** Whether a file that starts with [head] is a single font that is not packed yet. */
    fun isSfnt(head: ByteArray): Boolean = head.size >= 4 && u32(head, 0).let { it == 0x00010000L || it == OTTO || it == TRUE }

    /** [font] as a WOFF2 file, or null for one that is not a whole TrueType or OpenType font. */
    fun encode(font: ByteArray): ByteArray? {
        if (!isSfnt(font)) return null
        val tables = tablesOf(font) ?: return null
        val directory = ByteArrayBuilder(tables.size * 6)
        val data = ByteArrayBuilder(font.size)
        for (table in tables) {
            val known = Woff2.KNOWN_TAGS.indexOf(table.tag)
            // Version 0 is the plain form of every table but these two (4.1).
            val version = if (table.tag == "glyf" || table.tag == "loca") 3 else 0
            directory.append((version shl 6 or if (known < 0) 0x3F else known).toByte())
            if (known < 0) directory.appendAscii(table.tag)
            appendBase128(directory, table.data.size)
            data.append(table.data)
        }
        val stream = Codecs.BROTLI.compress(data.toByteArray(), BrotliOptions { quality = 11; window = 24 })
        val end = HEADER + directory.size() + stream.size
        // Browsers refuse a file whose length does not count the padding of the last block.
        val size = (end + 3) and 3.inv()
        val out = ByteArrayBuilder(size)
        out.appendAscii("wOF2")
        out.append(font, 0, 4)
        out.appendU32BE(size)
        out.appendU16BE(tables.size)
        out.appendU16BE(0)
        out.appendU32BE(12 + 16 * tables.size + tables.sumOf { (it.data.size + 3) and 3.inv() })
        out.appendU32BE(stream.size)
        // The version of the font, which head has, and no metadata and no private data.
        out.append(tables.first { it.tag == "head" }.data, 4, 4)
        repeat(5) { out.appendU32BE(0) }
        out.append(directory.toByteArray())
        out.append(stream)
        out.appendFill(0, size - end)
        return out.toByteArray()
    }

    /** The tables of [font] in the order that a WOFF2 file has them, or null when one is missing or reaches past the end. */
    private fun tablesOf(font: ByteArray): List<Table>? {
        if (font.size < 12) return null
        val count = u16(font, 4)
        if (font.size < 12 + 16 * count) return null
        val tables = ArrayList<Table>(count)
        val tags = HashSet<String>()
        var total = 0L
        for (i in 0 until count) {
            val at = 12 + 16 * i
            val tag = CharArray(4) { (font[at + it].toInt() and 0xFF).toChar() }.concatToString()
            val offset = u32(font, at + 8)
            val length = u32(font, at + 12)
            total += length
            if (offset + length > font.size || !tags.add(tag) || total > Woff.MAX_FONT_BYTES) return null
            // The signature is over the bytes of this file, and a reader puts the tables together in its own way (5).
            if (tag == "DSIG") continue
            tables += Table(tag, font.copyOfRange(offset.toInt(), (offset + length).toInt()))
        }
        val head = tables.firstOrNull { it.tag == "head" }?.data?.takeIf { it.size >= 54 } ?: return null
        // Bit 11 of the flags says that the font went through a lossless compression (5).
        head[16] = (head[16].toInt() or 0x08).toByte()
        val loca = tables.firstOrNull { it.tag == "loca" }
        val glyf = tables.firstOrNull { it.tag == "glyf" }
        if ((loca == null) != (glyf == null)) return null
        tables.sortBy { it.tag }
        if (loca != null) {
            // It must stand behind glyf (5.5).
            tables.remove(loca)
            tables.add(tables.indexOf(glyf!!) + 1, loca)
        }
        return tables
    }

    /** UIntBase128: seven bits in each byte, the high ones first, and the top bit on all but the last (4.1). */
    private fun appendBase128(out: ByteArrayBuilder, value: Int) {
        var shift = 28
        while (shift > 0 && value ushr shift == 0) shift -= 7
        while (shift > 0) {
            out.append((0x80 or (value ushr shift and 0x7F)).toByte())
            shift -= 7
        }
        out.append((value and 0x7F).toByte())
    }

    private const val HEADER = 48
    private const val OTTO = 0x4F54544FL
    private const val TRUE = 0x74727565L

    private fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF shl 8) or (b[at + 1].toInt() and 0xFF)
    private fun u32(b: ByteArray, at: Int): Long = (u16(b, at).toLong() shl 16) or u16(b, at + 2).toLong()
}
