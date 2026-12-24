package io.github.yuroyami.kitepdf.core

/**
 * SHA-1 (FIPS 180-4), for what asks for it by name: the key of an obfuscated EPUB font, older PDF
 * signatures, and a UUID made from content. It is broken as a protection, so nothing new relies on
 * it for one.
 */
@KiteRawApi
public class Sha1 {
    private var h0 = 0x67452301
    private var h1 = 0xEFCDAB89.toInt()
    private var h2 = 0x98BADCFE.toInt()
    private var h3 = 0x10325476
    private var h4 = 0xC3D2E1F0.toInt()
    private val block = ByteArray(64)
    private var filled = 0
    private var total = 0L
    private val w = IntArray(80)

    /** Takes in [length] bytes of [bytes] from [offset]. */
    public fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        total += length
        var at = offset
        val end = offset + length
        if (filled > 0) {
            val n = minOf(64 - filled, length)
            bytes.copyInto(block, filled, at, at + n)
            filled += n
            at += n
            if (filled < 64) return
            process(block, 0)
            filled = 0
        }
        while (at + 64 <= end) { process(bytes, at); at += 64 }
        bytes.copyInto(block, 0, at, end)
        filled = end - at
    }

    /** The 20 bytes of the hash of everything taken in. Nothing can follow. */
    public fun digest(): ByteArray {
        val bits = total * 8
        val padding = ByteArray(if (filled < 56) 64 - filled else 128 - filled)
        padding[0] = 0x80.toByte()
        for (i in 0 until 8) padding[padding.size - 1 - i] = (bits ushr (8 * i)).toByte()
        update(padding)
        val h = intArrayOf(h0, h1, h2, h3, h4)
        return ByteArray(20) { (h[it / 4] ushr (24 - 8 * (it % 4))).toByte() }
    }

    private fun process(b: ByteArray, from: Int) {
        for (i in 0 until 16) {
            val o = from + i * 4
            w[i] = ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
        }
        for (i in 16 until 80) w[i] = (w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]).rotateLeft(1)
        var a = h0; var b1 = h1; var c = h2; var d = h3; var e = h4
        for (i in 0 until 80) {
            val f = when {
                i < 20 -> ((b1 and c) or (b1.inv() and d)) + 0x5A827999
                i < 40 -> (b1 xor c xor d) + 0x6ED9EBA1
                i < 60 -> ((b1 and c) or (b1 and d) or (c and d)) + 0x8F1BBCDC.toInt()
                else -> (b1 xor c xor d) + 0xCA62C1D6.toInt()
            }
            val t = a.rotateLeft(5) + f + e + w[i]
            e = d; d = c; c = b1.rotateLeft(30); b1 = a; a = t
        }
        h0 += a; h1 += b1; h2 += c; h3 += d; h4 += e
    }

    @KiteRawApi
    public companion object {
        /** The hash of [bytes]. */
        public fun hash(bytes: ByteArray): ByteArray = Sha1().apply { update(bytes) }.digest()
    }
}
