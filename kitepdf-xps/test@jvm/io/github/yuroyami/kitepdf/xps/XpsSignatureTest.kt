package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteRevocation
import io.github.yuroyami.kitepdf.core.KiteSignatureMethod
import io.github.yuroyami.kitepdf.core.KiteSignatureStatus
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureDraft
import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalForm
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.difftest.TestSigner
import io.github.yuroyami.kitepdf.difftest.XpsSchemas
import io.github.yuroyami.kitepdf.difftest.orOracle
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Signatures of XPS documents: ECMA-388, 17.2, on ECMA-376 part 2, 10. */
class XpsSignatureTest {
    private companion object {
        val root = TestSigner.rsa("Root", isIssuer = true)
        val ada = TestSigner.rsa("Ada", root)
        val grace = TestSigner.ec("Grace", issuer = root)
        val stranger = TestSigner.rsa("Stranger")
        const val TIME = 1_798_102_800L
        val folder = File("build/xps-signatures").apply { mkdirs() }
    }

    private val request = XpsSignatureRequest("Approval", "Ada", "I agree & <accept>", 1_800_000_000, "London", pageIndex = 1, x = 72.0, y = 700.5)

    private fun sample(flavor: XpsFlavor = XpsFlavor.OpenXps): ByteArray = XpsBuilder(flavor)
        .metadata { title = "Contract" }
        .thumbnail(XpsSample.picture("png", 16, 16))
        .printTicket(XpsSample.TICKET.encodeToByteArray())
        .page(300.0, 400.0) {
            printTicket = XpsSample.TICKET.encodeToByteArray()
            text("First page", 36.0, 60.0, font(XpsSample.fontFile("DejaVuSans.ttf")), 18.0)
            image(XpsSample.picture("jpg"), 36.0, 100.0, 60.0, 40.0)
        }
        .page(300.0, 400.0) { text("Second page", 36.0, 60.0, font(XpsSample.fontFile("DejaVuSans.ttf")), 18.0) }
        .newDocument()
        .page(300.0, 400.0) { image(XpsSample.picture("png"), 36.0, 100.0, 60.0, 40.0) }
        .outline(listOf(XpsOutlineItem("Start", XpsLink.Page(0))))
        .signatureRequest(request)
        .build()

    private fun sign(
        xps: ByteArray, by: TestSigner = ada, method: KiteSignatureMethod? = null, request: XpsSignatureRequest? = null, core: Boolean = true, more: Boolean = true,
    ): ByteArray {
        val signer = XpsSigner(XpsDocument.open(xps), by.chain, TIME, method, request, core, more)
        return signer.embed(by.sign(signer.method, signer.signedBytes))
    }

    private fun check(xps: ByteArray, index: Int = 0): XpsSignatureValidation = XpsDocument.open(xps).signatures[index].validate(listOf(root.certificate))

    private fun change(xps: ByteArray, block: ZipPackage.() -> Unit): ByteArray = ZipPackage(ZipReader(xps)).apply(block).toByteArray()

    private fun ZipPackage.edit(name: String, from: String, to: String) {
        val text = read(name)!!.decodeToString()
        assertContains(text, from)
        put(name, text.replaceFirst(from, to).encodeToByteArray())
    }

    private val signed by lazy { sign(sample()) }
    private val signaturePart = "package/services/digital-signature/xml-signature/kite1.psdsxs"

    @Test
    fun a_signed_document_is_valid_in_both_flavours_and_by_every_method() {
        for (flavor in XpsFlavor.entries) {
            val plain = sample(flavor)
            for (method in KiteSignatureMethod.entries) {
                val by = if (method.name.startsWith("Ecdsa")) grace else ada
                val bytes = sign(plain, by, method)
                val result = check(bytes)
                assertEquals(XpsSignatureState.Valid, result.state, "$flavor $method: ${result.detail}")
                assertNull(result.detail)
                assertTrue(result.isTrusted)
                assertEquals(true, result.certificatesValidAtSigning)
                assertEquals(listOf(by.name, "Root"), result.chain.map { it.commonName })
                if (method.name.endsWith("Sha256")) File(folder, "${flavor.name}-${method.name}.${flavor.extension}").writeBytes(bytes)
            }
            assertEquals(emptyList(), if (XpsSchemas.isThere) XpsSchemas.findings(sign(plain)) else emptyList())
        }
        for (curve in listOf("secp384r1", "secp521r1")) {
            val by = TestSigner.ec("Grace", curve, root)
            assertEquals(XpsSignatureState.Valid, check(sign(sample(), by)).state, curve)
        }
    }

