package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteWarnings
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.writer.PdfEditor
import io.github.yuroyami.kitepdf.writer.PdfSaveOptions
import io.github.yuroyami.kitepdf.writer.StandardFont
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which crypt filter counts for a string, a page, an attachment and a stream that names its own (ISO 32000-1, 7.4.10 and 7.6.5). */
@OptIn(KiteRawApi::class)
class CryptFilterTest {

    @AfterTest
    fun tearDown() {
        KiteWarnings.sink = null
    }

    private val page = Zlib.encode("BT /F1 12 Tf 20 100 Td (PAGE1) Tj ET".encodeToByteArray())
    private val title = "Secret title".encodeToByteArray()

    private fun contents(data: ByteArray) = TestPdf.Stream("/Filter /FlateDecode", data)

    private fun assertReads(what: String, bytes: ByteArray) {
        val doc = PdfDocument.open(bytes)
        assertEquals("PAGE1", doc.pages[0].extractText().trim(), what)
        assertEquals("Secret title", doc.info.title, what)
    }

    @Test
    fun a_missing_stmf_or_strf_means_that_the_data_is_in_clear() {
        for (r in listOf(4, 6)) for (streams in listOf(true, false)) for (strings in listOf(true, false)) {
            val method = if (r == 6) "AESV3" else "AESV2"
            val pdf = EncryptedPdf(
                if (r == 6) 5 else 4, r,
                "/CF << /StdCF << /CFM /$method >> >> ${if (streams) "/StmF /StdCF" else ""} ${if (strings) "/StrF /StdCF" else ""}",
            )
            val bytes = pdf.build(
                EncryptedPdf.onePage + contents(if (streams) pdf.aes(4, page) else page) +
                    "<< /Title <${EncryptedPdf.hex(if (strings) pdf.aes(5, title) else title)}> >>",
                info = "/Info 5 0 R",
            )
            val what = "R$r, StmF $streams, StrF $strings"
            assertReads(what, bytes)
            // A save writes new objects by the same rule.
            val source = PdfDocument.open(bytes)
            val saved = PdfDocument.open(
                source.edit(Random(1)).apply {
                    setInfo(author = "The author")
                    stampPage(source.pages[0]) { text(StandardFont.Helvetica, 12.0, 20.0, 50.0, "ADDED") }
                }.saveIncremental(),
            )
            val text = saved.pages[0].extractText()
            assertTrue("PAGE1" in text && "ADDED" in text, "$what: $text")
            assertEquals("The author", saved.info.author, what)
            assertEquals(!strings, "(The author)" in saved.rawBytes.decodeToString(), what)
        }
    }

    @Test
    fun the_old_versions_use_rc4_for_strings_and_streams() {
        for ((v, r) in listOf(1 to 2, 2 to 3)) {
            val pdf = EncryptedPdf(v, r, "")
            assertReads("V$v", pdf.build(EncryptedPdf.onePage + contents(pdf.rc4(4, page)) + "<< /Title <${EncryptedPdf.hex(pdf.rc4(5, title))}> >>", info = "/Info 5 0 R"))
        }
    }

    /** The key of a file without an `/ID` is made from an empty one, which each save has to keep. */
    @Test
    fun an_encrypted_file_without_an_id_opens_after_each_save() {
        val pdf = EncryptedPdf(4, 4, "/CF << /StdCF << /CFM /AESV2 >> >> /StmF /StdCF /StrF /StdCF", hasId = false)
        val bytes = pdf.build(EncryptedPdf.onePage + contents(pdf.aes(4, page)))
        val saves = mapOf<String, (PdfEditor) -> ByteArray>(
            "incremental" to { it.setInfo(title = "New"); it.saveIncremental() }, "rewritten" to { it.saveRewritten() },
            "with object streams" to { it.saveRewritten(PdfSaveOptions(useObjectStreams = true)) }, "linearized" to { it.saveLinearized() },
            "in clear" to { it.saveRewritten(PdfSaveOptions(keepEncryption = false)) },
        )
        for ((what, save) in saves) {
            val saved = save(PdfDocument.open(bytes).edit(Random(2)))
            assertTrue("PAGE1" in PdfDocument.open(saved).pages[0].extractText(), what)
            assertTrue("PAGE1" in PdfDocument.open(PdfDocument.open(saved).edit(Random(3)).saveRewritten()).pages[0].extractText(), "$what, saved again")
        }
    }

