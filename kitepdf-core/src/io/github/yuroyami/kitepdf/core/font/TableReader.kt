package io.github.yuroyami.kitepdf.core.font

/**
 * A big-endian cursor over one layout table of a font. A read past the end throws on every platform:
 * the parsers count on it to stop at a damaged count, and Kotlin/JS reads 0 there without an error.
 */
internal class TableReader(private val b: ByteArray) {
    private var p = 0

    fun seek(o: Int) { p = o }

    fun u16(): Int {
        val at = take(2)
        return ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
    }

    fun s16(): Int = u16().toShort().toInt()

    fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()

    private fun take(n: Int): Int {
        val at = p
        if (at < 0 || at > b.size - n) throw IndexOutOfBoundsException("offset $at of a table of ${b.size} bytes")
        p = at + n
        return at
    }
}
