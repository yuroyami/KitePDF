package io.github.yuroyami.kitepdf.core.crypto

import io.github.yuroyami.kitepdf.core.KiteSignatureMethod
import io.github.yuroyami.kitepdf.core.KiteSignatureStatus
import io.github.yuroyami.kitepdf.core.crypto.JdkXmlSignatures.reference
import io.github.yuroyami.kitepdf.core.crypto.JdkXmlSignatures.sign
import io.github.yuroyami.kitepdf.core.crypto.JdkXmlSignatures.transform
import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalForm
import io.github.yuroyami.kitepdf.core.xml.XmlInfoset
import java.security.KeyPair
import java.security.Signature
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec
import javax.xml.crypto.dsig.SignatureMethod
import javax.xml.crypto.dsig.Transform
import javax.xml.crypto.dsig.spec.ExcC14NParameterSpec
import javax.xml.crypto.dsig.spec.SignatureMethodParameterSpec
import javax.xml.crypto.dsig.spec.XPathFilterParameterSpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The XML signature engine against the one of the JDK, in both directions, and against what an attacker would try (#1391). */
class XmlSignatureJdkTest {

    private val rsa = SigningKeys.rsaKeys()
    private val rsaCert = SigningKeys.certificate("RSA Signer", rsa)
    private val ec = SigningKeys.ecKeys()
    private val ecCert = SigningKeys.certificate("EC Signer", ec)
    private val files = mapOf("/page" to "a page".encodeToByteArray(), "/font" to ByteArray(3000) { it.toByte() }, "/base64" to "AAAA".encodeToByteArray(), "/xml" to "<a/>".encodeToByteArray())

    private fun source(files: Map<String, ByteArray>) = object : XmlSignatureSource {
        override fun resolve(uri: String): XmlSignedContent = when {
            "://" in uri -> throw XmlSignatureException(KiteSignatureStatus.Unsupported, "$uri is outside")
            uri in files -> XmlSignedContent.Found(uri) { files.getValue(uri) }
            else -> XmlSignedContent.Missing(uri)
        }
    }

    private fun check(xml: ByteArray, files: Map<String, ByteArray> = this.files): XmlSignatureResult = check(xml.decodeToString(), files)

    private fun check(xml: String, files: Map<String, ByteArray> = this.files): XmlSignatureResult {
        val document = XmlInfoset.parse(xml)
        val element = document.root.descendants().first { it.isNamed(XmlSignature.NAMESPACE, "Signature") }
        return try {
            XmlSignature(document, element).verify(source(files))
        } catch (e: XmlSignatureException) {
            XmlSignatureResult(e.status, e.message, null, emptyList(), emptyList())
        }
    }

    private fun assertStatus(expected: KiteSignatureStatus, result: XmlSignatureResult, what: String = "") =
        assertEquals(expected, result.status, "$what: ${result.detail}")

    private val more = "http://www.w3.org/2001/04/xmldsig-more#"
    private val newer = "http://www.w3.org/2007/05/xmldsig-more#"
    private val digests = listOf("http://www.w3.org/2000/09/xmldsig#sha1", "http://www.w3.org/2001/04/xmlenc#sha256", more + "sha384", "http://www.w3.org/2001/04/xmlenc#sha512")

    @Test
    fun every_algorithm_of_the_jdk_checks_here() {
        val ecKeys = listOf("secp256r1", "secp384r1", "secp521r1").map(SigningKeys::ecKeys)
        val algorithms = listOf("http://www.w3.org/2000/09/xmldsig#rsa-sha1", more + "rsa-sha256", more + "rsa-sha384", more + "rsa-sha512") +
            listOf("sha1", "sha256", "sha384", "sha512").map { "$newer$it-rsa-MGF1" }
        val cases = algorithms.map { it to rsa } + ecKeys.flatMap { k -> listOf("sha1", "sha256", "sha384", "sha512").map { "${more}ecdsa-$it" to k } }
        for ((i, case) in cases.withIndex()) {
            val (algorithm, keys) = case
            val references = listOf(reference("/page", digests[i % 4]), reference("/font", digests[(i + 1) % 4]))
            val xml = sign(references, algorithm, keys.private, listOf(SigningKeys.certificate("Signer", keys)), files)
            val result = check(xml)
            assertStatus(KiteSignatureStatus.Valid, result, algorithm)
            assertEquals(listOf<String?>("/page", "/font"), result.references.map { it.name })
            assertEquals("Signer", result.signer?.commonName)
            assertStatus(KiteSignatureStatus.DigestMismatch, check(xml, files + ("/font" to ByteArray(3))), algorithm)
            assertStatus(KiteSignatureStatus.Invalid, check(xml.decodeToString().replace("/page", "/font")), algorithm)
        }
    }

    @Test
    fun rsa_pss_parameters_are_read() {
        val spec = PSSParameterSpec("SHA-384", "MGF1", MGF1ParameterSpec.SHA256, 20, 1)
        // The class came with Java 17, and the tests compile against Java 11.
        val stated = Class.forName("javax.xml.crypto.dsig.spec.RSAPSSParameterSpec").getConstructor(PSSParameterSpec::class.java).newInstance(spec) as SignatureMethodParameterSpec
        for (parameters in listOf(null, stated)) {
            val xml = sign(listOf(reference("/page")), newer + "rsa-pss", rsa.private, listOf(rsaCert), files, parameters = parameters)
            assertStatus(KiteSignatureStatus.Valid, check(xml), "$parameters")
        }
    }

    @Test
    fun every_method_that_is_written_checks_in_the_jdk() {
        for (method in KiteSignatureMethod.entries) {
            val keys = if (method.name.startsWith("Ecdsa")) ec else rsa
            val cert = if (keys === ec) ecCert else rsaCert
            for (objectForm in listOf(null, XmlCanonicalForm.Exclusive)) {
                val draft = draft(method, cert, objectForm)
                val hash = "SHA" + method.name.takeLast(3)
                val value = when {
                    "Pss" in method.name -> Signature.getInstance("RSASSA-PSS").run {
                        val name = "SHA-" + method.name.takeLast(3)
                        setParameter(PSSParameterSpec(name, "MGF1", MGF1ParameterSpec(name), method.name.takeLast(3).toInt() / 8, 1))
                        initSign(keys.private); update(draft.signedBytes); sign()
                    }
                    else -> Signature.getInstance(hash + if (keys === ec) "withECDSA" else "withRSA").run { initSign(keys.private); update(draft.signedBytes); sign() }
                }
                val xml = draft.embed(value)
                assertStatus(KiteSignatureStatus.Valid, check(xml), "$method")
                assertEquals("/page", check(xml).references.last().name)
                assertTrue(JdkXmlSignatures.verifies(xml, keys.public, files), "$method in the JDK")
            }
        }
    }

    private fun draft(method: KiteSignatureMethod, cert: ByteArray, objectForm: XmlCanonicalForm? = null): XmlSignatureDraft {
        val page = files.getValue("/page")
        val manifest = "<Manifest><Reference URI=\"/page\"><DigestMethod Algorithm=\"${XmlSignatureDraft.digestAlgorithm(method)}\"/>" +
            "<DigestValue>${XmlSignatureDraft.digest(method, page)}</DigestValue></Reference></Manifest>"
        return XmlSignatureDraft(
            method, listOf(cert), "s1", XmlCanonicalForm.Xml10, objectForm, listOf(XmlSignatureDraft.SignedObject("o1", null, manifest)),
        ) { "<w:box xmlns:w=\"urn:w\" xmlns=\"urn:other\" xml:lang=\"en\">$it</w:box>" }
    }

    @Test
    fun a_value_that_does_not_fit_is_refused_on_writing() {
        val draft = draft(KiteSignatureMethod.EcdsaSha256, ecCert)
        val other = SigningKeys.ecKeys()
        assertFailsWith<IllegalArgumentException> {
            draft.embed(Signature.getInstance("SHA256withECDSA").run { initSign(other.private); update(draft.signedBytes); sign() })
        }
        assertFailsWith<IllegalArgumentException> { draft(KiteSignatureMethod.RsaSha256, ecCert) }
        assertContentEquals(draft.signedBytes, draft(KiteSignatureMethod.EcdsaSha256, ecCert).signedBytes)
        val raw = draft.embed(Signature.getInstance("SHA256withECDSAinP1363Format").run { initSign(ec.private); update(draft.signedBytes); sign() })
        assertStatus(KiteSignatureStatus.Valid, check(raw))
    }

    @Test
    fun references_into_the_document_and_their_transforms_check() {
        val inside = """<?xml version="1.0"?><b:book xmlns:b="urn:b" xmlns:u="urn:unused" xmlns="urn:d" xml:lang="en"><!-- note --><part ID="p1"><b:x z="1" a="2"/></part></b:book>""".encodeToByteArray()
        // A transform of the JDK remembers the document that it was used on, so each signature gets its own.
        val algorithms = listOf(
            emptyList(), listOf(JdkXmlSignatures.EXCLUSIVE to ExcC14NParameterSpec(listOf("u", "#default"))), listOf(JdkXmlSignatures.C14N11 to null),
            listOf(JdkXmlSignatures.EXCLUSIVE to null), listOf(JdkXmlSignatures.C14N + "#WithComments" to null),
        )
        for ((i, after) in algorithms.withIndex()) for (form in listOf(JdkXmlSignatures.C14N, JdkXmlSignatures.EXCLUSIVE, JdkXmlSignatures.C14N11)) {
            val transforms = listOf(transform(Transform.ENVELOPED)) + after.map { (uri, parameters) -> transform(uri, parameters) }
            val xml = sign(listOf(reference("", transforms = transforms)), more + "ecdsa-sha256", ec.private, listOf(ecCert), inside = inside, form = form)
            val result = check(xml)
            assertTrue(JdkXmlSignatures.verifies(xml, ec.public), "case $i with $form in the JDK")
            assertStatus(KiteSignatureStatus.Valid, result, "case $i with $form")
            assertEquals(emptyList(), result.signedElements, "the document without the signature is no whole element")
            assertStatus(KiteSignatureStatus.Valid, check(xml.decodeToString().replace(" note ", " other ")), "comments do not count")
            assertStatus(KiteSignatureStatus.DigestMismatch, check(xml.decodeToString().replace("a=\"2\"", "a=\"3\"")), "case $i")
        }
    }

    @Test
    fun a_manifest_in_an_object_is_checked_through() {
        val factory = JdkXmlSignatures.factory
        val manifest = factory.newManifest(listOf(reference("/page"), reference("/font")), "m1")
        val o = factory.newXMLObject(listOf(manifest), "o1", null, null)
        for (uri in listOf("#o1", "#m1")) {
            val xml = sign(listOf(reference(uri)), more + "ecdsa-sha256", ec.private, listOf(ecCert), files, objects = listOf(o))
            val good = check(xml)
            assertStatus(KiteSignatureStatus.Valid, good)
            assertEquals(listOf<String?>(null, "/page", "/font"), good.references.map { it.name })
            assertNull(good.detail)
            val gone = check(xml, files - "/font")
            assertStatus(KiteSignatureStatus.DigestMismatch, gone)
            assertEquals(XmlSignatureReference.State.Missing, gone.references.last().state)
            assertStatus(KiteSignatureStatus.DigestMismatch, check(xml.decodeToString().replaceFirst("\"/font\"", "\"/other\"")), "a changed manifest")
        }
        // A manifest that no reference covers vouches for nothing.
        val loose = check(sign(listOf(reference("/page")), more + "ecdsa-sha256", ec.private, listOf(ecCert), files, objects = listOf(o)))
        assertEquals(listOf<String?>("/page"), loose.references.map { it.name })
    }

    private fun signed(vararg references: javax.xml.crypto.dsig.Reference, keys: KeyPair = rsa, certificates: List<ByteArray> = listOf(rsaCert)): String =
        sign(references.toList(), if (keys.private.algorithm == "EC") more + "ecdsa-sha256" else more + "rsa-sha256", keys.private, certificates, files).decodeToString()

    @Test
    fun what_is_not_done_is_said_and_never_guessed() {
        val unsupported = KiteSignatureStatus.Unsupported
        val plain = signed(reference("/page"))
        assertStatus(unsupported, check(plain.replace(more + "rsa-sha256", SignatureMethod.HMAC_SHA1)), "HMAC")
        assertStatus(unsupported, check(plain.replace(more + "rsa-sha256", "http://www.w3.org/2000/09/xmldsig#dsa-sha1")), "DSA")
        assertStatus(unsupported, check(signed(reference("/base64", transforms = listOf(transform(Transform.BASE64))))), "base64")
        val xpath = transform(Transform.XPATH, XPathFilterParameterSpec("true()"))
        val xml = sign(listOf(reference("", transforms = listOf(transform(Transform.ENVELOPED), xpath))), more + "rsa-sha256", rsa.private, listOf(rsaCert), inside = "<a/>".encodeToByteArray())
        assertStatus(unsupported, check(xml), "XPath")
        for (digest in listOf(more + "md5", "http://www.w3.org/2001/04/xmlenc#ripemd160")) {
            val manifest = "<Manifest><Reference URI=\"/page\"><DigestMethod Algorithm=\"$digest\"/><DigestValue>AAAA</DigestValue></Reference></Manifest>"
            val draft = XmlSignatureDraft(
                KiteSignatureMethod.EcdsaSha256, listOf(ecCert), "s1", XmlCanonicalForm.Xml10, null, listOf(XmlSignatureDraft.SignedObject("o1", null, manifest)),
            ) { it }
            assertStatus(unsupported, check(draft.embed(Signature.getInstance("SHA256withECDSA").run { initSign(ec.private); update(draft.signedBytes); sign() })), digest)
        }
        assertStatus(unsupported, check(plain.replace(Regex("<X509Data>[\\s\\S]*</X509Data>"), "<KeyName>me</KeyName>")), "no certificate")
        val small = SigningKeys.rsaKeys(1016)
        assertStatus(unsupported, check(signed(reference("/page"), keys = small, certificates = listOf(SigningKeys.certificate("Small", small)))), "a small key")
        // An issuer with a small key does not stop the check of the signer.
        assertStatus(KiteSignatureStatus.Valid, check(signed(reference("/page"), certificates = listOf(SigningKeys.certificate("Small", small), rsaCert))))
    }

    @Test
    fun nothing_is_fetched_from_outside() {
        val remote = "http://example.com/x"
        val xml = sign(listOf(reference(remote)), more + "rsa-sha256", rsa.private, listOf(rsaCert), mapOf(remote to ByteArray(1)))
        assertStatus(KiteSignatureStatus.Unsupported, check(xml))
    }

    @Test
    fun a_doubled_id_a_short_value_and_another_certificate_are_seen() {
        val o = JdkXmlSignatures.factory.run { newXMLObject(listOf(newManifest(listOf(reference("/page")))), "o1", null, null) }
        val xml = sign(listOf(reference("#o1")), more + "ecdsa-sha256", ec.private, listOf(ecCert), files, objects = listOf(o)).decodeToString()
        assertStatus(KiteSignatureStatus.Valid, check(xml))
        assertStatus(KiteSignatureStatus.Malformed, check(xml.replace("</Signature>", "<Object Id=\"o1\"/></Signature>")), "a doubled Id")
        assertStatus(KiteSignatureStatus.Malformed, check(xml.replace("</Signature>", "<Object><x id=\"o1\"/></Object></Signature>")), "a doubled Id by another name")
        val value = Regex("<SignatureValue>([^<]*)").find(xml)!!.groupValues[1]
        // The JDK breaks its lines, and a carriage return is a reference in the markup.
        val short = java.util.Base64.getEncoder().encodeToString(java.util.Base64.getMimeDecoder().decode(value.replace("&#13;", "")).copyOf(32))
        assertStatus(KiteSignatureStatus.Invalid, check(xml.replace(value, short)), "a short value")
        val other = java.util.Base64.getEncoder().encodeToString(SigningKeys.certificate("EC Signer", SigningKeys.ecKeys()))
        val swapped = xml.replace(Regex("(<X509Certificate>)[^<]*"), "$1$other")
        assertStatus(KiteSignatureStatus.Invalid, check(swapped), "another certificate")
        // Taking a reference out changes what is signed.
        val two = signed(reference("/page"), reference("/font"))
        assertStatus(KiteSignatureStatus.Invalid, check(two.replaceFirst(Regex("<Reference URI=\"/font\">.*?</Reference>"), "")), "a reference taken out")
    }

    @Test
    fun a_signature_cannot_ask_for_endless_work() {
        val unsupported = KiteSignatureStatus.Unsupported
        assertStatus(unsupported, check(signed(reference("/xml", transforms = List(9) { transform(JdkXmlSignatures.C14N) }))), "nine transforms")
        assertStatus(unsupported, check(signed(*Array(5) { reference("/page") })), "one part five times")
        assertStatus(unsupported, check(signed(reference("/page"), certificates = List(21) { rsaCert })), "21 certificates")
    }

    @Test
    fun sha_1_is_checked_and_remarked_on() {
        val xml = sign(listOf(reference("/page", JdkXmlSignatures.SHA1)), more + "rsa-sha256", rsa.private, listOf(rsaCert), files)
        val result = check(xml)
        assertStatus(KiteSignatureStatus.Valid, result)
        assertTrue("SHA-1" in result.detail.orEmpty())
    }
}
