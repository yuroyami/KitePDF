package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.KiteSignatureStatus
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubDocument
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** One signed book on every platform, with a key and a value that were made once. The JVM tests have the rest. */
class EpubSignatureFixtureTest {
    /** A book that is written out here, so that a change of [EpubBuilder] does not change what was signed. */
    private fun plain(): ByteArray {
        val zip = ZipPackage()
        fun put(name: String, text: String) = zip.put(name, text.encodeToByteArray())
        put("mimetype", "application/epub+zip")
        put("META-INF/container.xml", "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\" version=\"1.0\"><rootfiles><rootfile full-path=\"p.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>")
        put(
            "p.opf",
            "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"i\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"i\">x</dc:identifier><dc:title>T</dc:title><dc:language>en</dc:language></metadata>" +
                "<manifest><item id=\"c\" href=\"caf%C3%A9.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"c\"/></spine></package>",
        )
        put("café.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>T</title></head><body><p>Windy.</p></body></html>")
        return zip.toByteArray()
    }

    @Test
    fun a_book_is_signed_checked_and_changed() {
        val certificate = Base64.decode(CERTIFICATE)
        val signer = EpubSigner(EpubDocument.open(plain()), listOf(certificate), 1_798_102_800)
        val signed = signer.embed(Base64.decode(VALUE))
        fun check(bytes: ByteArray) = EpubDocument.open(bytes).signatures.single().validate(listOf(certificate))
        val good = check(signed)
        assertEquals(KiteSignatureStatus.Valid, good.status, good.detail)
        assertTrue(good.isTrusted && good.coversWholeBook)
        assertEquals(1_798_102_800, good.signingTime)
        val changed = ZipPackage(ZipReader(signed)).apply { put("café.xhtml", read("café.xhtml")!!.decodeToString().replace("Windy", "Calm").encodeToByteArray()) }
        val bad = check(changed.toByteArray())
        assertEquals(KiteSignatureStatus.DigestMismatch to listOf("café.xhtml"), bad.status to bad.changedFiles)
    }

    private companion object {
        const val CERTIFICATE = "MIIBEDCBt6ADAgECAgEHMAoGCCqGSM49BAMCMBIxEDAOBgNVBAMMB0ZpeHR1cmUwHhcNMjUwMTAxMDAwMDAwWhcNMzUwMTAxMDAwMDAwWjASMRAwDgYDVQQDDAdGaXh0dXJlMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEHS7SRb8kot75b2Aka37zh9T84drQqgUyfoY4WfI6zZKBUBchc2xGs7ZqRM92L6AZYcVkxS7OSwxsr7pDTU+JvjAKBggqhkjOPQQDAgNIADBFAiAPn+A6xKcXNhxhYaZYIz3lZtN5zTTI2VG878vgUtTV7wIhAONWo0wgjWSyfyh0Iw+8X16jGFmxCpJ4AX8jFZ9KFBOz"
        const val VALUE = "nTEav1iDYnPDBGky0+mHdSjbhKYcdOCqkVnYnqdAGc2Q6RmFqiTW8tmxLATVGlPFbfmu7QzsyqH6v4/nh4EXQQ=="
    }
}
