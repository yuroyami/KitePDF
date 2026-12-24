package io.github.yuroyami.kitepdf.difftest

import io.github.yuroyami.kitepdf.core.KiteSignatureMethod
import io.github.yuroyami.kitepdf.core.crypto.Asn1
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec

/** A key with its certificate, valid from 2025 to 2035, for the tests that sign documents (#1391). */
class TestSigner private constructor(val name: String, private val keys: KeyPair, private val issuer: TestSigner?, isIssuer: Boolean) {
    /** The certificate in DER. */
    val certificate: ByteArray

    /** The certificate and those of the issuers, the root last. */
    val chain: List<ByteArray> get() = listOf(certificate) + issuer?.chain.orEmpty()

    init {
        val by = issuer ?: this
        val ec = by.keys.private.algorithm == "EC"
        val algorithm = if (ec) seq(Asn1.oid("1.2.840.10045.4.3.2")) else seq(Asn1.oid("1.2.840.113549.1.1.11"), byteArrayOf(0x05, 0x00))
        val yes = Asn1.encode(0x01, byteArrayOf(-1))
        val constraints = seq(Asn1.oid("2.5.29.19"), yes, Asn1.encode(0x04, if (isIssuer) seq(yes) else seq()))
        val body = seq(
            Asn1.encode(0xA0, int(2)), int(if (isIssuer) 1 else 7), algorithm, nameOf(by.name),
            seq(Asn1.encode(0x17, "250101000000Z".encodeToByteArray()), Asn1.encode(0x17, "350101000000Z".encodeToByteArray())),
            nameOf(name), keys.public.encoded, Asn1.encode(0xA3, seq(constraints)),
        )
        val value = Signature.getInstance(if (ec) "SHA256withECDSA" else "SHA256withRSA").run { initSign(by.keys.private); update(body); sign() }
        certificate = seq(body, algorithm, Asn1.encode(0x03, byteArrayOf(0) + value))
    }

    /** The signature of [data] by [method], as `java.security` gives it. */
    fun sign(method: KiteSignatureMethod, data: ByteArray): ByteArray {
        val bits = method.name.takeLast(3)
        val signature = when {
            "Pss" in method.name -> Signature.getInstance("RSASSA-PSS").apply { setParameter(PSSParameterSpec("SHA-$bits", "MGF1", MGF1ParameterSpec("SHA-$bits"), bits.toInt() / 8, 1)) }
            else -> Signature.getInstance("SHA$bits" + if ("Ecdsa" in method.name) "withECDSA" else "withRSA")
        }
        return signature.run { initSign(keys.private); update(data); sign() }
    }

    companion object {
        fun rsa(name: String, issuer: TestSigner? = null, isIssuer: Boolean = false): TestSigner =
            TestSigner(name, KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair(), issuer, isIssuer)

        fun ec(name: String, curve: String = "secp256r1", issuer: TestSigner? = null): TestSigner =
            TestSigner(name, KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair(), issuer, false)

        private fun seq(vararg parts: ByteArray): ByteArray = Asn1.sequence(*parts)
        private fun int(v: Long): ByteArray = Asn1.encode(0x02, BigInteger.valueOf(v).toByteArray())
        private fun nameOf(cn: String): ByteArray = seq(Asn1.encode(0x31, seq(Asn1.oid("2.5.4.3"), Asn1.encode(0x0C, cn.encodeToByteArray()))))
    }
}
