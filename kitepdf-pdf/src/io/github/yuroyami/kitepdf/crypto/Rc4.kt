package io.github.yuroyami.kitepdf.crypto

/**
 * Pure-Kotlin RC4 stream cipher (RSA Data Security, Inc., 1987).
 *
 * Used by PDF Standard Security Handler V1 (40-bit) and V2 (40–128-bit). RC4
 * is symmetric: same routine for encrypt + decrypt. Don't use this anywhere
 * else. RC4 has well-known weaknesses; PDF kept it for back-compat.
 */
public object Rc4 {

    /** Returns the [data] XOR-ed with the RC4 keystream derived from [key]. */
    public fun process(key: ByteArray, data: ByteArray): ByteArray = ByteArray(data.size).also { State(key).process(data, it) }

    /** The keystream of [key], for data that comes in pieces. */
    internal class State(key: ByteArray) {
        /** The 256-byte permutation of the Key-Scheduling Algorithm. */
        private val s = IntArray(256) { it }
        private var i = 0
        private var j = 0

        init {
            var j = 0
            for (i in 0..255) {
                j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
                val tmp = s[i]; s[i] = s[j]; s[j] = tmp
            }
        }

        /** Pseudo-Random Generation Algorithm: XOR each byte of [data] with the keystream, into [out], which may be [data]. */
        fun process(data: ByteArray, out: ByteArray) {
            for (k in data.indices) {
                i = (i + 1) and 0xFF
                j = (j + s[i]) and 0xFF
                val tmp = s[i]; s[i] = s[j]; s[j] = tmp
                val key = s[(s[i] + s[j]) and 0xFF]
                out[k] = (data[k].toInt() xor key).toByte()
            }
        }
    }
}