    private fun crypt(name: String?) =
        "/Type /EmbeddedFile /Filter [ /Crypt ] /DecodeParms [ << /Type /CryptFilterDecodeParms ${if (name == null) "" else "/Name /$name"} >> ]"

    /** One page and one attachment, object 5, with the entries [entries] and the bytes [stored]. */
    private fun withAttachment(pdf: EncryptedPdf, contents: ByteArray, entries: String, stored: ByteArray): ByteArray = pdf.build(
        listOf("<< /Type /Catalog /Pages 2 0 R /Names << /EmbeddedFiles << /Names [<${"a.txt".encodeToByteArray().let(EncryptedPdf::hex)}> 6 0 R] >> >> >>") +
            EncryptedPdf.onePage.drop(1) + contents(contents) + TestPdf.Stream(entries, stored) +
            "<< /Type /Filespec /EF << /F 5 0 R >> >>" + "<< /Title <${EncryptedPdf.hex(title)}> >>",
        info = "/Info 7 0 R",
    )

    private val hello = "hello attachment".encodeToByteArray()

    private fun onlyAttachments(v: Int, r: Int, method: String, password: ByteArray = ByteArray(0)) = EncryptedPdf(
        v, r, "/CF << /StdCF << /CFM /$method /AuthEvent /EFOpen >> >> /StmF /Identity /StrF /Identity /EFF /StdCF", password,
    )

    private fun attachment(doc: PdfDocument) = doc.attachments.single().bytes.decodeToString()

    @Test
    fun an_attachment_decrypts_with_the_filter_it_names() {
        for ((v, r, method) in listOf(Triple(4, 4, "V2"), Triple(4, 4, "AESV2"), Triple(5, 6, "AESV3"))) {
            val pdf = onlyAttachments(v, r, method)
            val cipher = if (method == "V2") pdf.rc4(5, hello) else pdf.aes(5, hello)
            // With its own /Crypt filter, and without one, when /EFF counts (7.6.1, Table 20).
            for (entries in listOf(crypt("StdCF"), "/Type /EmbeddedFile")) {
                val bytes = withAttachment(pdf, page, entries, cipher)
                assertEquals("hello attachment", attachment(PdfDocument.open(bytes)), "$method $entries")
                assertEquals("hello attachment", attachment(PdfDocument.open(ArraySource(bytes))), "$method $entries, from a source")
                // A rewrite encrypts it the same way, so its text never stands in the file.
                val saved = PdfDocument.open(bytes).edit(Random(2)).saveRewritten()
                assertFalse("hello attachment" in saved.decodeToString(), method)
                assertEquals("hello attachment", attachment(PdfDocument.open(saved)), method)
            }
        }
    }

    @Test
    fun a_stream_can_name_another_filter_than_the_document_uses() {
        val pdf = EncryptedPdf(4, 4, "/CF << /StdCF << /CFM /AESV2 >> /Old << /CFM /V2 >> >> /StmF /StdCF /StrF /Identity")
        fun file(name: String?, stored: ByteArray) = withAttachment(pdf, pdf.aes(4, page), crypt(name), stored)
        assertEquals("hello attachment", attachment(PdfDocument.open(file("Old", pdf.rc4(5, hello)))))
        assertEquals("hello attachment", attachment(PdfDocument.open(file("Identity", hello))))
        assertEquals("hello attachment", attachment(PdfDocument.open(file(null, hello))))
        val warned = ArrayList<String>()
        KiteWarnings.sink = { warned.add(it) }
        assertEquals("hello attachment", attachment(PdfDocument.open(file("Gone", pdf.aes(5, hello)))))
        assertTrue(warned.any { "/Gone" in it }, "$warned")
    }

