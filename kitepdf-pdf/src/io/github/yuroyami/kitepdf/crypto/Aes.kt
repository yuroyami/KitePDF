package io.github.yuroyami.kitepdf.crypto

import io.github.yuroyami.archivekodec.crypto.AesKey
import io.github.yuroyami.kitepdf.KitePDF

/**
 * AES (FIPS 197) with keys of 128 and 256 bits, as the Standard Security Handler of a PDF uses it
 * (ISO 32000-2, 7.6.3): CBC with the IV in the first 16 bytes of the data, and single blocks for the
 * `/Perms` entry.
 *
 * [KitePDF.crypto] does the ciphering: the AES of the platform on the JVM and Android, and Kotlin code
 * elsewhere (#1447).
 */
public object Aes {

    /** Decrypt CBC-mode ciphertext. The first 16 bytes are the IV. */
    public fun decryptCbc(key: ByteArray, ciphertext: ByteArray, removePadding: Boolean = true): ByteArray {
        requireKey(key)
        // A malformed / empty encrypted string (e.g. the literal `()`) must not
        // throw and null out the whole containing object. Fewer than one block
        // holds no text: return empty rather than raising IllegalArgumentException.
        if (ciphertext.size < 16) return ByteArray(0)
        // The bytes after the last whole block decrypt to nothing, so they are dropped, as MuPDF,
        // Poppler and PDFium drop them. A writer that counts the line end before "endstream" in
        // /Length leaves one, and it lost the whole stream (#1146).
        val out = ciphertext.copyOfRange(16, ciphertext.size - ciphertext.size % 16)
        withKey(key) { it.decryptCbc(ciphertext.copyOf(16), out, 0, out.size) }
        return if (removePadding) stripPkcs7(out) else out
    }

    /** Decrypt one ECB block (used for the key-string encryption in V4). */
    public fun decryptEcb(key: ByteArray, block: ByteArray): ByteArray {
        requireKey(key)
        require(block.size == 16) { "AES ECB block must be 16 bytes" }
        // One CBC block with an IV of zeros is the block on its own.
        return block.copyOf().also { out -> withKey(key) { it.decryptCbc(ByteArray(16), out, 0, 16) } }
    }

    /** Encrypt one ECB block (used for the V5 /Perms entry, Algorithm 10). */
    public fun encryptEcb(key: ByteArray, block: ByteArray): ByteArray {
        requireKey(key)
        require(block.size == 16) { "AES ECB block must be 16 bytes" }
        return block.copyOf().also { out -> withKey(key) { it.encryptBlocks(out, 0, 16) } }
    }

    /** Encrypt CBC-mode plaintext, prepending the IV. PKCS#7 padding. */
    public fun encryptCbc(key: ByteArray, iv: ByteArray, plaintext: ByteArray): ByteArray {
        requireKey(key)
        require(iv.size == 16) { "AES IV must be 16 bytes" }
        val padding = 16 - plaintext.size % 16
        val out = ByteArray(16 + plaintext.size + padding)
        iv.copyInto(out)
        plaintext.copyInto(out, 16)
        out.fill(padding.toByte(), out.size - padding)
        withKey(key) { it.encryptCbc(iv.copyOf(), out, 16, out.size - 16) }
        return out
    }

    /**
     * Encrypt CBC-mode plaintext with NO padding and NO IV-prepend. The output
     * is exactly the same length as the input, which must already be a multiple
     * of 16 bytes. Used by the R6 Algorithm 2.B hardening loop, which encrypts a
     * length-multiple-of-16 buffer and inspects the raw ciphertext.
     */
    public fun encryptCbcNoPadding(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        requireKey(key)
        require(iv.size == 16) { "AES IV must be 16 bytes" }
        require(data.size % 16 == 0) { "data must be a multiple of 16 bytes (got ${data.size})" }
        return data.copyOf().also { out -> withKey(key) { it.encryptCbc(iv.copyOf(), out, 0, out.size) } }
    }

    private fun requireKey(key: ByteArray) = require(key.size == 16 || key.size == 32) { "AES key must be 16 or 32 bytes" }

    private inline fun withKey(key: ByteArray, block: (AesKey) -> Unit) = KitePDF.crypto.aes(key).use(block)

    /** The bytes of padding at the end of [data] that its last byte counts, or 0 when that byte is no such count. */
    internal fun paddingOf(data: ByteArray, end: Int = data.size): Int {
        val pad = if (end == 0) 0 else data[end - 1].toInt() and 0xFF
        return if (pad in 1..16 && end >= pad) pad else 0
    }

    private fun stripPkcs7(data: ByteArray): ByteArray = paddingOf(data).let { if (it == 0) data else data.copyOf(data.size - it) }
}
