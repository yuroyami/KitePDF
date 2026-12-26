package io.github.yuroyami.kitepdf.core.crypto

import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteSignatureStatus
import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalForm
import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalizer
import io.github.yuroyami.kitepdf.core.xml.XmlInfoset
import io.github.yuroyami.kitepdf.core.xml.XmlInfosetException
import kotlin.io.encoding.Base64

/** Why a signature, or one reference of it, cannot be checked to a good end. */
@KiteRawApi
public class XmlSignatureException(public val status: KiteSignatureStatus, message: String) : Exception(message)

/** What the URI of a reference leads to in the package around a signature. */
@KiteRawApi
public sealed class XmlSignedContent {
    /**
     * The file or part [name], which results name, with the [bytes] that the signature is over.
     * [isSignature] says that it is the document that holds the signature itself, and [problem] what
     * about it is no longer as it was signed although its bytes may be, or null.
     */
    @KiteRawApi
    public class Found(public val name: String, public val isSignature: Boolean = false, public val problem: String? = null, public val bytes: () -> ByteArray?) : XmlSignedContent()

    /** Nothing: [name] was in the package when the signature was made, and is gone. */
    @KiteRawApi
    public class Missing(public val name: String) : XmlSignedContent()
}

/**
 * The package around a signature, as its references see it. KitePDF fetches nothing, so [resolve]
 * answers only for what the package holds, and throws an [XmlSignatureException] for anything else.
 */
@KiteRawApi
public interface XmlSignatureSource {
    /** What [uri] leads to. It is never a reference into the document of the signature. */
    public fun resolve(uri: String): XmlSignedContent

    /** The output of a [transform] of the package's own over the [bytes] of [content], or null when the package has none of that name. */
    public fun transform(transform: XmlInfoset.Element, content: XmlSignedContent.Found, bytes: ByteArray): ByteArray? = null
}

/** One reference of a signature, once it is checked: what it covers, and whether that is as it was. */
@KiteRawApi
public class XmlSignatureReference internal constructor(
    /** The URI as it is written. */
    public val uri: String,
    /** The `Type` attribute, or null. */
    public val type: String?,
    /** The `Transform` elements, in order. */
    public val transforms: List<XmlInfoset.Element>,
    /** The file or part that it leads to, or null for an element of the signature's own document. */
    public val name: String?,
    /** The element of the signature's own document that it covers whole, or null. */
    public val element: XmlInfoset.Element?,
    /** The manifest that lists it, or null when the signature itself does. */
    public val manifest: XmlInfoset.Element?,
    public val state: State,
    /** What is wrong, or null when [state] is [State.Matches]. */
    public val problem: String?,
    /** Whether the digest is SHA-1. */
    internal val isWeak: Boolean,
) {
    /** What the check of a reference found. */
    @KiteRawApi
    public enum class State {
        /** The content is as it was signed. */
        Matches,

        /** The content changed. */
        Changed,

        /** The content is gone. */
        Missing,

        /** KitePDF cannot tell, because the reference uses something that it does not do. */
        Unsupported,

        /** The reference does not read. */
        Malformed,
    }
}

/** What the check of an XML signature found, before any question of trust. */
@KiteRawApi
public class XmlSignatureResult internal constructor(
    public val status: KiteSignatureStatus,
    /** What is wrong, or a remark on a valid signature, or null. */
    public val detail: String?,
    /** The certificate whose key the signature matches, or the first one at hand when none does, or null. */
    public val signer: X509?,
    /** Every certificate at hand, for the chain. */
    public val certificates: List<X509>,
    /** The references of the signature and those of the manifests that it covers. It is empty when the signature value does not hold. */
    public val references: List<XmlSignatureReference>,
) {
    /** The elements of the signature's document that it covers and that are unchanged. */
    public val signedElements: List<XmlInfoset.Element>
        get() = references.mapNotNull { r -> r.element?.takeIf { r.manifest == null && r.state == XmlSignatureReference.State.Matches } }
}

