package io.github.yuroyami.kitepdf.crypto.sig

import io.github.yuroyami.kitepdf.PdfDate
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfSignatureValidation.Status
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.PdfSigner
import io.github.yuroyami.kitepdf.writer.StandardFont
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What PdfSigner writes about a signature and how its widget looks (ISO 32000-1, 12.8.1 and 12.7.4.5; #922). */
class PdfSignerOptionsTest {

    private companion object {
        val root = SigFixtures.certificate("Options Root", SigFixtures.rsaKeys(), issuer = null, ca = true, serial = 1)
        val signer = SigFixtures.certificate("Options Signer", SigFixtures.rsaKeys(), issuer = root, ca = false, serial = 2)
        val when_ = PdfDate(2026, 9, 28, 12, 0, 0, 'Z', 0, 0)
    }

    private fun plain(): ByteArray = PdfBuilder().page(300.0, 300.0) { text(StandardFont.Helvetica, 12.0, 20.0, 250.0, "Contract") }.build()

    private fun sign(pdf: ByteArray, field: String, rect: KiteRectangle?, options: PdfSigner.Options): ByteArray {
        val doc = PdfDocument.open(pdf)
        val signer = PdfSigner(doc, doc.edit(), placeholderSize = 8192)
        signer.prepareSignature(field, rect, 0, options)
        val target = signer.saveForSigning()
        val signed = SigFixtures.concat(listOf(target.bytes.copyOfRange(0, target.byteRange[1]), target.bytes.copyOfRange(target.byteRange[2], target.bytes.size)))
        return PdfSigner.embedSignature(target.bytes, target.byteRange, SigFixtures.cms(PdfSignerOptionsTest.signer, listOf(PdfSignerOptionsTest.signer, root), signed))
    }

    private val options = PdfSigner.Options(name = "Ada Lovelace", reason = "I approve", location = "London", contactInfo = "ada@example.org", signingTime = when_)

    @Test
    fun theEntriesReadBack() {
        val out = sign(plain(), "Approval", null, options)
        val signature = PdfDocument.open(out).signatures.single()
        assertEquals("Ada Lovelace", signature.name)
        assertEquals("I approve", signature.reason)
        assertEquals("London", signature.location)
        assertEquals("ada@example.org", signature.contactInfo)
        assertEquals(when_, signature.signingTime)
        assertEquals(Status.Valid, signature.validate(listOf(root.cert)).status)
        val widget = PdfDocument.open(out).formFields.single { it.fullyQualifiedName == "Approval" }
        assertNull(widget.fieldDict["AP"], "an invisible signature has no appearance")
    }

    @Test
    fun aVisibleSignatureDrawsTheDefaultAppearance() {
        val out = sign(plain(), "Approval", KiteRectangle(20.0, 20.0, 220.0, 80.0), options)
        val doc = PdfDocument.open(out)
        val field = doc.formFields.single { it.fullyQualifiedName == "Approval" }
        val look = assertNotNull(field.fieldDict.getDict("AP", doc)?.get("N")?.resolve(doc) as? PdfStream)
        val content = FilterChain.decode(look).decodeToString()
        assertContains(content, "Digitally signed by Ada Lovelace")
        assertContains(content, "Reason: I approve")
        assertContains(content, "Date: 2026-09-28 12:00:00 Z")
        assertEquals(Status.Valid, doc.signatures.single().validate(listOf(root.cert)).status)
    }

    @Test
    fun anAppearanceOfTheAppsOwn() {
        val custom = PdfSigner.Options(name = "Ada", appearance = { w, h -> setFillRgb(0.0, 0.0, 1.0); rectangle(0.0, 0.0, w, h / 2); fill() })
        val out = sign(plain(), "Approval", KiteRectangle(20.0, 20.0, 120.0, 60.0), custom)
        val doc = PdfDocument.open(out)
        val look = doc.formFields.single { it.fullyQualifiedName == "Approval" }.fieldDict.getDict("AP", doc)?.get("N")?.resolve(doc) as PdfStream
        val content = FilterChain.decode(look).decodeToString()
        assertContains(content, "0 0 100 20 re")
    }

    @Test
    fun aDocumentWithAnUnfilledPlaceholderCanBeSignedAgain() {
        // The first saveForSigning leaves its placeholder, never filled, in the file.
        val doc = PdfDocument.open(plain())
        val abandoned = PdfSigner(doc, doc.edit(), placeholderSize = 8192).apply { prepareSignature("Abandoned") }.saveForSigning().bytes
        val out = sign(abandoned, "Second", null, PdfSigner.Options(name = "Second signer"))
        val second = PdfDocument.open(out).signatures.single { it.field.fullyQualifiedName == "Second" }
        assertEquals(Status.Valid, second.validate(listOf(root.cert)).status)
    }

    @Test
    fun popplerReadsTheSignature() {
        assumeTrue("Poppler's pdfsig is not installed", runCatching { ProcessBuilder("pdfsig", "-v").start().waitFor(10, TimeUnit.SECONDS) }.getOrDefault(false))
        val file = File.createTempFile("signed", ".pdf").apply { writeBytes(sign(plain(), "Approval", null, options)); deleteOnExit() }
        val process = ProcessBuilder("pdfsig", "-nocert", file.path).redirectErrorStream(true).start()
        val output = process.inputStream.readBytes().decodeToString()
        process.waitFor(30, TimeUnit.SECONDS)
        // This Poppler prints the field and the signer but not /Reason or /Location.
        assertContains(output, "Signature Field Name: Approval")
        assertContains(output, "Signer Certificate Common Name: Options Signer")
        assertTrue("Reason" !in output || "I approve" in output, output)

        file.writeBytes(sign(sign(formToSign(), "SignHere", null, options), "Second", null, options))
        val both = ProcessBuilder("pdfsig", "-nocert", file.path).redirectErrorStream(true).start().run { inputStream.readBytes().decodeToString().also { waitFor(30, TimeUnit.SECONDS) } }
        assertEquals(listOf("Second", "SignHere"), Regex("Signature Field Name: (\\S+)").findAll(both).map { it.groupValues[1] }.toList().sorted(), both)
    }

    /** A form with a text field and an empty signature field that its author placed and gave a lock (#1110). */
    private fun formToSign(
        name: String = "/FT /Tx /T (Name) /V (before)",
        toSign: String = "/T (SignHere) /Lock << /Type /SigFieldLock /Action /Include /Fields [(Name)] >>",
    ): ByteArray {
        val sb = StringBuilder("%PDF-1.7\n")
        val offsets = IntArray(6)
        fun obj(n: Int, body: String) { offsets[n] = sb.length; sb.append("$n 0 obj\n$body\nendobj\n") }
        obj(1, "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 5 0 R] >> >>")
        obj(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
        obj(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 300] /Annots [4 0 R 5 0 R] >>")
        obj(4, "<< /Type /Annot /Subtype /Widget $name /Rect [20 200 200 220] /F 4 /P 3 0 R >>")
        obj(5, "<< /Type /Annot /Subtype /Widget /FT /Sig $toSign /Rect [20 40 180 90] /F 4 /P 3 0 R >>")
        val xref = sb.length
        sb.append("xref\n0 6\n0000000000 65535 f \n")
        for (n in 1..5) sb.append(offsets[n].toString().padStart(10, '0') + " 00000 n \n")
        sb.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return sb.toString().encodeToByteArray()
    }

    @Test
    fun anEmptySignatureFieldOfTheFormIsSigned() {
        val out = sign(formToSign(), "SignHere", null, options)
        val doc = PdfDocument.open(out)
        val field = doc.formFields.single { it.fullyQualifiedName == "SignHere" }
        assertEquals(listOf("Name", "SignHere"), doc.formFields.map { it.fullyQualifiedName })
        assertEquals(KiteRectangle(20.0, 40.0, 180.0, 90.0), field.rect)
        assertEquals(2, doc.pages[0].annotations.size)
        assertNotNull(field.widgetDict["AP"], "a visible field shows the signature")
        val reference = field.fieldDict.getDict("V", doc)!!.getArray("Reference", doc)!!.single() as PdfDictionary
        assertEquals("FieldMDP", reference.getName("TransformMethod"))
        assertEquals("Include", reference.getDict("TransformParams", doc)!!.getName("Action"))
        assertEquals(Status.Valid, doc.signatures.single().validate(listOf(root.cert)).status)
        // The lock names the text field, so filling it in after the signature is not allowed.
        val filled = doc.edit().apply { setTextFieldValue(doc.formField("Name")!!, "after") }.saveIncremental()
        val result = PdfDocument.open(filled).signatures.single().validate(listOf(root.cert))
        assertEquals(false, result.areChangesPermitted, "${result.changes}")
    }

    @Test
    fun aNameThatCannotBeSignedIsRefused() {
        val once = sign(formToSign(), "SignHere", null, options)
        assertContains(assertFailsWith<IllegalArgumentException> { sign(once, "SignHere", null, options) }.message!!, "SignHere")
        assertContains(assertFailsWith<IllegalArgumentException> { sign(once, "Name", null, options) }.message!!, "Name")
        assertContains(assertFailsWith<IllegalArgumentException> { sign(once, "a.b", null, options) }.message!!, "a.b")
        assertEquals(2, PdfDocument.open(sign(once, "Second", null, options)).signatures.size)
    }

    /** A new root field of that name would be a second field of the same full name (12.7.3.2). */
    @Test
    fun theNameOfAGroupOfFieldsIsRefused() {
        val group = PdfDocument.open(formToSign())
        val editor = group.edit()
        val child = editor.addObject(PdfDictionary(mapOf("FT" to PdfName("Tx"), "T" to PdfString("b".encodeToByteArray()))))
        val parent = editor.addObject(PdfDictionary(mapOf("T" to PdfString("a".encodeToByteArray()), "Kids" to PdfArray(listOf(child)))))
        val form = group.catalog.getDict("AcroForm", group)!!
        val fields = PdfArray(form.getArray("Fields", group)!!.toList() + parent)
        editor.updateObject(group.trailer["Root"] as PdfReference, PdfDictionary(group.catalog.map + ("AcroForm" to PdfDictionary(form.map + ("Fields" to fields)))))
        val pdf = editor.saveIncremental()
        assertContains(PdfDocument.open(pdf).formFields.map { it.fullyQualifiedName }, "a.b")
        assertContains(assertFailsWith<IllegalArgumentException> { sign(pdf, "a", null, options) }.message!!, "group")
        assertEquals(1, PdfDocument.open(sign(pdf, "ab", null, options)).signatures.size)
    }

    /** An entry whose value is null is the same as none (ISO 32000-1, 7.3.9), so such a field is not signed yet (#1407). */
    @Test
    fun signingAFieldWithANullValueLeavesAnEarlierSignatureWhole() {
        val pdf = formToSign(name = "/FT /Sig /T (First)", toSign = "/T (Second) /V null")
        val both = PdfDocument.open(sign(sign(pdf, "First", null, options), "Second", null, options))
        assertEquals(2, both.signatures.size)
        for (signature in both.signatures) {
            val result = signature.validate(listOf(root.cert))
            assertEquals(Status.Valid, result.status, result.detail)
            assertTrue(result.areChangesPermitted, "${signature.field.fullyQualifiedName}: ${result.changes}")
        }
    }

    @Test
    fun eachArchiveTimestampHasAFieldOfItsOwn() {
        fun stamp(pdf: ByteArray): ByteArray {
            val doc = PdfDocument.open(pdf)
            return PdfSigner(doc, doc.edit(), placeholderSize = 64).apply { prepareDocumentTimestamp() }.saveForSigning().bytes
        }
        val doc = PdfDocument.open(stamp(stamp(plain())))
        assertEquals(listOf("DocTimeStamp", "DocTimeStamp2"), doc.formFields.map { it.fullyQualifiedName })
    }

    /** A one-page form with a text field Name, certified at [level]. */
    private fun certified(level: Int): ByteArray {
        val sb = StringBuilder("%PDF-1.7\n")
        val offsets = IntArray(5)
        fun obj(n: Int, body: String) { offsets[n] = sb.length; sb.append("$n 0 obj\n$body\nendobj\n") }
        obj(1, "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] >> >>")
        obj(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
        obj(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 300] /Annots [4 0 R] >>")
        obj(4, "<< /Type /Annot /Subtype /Widget /FT /Tx /T (Name) /Rect [20 200 200 220] /F 4 /P 3 0 R /V (before) >>")
        val xref = sb.length
        sb.append("xref\n0 5\n0000000000 65535 f \n")
        for (n in 1..4) sb.append(offsets[n].toString().padStart(10, '0') + " 00000 n \n")
        sb.append("trailer\n<< /Size 5 /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return sign(sb.toString().encodeToByteArray(), "Certification", null, PdfSigner.Options(name = "Author", certificationLevel = level))
    }

    @Test
    fun aCertificationReadsBackAtEachLevel() {
        for (level in 1..3) {
            val doc = PdfDocument.open(certified(level))
            val signature = doc.signatures.single()
            assertEquals(level, signature.certificationLevel)
            assertEquals(Status.Valid, signature.validate(listOf(root.cert)).status)
            val perms = assertNotNull(doc.catalog.getDict("Perms", doc))
            assertEquals(doc.formFields.single { it.fullyQualifiedName == "Certification" }.fieldDict["V"], perms["DocMDP"])
        }
    }

    @Test
    fun aFormFillAfterACertificationIsJudgedByItsLevel() {
        for ((level, permitted) in listOf(1 to false, 2 to true)) {
            val doc = PdfDocument.open(certified(level))
            val filled = doc.edit().apply { setTextFieldValue(doc.formFields.single { it.fullyQualifiedName == "Name" }, "after") }.saveIncremental()
            val result = PdfDocument.open(filled).signatures.single().validate(listOf(root.cert))
            assertEquals(Status.Valid, result.status, result.detail)
            assertEquals(permitted, result.areChangesPermitted, "level $level: ${result.changes}")
        }
    }

    @Test
    fun aSignedDocumentCannotBeCertified() {
        val signed = sign(plain(), "Approval", null, options)
        val doc = PdfDocument.open(signed)
        val signer = PdfSigner(doc, doc.edit(), placeholderSize = 8192)
        kotlin.test.assertFailsWith<IllegalArgumentException> { signer.prepareSignature("Late", null, 0, PdfSigner.Options(certificationLevel = 2)) }
        kotlin.test.assertFailsWith<IllegalArgumentException> { PdfSigner.Options(certificationLevel = 4) }
    }
}