    @Test
    fun a_file_that_encrypts_only_its_attachments_opens_without_the_password() {
        for ((v, r, method) in listOf(Triple(4, 4, "V2"), Triple(4, 4, "AESV2"), Triple(5, 6, "AESV3"))) {
            val pdf = onlyAttachments(v, r, method, "secret".encodeToByteArray())
            val bytes = withAttachment(pdf, page, crypt("StdCF"), if (method == "V2") pdf.rc4(5, hello) else pdf.aes(5, hello))
            for (doc in listOf(PdfDocument.open(bytes), PdfDocument.open(ArraySource(bytes)), PdfDocument.open(bytes, "wrong"))) {
                assertEquals("PAGE1", doc.pages[0].extractText().trim(), method)
                assertEquals("Secret title", doc.info.title)
                assertFalse(doc.isAuthenticated)
                assertFailsWith<KiteWrongPasswordException> { doc.attachments.single().bytes }
            }
            assertEquals("hello attachment", attachment(PdfDocument.open(bytes, "secret")), method)
        }
    }

    @Test
    fun a_file_that_encrypts_more_still_needs_the_password() {
        val password = "secret".encodeToByteArray()
        for (entries in listOf(
            "/CF << /StdCF << /CFM /AESV2 /AuthEvent /EFOpen >> >> /StmF /StdCF /StrF /Identity",
            "/CF << /StdCF << /CFM /AESV2 /AuthEvent /EFOpen >> >> /StmF /Identity /StrF /StdCF",
            "/CF << /StdCF << /CFM /AESV2 /AuthEvent /DocOpen >> >> /StmF /Identity /StrF /Identity /EFF /StdCF",
        )) {
            val pdf = EncryptedPdf(4, 4, entries, password)
            assertFailsWith<KiteWrongPasswordException>(entries) { PdfDocument.open(withAttachment(pdf, page, crypt("StdCF"), pdf.aes(5, hello))) }
        }
    }

    /* ─── Rewrites of a stream in clear (#1108) ─────────────────────────── */

    private fun clearText(bytes: ByteArray, password: String): String {
        val doc = PdfDocument.open(bytes, password)
        val stream = doc.catalog.getDict("Extra", doc)!!["S"]!!.let { doc.resolve(it as io.github.yuroyami.kitepdf.core.parser.PdfReference) } as PdfStream
        return FilterChain.decode(stream).decodeToString()
    }

    @Test
    fun a_stream_kept_in_clear_survives_every_save() {
        val pdf = EncryptedPdf(5, 6, "/CF << /StdCF << /CFM /AESV3 >> >> /StmF /StdCF /StrF /StdCF", "user".encodeToByteArray())
        for (filter in listOf(crypt("Identity"), "/Filter /Crypt", "/Filter [/Crypt /ASCIIHexDecode] /DecodeParms [null null]")) {
            val stored = if ("Hex" in filter) EncryptedPdf.hex("CLEARSTREAMCONTENT".encodeToByteArray()).encodeToByteArray() else "CLEARSTREAMCONTENT".encodeToByteArray()
            val bytes = pdf.build(
                listOf("<< /Type /Catalog /Pages 2 0 R /Extra << /S 5 0 R >> >>") + EncryptedPdf.onePage.drop(1) +
                    contents(pdf.aes(4, page)) + TestPdf.Stream(filter.replace("/Type /EmbeddedFile", ""), stored),
            )
            assertEquals("CLEARSTREAMCONTENT", clearText(bytes, "user"), filter)
            // The user password of this file opens it with every permission.
            fun save(password: String, what: String, save: PdfEditor.() -> ByteArray) {
                val out = PdfDocument.open(bytes, "owner").edit(Random(3)).save()
                assertEquals("CLEARSTREAMCONTENT", clearText(out, password), "$filter, $what")
                assertEquals("PAGE1", PdfDocument.open(out, password).pages[0].extractText().trim(), "$filter, $what")
            }
            save("user", "saveRewritten") { saveRewritten() }
            save("user", "object streams") { saveRewritten(true) }
            save("user", "linearized") { saveLinearized() }
            save("new", "a new password") { encrypt("new", random = Random(4)); saveRewritten() }
            save("", "no encryption") { removeEncryption(); saveRewritten().also { assertFalse("/Crypt" in it.decodeToString()) } }
            save("", "a decrypted copy") { saveRewritten(false, keepEncryption = false).also { assertFalse("/Crypt" in it.decodeToString()) } }
        }
    }

