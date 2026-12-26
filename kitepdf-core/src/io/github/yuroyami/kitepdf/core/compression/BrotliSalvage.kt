package io.github.yuroyami.kitepdf.core.compression

import io.github.yuroyami.archivekodec.base.ArchiveException
import io.github.yuroyami.archivekodec.codec.brotli.BrotliCodecs

/**
 * A Brotli decoder (RFC 7932) for the streams that ArchiveKodec refuses. It keeps what it decoded before the
 * damage. ArchiveKodec has that for DEFLATE (`keepPartialOutput`) and not for Brotli, so this can go once it does.
 *
 * It takes one bit at a time, because it runs for damaged streams only. It has no copy of the static dictionary
 * of 120 KB: [word] asks ArchiveKodec for each word that a stream uses.
 */
internal class BrotliSalvage(private val input: ByteArray, private val maxOutputBytes: Int) {

    private class Damage(message: String) : Exception(message)

    private fun fail(message: String): Nothing = throw Damage(message)

    fun decode(): Brotli.Result {
        val damage = try {
            stream()
            null
        } catch (e: Damage) {
            e.message
        }
        return Brotli.Result(out.copyOf(size), damage)
    }

    /* ─── Input ──────────────────────────────────────────────────────────── */

    private var at = 0
    private var held = 0
    private var heldBits = 0

    private fun bit(): Int {
        if (heldBits == 0) {
            if (at >= input.size) fail("the data ends early")
            held = input[at++].toInt() and 0xFF
            heldBits = 8
        }
        val bit = held and 1
        held = held ushr 1
        heldBits--
        return bit
    }

    private fun bits(count: Int): Int {
        var value = 0
        for (i in 0 until count) value = value or (bit() shl i)
        return value
    }

    /* ─── Output ─────────────────────────────────────────────────────────── */

    private var out = ByteArray(minOf(maxOf(input.size.toLong() * 4, 256L), maxOutputBytes.toLong()).toInt())
    private var size = 0

    private fun put(byte: Byte) {
        if (size == out.size) {
            if (size >= maxOutputBytes) throw InflateException("brotli output exceeds cap: $maxOutputBytes bytes")
            out = out.copyOf(minOf(maxOf(size.toLong() * 2, 256L), maxOutputBytes.toLong()).toInt())
        }
        out[size++] = byte
    }

    /* ─── Stream and meta-blocks (9.1 and 9.2) ───────────────────────────── */

    private var large = false

    /** The last four distances, the latest one at the end (section 4). */
    private val distances = intArrayOf(16, 15, 11, 4)

    private fun stream() {
        val window = (1L shl windowBits()) - 16
        while (true) {
            val last = bit() == 1
            if (last && bit() == 1) return
            val nibbles = bits(2) + 4
            if (nibbles == 7) {
                if (bit() != 0) fail("a reserved bit is set")
                val skip = bits(2).let { count -> if (count == 0) 0L else (bits(8 * count).toLong() and 0xFFFFFFFFL) + 1 }
                toByte()
                if (skip > input.size - at) fail("the data ends early")
                at += skip.toInt()
                if (last) return
                continue
            }
            val length = bits(4 * nibbles) + 1
            if (!last && bit() == 1) {
                toByte()
                repeat(length) {
                    if (at >= input.size) fail("the data ends early")
                    put(input[at++])
                }
            } else {
                compressed(length, window)
            }
            if (last) return
        }
    }

    private fun toByte() {
        heldBits = 0
    }

    private fun windowBits(): Int {
        if (bit() == 0) return 16
        val n = bits(3)
        if (n != 0) return 17 + n
        val m = bits(3)
        if (m == 0) return 17
        if (m != 1) return 8 + m
        // Not of RFC 7932: the header of `brotli --large_window`.
        if (bit() == 1) fail("the window size is not valid")
        large = true
        return bits(6).also { if (it !in 10..30) fail("the window size is not valid") }
    }

    /** One of the three categories of blocks, with the codes that switch between its types (section 6). */
    private inner class Blocks {
        val types = count()
        private val typeCode = if (types > 1) prefixCode(types + 2) else null
        private val lengthCode = if (types > 1) prefixCode(26) else null
        private var left = if (lengthCode != null) length(lengthCode) else Int.MAX_VALUE
        private var previous = 1
        var type = 0
            private set

        private fun length(code: PrefixCode): Int = code.read().let { BLOCK_BASE[it] + bits(BLOCK_BITS[it]) }

        fun next() {
            if (left == 0) {
                val next = when (val symbol = typeCode!!.read()) {
                    0 -> previous
                    1 -> type + 1
                    else -> symbol - 2
                } % types
                previous = type
                type = next
                left = length(lengthCode!!)
            }
            left--
        }
    }

