package io.github.yuroyami.kitepdf.core.crypto

import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteSignatureMethod
import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalForm
import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalizer
import io.github.yuroyami.kitepdf.core.xml.XmlInfoset
import io.github.yuroyami.kitepdf.core.xml.XmlWriter
import kotlin.io.encoding.Base64

/**
 * An XML signature that waits for its value. [signedBytes] go to the caller's key, and [embed]
 * takes the value back and gives the finished document.
 *
 * The signature covers its [objects], and an object covers files through a `Manifest`. [around] puts
 * the `Signature` element into its document. Everything is canonicalized in that document, so the
 * namespaces that the signature inherits there count as a checker sees them.
 */
@KiteRawApi
public class XmlSignatureDraft(
    private val method: KiteSignatureMethod,
    /** The certificate of the signer first, then those of its issuers, in DER. */
    private val certificates: List<ByteArray>,
    /** The `Id` of the signature, which no other element of the document has. */
    private val id: String,
    /** The canonical form of `SignedInfo`. */
    private val form: XmlCanonicalForm,
    /** The canonical form that each reference to an object names, or null for a reference without transforms, which means Canonical XML 1.0. */
    private val objectForm: XmlCanonicalForm?,
    private val objects: List<SignedObject>,
    private val around: (signature: String) -> String,
) {
    /** An `Object` with the content [markup], which stands in the namespace of XML signatures, and the [type] that the reference to it states. */
    @KiteRawApi
    public class SignedObject(public val id: String, public val type: String?, public val markup: String)

    private val signer: X509
    private val digests: List<String>

    /** The bytes to sign: the canonical form of `SignedInfo`. */
    public val signedBytes: ByteArray

    init {
        require(certificates.isNotEmpty()) { "a signature needs the certificate of its signer" }
        signer = requireNotNull(X509.parse(certificates[0])) { "the first certificate does not read as an X.509 certificate in DER" }
        certificates.drop(1).forEachIndexed { i, der -> requireNotNull(X509.parse(der)) { "certificate ${i + 1} does not read as an X.509 certificate in DER" } }
        require(XmlSignatureMethods.fits(method.uri, signer.key)) { "the key of ${signer.commonName} cannot sign with $method" }
        val empty = XmlInfoset.parse(document(objects.map { "" }, ""))
        val signature = signatureIn(empty)
        digests = objects.map { o ->
            val element = signature.elements(XmlSignature.NAMESPACE, "Object").first { it.attribute("Id") == o.id }
            digest(method, XmlCanonicalizer.canonicalizeElement(empty, element, objectForm ?: XmlCanonicalForm.Xml10, comments = false))
        }
        val filled = XmlInfoset.parse(document(digests, ""))
        signedBytes = XmlCanonicalizer.canonicalizeElement(filled, signatureIn(filled).elements[0], form)
    }

    /**
     * The document with [value], the signature of [signedBytes] by the key of the first certificate.
     * An ECDSA value may be the ASN.1 form that most libraries give, or r and s one after the other.
     */
    public fun embed(value: ByteArray): ByteArray {
        val plain = listOfNotNull(value, fromAsn1(value)).firstOrNull { XmlSignatureMethods.verify(method.uri, signer, signedBytes, it) }
        requireNotNull(plain) { "the value is no $method signature of the signed bytes by the key of ${signer.commonName}" }
        return document(digests, Base64.encode(plain)).encodeToByteArray()
    }

    private fun signatureIn(document: XmlInfoset): XmlInfoset.Element =
        document.root.descendants().single { it.isNamed(XmlSignature.NAMESPACE, "Signature") && it.attribute("Id") == id }

    /** The r and s of an ASN.1 ECDSA value [value] (RFC 3279, 2.2.3) as XML Signature 1.1, 6.4.3 writes them, or null. */
    private fun fromAsn1(value: ByteArray): ByteArray? {
        val key = signer.key as? PublicKey.EcKey ?: return null
        val pair = Asn1.read(value, 0)?.takeIf { it.tag == Asn1.SEQUENCE }?.children ?: return null
        val size = (key.curve.n.bitLength + 7) / 8
        val r = pair.getOrNull(0)?.integer()?.toBytes(size) ?: return null
        val s = pair.getOrNull(1)?.integer()?.toBytes(size) ?: return null
        return r + s
    }

    private fun document(digests: List<String>, value: String): String {
        val x = XmlWriter()
        x.start("Signature", "xmlns" to XmlSignature.NAMESPACE, "Id" to id)
        x.start("SignedInfo")
        x.empty("CanonicalizationMethod", "Algorithm" to form.uri)
        x.empty("SignatureMethod", "Algorithm" to method.uri)
        objects.forEachIndexed { i, o ->
            x.start("Reference", "URI" to "#${o.id}", "Type" to o.type)
            if (objectForm != null) x.start("Transforms").empty("Transform", "Algorithm" to objectForm.uri).end()
            x.empty("DigestMethod", "Algorithm" to method.digestUri)
            x.element("DigestValue", digests[i])
            x.end()
        }
        x.end()
        x.element("SignatureValue", value)
        x.start("KeyInfo").start("X509Data")
        for (certificate in certificates) x.element("X509Certificate", Base64.encode(certificate))
        x.end().end()
        for (o in objects) x.start("Object", "Id" to o.id).raw(o.markup).end()
        x.end()
        return around(x.toString())
    }

    @KiteRawApi
    public companion object {
        /** The method that suits the key of the first of [certificates]: SHA-256, or the hash as long as the elliptic curve. */
        public fun methodFor(certificates: List<ByteArray>): KiteSignatureMethod {
            val signer = X509.parse(requireNotNull(certificates.firstOrNull()) { "a signature needs the certificate of its signer" })
            requireNotNull(signer) { "the first certificate does not read as an X.509 certificate in DER" }
            return when (val key = signer.key) {
                is PublicKey.RsaKey -> KiteSignatureMethod.RsaSha256
                is PublicKey.EcKey -> when (key.curve) {
                    EcCurve.P384 -> KiteSignatureMethod.EcdsaSha384
                    EcCurve.P521 -> KiteSignatureMethod.EcdsaSha512
                    else -> KiteSignatureMethod.EcdsaSha256
                }
                is PublicKey.EdKey, null -> throw IllegalArgumentException("the key of ${signer.commonName} is of a kind that KitePDF does not sign with")
            }
        }

        /** The digest of [bytes] as a reference of a signature by [method] writes it. */
        public fun digest(method: KiteSignatureMethod, bytes: ByteArray): String =
            Base64.encode(XmlSignatureMethods.digest(method.digestUri).digest(bytes))

        /** The identifier of the digest of [method]. */
        public fun digestAlgorithm(method: KiteSignatureMethod): String = method.digestUri
    }
}
