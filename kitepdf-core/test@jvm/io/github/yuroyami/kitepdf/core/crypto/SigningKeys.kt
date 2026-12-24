package io.github.yuroyami.kitepdf.core.crypto

import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec

/** Keys of the JDK, DER by hand and X.509 certificates, for the tests of the checks in this module. */
internal object SigningKeys {
    const val SHA256 = "2.16.840.1.101.3.4.2.1"
    const val SHA384 = "2.16.840.1.101.3.4.2.2"

    /** A PSS parameter set with SHA-256 throughout and a salt of 32 bytes. */
    val PSS_SHA256 = PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1)

    val NULL: ByteArray = byteArrayOf(0x05, 0x00)

    fun rsaKeys(bits: Int = 2048): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(bits) }.generateKeyPair()

    fun ecKeys(curve: String = "secp256r1"): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair()

    fun seq(vararg parts: ByteArray): ByteArray = Asn1.sequence(*parts)

    fun octets(b: ByteArray): ByteArray = Asn1.encode(0x04, b)

    fun algorithm(oid: String, vararg params: ByteArray): ByteArray = seq(Asn1.oid(oid), *params)

    private fun int(v: Long): ByteArray = Asn1.encode(0x02, BigInteger.valueOf(v).toByteArray())

    private fun name(cn: String): ByteArray =
        seq(Asn1.encode(0x31, seq(Asn1.oid("2.5.4.3"), Asn1.encode(0x0C, cn.encodeToByteArray()))))

    /**
     * A v3 certificate in DER for [keys], named [cn] and valid from 2025 to 2035, that [issuer], a
     * name and its keys, signs. Without one it signs itself.
     */
    fun certificate(cn: String, keys: KeyPair, issuer: Pair<String, KeyPair>? = null, ca: Boolean = false, serial: Long = 7): ByteArray {
        val signer = issuer?.second ?: keys
        val ec = signer.private.algorithm == "EC"
        val algorithm = if (ec) algorithm("1.2.840.10045.4.3.2") else algorithm("1.2.840.113549.1.1.11", NULL)
        val constraints = seq(Asn1.oid("2.5.29.19"), Asn1.encode(0x01, byteArrayOf(-1)), octets(if (ca) seq(Asn1.encode(0x01, byteArrayOf(-1))) else seq()))
        val tbs = seq(
            Asn1.encode(0xA0, int(2)), int(serial), algorithm, name(issuer?.first ?: cn),
            seq(Asn1.encode(0x17, "250101000000Z".encodeToByteArray()), Asn1.encode(0x17, "350101000000Z".encodeToByteArray())),
            name(cn), keys.public.encoded, Asn1.encode(0xA3, seq(constraints)),
        )
        val signature = Signature.getInstance(if (ec) "SHA256withECDSA" else "SHA256withRSA").run { initSign(signer.private); update(tbs); sign() }
        return seq(tbs, algorithm, Asn1.encode(0x03, byteArrayOf(0) + signature))
    }
}
