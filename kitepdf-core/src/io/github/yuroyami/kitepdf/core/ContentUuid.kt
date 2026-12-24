package io.github.yuroyami.kitepdf.core

/**
 * A UUID made from [parts] (RFC 9562, 5.5, a name-based one), such as
 * `9f2c5b1e-0d4a-5c3b-8e57-1c2d3e4f5a6b`. The same parts give the same one, so a format that asks
 * for an identifier gets it and the same document still gives the same file.
 */
@KiteRawApi
public fun contentUuid(vararg parts: ByteArray): String {
    val sha = Sha1()
    sha.update(NAMESPACE)
    for (part in parts) {
        // The length first, so that moving a byte from one part to the next gives another UUID.
        val length = ByteArray(4) { (part.size ushr (24 - 8 * it)).toByte() }
        sha.update(length)
        sha.update(part)
    }
    val b = sha.digest().copyOf(16)
    b[6] = ((b[6].toInt() and 0x0F) or 0x50).toByte()
    b[8] = ((b[8].toInt() and 0x3F) or 0x80).toByte()
    return buildString(36) {
        for (i in b.indices) {
            if (i == 4 || i == 6 || i == 8 || i == 10) append('-')
            val v = b[i].toInt() and 0xFF
            append("0123456789abcdef"[v shr 4]).append("0123456789abcdef"[v and 15])
        }
    }
}

/** The namespace of the UUIDs that KitePDF makes, itself a random one. */
private val NAMESPACE = byteArrayOf(0x3D, 0x77, 0x1A, 0x5C, 0x42, 0x0E, 0x4B, 0x69, 0x91.toByte(), 0x4B, 0x69, 0x74, 0x65, 0x50, 0x44, 0x46)
