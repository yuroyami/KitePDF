package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.KiteRevocation
import io.github.yuroyami.kitepdf.core.KiteSignatureMethod
import io.github.yuroyami.kitepdf.core.KiteSignatureStatus
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.difftest.EpubCheck
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.TestSigner
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubFixtures
import io.github.yuroyami.kitepdf.epub.EpubSignature
import io.github.yuroyami.kitepdf.epub.EpubSignatureValidation
import io.github.yuroyami.kitepdf.epub.orOracle
import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Signatures of books in `META-INF/signatures.xml` (EPUB 3.3, 4.2.6.3.6). */
class EpubSignatureTest {
    private companion object {
        val root = TestSigner.rsa("Root", isIssuer = true)
        val ada = TestSigner.rsa("Ada", root)
        val grace = TestSigner.ec("Grace", issuer = root)
        val stranger = TestSigner.rsa("Stranger")
        const val TIME = 1_798_102_800L
        const val SIGNATURES = "META-INF/signatures.xml"
        val folder = File("build/epub-signatures").apply { mkdirs() }
    }

    private val book: ByteArray by lazy {
        EpubBuilder().metadata { title = "The Kite"; languages = listOf("en"); identifier = "urn:isbn:9780000000002"; modified = 1_700_000_000 }
            .chapter("One", "<p>It is windy.</p>")
            .chapter("Two", "<p>It is still windy.</p>")
            .build()
    }

    private fun sign(book: ByteArray, by: TestSigner = ada, method: KiteSignatureMethod? = null, time: Long? = TIME, files: List<String>? = null): ByteArray {
        val signer = EpubSigner(EpubDocument.open(book), by.chain, time, method, files)
        return signer.embed(by.sign(signer.method, signer.signedBytes))
    }

    private fun check(book: ByteArray, index: Int = 0): EpubSignatureValidation = EpubDocument.open(book).signatures[index].validate(listOf(root.certificate))

    private fun change(book: ByteArray, block: ZipPackage.() -> Unit): ByteArray = ZipPackage(ZipReader(book)).apply(block).toByteArray()

    private fun ZipPackage.edit(name: String, from: String, to: String) {
        val text = read(name)!!.decodeToString()
        assertContains(text, from)
        put(name, text.replaceFirst(from, to).encodeToByteArray())
    }

    private fun chapterOf(book: ByteArray): String = ZipReader(book).names.first { it.endsWith(".xhtml") && "nav" !in it }

