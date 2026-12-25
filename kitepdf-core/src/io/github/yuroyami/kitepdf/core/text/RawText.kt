package io.github.yuroyami.kitepdf.core.text

/**
 * Text whose encoding nobody knows, kept so that every byte can be written back: ASCII reads as
 * itself, and a byte above it stands as one of the lone surrogates U+DC80 to U+DCFF, which no
 * well-formed text holds. The markup characters are ASCII in every encoding that a file on the web
 * may have but UTF-16, so tags and attributes read right without the encoding.
 */
internal object RawText {

    /** [bytes] from [from] on. */
    fun of(bytes: ByteArray, from: Int = 0): String {
        val chars = CharArray(bytes.size - from) { i -> bytes[from + i].toInt().let { if (it >= 0) it.toChar() else (BASE + (it and 0xFF)).toChar() } }
        return chars.concatToString()
    }

    /** Whether the character of [s] at [i] stands for a byte. The second half of a surrogate pair does not. */
    fun isByte(s: CharSequence, i: Int): Boolean = s[i] in FIRST..LAST && (i == 0 || !s[i - 1].isHighSurrogate())

    fun byteOf(c: Char): Byte = (c.code - BASE).toByte()

    /** [s] to show to somebody: a run of bytes that is UTF-8 as UTF-8, and any other byte as Windows-1252. */
    fun readable(s: String): String {
        val first = s.indices.firstOrNull { isByte(s, it) } ?: return s
        val out = StringBuilder(s.length).append(s, 0, first)
        var i = first
        while (i < s.length) {
            if (!isByte(s, i)) { out.append(s[i++]); continue }
            var end = i
            while (end < s.length && s[end] in FIRST..LAST) end++
            val run = ByteArray(end - i) { byteOf(s[i + it]) }
            var k = 0
            while (k < run.size) {
                val length = TextEncoding.utf8Length(run, k)
                if (length > 0) out.append(run.decodeToString(k, k + length))
                else (run[k].toInt() and 0xFF).let { out.append(if (it < 0xA0) TextEncoding.CP1252_HIGH[it - 0x80] else it.toChar()) }
                k += maxOf(length, 1)
            }
            i = end
        }
        return out.toString()
    }

    private const val BASE = 0xDC00
    private val FIRST = (BASE + 0x80).toChar()
    private val LAST = (BASE + 0xFF).toChar()
}