/**
 * The signature in [element], a `Signature` of XML Signature Syntax and Processing 1.1, inside
 * [document]. The constructor throws an [XmlSignatureException] when the element does not read as one.
 *
 * Whoever uses the result must look at what it covers ([XmlSignatureResult.references]): a signature
 * can be valid and cover something else than the reader sees.
 */
@KiteRawApi
public class XmlSignature(private val document: XmlInfoset, public val element: XmlInfoset.Element) {

    /** The `Id` of the signature, or null. */
    public val id: String? = element.attribute("Id")

    /** The `Object` elements, in order. */
    public val objects: List<XmlInfoset.Element>

    /** The certificates of `KeyInfo`, in DER. */
    public val certificates: List<ByteArray>

    private val signedInfo: XmlInfoset.Element
    private val value: ByteArray

    init {
        if (!element.isNamed(NAMESPACE, "Signature")) malformed("the element is no Signature")
        val parts = element.elements
        for (part in parts) if (part.namespace != NAMESPACE) malformed("the Signature holds a ${part.name} that does not belong there")
        // XML Signature 1.1, 4.1: SignedInfo, SignatureValue, KeyInfo?, Object*.
        val names = parts.map { it.name }
        val afterKey = if (names.getOrNull(2) == "KeyInfo") 3 else 2
        if (names.getOrNull(0) != "SignedInfo" || names.getOrNull(1) != "SignatureValue" || names.drop(afterKey).any { it != "Object" }) {
            malformed("the parts of the Signature are not those of XML Signature, 4.1")
        }
        signedInfo = parts[0]
        value = base64(parts[1])
        objects = parts.drop(afterKey)
        val held = if (afterKey == 3) parts[2].elements(NAMESPACE, "X509Data").flatMap { it.elements(NAMESPACE, "X509Certificate") } else emptyList()
        if (held.size > MAX_CERTIFICATES) unsupported("the signature holds more than $MAX_CERTIFICATES certificates")
        certificates = held.map(::base64)
    }

    /**
     * Checks the signature value and then each reference, against the package that [source] answers
     * for. [moreCertificates] are certificates in DER that the package keeps outside the signature.
     */
    public fun verify(source: XmlSignatureSource, moreCertificates: List<ByteArray> = emptyList()): XmlSignatureResult {
        val known = (certificates + moreCertificates).take(MAX_CERTIFICATES).mapNotNull { X509.parse(it) }
        var signer = known.firstOrNull()
        fun result(status: KiteSignatureStatus, detail: String?, references: List<XmlSignatureReference> = emptyList()) =
            XmlSignatureResult(status, detail, signer, known, references)
        return try {
            Work(source).run {
                val references = readSignedInfo()
                val signed = canonicalSignedInfo()
                if (known.isEmpty()) unsupported("the signature holds no certificate, so nothing says who signed")
                val method = signedInfo.elements[1]
                var unusable: XmlSignatureException? = null
                val matching = known.firstOrNull { cert ->
                    try {
                        XmlSignatureMethods.verify(method, cert, signed, value)
                    } catch (e: XmlSignatureException) {
                        // The key of an issuer in the list may be one that KitePDF cannot use.
                        unusable = e
                        false
                    }
                } ?: unusable?.let { throw it }
                    ?: return result(KiteSignatureStatus.Invalid, "the signature does not match the signer's certificate")
                signer = matching
                val checked = references.map { check(it, null) }.toMutableList()
                for (reference in checked.toList()) checked += manifestsOf(reference).flatMap { m -> manifestReferences(m).map { check(it, m) } }
                val bad = SEVERITY.firstNotNullOfOrNull { state -> checked.firstOrNull { it.state == state } }
                when (bad?.state) {
                    null, XmlSignatureReference.State.Matches -> {
                        val weak = XmlSignatureMethods.isSha1(method) || checked.any { it.isWeak }
                        result(KiteSignatureStatus.Valid, if (weak) "the signature uses SHA-1, which no longer proves that nothing changed" else null, checked)
                    }
                    XmlSignatureReference.State.Malformed -> result(KiteSignatureStatus.Malformed, bad.problem, checked)
                    XmlSignatureReference.State.Unsupported -> result(KiteSignatureStatus.Unsupported, bad.problem, checked)
                    else -> result(KiteSignatureStatus.DigestMismatch, bad.problem, checked)
                }
            }
        } catch (e: XmlSignatureException) {
            result(e.status, e.message)
        } catch (e: XmlInfosetException) {
            result(if (e.unsupported) KiteSignatureStatus.Unsupported else KiteSignatureStatus.Malformed, e.message)
        }
    }