    /** A count from 1 to 256 (9.2, `NBLTYPESL`). */
    private fun count(): Int = if (bit() == 0) 1 else bits(3).let { (1 shl it) + bits(it) + 1 }

    private fun compressed(length: Int, window: Long) {
        val literals = Blocks()
        val commands = Blocks()
        val copies = Blocks()
        val postfix = bits(2)
        val direct = bits(4) shl postfix
        val modes = IntArray(literals.types) { bits(2) }
        val literalTrees = count()
        val literalMap = contextMap(64 * literals.types, literalTrees)
        val distanceTrees = count()
        val distanceMap = contextMap(4 * copies.types, distanceTrees)
        val literalCodes = List(literalTrees) { prefixCode(256) }
        val commandCodes = List(commands.types) { prefixCode(704) }
        val distanceCodes = List(distanceTrees) { prefixCode(16 + direct + ((if (large) 124 else 48) shl postfix)) }

        val end = size.toLong() + length
        while (size < end) {
            commands.next()
            val command = commandCodes[commands.type].read()
            val insertCode = CELL_INSERT[command shr 6] + (command shr 3 and 7)
            val copyCode = CELL_COPY[command shr 6] + (command and 7)
            val insert = INSERT_BASE[insertCode] + bits(INSERT_BITS[insertCode])
            val copy = COPY_BASE[copyCode] + bits(COPY_BITS[copyCode])
            repeat(insert) {
                if (size >= end) fail("a literal passes the end of its block")
                literals.next()
                val context = context(modes[literals.type])
                put(literalCodes[literalMap[64 * literals.type + context]].read().toByte())
            }
            if (size >= end) return

            var code = 0
            if (command >= 128) {
                copies.next()
                code = distanceCodes[distanceMap[4 * copies.type + minOf(copy - 2, 3)]].read()
            }
            val distance = distance(code, direct, postfix)
            val reach = minOf(size.toLong(), window)
            if (distance > reach) {
                val word = word(copy, distance - reach - 1)
                if (word.size > end - size) fail("a word passes the end of its block")
                for (b in word) put(b)
            } else {
                if (copy > end - size) fail("a copy passes the end of its block")
                repeat(copy) { put(out[size - distance.toInt()]) }
                if (code != 0) {
                    distances.copyInto(distances, 0, 1, 4)
                    distances[3] = distance.toInt()
                }
            }
        }
    }

    private fun distance(code: Int, direct: Int, postfix: Int): Long {
        if (code < 16) {
            val distance = distances[3 - SHORT_SLOT[code]] + SHORT_DELTA[code]
            if (distance <= 0) fail("a distance is not positive")
            return distance.toLong()
        }
        if (code < 16 + direct) return code - 15L
        val rest = code - direct - 16
        val extra = 1 + (rest ushr (postfix + 1))
        if (extra > 30) fail("a distance is too long")
        val offset = ((2L + ((rest ushr postfix) and 1)) shl extra) - 4
        return ((offset + bits(extra)) shl postfix) + (rest and ((1 shl postfix) - 1)) + direct + 1
    }

    /** The context of a literal by the two bytes before it (7.1). */
    private fun context(mode: Int): Int {
        val p1 = if (size > 0) out[size - 1].toInt() and 0xFF else 0
        val p2 = if (size > 1) out[size - 2].toInt() and 0xFF else 0
        return when (mode) {
            0 -> p1 and 0x3F
            1 -> p1 shr 2
            2 -> when {
                p1 < 128 -> (UTF8_CLASSES[p1] - 'A') * 4 + utf8Class(p2)
                p1 < 192 -> (p1 and 1) or utf8Class(p2)
                else -> 2 + (p1 and 1) or utf8Class(p2)
            }
            else -> signedClass(p1) * 8 + signedClass(p2)
        }
    }

    private fun utf8Class(byte: Int): Int = when (byte) {
        in 'a'.code..'z'.code -> 3
        in '0'.code..'9'.code, in 'A'.code..'Z'.code, in 224..255 -> 2
        in 33..126 -> 1
        else -> 0
    }

    private fun signedClass(byte: Int): Int = when {
        byte == 0 -> 0
        byte < 16 -> 1
        byte < 64 -> 2
        byte < 128 -> 3
        byte < 192 -> 4
        byte < 240 -> 5
        byte < 255 -> 6
        else -> 7
    }

    /** Which prefix code each context uses (7.3). */
    private fun contextMap(length: Int, trees: Int): IntArray {
        val map = IntArray(length)
        if (trees < 2) return map
        val runs = if (bit() == 1) bits(4) + 1 else 0
        val code = prefixCode(trees + runs)
        var i = 0
        while (i < length) {
            val symbol = code.read()
            if (symbol in 1..runs) {
                val run = (1 shl symbol) + bits(symbol)
                if (run > length - i) fail("a run passes the end of the context map")
                i += run
            } else {
                map[i++] = if (symbol == 0) 0 else symbol - runs
            }
        }
        if (bit() == 1) {
            val recent = MutableList(256) { it }
            for (k in map.indices) map[k] = recent.removeAt(map[k]).also { recent.add(0, it) }
        }
        return map
    }