    /** Any entry may be a reference (7.3.10): read as clear, the stream kept its ciphertext, and a rewrite lost the predictor. */
    @Test
    fun the_parameters_of_a_crypt_filter_may_be_references() {
        val pdf = onlyAttachments(4, 4, "AESV2")
        // Two rows of eight bytes, each after its PNG filter type 0.
        val rows = Zlib.encode(byteArrayOf(0) + hello.copyOf(8) + byteArrayOf(0) + hello.copyOfRange(8, 16))
        val predictor = "<< /Predictor 12 /Columns 8 >>"
        for ((entries, parms) in listOf(
            "/Filter [/Crypt /FlateDecode] /DecodeParms 8 0 R" to "[<< /Name /StdCF >> $predictor]",
            "/Filter [/Crypt /FlateDecode] /DecodeParms [8 0 R $predictor]" to "<< /Name /StdCF >>",
        )) {
            val bytes = pdf.build(
                listOf("<< /Type /Catalog /Pages 2 0 R /Names << /EmbeddedFiles << /Names [<${"a.txt".encodeToByteArray().let(EncryptedPdf::hex)}> 6 0 R] >> >> >>") +
                    EncryptedPdf.onePage.drop(1) + contents(page) + TestPdf.Stream("/Type /EmbeddedFile $entries", pdf.aes(5, rows)) +
                    "<< /Type /Filespec /EF << /F 5 0 R >> >>" + "<< /Title <${EncryptedPdf.hex(title)}> >>" + parms,
                info = "/Info 7 0 R",
            )
            assertEquals("hello attachment", attachment(PdfDocument.open(bytes)), entries)
            val clear = PdfDocument.open(bytes).edit(Random(5)).apply { removeEncryption() }.saveRewritten()
            assertFalse("/Crypt" in clear.decodeToString(), entries)
            assertEquals("hello attachment", attachment(PdfDocument.open(clear)), entries)
        }
    }

    /** The ciphertext went into the target as if it were the file (#1149). */
    @Test
    fun a_locked_file_does_not_go_into_another_document() {
        val pdf = onlyAttachments(4, 4, "AESV2", "secret".encodeToByteArray())
        val bytes = pdf.build(
            EncryptedPdf.onePage.map { if ("/Type /Page " in "$it ") "$it".replaceFirst("/Type /Page ", "/Type /Page /Annots [6 0 R] ") else it } +
                contents(page) + TestPdf.Stream("/Type /EmbeddedFile", pdf.aes(5, hello)) +
                "<< /Type /Annot /Subtype /FileAttachment /Rect [1 1 9 9] /FS << /Type /Filespec /F (a.txt) /EF << /F 5 0 R >> >> >>",
        )
        val warned = ArrayList<String>()
        KiteWarnings.sink = { warned.add(it) }
        fun copied(password: String): PdfDocument = PdfDocument.open(PdfDocument.open(TestPdf.onePage("")).edit().apply { mergeDocument(PdfDocument.open(bytes, password)) }.saveRewritten())
        assertEquals("hello attachment", copied("secret").pages[1].annotations.single().attachment!!.bytes.decodeToString())
        assertTrue(warned.isEmpty(), "$warned")
        val locked = copied("").pages[1]
        assertEquals("PAGE1", locked.extractText().trim())
        assertEquals(0, locked.annotations.single().attachment!!.bytes.size)
        assertTrue(warned.any { "password" in it }, "$warned")
    }
}