    /** What a transform reads and writes: a node-set of the signature's document, or octets. */
    private sealed class Data {
        /** The whole document when [apex] is null. */
        class Nodes(val apex: XmlInfoset.Element?, val comments: Boolean, val without: XmlInfoset.Element? = null) : Data()

        class Octets(val bytes: ByteArray) : Data()
    }

    /** One check, with the limits that keep a hostile signature from asking for endless work. */
    private inner class Work(private val source: XmlSignatureSource) {
        private var output = MAX_GROWTH * document.length + (1L shl 20)
        private var references = 0
        private val uses = HashMap<String, Int>()

        /** The elements of the document by their identifiers. One identifier on two elements makes every reference to it a guess. */
        private val ids: Map<String, XmlInfoset.Element> = HashMap<String, XmlInfoset.Element>().also { ids ->
            for (e in document.root.descendants()) for (a in e.attributes) {
                val isId = a.isId || a.namespace.isEmpty() && (a.name == "Id" || a.name == "ID" || a.name == "id") ||
                    a.name == "id" && a.namespace == XML_NAMESPACE
                if (!isId) continue
                val other = ids.put(a.value, e)
                if (other != null && other !== e) malformed("the Id ${a.value} is on two elements")
            }
        }

        /** The references of `SignedInfo`, whose shape it checks (XML Signature 1.1, 4.4). */
        fun readSignedInfo(): List<XmlInfoset.Element> {
            val parts = signedInfo.elements
            if (parts.size < 3 || !parts[0].isNamed(NAMESPACE, "CanonicalizationMethod") || !parts[1].isNamed(NAMESPACE, "SignatureMethod")) {
                malformed("the parts of SignedInfo are not those of XML Signature, 4.4")
            }
            return parts.drop(2).onEach { if (!it.isNamed(NAMESPACE, "Reference")) malformed("SignedInfo holds a ${it.name}") }
        }

        fun canonicalSignedInfo(): ByteArray {
            val method = signedInfo.elements[0]
            val form = XmlCanonicalForm.of(method.attribute("Algorithm"))
                ?: unsupported("the signature is over ${method.attribute("Algorithm")}, which KitePDF does not write")
            return canonical(Data.Nodes(signedInfo, comments = true), form, prefixesOf(method))
        }

        private fun canonical(data: Data, form: XmlCanonicalForm, prefixes: Set<String> = emptySet()): ByteArray = when (data) {
            is Data.Octets -> XmlCanonicalizer.canonicalize(XmlInfoset.parse(data.bytes), form, prefixes, limit = limitFor(data.bytes.size.toLong()))
            is Data.Nodes -> {
                val limit = output.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                val bytes = if (data.apex == null) XmlCanonicalizer.canonicalize(document, form, prefixes, data.comments, data.without, limit)
                else XmlCanonicalizer.canonicalizeElement(document, data.apex, form, prefixes, data.comments, data.without, limit)
                output -= bytes.size + 64
                bytes
            }
        }

        private fun limitFor(size: Long): Int = (MAX_GROWTH * size + (1L shl 20)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

        /** The manifests that [reference] covers: the element itself, or those directly inside an `Object` of this signature. */
        fun manifestsOf(reference: XmlSignatureReference): List<XmlInfoset.Element> {
            val covered = reference.element?.takeIf { reference.state == XmlSignatureReference.State.Matches } ?: return emptyList()
            return when {
                covered in objects -> covered.elements(NAMESPACE, "Manifest")
                covered.isNamed(NAMESPACE, "Manifest") && covered.parent in objects -> listOf(covered)
                else -> emptyList()
            }
        }

        fun manifestReferences(manifest: XmlInfoset.Element): List<XmlInfoset.Element> {
            val parts = manifest.elements
            if (parts.isEmpty() || parts.any { !it.isNamed(NAMESPACE, "Reference") }) malformed("a Manifest holds something else than references")
            return parts
        }

        /** Checks one reference (XML Signature 1.1, 4.4.3). What stops this one alone becomes its state. */
        fun check(reference: XmlInfoset.Element, manifest: XmlInfoset.Element?): XmlSignatureReference {
            if (++references > MAX_REFERENCES) unsupported("the signature has more than $MAX_REFERENCES references")
            val uri = reference.attribute("URI")
            val parts = reference.elements
            val withTransforms = parts.firstOrNull()?.isNamed(NAMESPACE, "Transforms") == true
            val transforms = if (withTransforms) parts[0].elements else emptyList()
            var name: String? = null
            var covered: XmlInfoset.Element? = null
            var weak = false
            fun result(state: XmlSignatureReference.State, problem: String?) =
                XmlSignatureReference(uri.orEmpty(), reference.attribute("Type"), transforms, name, covered, manifest, state, problem, weak)
            return try {
                val rest = if (withTransforms) parts.drop(1) else parts
                if (rest.size != 2 || !rest[0].isNamed(NAMESPACE, "DigestMethod") || !rest[1].isNamed(NAMESPACE, "DigestValue")) {
                    malformed("the parts of a Reference are not those of XML Signature, 4.4.3")
                }
                if (transforms.any { !it.isNamed(NAMESPACE, "Transform") }) malformed("Transforms holds something else than transforms")
                if (transforms.size > MAX_TRANSFORMS) unsupported("a reference has more than $MAX_TRANSFORMS transforms")
                uri ?: unsupported("a reference has no URI")
                val hash = XmlSignatureMethods.digest(rest[0].attribute("Algorithm"))
                weak = hash == Hash.SHA1
                val expected = base64(rest[1])
                if (expected.size != hash.size) throw XmlSignatureException(KiteSignatureStatus.Malformed, "the digest of $uri has not the length of its kind")
                if ((uses.put(uri, (uses[uri] ?: 0) + 1) ?: 0) >= MAX_USES) unsupported("the signature refers to $uri more than $MAX_USES times")

                val target = sameDocument(uri)
                val content: XmlSignedContent.Found?
                var data: Data
                if (target != null) {
                    content = null
                    data = target
                } else {
                    val found = source.resolve(uri)
                    if (found is XmlSignedContent.Missing) {
                        name = found.name
                        return result(XmlSignatureReference.State.Missing, "${found.name} is gone")
                    }
                    content = found as XmlSignedContent.Found
                    name = content.name
                    content.problem?.let { return result(XmlSignatureReference.State.Changed, it) }
                    data = if (content.isSignature) Data.Nodes(null, comments = true)
                    else Data.Octets(content.bytes() ?: return result(XmlSignatureReference.State.Missing, "${content.name} cannot be read"))
                }
                for (transform in transforms) data = transformed(data, transform, content)
                if (target != null && transforms.none { it.attribute("Algorithm") == ENVELOPED }) covered = target.apex ?: document.root
                // 4.4.3.2: a node-set at the end is written as Canonical XML 1.0 without comments.
                val octets = if (data is Data.Octets) data.bytes else canonical(data, XmlCanonicalForm.Xml10)
                if (hash.digest(octets).contentEquals(expected)) result(XmlSignatureReference.State.Matches, null)
                else result(XmlSignatureReference.State.Changed, "${name ?: "an object inside the signature"} changed after signing")
            } catch (e: XmlSignatureException) {
                result(if (e.status == KiteSignatureStatus.Malformed) XmlSignatureReference.State.Malformed else XmlSignatureReference.State.Unsupported, e.message)
            } catch (e: XmlInfosetException) {
                // A part that was XML when it was signed and does not read now has changed, or KitePDF cannot tell.
                result(if (e.unsupported) XmlSignatureReference.State.Unsupported else XmlSignatureReference.State.Changed, "${name ?: uri}: ${e.message}")
            }
        }

        /** The node-set of a reference into the signature's own document (XML Signature 1.1, 4.4.3.3), or null for any other URI. */
        private fun sameDocument(uri: String): Data.Nodes? {
            if (uri.isEmpty()) return Data.Nodes(null, comments = false)
            if (uri[0] != '#') return null
            if (uri == "#xpointer(/)") return Data.Nodes(null, comments = true)
            val byPointer = XPOINTER_ID.matchEntire(uri)?.groupValues?.get(2)
            if (byPointer == null && uri.startsWith("#xpointer(")) unsupported("the signature uses the pointer $uri")
            val id = byPointer ?: uri.substring(1)
            return Data.Nodes(ids[id] ?: malformed("nothing in the signature has the Id $id"), comments = byPointer != null)
        }

        private fun transformed(data: Data, transform: XmlInfoset.Element, content: XmlSignedContent.Found?): Data {
            val algorithm = transform.attribute("Algorithm") ?: malformed("a Transform names no algorithm")
            XmlCanonicalForm.of(algorithm)?.let { return Data.Octets(canonical(data, it, prefixesOf(transform))) }
            if (algorithm == ENVELOPED) {
                val nodes = data as? Data.Nodes ?: unsupported("the enveloped signature transform is used on another document")
                if (nodes.apex != null && generateSequence(element) { it.parent }.none { it === nodes.apex }) malformed("a reference with the enveloped signature transform does not hold the signature")
                return Data.Nodes(nodes.apex, nodes.comments, without = element)
            }
            if (content != null && data is Data.Octets) source.transform(transform, content, data.bytes)?.let { return Data.Octets(it) }
            unsupported("the signature uses the transform $algorithm, which KitePDF does not do")
        }

        /** The PrefixList of an `InclusiveNamespaces` in [method] (Exclusive XML Canonicalization 1.0, 4). */
        private fun prefixesOf(method: XmlInfoset.Element): Set<String> {
            val inside = method.elements
            if (inside.isEmpty()) return emptySet()
            val exclusive = XmlCanonicalForm.of(method.attribute("Algorithm"))?.isExclusive == true
            if (!exclusive || inside.size != 1 || !inside[0].isNamed(XmlCanonicalForm.Exclusive.uri, "InclusiveNamespaces")) {
                unsupported("${method.name} holds a ${inside[0].name}, which KitePDF does not know")
            }
            return inside[0].attribute("PrefixList").orEmpty().split(' ', '\t', '\n', '\r').filterTo(HashSet()) { it.isNotEmpty() }
        }
    }

    @KiteRawApi
    public companion object {
        /** The namespace of XML signatures. */
        public const val NAMESPACE: String = "http://www.w3.org/2000/09/xmldsig#"

        internal const val ENVELOPED: String = "http://www.w3.org/2000/09/xmldsig#enveloped-signature"
        private const val XML_NAMESPACE = "http://www.w3.org/XML/1998/namespace"
        private const val MAX_CERTIFICATES = 20
        private const val MAX_TRANSFORMS = 8
        private const val MAX_REFERENCES = 65_536

        /** How often a signature may refer to one URI. A part has one reference, and perhaps one more for its relationships. */
        private const val MAX_USES = 4

        /** How much longer than its document a canonical form may be, which only repeated namespaces make it. */
        private const val MAX_GROWTH = 16L

        private val XPOINTER_ID = Regex("""#xpointer\(id\((['"])([^'"]*)\1\)\)""")

        /** Which state of a reference decides the status of the signature, when several are not well: what is proven comes first. */
        private val SEVERITY = listOf(
            XmlSignatureReference.State.Malformed, XmlSignatureReference.State.Missing, XmlSignatureReference.State.Changed,
            XmlSignatureReference.State.Unsupported,
        )

        private fun malformed(message: String): Nothing = throw XmlSignatureException(KiteSignatureStatus.Malformed, message)

        private fun unsupported(message: String): Nothing = throw XmlSignatureException(KiteSignatureStatus.Unsupported, message)

        /** The bytes that the text of [e] writes in Base64, with white space anywhere. */
        private fun base64(e: XmlInfoset.Element): ByteArray {
            val digits = e.text.filterNot { it == ' ' || it == '\n' || it == '\t' || it == '\r' }
            return runCatching { Base64.decode(digits) }.getOrNull()?.takeIf { e.elements.isEmpty() } ?: malformed("the ${e.name} is not in Base64")
        }
    }
}

/** The algorithms of XML signatures by their identifiers (XML Signature 1.1, 6; RFC 9231). */
internal object XmlSignatureMethods {
    private const val DSIG = "http://www.w3.org/2000/09/xmldsig#"
    private const val MORE = "http://www.w3.org/2001/04/xmldsig-more#"
    private const val MORE_2007 = "http://www.w3.org/2007/05/xmldsig-more#"

