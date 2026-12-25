package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteSignatureStatus
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** One signed document on every platform, with a key and a value that were made once. The JVM tests have the rest. */
class XpsSignatureFixtureTest {
    /** A document that is written out here, so that a change of [XpsBuilder] does not change what was signed. */
    private fun plain(): ByteArray {
        val ns = "http://schemas.openxps.org/oxps/v1.0"
        val rels = "http://schemas.openxmlformats.org/package/2006/relationships"
        fun relationships(vararg lines: String) = "<Relationships xmlns=\"$rels\">${lines.joinToString("")}</Relationships>"
        val zip = ZipPackage()
        fun put(name: String, text: String) = zip.put(name, text.encodeToByteArray())
        put(
            "[Content_Types].xml",
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                "<Default Extension=\"fdseq\" ContentType=\"application/vnd.ms-package.xps-fixeddocumentsequence+xml\"/><Default Extension=\"fdoc\" ContentType=\"application/vnd.ms-package.xps-fixeddocument+xml\"/>" +
                "<Default Extension=\"fpage\" ContentType=\"application/vnd.ms-package.xps-fixedpage+xml\"/><Default Extension=\"def\" ContentType=\"application/vnd.ms-package.xps-signaturedefinitions+xml\"/></Types>",
        )
        put("_rels/.rels", relationships("<Relationship Id=\"R1\" Type=\"$ns/fixedrepresentation\" Target=\"/All.fdseq\"/>"))
        put("All.fdseq", "<FixedDocumentSequence xmlns=\"$ns\"><DocumentReference Source=\"One.fdoc\"/></FixedDocumentSequence>")
        put("One.fdoc", "<FixedDocument xmlns=\"$ns\"><PageContent Source=\"/Seite%201.fpage\"/></FixedDocument>")
        put("_rels/One.fdoc.rels", relationships("<Relationship Id=\"R1\" Type=\"$ns/signature-definitions\" Target=\"/Ask.def\"/>"))
        put("Ask.def", "<SignatureDefinitions xmlns=\"$ns/signature-definitions\"><SignatureDefinition SpotID=\"Here\" SignerName=\"Ada\"><SpotLocation PageURI=\"/Seite%201.fpage\" StartX=\"96\" StartY=\"192\"/></SignatureDefinition></SignatureDefinitions>")
        put("Seite 1.fpage", "<FixedPage xmlns=\"$ns\" Width=\"200\" Height=\"300\" xml:lang=\"de\"><Path Data=\"M 0,0 L 9,0 9,9 Z\" Fill=\"#FF0000\"/></FixedPage>")
        return zip.toByteArray()
    }

    @Test
    fun a_document_is_signed_checked_and_changed() {
        val document = XpsDocument.open(plain())
        val request = document.signatureRequests.single()
        assertEquals(listOf<Any?>("Here", 0, 72.0, 144.0), listOf(request.id, request.pageIndex, request.x, request.y))
        val certificate = Base64.decode(CERTIFICATE)
        val signer = XpsSigner(document, listOf(certificate), 1_798_102_800, request = request)
        val signed = signer.embed(Base64.decode(VALUE))
        fun check(bytes: ByteArray) = XpsDocument.open(bytes).signatures.single().validate(listOf(certificate))
        val good = check(signed)
        assertEquals(XpsSignatureState.Valid, good.state, good.detail)
        assertEquals("Here", XpsDocument.open(signed).signatures.single().request?.id)
        assertTrue("Seite 1.fpage" in XpsDocument.open(signed).signatures.single().parts)
        val changed = ZipPackage(ZipReader(signed)).apply { put("Seite 1.fpage", read("Seite 1.fpage")!!.decodeToString().replace("#FF0000", "#00FF00").encodeToByteArray()) }
        val bad = check(changed.toByteArray())
        assertEquals(KiteSignatureStatus.DigestMismatch to listOf("Seite 1.fpage"), bad.status to bad.changedParts)
    }

    private companion object {
        const val CERTIFICATE = "MIIBEDCBt6ADAgECAgEHMAoGCCqGSM49BAMCMBIxEDAOBgNVBAMMB0ZpeHR1cmUwHhcNMjUwMTAxMDAwMDAwWhcNMzUwMTAxMDAwMDAwWjASMRAwDgYDVQQDDAdGaXh0dXJlMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEHS7SRb8kot75b2Aka37zh9T84drQqgUyfoY4WfI6zZKBUBchc2xGs7ZqRM92L6AZYcVkxS7OSwxsr7pDTU+JvjAKBggqhkjOPQQDAgNIADBFAiAPn+A6xKcXNhxhYaZYIz3lZtN5zTTI2VG878vgUtTV7wIhAONWo0wgjWSyfyh0Iw+8X16jGFmxCpJ4AX8jFZ9KFBOz"
        const val VALUE = "CG8bQs1mpLnAa1ISd+e5ntfq3d0audtjvF0JfkahoDlxJVzXNEgdCELm9tgxL7nGpPYgJOeKhi/vqGAZgJ5xzg=="
    }
}
