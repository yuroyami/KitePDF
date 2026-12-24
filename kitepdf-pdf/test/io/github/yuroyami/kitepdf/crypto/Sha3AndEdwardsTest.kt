package io.github.yuroyami.kitepdf.crypto

import io.github.yuroyami.kitepdf.crypto.sig.EdCurve
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The example values of FIPS 202 and the test vectors of RFC 8032, 7.1 and 7.4 (#1283). */
class Sha3AndEdwardsTest {

    private fun ByteArray.hex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    /** The empty message, "abc", and 1600 bits of A3, which take more than one block of each hash. */
    @Test
    fun the_hashes_give_the_standard_values() {
        val input0 = ByteArray(0)
        assertEquals("a7ffc6f8bf1ed76651c14756a061d662f580ff4de43b49fa82d80a4b80f8434a", Sha3.hash256(input0).hex())
        assertEquals("0c63a75b845e4f7d01107d852e4c2485c51a50aaaa94fc61995e71bbee983a2ac3713831264adb47fb6bd1e058d5f004", Sha3.hash384(input0).hex())
        assertEquals("a69f73cca23a9ac5c8b567dc185a756e97c982164fe25859e0d1dcc1475c80a615b2123af1f5f94c11e3e9402c3ac558f500199d95b6d3e301758586281dcd26", Sha3.hash512(input0).hex())
        assertEquals("46b9dd2b0ba88d13233b3feb743eeb243fcd52ea62b81b82b50c27646ed5762fd75dc4ddd8c0f200cb05019d67b592f6fc821c49479ab48640292eacb3b7c4be", Sha3.shake256(input0, 64).hex())
        assertEquals("d14a028c2a3a2bc9476102bb288234c415a2b01f828ea62ac5b3e42f", Sha256.hash224(input0).hex())
        val input1 = "abc".encodeToByteArray()
        assertEquals("3a985da74fe225b2045c172d6bd390bd855f086e3e9d525b46bfe24511431532", Sha3.hash256(input1).hex())
        assertEquals("ec01498288516fc926459f58e2c6ad8df9b473cb0fc08c2596da7cf0e49be4b298d88cea927ac7f539f1edf228376d25", Sha3.hash384(input1).hex())
        assertEquals("b751850b1a57168a5693cd924b6b096e08f621827444f70d884f5d0240d2712e10e116e9192af3c91a7ec57647e3934057340b4cf408d5a56592f8274eec53f0", Sha3.hash512(input1).hex())
        assertEquals("483366601360a8771c6863080cc4114d8db44530f8f1e1ee4f94ea37e78b5739d5a15bef186a5386c75744c0527e1faa9f8726e462a12a4feb06bd8801e751e4", Sha3.shake256(input1, 64).hex())
        assertEquals("23097d223405d8228642a477bda255b32aadbce4bda0b3f7e36c9da7", Sha256.hash224(input1).hex())
        val input2 = ByteArray(200) { 0xA3.toByte() }
        assertEquals("79f38adec5c20307a98ef76e8324afbfd46cfd81b22e3973c65fa1bd9de31787", Sha3.hash256(input2).hex())
        assertEquals("1881de2ca7e41ef95dc4732b8f5f002b189cc1e42b74168ed1732649ce1dbcdd76197a31fd55ee989f2d7050dd473e8f", Sha3.hash384(input2).hex())
        assertEquals("e76dfad22084a8b1467fcf2ffa58361bec7628edf5f3fdc0e4805dc48caeeca81b7c13c30adf52a3659584739a2df46be589c51ca1a4a8416df6545a1ce8ba00", Sha3.hash512(input2).hex())
        assertEquals("cd8a920ed141aa0407a22d59288652e9d9f1a7ee0c1e7c1ca699424da84a904d2d700caae7396ece96604440577da4f3aa22aeb8857f961c4cd8e06f0ae6610b", Sha3.shake256(input2, 64).hex())
        assertEquals("5232de71f65951bcd3d6dd18b73e6f12ebb5702de4c738446222217a", Sha256.hash224(input2).hex())
    }

    @Test
    fun shake_goes_on_past_its_first_block() {
        assertEquals("ff96390bf9a66d1368b208e21f7c10d0", Sha3.shake256(ByteArray(0), 300).copyOfRange(284, 300).hex())
    }

    private class Vector(val oid: String, val key: String, val message: String, val signature: String)

    private val vectors = listOf(
        Vector("1.3.101.112", "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", "",
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
                "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b"),
        Vector("1.3.101.112", "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c", "72",
            "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da" +
                "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00"),
        Vector("1.3.101.112", "fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025", "af82",
            "6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac" +
                "18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a"),
        Vector("1.3.101.113", "5fd7449b59b461fd2ce787ec616ad46a1da1342485a70e1f8a0ea75d80e96778edf124769b46c7061bd6783df1e50f6cd1fa1abeafe8256180", "",
            "533a37f6bbe457251f023c0d88f976ae2dfb504a843e34d2074fd823d41a591f2b233f034f628281f2fd7a22ddd47d7828c59bd0a21bfd3980" +
                "ff0d2028d4b18a9df63e006c5d1c2d345b925d8dc00b4104852db99ac5c7cdda8530a113a0f4dbb61149f05a7363268c71d95808ff2e652600"),
        Vector("1.3.101.113", "43ba28f430cdff456ae531545f7ecd0ac834a55d9358c0372bfa0c6c6798c0866aea01eb00742802b8438ea4cb82169c235160627b4c3a9480", "03",
            "26b8f91727bd62897af15e41eb43c377efb9c610d48f2335cb0bd0087810f4352541b143c4b981b7e18f62de8ccdf633fc1bf037ab7cd77980" +
                "5e0dbcc0aae1cbcee1afb2e027df36bc04dcecbf154336c19f0af7e0a6472905e799f1953d2a0ff3348ab21aa4adafd1d234441cf807c03a00"),
    )

    @Test
    fun the_vectors_of_rfc_8032_verify_and_a_changed_byte_does_not() {
        for (v in vectors) {
            val curve = assertNotNull(EdCurve.byOid(v.oid))
            val key = bytes(v.key)
            val message = bytes(v.message)
            val signature = bytes(v.signature)
            assertTrue(curve.verify(key, message, signature), v.key)
            assertFalse(curve.verify(key, message + 1, signature), "another message")
            for (at in listOf(0, signature.size / 2 - 2, signature.size / 2, signature.size - 2)) {
                val changed = signature.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
                assertFalse(curve.verify(key, message, changed), "byte $at of the signature")
            }
            assertFalse(curve.verify(key, message, signature.copyOf(signature.size - 1)), "a short signature")
            assertFalse(curve.verify(ByteArray(key.size) { -1 }, message, signature), "a key that is no point")
        }
    }
}