    private val DIGESTS = mapOf(
        DSIG + "sha1" to Hash.SHA1,
        "http://www.w3.org/2001/04/xmlenc#sha256" to Hash.SHA256,
        MORE + "sha384" to Hash.SHA384,
        "http://www.w3.org/2001/04/xmlenc#sha512" to Hash.SHA512,
    )
    private val PKCS1 = mapOf(
        DSIG + "rsa-sha1" to Hash.SHA1, MORE + "rsa-sha256" to Hash.SHA256, MORE + "rsa-sha384" to Hash.SHA384, MORE + "rsa-sha512" to Hash.SHA512,
    )
    private val ECDSA = mapOf(
        MORE + "ecdsa-sha1" to Hash.SHA1, MORE + "ecdsa-sha256" to Hash.SHA256, MORE + "ecdsa-sha384" to Hash.SHA384, MORE + "ecdsa-sha512" to Hash.SHA512,
    )
    private val PSS = mapOf(
        MORE_2007 + "sha1-rsa-MGF1" to Hash.SHA1, MORE_2007 + "sha256-rsa-MGF1" to Hash.SHA256,
        MORE_2007 + "sha384-rsa-MGF1" to Hash.SHA384, MORE_2007 + "sha512-rsa-MGF1" to Hash.SHA512,
    )