    @Test
    fun a_signature_says_what_it_covers_and_leaves_every_part_alone() {
        val plain = sample()
        val bytes = sign(plain)
        assertContentEquals(bytes, sign(plain))
        val signature = XpsDocument.open(bytes).signatures.single()
        assertEquals(TIME, signature.signingTime)
        assertEquals("Signature1", signature.id)
        assertTrue(signature.coversCoreProperties && signature.allowsMoreSignatures)
        val before = ZipReader(plain); val after = ZipReader(bytes)
        val structural = setOf("[Content_Types].xml", "_rels/.rels")
        for (name in before.names - structural) assertContentEquals(before.read(name), after.read(name), name)
        val unsigned = before.names.filter { !it.endsWith(".rels") && it !in signature.parts }
        assertEquals(setOf("[Content_Types].xml", "Metadata/Job_PT.xml", "Documents/1/Metadata/Page1_PT.xml"), unsigned.toSet())
        assertTrue(!XpsDocument.open(sign(plain, core = false)).signatures.single().coversCoreProperties)
        assertEquals(XpsSignatureState.Valid, check(sign(plain, core = false)).state)
        assertEquals(TIME, XpsDocument.open(bytes).signatures.single().signingTime)
    }

    @Test
    fun a_signature_by_somebody_unknown_is_questionable() {
        val result = check(sign(sample(), stranger))
        assertEquals(XpsSignatureState.Questionable, result.state)
        assertEquals(KiteSignatureStatus.Valid, result.status)
        assertTrue(!result.isTrusted)
        assertEquals(XpsSignatureState.Questionable, XpsDocument.open(signed).signatures.single().validate().state)
    }

    @Test
    fun a_revoked_certificate_makes_a_signature_questionable() {
        val signature = XpsDocument.open(signed).signatures.single()
        val good = signature.validate(listOf(root.certificate), listOf(root.revocationList()))
        assertEquals(XpsSignatureState.Valid, good.state, good.detail)
        assertEquals(KiteRevocation.Good, good.signer?.revocation)
        val revoked = signature.validate(listOf(root.certificate), listOf(root.revocationList(ada)))
        assertEquals(XpsSignatureState.Questionable, revoked.state)
        assertEquals(KiteRevocation.Revoked, revoked.signer?.revocation)
        assertEquals("the chain is not trusted: the certificate of Ada was revoked", revoked.detail)
        assertTrue(!revoked.isTrusted)
    }

    @Test
    fun a_second_signature_leaves_the_first_one_valid_unless_that_forbids_it() {
        val twice = sign(signed, grace)
        assertEquals(listOf("Signature1", "Signature2"), XpsDocument.open(twice).signatures.map { it.id })
        for (i in 0..1) assertEquals(XpsSignatureState.Valid, check(twice, i).state, "$i ${check(twice, i).detail}")
        val last = sign(signed, more = false)
        val document = XpsDocument.open(last)
        assertEquals(listOf(true, false), document.signatures.map { it.allowsMoreSignatures })
        for (i in 0..1) assertEquals(XpsSignatureState.Valid, check(last, i).state, "$i ${check(last, i).detail}")
        assertEquals(listOf("Signature2"), XpsSigner(document, grace.chain, TIME).brokenSignatures.map { it.id })
        val third = sign(last, grace)
        assertEquals(listOf(XpsSignatureState.Valid, XpsSignatureState.Broken, XpsSignatureState.Valid), List(3) { check(third, it).state })
    }