    /* ─── Prefix codes (section 3) ───────────────────────────────────────── */

    /** The canonical code in which symbol `i` has `lengths[i]` bits. A code of one symbol, [only], takes no bits. */
    private inner class PrefixCode(lengths: IntArray, private val only: Int = -1) {
        private val counts = IntArray(16)
        private val symbols: IntArray

        init {
            for (l in lengths) if (l > 0) counts[l]++
            val next = IntArray(16)
            for (l in 1 until 15) next[l + 1] = next[l] + counts[l]
            symbols = IntArray(lengths.count { it > 0 })
            for ((symbol, l) in lengths.withIndex()) if (l > 0) symbols[next[l]++] = symbol
        }

        fun read(): Int {
            if (only >= 0) return only
            var code = 0
            var first = 0
            var index = 0
            for (l in 1..15) {
                code = code or bit()
                if (code - first < counts[l]) return symbols[index + code - first]
                index += counts[l]
                first = (first + counts[l]) shl 1
                code = code shl 1
            }
            fail("a prefix code is not valid")
        }
    }

    private fun prefixCode(alphabet: Int): PrefixCode {
        val skip = bits(2)
        val lengths = IntArray(alphabet)
        if (skip == 1) {
            val width = 32 - (alphabet - 1).countLeadingZeroBits()
            val symbols = IntArray(bits(2) + 1) { bits(width).also { if (it >= alphabet) fail("a symbol is out of range") } }
            if (symbols.size == 1) return PrefixCode(lengths, symbols[0])
            val shape = when (symbols.size) {
                2 -> intArrayOf(1, 1)
                3 -> intArrayOf(1, 2, 2)
                else -> if (bit() == 0) intArrayOf(2, 2, 2, 2) else intArrayOf(1, 2, 3, 3)
            }
            for ((i, symbol) in symbols.withIndex()) {
                if (lengths[symbol] != 0) fail("a prefix code has a symbol twice")
                lengths[symbol] = shape[i]
            }
            return PrefixCode(lengths)
        }

        val lengthLengths = IntArray(18)
        var space = 32
        var used = 0
        for (i in skip until 18) {
            // 0, 3 and 4 have two bits, 2 has three, 1 and 5 have four (3.5).
            val length = when (bits(2)) {
                0 -> 0
                1 -> 4
                2 -> 3
                else -> if (bit() == 0) 2 else if (bit() == 0) 1 else 5
            }
            lengthLengths[LENGTH_ORDER[i]] = length
            if (length != 0) {
                space -= 32 shr length
                used++
                if (space <= 0) break
            }
        }
        if (used != 1 && space != 0) fail("a prefix code is not complete")
        val lengthCode = PrefixCode(lengthLengths, if (used == 1) lengthLengths.indexOfFirst { it != 0 } else -1)
        var symbol = 0
        var left = 32768
        var previous = 8
        var repeated = -1
        var run = 0
        while (symbol < alphabet && left > 0) {
            val length = lengthCode.read()
            if (length < 16) {
                run = 0
                repeated = -1
                lengths[symbol++] = length
                if (length != 0) {
                    previous = length
                    left -= 32768 shr length
                }
                continue
            }
            // A second repeat of the same length in a row makes the first one longer.
            val extra = if (length == 16) 2 else 3
            val value = if (length == 16) previous else 0
            if (value != repeated) run = 0
            repeated = value
            val before = run
            run = (if (run > 0) (run - 2) shl extra else 0) + bits(extra) + 3
            if (run - before > alphabet - symbol) fail("a prefix code passes its alphabet")
            repeat(run - before) { lengths[symbol++] = value }
            if (value != 0) left -= (run - before) shl (15 - value)
        }
        if (left != 0) fail("a prefix code is not complete")
        return PrefixCode(lengths)
    }

    /* ─── The static dictionary (section 8) ──────────────────────────────── */

    private val words = HashMap<Long, ByteArray>()

    /**
     * The word that a copy of [length] bytes names by [address], transformed. ArchiveKodec gives it: it decodes a
     * stream of one command that inserts nothing and copies that word. The stream has to say how long the result
     * is, and only ArchiveKodec knows, so this tries each length, from 1 on: a longer one could fit the word twice.
     */
    private fun word(length: Int, address: Long): ByteArray {
        if (length !in 4..24 || address shr WORD_BITS[length] >= 121) fail("a distance is too long")
        return words.getOrPut(address * 32 + length) {
            (1..length + MAX_AFFIXES).firstNotNullOfOrNull { size ->
                try {
                    BrotliCodecs.BROTLI.decompress(wordStream(length, address.toInt(), size))
                } catch (_: ArchiveException) {
                    null
                }
            } ?: ByteArray(0)
        }
    }