    private const val MIN_RSA_BITS = 1024

    private fun unsupported(message: String): Nothing = throw XmlSignatureException(KiteSignatureStatus.Unsupported, message)

    fun digest(algorithm: String?): Hash = DIGESTS[algorithm] ?: unsupported("the signature digests with $algorithm, which KitePDF does not check")

    fun isSha1(method: XmlInfoset.Element): Boolean {
        val algorithm = method.attribute("Algorithm")
        if (algorithm == MORE_2007 + "rsa-pss") return pssOf(method).hash == Hash.SHA1
        return (PKCS1[algorithm] ?: ECDSA[algorithm] ?: PSS[algorithm]) == Hash.SHA1
    }

    private class Pss(val hash: Hash, val mask: Hash, val salt: Int)

    /** Whether [signature] signs [data] by the `SignatureMethod` [method] under the key of [cert]. */
    fun verify(method: XmlInfoset.Element, cert: X509, data: ByteArray, signature: ByteArray): Boolean {
        val algorithm = method.attribute("Algorithm").orEmpty()
        if (algorithm == MORE_2007 + "rsa-pss") return pss(pssOf(method), cert, data, signature)
        if (method.elements.isNotEmpty()) unsupported("the signature method has parameters that KitePDF does not know")
        return verify(algorithm, cert, data, signature)
    }

