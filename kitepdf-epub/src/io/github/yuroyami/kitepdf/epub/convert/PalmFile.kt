package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder

/** Builds a Palm database of type `BOOKMOBI`: a header, a list of where each record starts, and the records. */
internal object PalmFile {

    /** The database called [name] with [records], made at [time] in seconds since 1970. */
    fun build(name: String, time: Long, records: List<ByteArray>): ByteArray {
        require(records.size <= 0xFFFF) { "The book needs ${records.size} records, and a Kindle file holds 65535" }
        val out = ByteArrayBuilder(records.sumOf { it.size.toLong() + 8 }.plus(80).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        out.append(ByteArray(32).also { name.encodeToByteArray().copyInto(it, endIndex = minOf(31, name.length)) })
        out.appendFill(0, 4)
        // The time of the making, and the time of the last change.
        repeat(2) { out.appendU32BE(time.toInt()) }
        out.appendFill(0, 16)
        out.appendAscii("BOOKMOBI")
        out.appendU32BE(2 * records.size - 1)
        out.appendU32BE(0)
        out.appendU16BE(records.size)
        var at = 78L + 8L * records.size + 2
        for ((i, r) in records.withIndex()) {
            require(at <= Int.MAX_VALUE) { "The book is over 2 GB, which a Kindle file does not hold" }
            out.appendU32BE(at.toInt())
            out.appendU32BE(2 * i)
            at += r.size
        }
        out.appendFill(0, 2)
        for (r in records) out.append(r)
        return out.toByteArray()
    }

    /** What is appended to a record so that the next one starts at a multiple of 4. */
    fun ByteArrayBuilder.align(): ByteArrayBuilder = apply { while (size() % 4 != 0) append(0) }
}

/**
 * An `INDX` index of a Kindle file: names, each with the values of some tags. A header record has the `TAGX`
 * table of the tags, the records after it have the entries, and `CNCX` records after those have the strings.
 */
internal class KindleIndex(private val tags: List<Tag>) {

    /** A tag with [values] numbers for each time it stands in an entry. [mask] is its place in the control byte, which counts how often. */
    class Tag(val number: Int, val values: Int, val mask: Int)

    private class Entry(val name: String, val values: Map<Int, List<Int>>)

    private val entries = ArrayList<Entry>()
    private val strings = ArrayList<ByteArrayBuilder>()
    private val places = HashMap<String, Int>()

    fun add(name: String, vararg values: Pair<Int, List<Int>?>) {
        entries += Entry(name, values.mapNotNull { (tag, v) -> v?.let { tag to it } }.toMap())
    }

    /** The place of [text] in the strings, which gets it when it is new. */
    fun string(text: String): Int = places.getOrPut(text) {
        var bytes = text.encodeToByteArray()
        if (bytes.size > LONGEST) bytes = bytes.copyOf(charStart(bytes, LONGEST))
        if (strings.isEmpty() || strings.last().size() + bytes.size + 5 > MOST_STRINGS) strings += ByteArrayBuilder()
        val record = strings.last()
        val at = ((strings.size - 1) shl 16) + record.size()
        record.number(bytes.size)
        record.append(bytes)
        at
    }

    /** The records of the index, the header first. */
    fun records(): List<ByteArray> {
        class Block { val body = ByteArrayBuilder(); val starts = ByteArrayBuilder(); var count = 0; var last = "" }
        val blocks = arrayListOf(Block())
        for (e in entries) {
            val one = ByteArrayBuilder()
            one.append(e.name.length.toByte())
            one.appendAscii(e.name)
            var control = 0
            for (t in tags) e.values[t.number]?.let { control = control or ((it.size / t.values) shl t.mask.countTrailingZeroBits()) }
            one.append(control.toByte())
            for (t in tags) for (v in e.values[t.number].orEmpty()) one.number(v)
            var block = blocks.last()
            if (HEADER + block.body.size() + block.starts.size() + one.size() + 16 > MOST_ENTRIES) block = Block().also(blocks::add)
            block.starts.appendU16BE(HEADER + block.body.size())
            block.body.append(one.toByteArray())
            block.count++
            block.last = e.name
        }
        val table = ByteArrayBuilder()
        table.appendAscii("TAGX")
        table.appendU32BE(12 + 4 * (tags.size + 1))
        table.appendU32BE(1)
        for (t in tags) table.append(byteArrayOf(t.number.toByte(), t.values.toByte(), t.mask.toByte(), 0))
        table.append(byteArrayOf(0, 0, 0, 1))
        // The header lists the last name of each record, with the count of its entries.
        val starts = ByteArrayBuilder()
        for (b in blocks) {
            starts.appendU16BE(HEADER + table.size())
            table.append(b.last.length.toByte())
            table.appendAscii(b.last)
            table.appendU16BE(b.count)
        }
        val out = ArrayList<ByteArray>()
        out += record(0, 2, table, starts, blocks.size, UTF_8, entries.size, strings.size, HEADER)
        for (b in blocks) out += record(1, 0, b.body, b.starts, b.count, -1, -1, 0, 0)
        for (s in strings) out += with(PalmFile) { s.align() }.toByteArray()
        return out
    }

    private fun record(kind: Int, generation: Int, body: ByteArrayBuilder, starts: ByteArrayBuilder, count: Int, encoding: Int, total: Int, strings: Int, tagx: Int): ByteArray = with(PalmFile) {
        body.align()
        val out = ByteArrayBuilder(HEADER + body.size() + starts.size() + 8)
        out.appendAscii("INDX")
        for (v in listOf(HEADER, 0, kind, generation, HEADER + body.size(), count, encoding)) out.appendU32BE(v)
        out.appendU32BE(-1)
        out.appendU32BE(if (total < 0) 0 else total)
        out.appendFill(0, 12)
        out.appendU32BE(strings)
        out.appendFill(0, 124)
        out.appendU32BE(tagx)
        out.appendFill(0, 8)
        out.append(body.toByteArray())
        out.appendAscii("IDXT")
        out.append(starts.toByteArray())
        out.align().toByteArray()
    }

    companion object {
        private const val HEADER = 192
        private const val UTF_8 = 65001

        /** A record stays below 64 KB, since the places in it are 16-bit numbers. */
        private const val MOST_ENTRIES = 0x10000 - 1048
        private const val MOST_STRINGS = 0xF800
        private const val LONGEST = 500

        /** The start of the character that [at] is in, so that a cut there leaves whole characters. */
        fun charStart(utf8: ByteArray, at: Int): Int {
            var i = at
            while (i > 0 && i < utf8.size && utf8[i].toInt() and 0xC0 == 0x80) i--
            return i
        }

        /** A number of seven bits a byte, whose last byte has the high bit set. */
        private fun ByteArrayBuilder.number(value: Int) {
            var shift = 28
            while (shift > 0 && value ushr shift == 0) shift -= 7
            while (shift >= 0) {
                append(((value ushr shift) and 0x7F or if (shift == 0) 0x80 else 0).toByte())
                shift -= 7
            }
        }
    }
}