    private fun wordStream(length: Int, address: Int, size: Int): ByteArray {
        val stream = BitWriter()
        stream.put(0, 1) // WBITS: 16
        stream.put(1, 2) // ISLAST, and not empty
        stream.put(0, 2) // MNIBBLES: 4
        stream.put(size - 1, 16)
        stream.put(0, 3) // one block type for each of the three categories
        stream.put(0, 6) // NPOSTFIX and NDIRECT
        stream.put(0, 2) // the context mode
        stream.put(0, 2) // one literal and one distance tree
        fun only(symbol: Int, width: Int) {
            stream.put(1, 4)
            stream.put(symbol, width)
        }
        only(0, 8)
        val copyCode = COPY_BASE.indexOfLast { it <= length }
        only((if (copyCode < 8) 128 else 192) + (copyCode and 7), 10)
        // The distance less 1 is the address, because nothing stands before the word.
        val offset = address + 4
        val extra = 30 - offset.countLeadingZeroBits()
        val high = (offset shr extra) and 1
        only(16 + 2 * (extra - 1) + high, 6)
        stream.put(length - COPY_BASE[copyCode], COPY_BITS[copyCode])
        stream.put(offset and ((1 shl extra) - 1), extra)
        return stream.bytes()
    }

    private class BitWriter {
        private val bits = ArrayList<Boolean>()

        fun put(value: Int, count: Int) {
            for (i in 0 until count) bits.add((value shr i) and 1 == 1)
        }

        fun bytes(): ByteArray = ByteArray((bits.size + 7) / 8) { byte ->
            var value = 0
            for (i in 0 until 8) if (bits.getOrElse(byte * 8 + i) { false }) value = value or (1 shl i)
            value.toByte()
        }
    }

    private companion object {
        /** More than any transform of Appendix B adds before and after a word. */
        const val MAX_AFFIXES = 24

        /** How many bits of an address choose the word of each length; the rest is the transform (Appendix A). */
        val WORD_BITS = intArrayOf(0, 0, 0, 0, 10, 10, 11, 11, 10, 10, 10, 10, 10, 9, 9, 8, 7, 7, 8, 7, 7, 6, 6, 5, 5)

        val LENGTH_ORDER = intArrayOf(1, 2, 3, 4, 0, 5, 17, 6, 16, 7, 8, 9, 10, 11, 12, 13, 14, 15)

        val BLOCK_BASE = intArrayOf(
            1, 5, 9, 13, 17, 25, 33, 41, 49, 65, 81, 97, 113, 145, 177, 209, 241, 305, 369, 497,
            753, 1265, 2289, 4337, 8433, 16625,
        )
        val BLOCK_BITS = intArrayOf(2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 6, 6, 7, 8, 9, 10, 11, 12, 13, 24)

        val INSERT_BASE = intArrayOf(
            0, 1, 2, 3, 4, 5, 6, 8, 10, 14, 18, 26, 34, 50, 66, 98, 130, 194, 322, 578, 1090, 2114, 6210, 22594,
        )
        val INSERT_BITS = intArrayOf(0, 0, 0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 7, 8, 9, 10, 12, 14, 24)
        val COPY_BASE = intArrayOf(
            2, 3, 4, 5, 6, 7, 8, 9, 10, 12, 14, 18, 22, 30, 38, 54, 70, 102, 134, 198, 326, 582, 1094, 2118,
        )
        val COPY_BITS = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 7, 8, 9, 10, 24)

        /** The first insert code and the first copy code of each cell of 64 commands (section 5). */
        val CELL_INSERT = intArrayOf(0, 0, 0, 0, 8, 8, 0, 16, 8, 16, 16)
        val CELL_COPY = intArrayOf(0, 8, 0, 8, 0, 8, 16, 0, 16, 8, 16)

        val SHORT_SLOT = intArrayOf(0, 1, 2, 3, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1)
        val SHORT_DELTA = intArrayOf(0, 0, 0, 0, -1, 1, -2, 2, -3, 3, -1, 1, -2, 2, -3, 3)

        /** The class of each ASCII character that a UTF-8 context starts from, as the letter `A` plus the class (7.1, Lut0 / 4). */
        const val UTF8_CLASSES = "AAAAAAAAABBAABAAAAAAAAAAAAAAAAAACDEDDFDEGHDDIDJDLLLLLLLLLLIIGKHDDMNNNMNNNMNNNNNMNNNNNMNNNNNGDHDDDOPPPOPPPOPPPPPOPPPPPOPPPPPGDHDA"
    }
}