    /** Unpacks [book] and lets xmlsec1 check its signature [index], every file of the manifest too. */
    private fun xmlsec(book: ByteArray, index: Int): Pair<Int, String> {
        val tool = Oracles.program("xmlsec1").orOracle("xmlsec1")
        val home = File.createTempFile("kitepdf", "book").apply { delete(); mkdirs() }
        try {
            val zip = ZipReader(book)
            for (name in zip.names) File(home, name).apply { parentFile.mkdirs() }.writeBytes(zip.read(name)!!)
            val anchor = File(home, "root.der").apply { writeBytes(root.certificate) }
            val process = ProcessBuilder(
                // Without --verbose, xmlsec1 1.3.9 leaves the counts of the references out.
                tool.path, "--verify", "--verbose", "--verification-gmt-time", "2026-12-24+10:00:00", "--trusted-der", anchor.path,
                "--id-attr:Id", "Object", "--node-xpath", "(//*[local-name()='Signature'])[${index + 1}]", SIGNATURES,
            ).directory(home).redirectErrorStream(true).start()
            val said = process.inputStream.readBytes().decodeToString()
            return process.waitFor() to said
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun a_signed_book_is_valid_and_wholly_covered_by_every_method() {
        for (method in KiteSignatureMethod.entries) {
            val by = if (method.name.startsWith("Ecdsa")) grace else ada
            val signed = sign(book, by, method)
            val result = check(signed)
            assertEquals(KiteSignatureStatus.Valid, result.status, "$method ${result.detail}")
            assertTrue(result.coversWholeBook && result.isTrusted, "$method")
            assertNull(result.detail)
            assertEquals(TIME, result.signingTime)
            assertEquals(true, result.certificatesValidAtSigning)
            assertEquals(listOf(by.name, "Root"), result.chain.map { it.commonName })
            assertEquals(ZipReader(book).names.toList(), result.coveredFiles)
        }
    }

    @Test
    fun every_file_stays_as_it_is_and_the_media_type_comes_first() {
        val signed = sign(book)
        assertContentEquals(signed, sign(book))
        val before = ZipReader(book); val after = ZipReader(signed)
        assertEquals(before.names.toList() + SIGNATURES, after.names.toList())
        for (name in before.names) assertContentEquals(before.read(name), after.read(name), name)
        // The first entry is stored, and its content lies at byte 38 (EPUB 3.3, 4.3.3).
        assertEquals("mimetypeapplication/epub+zip", signed.copyOfRange(30, 58).decodeToString())
        assertNull(check(sign(book, time = null)).signingTime)
        assertEquals(KiteSignatureStatus.Valid, check(sign(book, time = null)).status)
    }

    @Test
    fun a_signature_without_a_time_says_that_nobody_checked_the_dates() {
        val result = check(sign(book, time = null))
        assertTrue(result.isTrusted)
        assertNull(result.certificatesValidAtSigning)
        assertEquals("the signature states no signing time, so the validity dates of its certificates were not checked", result.detail)
    }

    @Test
    fun a_revoked_certificate_is_not_trusted() {
        val signature = EpubDocument.open(sign(book)).signatures.single()
        assertTrue(signature.validate(listOf(root.certificate), listOf(root.revocationList())).isTrusted)
        val result = signature.validate(listOf(root.certificate), listOf(root.revocationList(ada)))
        assertEquals(KiteSignatureStatus.Valid, result.status)
        assertEquals(KiteRevocation.Revoked, result.signer?.revocation)
        assertEquals("the chain is not trusted: the certificate of Ada was revoked", result.detail)
        assertTrue(!result.isTrusted)
    }

    @Test
    fun a_second_signature_goes_last_and_leaves_the_first_one_valid() {
        val twice = sign(sign(book), grace)
        val signatures = EpubDocument.open(twice).signatures
        assertEquals(listOf("Signature1", "Signature2"), signatures.map { it.id })
        for (i in 0..1) assertTrue(check(twice, i).coversWholeBook, "$i ${check(twice, i).detail}")
        assertTrue(signatures.all { it.allowsMoreSignatures })
        assertEquals(emptyList(), EpubSigner(EpubDocument.open(twice), ada.chain).brokenSignatures)
    }

    @Test
    fun a_signature_of_some_files_says_so() {
        val chapter = chapterOf(book)
        val result = check(sign(book, files = listOf(chapter)))
        assertEquals(KiteSignatureStatus.Valid, result.status)
        assertTrue(!result.coversWholeBook)
        assertEquals(listOf(chapter), result.coveredFiles)
        assertEquals(ZipReader(book).names.toList() - chapter, result.uncoveredFiles)
        assertFailsWith<IllegalArgumentException> { sign(book, files = listOf("nothing.xhtml")) }
        assertFailsWith<IllegalArgumentException> { sign(sign(book), files = listOf(SIGNATURES)) }
        assertFailsWith<IllegalArgumentException> { sign(book, files = emptyList()) }
    }

    @Test
    fun each_change_of_the_book_shows() {
        val signed = sign(book)
        val chapter = chapterOf(book)
        val edited = check(change(signed) { edit(chapter, "windy", "calm") })
        assertEquals(KiteSignatureStatus.DigestMismatch to listOf(chapter), edited.status to edited.changedFiles)
        assertTrue(!edited.isTrusted && !edited.coversWholeBook)
        val gone = check(change(signed) { remove(chapter) })
        assertEquals(KiteSignatureStatus.DigestMismatch to listOf(chapter), gone.status to gone.missingFiles)
        val added = check(change(signed) { put("OEBPS/new.xhtml", "<html/>".encodeToByteArray()) })
        assertEquals(KiteSignatureStatus.Valid to listOf("OEBPS/new.xhtml"), added.status to added.uncoveredFiles)
        assertTrue(!added.coversWholeBook)
        fun status(from: String, to: String) = check(change(signed) { edit(SIGNATURES, from, to) }).status
        assertEquals(KiteSignatureStatus.DigestMismatch, status("2026-12-24T", "2026-12-25T"))
        assertEquals(KiteSignatureStatus.Invalid, status(Base64.getEncoder().encodeToString(ada.certificate), Base64.getEncoder().encodeToString(stranger.certificate)))
        assertEquals(KiteSignatureStatus.Malformed, status("</Signature>", "<Object Id=\"Signature1-content\"/></Signature>"))
        assertEquals(KiteSignatureStatus.Malformed, status("</signatures>", "</signature>"))
        val text = ZipReader(signed).read(SIGNATURES)!!.decodeToString()
        val fewer = change(signed) { put(SIGNATURES, text.replaceFirst(Regex("<Reference URI=\"mimetype\".*?</Reference>"), "").encodeToByteArray()) }
        assertEquals(KiteSignatureStatus.DigestMismatch, check(fewer).status)
    }

    @Test
    fun a_signature_by_somebody_unknown_is_not_trusted() {
        val result = check(sign(book, stranger))
        assertEquals(KiteSignatureStatus.Valid, result.status)
        assertTrue(!result.isTrusted && result.coversWholeBook)
        assertTrue(!EpubDocument.open(sign(book)).signatures.single().validate().isTrusted)
    }

    @Test
    fun the_editor_drops_signatures_with_a_change_and_keeps_them_without_one() {
        val signed = sign(book)
        val editor = EpubDocument.open(signed).edit()
        assertTrue(check(editor.save()).coversWholeBook)
        editor.metadata { title = "Another" }
        assertEquals(emptyList<EpubSignature>(), EpubDocument.open(editor.save()).signatures)
    }

    @Test
    fun a_name_with_every_kind_of_character_is_found_again() {
        val name = "OEBPS/a b%20é'(1)&#+漢.txt"
        val odd = change(book) { put(name, "x".encodeToByteArray()) }
        val result = check(sign(odd))
        assertTrue(result.coversWholeBook, "${result.detail} ${result.uncoveredFiles}")
        assertContains(result.coveredFiles, name)
    }

    @Test
    fun xmlsec_and_epubcheck_accept_the_result() {
        val twice = sign(sign(book), grace)
        File(folder, "twice.epub").writeBytes(twice)
        val files = ZipReader(book).names.size
        for (i in 0..1) xmlsec(twice, i).let { (exit, said) -> assertEquals(0, exit, said); assertContains(said, "Manifests References (ok/all): $files/$files") }
        val changed = change(twice) { edit(chapterOf(book), "windy", "calm") }
        // A file of a manifest that changed leaves the exit code of xmlsec1 at 0, so only the count shows that it looked.
        assertContains(xmlsec(changed, 0).second, "Manifests References (ok/all): ${files - 1}/$files")
        assertEquals(emptyList(), EpubCheck.findings(twice))
    }

    @Test
    fun a_file_that_is_there_twice_is_not_covered() {
        val signed = sign(book)
        val chapter = chapterOf(signed)
        val zip = ZipReader(signed)
        // The signed file comes last, so KitePDF shows it, and another program may show the first one.
        val files = zip.names.map { it to zip.read(it)!! }
        val twice = EpubFixtures.storedZip(files.take(1) + (chapter to "<html/>".encodeToByteArray()) + files.drop(1))
        val result = check(twice)
        assertEquals(KiteSignatureStatus.Valid, result.status, result.detail)
        assertEquals(listOf(chapter), result.uncoveredFiles)
        assertFalse(result.coversWholeBook)
    }
}
