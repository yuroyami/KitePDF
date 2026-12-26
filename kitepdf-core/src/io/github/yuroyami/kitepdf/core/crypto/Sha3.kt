package io.github.yuroyami.kitepdf.core.crypto

/** SHA-3 and SHAKE256 (FIPS 202), which PDF 2.0 signatures may digest with (ISO/TS 32001). */
internal object Sha3 {

    fun hash256(input: ByteArray): ByteArray = sponge(input, rate = 136, suffix = 0x06, length = 32)

    fun hash384(input: ByteArray): ByteArray = sponge(input, rate = 104, suffix = 0x06, length = 48)

    fun hash512(input: ByteArray): ByteArray = sponge(input, rate = 72, suffix = 0x06, length = 64)

    /** The first [length] bytes of SHAKE256, whose output has no end of its own. */
    fun shake256(input: ByteArray, length: Int): ByteArray = sponge(input, rate = 136, suffix = 0x1F, length = length)

    /**
     * The sponge of FIPS 202, section 4: the input goes into the first [rate] bytes of the state a
     * block at a time, and the output comes out of them. [suffix] is the domain's bits with the
     * first bit of the padding, as its appendix B.2 gives them for whole bytes.
     */
    private fun sponge(input: ByteArray, rate: Int, suffix: Int, length: Int): ByteArray {
        val state = LongArray(25)
        fun xor(at: Int, value: Int) { state[at / 8] = state[at / 8] xor ((value and 0xFF).toLong() shl (8 * (at % 8))) }
        var start = 0
        while (input.size - start >= rate) {
            for (i in 0 until rate) xor(i, input[start + i].toInt())
            permute(state)
            start += rate
        }
        for (i in 0 until input.size - start) xor(i, input[start + i].toInt())
        xor(input.size - start, suffix)
        xor(rate - 1, 0x80)
        permute(state)
        val out = ByteArray(length)
        for (i in 0 until length) {
            val at = i % rate
            if (i > 0 && at == 0) permute(state)
            out[i] = (state[at / 8] ushr (8 * (at % 8))).toByte()
        }
        return out
    }

    /** Keccak-f[1600], FIPS 202, 3.3: 24 rounds over 5 by 5 lanes, lane (x, y) at x + 5y. */
    private fun permute(a: LongArray) {
        val c = LongArray(5)
        val b = LongArray(25)
        for (constant in ROUND_CONSTANTS) {
            for (x in 0 until 5) c[x] = a[x] xor a[x + 5] xor a[x + 10] xor a[x + 15] xor a[x + 20]
            for (x in 0 until 5) {
                val d = c[(x + 4) % 5] xor c[(x + 1) % 5].rotateLeft(1)
                for (y in 0 until 25 step 5) a[x + y] = a[x + y] xor d
            }
            for (x in 0 until 5) for (y in 0 until 5) b[y + 5 * ((2 * x + 3 * y) % 5)] = a[x + 5 * y].rotateLeft(ROTATIONS[x + 5 * y])
            for (y in 0 until 25 step 5) for (x in 0 until 5) a[x + y] = b[x + y] xor (b[(x + 1) % 5 + y].inv() and b[(x + 2) % 5 + y])
            a[0] = a[0] xor constant
        }
    }

    private val ROTATIONS = intArrayOf(
        0, 1, 62, 28, 27,
        36, 44, 6, 55, 20,
        3, 10, 43, 25, 39,
        41, 45, 15, 21, 8,
        18, 2, 61, 56, 14,
    )

    private val ROUND_CONSTANTS = longArrayOf(
        0x0000000000000001L, 0x0000000000008082L, 0x800000000000808AuL.toLong(), 0x8000000080008000uL.toLong(),
        0x000000000000808BL, 0x0000000080000001L, 0x8000000080008081uL.toLong(), 0x8000000000008009uL.toLong(),
        0x000000000000008AL, 0x0000000000000088L, 0x0000000080008009L, 0x000000008000000AL,
        0x000000008000808BL, 0x800000000000008BuL.toLong(), 0x8000000000008089uL.toLong(), 0x8000000000008003uL.toLong(),
        0x8000000000008002uL.toLong(), 0x8000000000000080uL.toLong(), 0x000000000000800AL, 0x800000008000000AuL.toLong(),
        0x8000000080008081uL.toLong(), 0x8000000000008080uL.toLong(), 0x0000000080000001L, 0x8000000080008008uL.toLong(),
    )
}
