package io.github.yuroyami.kitepdf

import io.github.yuroyami.archivekodec.base.ArchiveKodecImplementationApi
import io.github.yuroyami.archivekodec.crypto.AesKey
import io.github.yuroyami.archivekodec.crypto.CryptoProvider
import io.github.yuroyami.archivekodec.crypto.builtin.BuiltInCryptoProvider
import io.github.yuroyami.archivekodec.crypto.builtin.KotlinCryptoProvider
import io.github.yuroyami.kitepdf.crypto.Aes
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The AES that [KitePDF.crypto] gives (#1447): the vectors of the standard with each provider, and an app's own provider. */
class AesProviderTest {

    @AfterTest
    fun tearDown() {
        KitePDF.crypto = BuiltInCryptoProvider
    }

    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** NIST SP 800-38A, F.2.1 and F.2.5: the first two blocks of CBC with a key of 128 and of 256 bits. */
    @Test
    fun the_vectors_of_nist_pass_with_every_provider() {
        val iv = bytes("000102030405060708090a0b0c0d0e0f")
        val plain = bytes("6bc1bee22e409f96e93d7e117393172aae2d8a571e03ac9c9eb76fac45af8e51")
        val vectors = listOf(
            bytes("2b7e151628aed2a6abf7158809cf4f3c") to bytes("7649abac8119b246cee98e9b12e9197d5086cb9b507219ee95db113a917678b2"),
            bytes("603deb1015ca71be2b73aef0857d77811f352c073b6108d72d9810a30914dff4") to
                bytes("f58c4c04d6e5f1ba779eabfb5f7bfbd69cfc4e967edb808d679f777bc6702c7d"),
        )
        for (provider in listOf(BuiltInCryptoProvider, KotlinCryptoProvider)) {
            KitePDF.crypto = provider
            for ((key, cipher) in vectors) {
                assertContentEquals(cipher, Aes.encryptCbcNoPadding(key, iv, plain))
                assertContentEquals(iv + cipher, Aes.encryptCbc(key, iv, plain).copyOf(48))
                assertContentEquals(plain, Aes.decryptCbc(key, iv + cipher, removePadding = false))
                // The last byte, 0x51, counts no padding, so the text keeps it.
                assertContentEquals(plain, Aes.decryptCbc(key, iv + cipher))
                assertContentEquals(plain, Aes.decryptCbc(key, Aes.encryptCbc(key, iv, plain)))
            }
        }
        assertContentEquals(bytes("000102030405060708090a0b0c0d0e0f"), iv, "the caller's IV does not change")
    }

    @Test
    @OptIn(ArchiveKodecImplementationApi::class)
    fun an_app_gives_its_own_provider() {
        var keys = 0
        KitePDF.crypto = object : CryptoProvider by KotlinCryptoProvider {
            override fun aes(key: ByteArray): AesKey {
                keys++
                return KotlinCryptoProvider.aes(key)
            }
        }
        val locked = PdfDocument.open(TestPdf.onePage("BT (Hello) Tj ET")).edit().apply { encrypt("user", "owner", random = Random(4)) }.saveRewritten()
        assertTrue(keys > 0)
        val written = keys
        val doc = PdfDocument.open(locked, "user")
        assertEquals("BT (Hello) Tj ET", doc.pages[0].contentBytes.decodeToString().trim())
        assertTrue(keys > written)

        // Another provider reads the same file.
        KitePDF.crypto = BuiltInCryptoProvider
        assertEquals("BT (Hello) Tj ET", PdfDocument.open(locked, "user").pages[0].contentBytes.decodeToString().trim())
    }
}