    /** [verify] for an algorithm without parameters. */
    fun verify(algorithm: String, cert: X509, data: ByteArray, signature: ByteArray): Boolean {
        PSS[algorithm]?.let { return pss(Pss(it, it, it.size), cert, data, signature) }
        PKCS1[algorithm]?.let { hash ->
            val key = rsa(cert) ?: return false
            return signature.size == (key.n.bitLength + 7) / 8 && Rsa.verifyPkcs1(key.n, key.e, signature, hash.oid, hash.digest(data))
        }
        val hash = ECDSA[algorithm] ?: unsupported("the signature uses $algorithm, which KitePDF does not check")
        val key = keyOf(cert) as? PublicKey.EcKey ?: return false
        // XML Signature 1.1, 6.4.3: r and s one after the other, each as long as the order of the curve.
        val size = (key.curve.n.bitLength + 7) / 8
        if (signature.size != 2 * size) return false
        return key.curve.verify(key.x, key.y, hash.digest(data), BigNat.fromBytes(signature, 0, size), BigNat.fromBytes(signature, size, size))
    }

    private fun pss(parameters: Pss, cert: X509, data: ByteArray, signature: ByteArray): Boolean {
        val key = rsa(cert) ?: return false
        return signature.size == (key.n.bitLength + 7) / 8 &&
            Rsa.verifyPss(key.n, key.e, signature, parameters.hash, parameters.mask, parameters.hash.digest(data), parameters.salt)
    }

