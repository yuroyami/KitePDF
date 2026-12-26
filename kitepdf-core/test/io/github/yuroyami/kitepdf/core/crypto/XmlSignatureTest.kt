package io.github.yuroyami.kitepdf.core.crypto

import io.github.yuroyami.kitepdf.core.KiteSignatureMethod
import io.github.yuroyami.kitepdf.core.KiteSignatureStatus
import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalForm
import io.github.yuroyami.kitepdf.core.xml.XmlInfoset
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** One XML signature on every platform, with a key and a value that were made once. The JVM tests have the rest. */
class XmlSignatureTest {
    private val page = "a page".encodeToByteArray()
    private val certificate = Base64.decode(CERTIFICATE)

    private fun draft(): XmlSignatureDraft {
        val method = KiteSignatureMethod.EcdsaSha256
        val manifest = "<Manifest><Reference URI=\"page\"><DigestMethod Algorithm=\"${XmlSignatureDraft.digestAlgorithm(method)}\"/>" +
            "<DigestValue>${XmlSignatureDraft.digest(method, page)}</DigestValue></Reference></Manifest><p:é xmlns:p=\"urn:p\" z='1' a=\"&lt;\t\"/>"
        return XmlSignatureDraft(
            method, listOf(certificate), "s1", XmlCanonicalForm.Exclusive, XmlCanonicalForm.Xml10,
            listOf(XmlSignatureDraft.SignedObject("o1", null, manifest)),
        ) { "<box xmlns=\"urn:box\" xmlns:p=\"urn:other\">$it</box>" }
    }

    private fun check(xml: String, bytes: ByteArray = page): XmlSignatureResult {
        val document = XmlInfoset.parse(xml)
        val source = object : XmlSignatureSource {
            override fun resolve(uri: String): XmlSignedContent = if (uri == "page") XmlSignedContent.Found(uri) { bytes } else XmlSignedContent.Missing(uri)
        }
        return XmlSignature(document, document.root.elements[0]).verify(source)
    }

    @Test
    fun a_signature_is_made_and_checked() {
        val xml = draft().embed(Base64.decode(VALUE)).decodeToString()
        val good = check(xml)
        assertEquals(KiteSignatureStatus.Valid, good.status, good.detail)
        assertEquals("Fixture", good.signer?.commonName)
        assertEquals(listOf(null, "page"), good.references.map { it.name })
        assertEquals(KiteSignatureStatus.DigestMismatch, check(xml, "another".encodeToByteArray()).status)
        assertEquals(KiteSignatureStatus.DigestMismatch, check(xml.replace("z='1'", "z='2'")).status)
        assertEquals(KiteSignatureStatus.Valid, check(xml.replace("z='1'", "z = \"&#49;\"")).status, "another way to write the same")
        assertEquals(KiteSignatureStatus.Invalid, check(xml.replace("<SignedInfo>", "<SignedInfo> ")).status)
        assertEquals(KiteSignatureStatus.Malformed, check(xml.replace("</Signature>", "<Object Id=\"o1\"/></Signature>")).status)
    }

    @Test
    fun a_value_of_other_bytes_is_refused() {
        assertFailsWith<IllegalArgumentException> { draft().embed(Base64.decode(VALUE).also { it[40] = (it[40] + 1).toByte() }) }
    }

    private companion object {
        const val CERTIFICATE = "MIIBEDCBt6ADAgECAgEHMAoGCCqGSM49BAMCMBIxEDAOBgNVBAMMB0ZpeHR1cmUwHhcNMjUwMTAxMDAwMDAwWhcNMzUwMTAxMDAwMDAwWjASMRAwDgYDVQQDDAdGaXh0dXJlMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEHS7SRb8kot75b2Aka37zh9T84drQqgUyfoY4WfI6zZKBUBchc2xGs7ZqRM92L6AZYcVkxS7OSwxsr7pDTU+JvjAKBggqhkjOPQQDAgNIADBFAiAPn+A6xKcXNhxhYaZYIz3lZtN5zTTI2VG878vgUtTV7wIhAONWo0wgjWSyfyh0Iw+8X16jGFmxCpJ4AX8jFZ9KFBOz"
        const val VALUE = "jqI4IsHVJabM4i/lCYgJfASXdbUfA+OBFXtsGr5e1bhTUHCMyprwRXHOG3VWefszH0NZdmupU79gwFxmxRpEow=="
    }
}