    @Test
    fun what_does_not_change_a_part_does_not_break_a_signature() {
        val source = ZipReader(signed)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.setLevel(9)
            for (name in source.names.reversed()) { zip.putNextEntry(ZipEntry(name)); zip.write(source.read(name)!!); zip.closeEntry() }
        }
        assertEquals(XpsSignatureState.Valid, check(out.toByteArray()).state)
        // The print ticket of a page is not signed, and the spaces of a relationships part do not count.
        val other = change(signed) {
            edit("Documents/1/Metadata/Page1_PT.xml", "version=\"1\"", "version=\"2\"")
            edit("Documents/1/Pages/_rels/1.fpage.rels", "<Relationship ", "\n  <!-- a note --><Relationship ")
        }
        assertEquals(XpsSignatureState.Valid, check(other).state)
    }

    @Test
    fun each_change_of_the_document_breaks_the_signature() {
        fun broken(expected: KiteSignatureStatus, part: String?, block: ZipPackage.() -> Unit): XpsSignatureValidation {
            val result = check(change(signed, block))
            assertEquals(XpsSignatureState.Broken, result.state, "$part: $result")
            assertEquals(expected, result.status, "$part: $result")
            assertTrue(!result.isTrusted || expected == KiteSignatureStatus.Valid)
            return result
        }
        val page = "Documents/1/Pages/1.fpage"
        val font = ZipReader(signed).names.first { it.endsWith(".odttf") }
        assertEquals(listOf(page), broken(KiteSignatureStatus.DigestMismatch, page) { edit(page, "Width=\"400\"", "Width=\"401\"") }.changedParts)
        assertEquals(listOf(font), broken(KiteSignatureStatus.DigestMismatch, font) { put(font, read(font)!!.also { it[it.size - 1] = (it.last() + 1).toByte() }) }.changedParts)
        assertEquals(listOf(font), broken(KiteSignatureStatus.DigestMismatch, font) { remove(font) }.missingParts)
        val rels = "Documents/1/Pages/_rels/1.fpage.rels"
        broken(KiteSignatureStatus.DigestMismatch, rels) { edit(rels, "</Relationships>", "<Relationship Id=\"New\" Type=\"${XpsFlavor.OpenXps.relationship(XpsNames.RESOURCE)}\" Target=\"/$page\"/></Relationships>") }
        broken(KiteSignatureStatus.DigestMismatch, "type") { edit("[Content_Types].xml", XpsNames.TYPE_FONT, "application/vnd.ms-opentype") }
        broken(KiteSignatureStatus.DigestMismatch, "core") { edit("docProps/core.xml", "Contract", "Contrast") }
        // The value of the signature no longer holds.
        broken(KiteSignatureStatus.Invalid, "certificate") {
            edit(signaturePart, java.util.Base64.getEncoder().encodeToString(ada.certificate), java.util.Base64.getEncoder().encodeToString(stranger.certificate))
        }
        broken(KiteSignatureStatus.DigestMismatch, "time") { edit(signaturePart, "<Value>2026", "<Value>2027") }
        broken(KiteSignatureStatus.DigestMismatch, "reference") {
            put(signaturePart, read(signaturePart)!!.decodeToString().replaceFirst(Regex("<Reference URI=\"/Documents.*?</Reference>"), "").encodeToByteArray())
        }
        broken(KiteSignatureStatus.Malformed, "id") { edit(signaturePart, "</Signature>", "<Object Id=\"idPackageObject\"/></Signature>") }
    }

    @Test
    fun a_page_that_is_added_does_not_pass() {
        val sequence = "FixedDocumentSequence.fdseq"
        val result = check(change(signed) { edit(sequence, "</FixedDocumentSequence>", "<DocumentReference Source=\"/Documents/1/FixedDocument.fdoc\"/></FixedDocumentSequence>") })
        assertEquals(listOf(sequence), result.changedParts)
        // A thumbnail of a page changes no signed part, and its relationship is of a type that the signature did not select.
        val added = check(change(signed) {
            edit("Documents/2/Pages/_rels/1.fpage.rels", "</Relationships>", "<Relationship Id=\"T\" Type=\"${XpsNames.REL_THUMBNAIL}\" Target=\"/Metadata/New.png\"/></Relationships>")
            put("Metadata/New.png", XpsSample.picture("png", 8, 8))
        })
        assertEquals(XpsSignatureState.Broken, added.state, "$added")
        assertEquals(KiteSignatureStatus.Valid, added.status)
        assertEquals(listOf("Metadata/New.png"), added.unsignedParts)
    }

    @Test
    fun a_part_that_is_there_twice_makes_every_signature_malformed() {
        val result = check(change(signed) { put("documents/1/pages/1.FPAGE", "<FixedPage/>".encodeToByteArray()) })
        assertEquals(KiteSignatureStatus.Malformed, result.status)
        assertEquals(XpsSignatureState.Broken, result.state)
        // Two entries with the very same name: the signed one comes last, and another program may show the first.
        val page = "Documents/1/Pages/1.fpage"
        val other = "Documents/1/Pages/~.fpage"
        val latin = Charsets.ISO_8859_1
        val twice = change(signed) { assertTrue(page in names); put(other, "<FixedPage/>".encodeToByteArray(), index = 0) }.toString(latin).replace(other, page).toByteArray(latin)
        assertEquals(setOf(page), ZipReader(twice).repeatedNames)
        assertEquals(KiteSignatureStatus.Malformed, check(twice).status)
    }

    /** [signed] with a signature that somebody else made, over the references of the first one as [change] gives them. */
    private fun resigned(time: String = "2026-12-24T09:00:00Z", change: (List<String>) -> List<String>): ByteArray {
        val text = ZipReader(signed).read(signaturePart)!!.decodeToString()
        val references = change(Regex("<Reference URI=\"/.*?</Reference>").findAll(text).map { it.value }.toList())
        val content = packageObjectMarkup(references, "Signature1", time)
        val draft = XmlSignatureDraft(
            KiteSignatureMethod.RsaSha256, ada.chain, "Signature1", XmlCanonicalForm.Xml10, null,
            listOf(XmlSignatureDraft.SignedObject(OpcNames.PACKAGE_OBJECT, null, content)),
        ) { it }
        return change(signed) { put(signaturePart, draft.embed(ada.sign(KiteSignatureMethod.RsaSha256, draft.signedBytes))) }
    }

    @Test
    fun a_signature_whose_time_does_not_read_says_that_nobody_checked_the_dates() {
        val result = check(resigned("yesterday") { it })
        assertEquals(XpsSignatureState.Valid, result.state, result.detail)
        assertTrue(result.isTrusted)
        assertNull(result.certificatesValidAtSigning)
        assertEquals("the signature states no signing time, so the validity dates of its certificates were not checked", result.detail)
    }

    @Test
    fun the_signing_policy_says_what_a_signature_covers() {
        val method = KiteSignatureMethod.RsaSha256
        fun reference(part: String, type: String, bytes: ByteArray, types: List<String>? = null) =
            partReferenceMarkup(part, type, XmlSignatureDraft.digestAlgorithm(method), XmlSignatureDraft.digest(method, bytes), types)
        assertEquals(XpsSignatureState.Valid, check(resigned { it }).state, "${check(resigned { it })}")

        val less = check(resigned { all -> all.filter { "Pages/2.fpage?" !in it } })
        assertEquals(XpsSignatureState.Broken to KiteSignatureStatus.Valid, less.state to less.status)
        assertEquals(listOf("Documents/1/Pages/2.fpage"), less.unsignedParts)
        assertEquals(XpsSignatureState.Broken, check(resigned { all -> all.filter { "Pages/_rels/2.fpage" !in it } }).state)

        // The list of types is a file of the package that no signature may cover, and a relationship to one signature is another.
        val types = ZipReader(signed).read("[Content_Types].xml")!!
        val typed = change(resigned { it + reference("other.txt", "text/plain", types) }) {
            edit("[Content_Types].xml", "</Types>", "<Default Extension=\"txt\" ContentType=\"text/plain\"/></Types>")
            put("other.txt", types)
        }
        assertEquals(XpsSignatureState.Incompliant, check(typed).state, "${check(typed)}")
        assertContains(check(typed).detail.orEmpty(), "other.txt")

        val origin = "package/services/digital-signature/_rels/origin.psdsor.rels"
        val relationships = OpcRelationships.parse(ZipReader(signed).read(origin)!!, "package/services/digital-signature/origin.psdsor")
        val group = reference(origin, XpsNames.TYPE_RELATIONSHIPS, relationships.transformed(emptySet(), setOf(OpcNames.REL_SIGNATURE)), listOf(OpcNames.REL_SIGNATURE))
        assertEquals(XpsSignatureState.Valid, check(resigned { it + group }).state)
        val alone = group.replace(Regex("<RelationshipsGroupReference (\\S+) SourceType=\"[^\"]*\"/>"), "<RelationshipReference $1 SourceId=\"${relationships.all[0].id}\"/>")
        assertEquals(XpsSignatureState.Incompliant, check(resigned { it + alone }).state, "${check(resigned { it + alone })}")
        val outside = check(resigned { it + group.replaceFirst("URI=\"/", "URI=\"http://example.org/") })
        assertEquals(KiteSignatureStatus.Unsupported, outside.status)
    }

    @Test
    fun markup_that_nobody_understands_is_not_signed() {
        val page = "Documents/1/Pages/1.fpage"
        val foreign = change(sample()) { edit(page, " xmlns=", " xmlns:mc=\"${OpcNames.MARKUP_COMPATIBILITY}\" xmlns:v=\"http://example.org/v\" mc:Ignorable=\"v\" v:Extra=\"1\" xmlns=") }
        assertContains(assertFailsWith<IllegalStateException> { sign(foreign) }.message.orEmpty(), "example.org/v")
        val unused = change(sample()) { edit(page, " xmlns=", " xmlns:mc=\"${OpcNames.MARKUP_COMPATIBILITY}\" xmlns:v=\"http://example.org/v\" mc:Ignorable=\"v\" xmlns=") }
        assertEquals(XpsSignatureState.Valid, check(sign(unused)).state)
        val font = ZipReader(sample()).names.first { it.endsWith(".odttf") }
        assertFailsWith<IllegalStateException> { sign(change(sample()) { remove(font) }) }
        assertFailsWith<IllegalStateException> { sign(change(sample()) { remove("Documents/1/Pages/_rels/1.fpage.rels") }) }
    }

    @Test
    fun a_request_is_read_and_answered() {
        for (flavor in XpsFlavor.entries) {
            val document = XpsDocument.open(sample(flavor))
            val read = document.signatureRequests.single()
            assertEquals(listOf<Any?>("Approval", "Ada", "I agree & <accept>", 1_800_000_000L, "London", 1), listOf(read.id, read.signerName, read.intent, read.signBy, read.location, read.pageIndex))
            assertEquals(72.0, read.x, 0.001); assertEquals(700.5, read.y, 0.001)
            val bytes = sign(sample(flavor), request = read)
            val signature = XpsDocument.open(bytes).signatures.single()
            assertEquals("Approval", signature.id)
            assertEquals("Ada", signature.request?.signerName)
            assertEquals(XpsSignatureState.Valid, check(bytes).state)
            assertFailsWith<IllegalArgumentException> { sign(bytes, request = read) }
        }
        assertFailsWith<IllegalArgumentException> { sign(sample(), request = XpsSignatureRequest("Other")) }
        assertFailsWith<IllegalArgumentException> { XpsBuilder().page { }.signatureRequest(XpsSignatureRequest("two words")) }
        assertFailsWith<IllegalArgumentException> { XpsBuilder().page { }.signatureRequest(XpsSignatureRequest("A", pageIndex = 1)).build() }
    }

    @Test
    fun the_editor_adds_requests_and_drops_signatures() {
        val editor = XpsDocument.open(signed).edit()
        editor.signatureRequest(XpsSignatureRequest("Second", pageIndex = 0, x = 10.0))
        editor.signatureRequest(XpsSignatureRequest("Third", pageIndex = 2))
        assertFailsWith<IllegalArgumentException> { editor.signatureRequest(XpsSignatureRequest("Approval")) }
        editor.removePage(1)
        val saved = editor.save()
        val document = XpsDocument.open(saved)
        assertTrue(!document.isSigned && document.signatures.isEmpty())
        assertEquals(listOf("Approval" to null, "Second" to 0, "Third" to 1), document.signatureRequests.map { it.id to it.pageIndex })
        if (XpsSchemas.isThere) assertEquals(emptyList(), XpsSchemas.findings(saved))
        assertEquals(XpsSignatureState.Valid, check(sign(saved)).state)
    }

    @Test
    fun a_wrong_value_is_refused() {
        val signer = XpsSigner(XpsDocument.open(sample()), ada.chain, TIME)
        assertFailsWith<IllegalArgumentException> { signer.embed(ByteArray(256)) }
        assertFailsWith<IllegalArgumentException> { signer.embed(stranger.sign(signer.method, signer.signedBytes)) }
        assertFailsWith<IllegalArgumentException> { XpsSigner(XpsDocument.open(sample()), ada.chain, TIME, KiteSignatureMethod.EcdsaSha256) }
    }

    /** [XpsSample] has every kind of part. */
    @Test
    fun the_whole_sample_can_be_signed() {
        for (flavor in XpsFlavor.entries) {
            val bytes = sign(XpsSample.build(flavor))
            File(folder, "sample-${flavor.name}.${flavor.extension}").writeBytes(bytes)
            assertEquals(XpsSignatureState.Valid, check(bytes).state, "${check(bytes)}")
        }
    }

    /**
     * The documents of `KITEPDF_OPC_SIGNATURES`, a folder with signed Office files such as those of the
     * tests of Apache POI (Apache License 2.0), which has them in `test-data/xmldsign`. They are OPC
     * packages, but no XPS, so this checks the layer under the policy.
     */
    @Test
    fun signatures_of_office_check() {
        val files = System.getenv("KITEPDF_OPC_SIGNATURES")?.let(::File)?.listFiles()
            ?.filter { it.extension in setOf("docx", "xlsx", "pptx") }?.sortedBy { it.name }
            ?.takeIf { it.isNotEmpty() }.orOracle("The folder with signed Office files (KITEPDF_OPC_SIGNATURES)")
        val counts = HashMap<String, Int>()
        for (file in files) {
            val zip = ZipReader(file.readBytes())
            val pack = XpsPackage(zip)
            val names = XpsFiles(zip)
            val signatures = names.relations("").filter { it.type == OpcNames.REL_ORIGIN }.flatMap { names.relations(it.target!!) }.filter { it.type == OpcNames.REL_SIGNATURE }.map { it.target!! }
            counts[file.name] = signatures.size
            for (part in signatures) {
                val parts = OpcParts(zip.names, pack::read)
                val signature = OpcSignature(part, parseXml(pack.read(part)!!, part))
                val result = signature.verify(parts)
                assertEquals(KiteSignatureStatus.Valid, result.status, "${file.name} $part: ${result.detail}")
                val covered = signature.covered(result).first { OpcParts.sourceOf(it.name!!) == null }.name!!
                val changed = OpcParts(zip.names) { name -> pack.read(name)?.let { if (name == covered) it + 32 else it } }
                assertEquals(KiteSignatureStatus.DigestMismatch, OpcSignature(part, parseXml(pack.read(part)!!, part)).verify(changed).status, file.name)
            }
        }
        for ((name, count) in counts) {
            if ("unsigned" in name) assertEquals(0, count, name)
            else if ("signed-twice" in name) assertEquals(2, count, name)
            else if ("signed" in name) assertTrue(count > 0, name)
        }
    }

    /** The steps of ECMA-376 part 2, 10.6: relationships by Id and by type, sorted, with their mode, and without the rest. */
    @Test
    fun the_relationships_transform_keeps_what_is_selected() {
        val rels = """<?xml version="1.0"?><!-- c --><r:Relationships xmlns:r="${XpsNames.RELATIONSHIPS}">
            <r:Relationship Id="b" Type="http://example.org/One" Target="b&amp;.xml"/> text
            <r:Relationship Type="http://example.org/two" Id="B" Target="http://example.org/" TargetMode="External"/>
            <r:Relationship Id="a" Type="http://example.org/one" Target="a.xml"/>
            <r:Relationship Id="c" Type="http://example.org/three" Target="c.xml"/></r:Relationships>"""
        fun line(id: String, target: String, mode: String, type: String) = "<Relationship Id=\"$id\" Target=\"$target\" TargetMode=\"$mode\" Type=\"$type\"></Relationship>"
        val expected = "<Relationships xmlns=\"${XpsNames.RELATIONSHIPS}\">" + line("B", "http://example.org/", "External", "http://example.org/two") +
            line("a", "a.xml", "Internal", "http://example.org/one") + line("b", "b&amp;.xml", "Internal", "http://example.org/One") + "</Relationships>"
        val parsed = OpcRelationships.parse(rels.encodeToByteArray(), "x")
        assertEquals(expected, parsed.transformed(setOf("B"), setOf("HTTP://example.org/ONE")).decodeToString())
    }
}