    private fun keyOf(cert: X509): PublicKey = cert.key ?: unsupported("the certificate of ${cert.commonName} holds a kind of key KitePDF does not check")

    private fun rsa(cert: X509): PublicKey.RsaKey? {
        val key = keyOf(cert) as? PublicKey.RsaKey ?: return null
        if (key.n.bitLength < MIN_RSA_BITS) unsupported("the RSA key of ${cert.commonName} has ${key.n.bitLength} bits, too few to prove anything")
        return key
    }

    /** The parameters of `rsa-pss` (RFC 9231, 2.3.10). Without any they are SHA-256 throughout and a salt of 32 bytes. */
    private fun pssOf(method: XmlInfoset.Element): Pss {
        val inside = method.elements
        if (inside.isEmpty()) return Pss(Hash.SHA256, Hash.SHA256, 32)
        val parameters = inside.singleOrNull()?.takeIf { it.isNamed(MORE_2007, "RSAPSSParams") } ?: unsupported("the signature method has parameters that KitePDF does not know")
        var hash = Hash.SHA256
        var mask: Hash? = null
        var salt: Int? = null
        for (p in parameters.elements) when (p.name) {
            "DigestMethod" -> hash = digest(p.attribute("Algorithm"))
            "MaskGenerationFunction" -> {
                if (p.attribute("Algorithm") != MORE_2007 + "MGF1") unsupported("the signature uses the mask ${p.attribute("Algorithm")}")
                mask = p.elements.firstOrNull()?.let { digest(it.attribute("Algorithm")) }
            }
            "SaltLength" -> salt = p.text.trim().toIntOrNull()?.takeIf { it in 0..65_535 } ?: unsupported("the salt length of the signature does not read")
            "TrailerField" -> if (p.text.trim() != "1") unsupported("the signature uses the trailer ${p.text.trim()}")
            else -> unsupported("the signature method has the parameter ${p.name}, which KitePDF does not know")
        }
        return Pss(hash, mask ?: unsupported("the signature does not say how it makes its mask"), salt ?: hash.size)
    }

    /** Whether [key] is of the kind that [algorithm] signs with. */
    fun fits(algorithm: String, key: PublicKey?): Boolean = when (key) {
        is PublicKey.RsaKey -> (algorithm in PKCS1 || algorithm in PSS) && key.n.bitLength >= MIN_RSA_BITS
        is PublicKey.EcKey -> algorithm in ECDSA
        is PublicKey.EdKey, null -> false
    }
}
