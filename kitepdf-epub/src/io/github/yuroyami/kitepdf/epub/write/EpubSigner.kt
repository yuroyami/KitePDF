package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.CivilTime
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteSignatureMethod
import io.github.yuroyami.kitepdf.core.crypto.XmlSignature
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureDraft
import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalForm
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import io.github.yuroyami.kitepdf.core.xml.XmlInfoset
import io.github.yuroyami.kitepdf.core.xml.XmlInfosetException
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubSignature

/**
 * Signs an EPUB book in two steps, so that the private key stays with you: the signer gives the
 * [signedBytes], your key makes the signature of them, and [embed] puts it into the book.
 *
 * ```kotlin
 * val signer = EpubSigner(document, certificates = listOf(certificateDer))
 * val value = java.security.Signature.getInstance("SHA256withRSA").run {
 *     initSign(privateKey)
 *     update(signer.signedBytes)
 *     sign()
 * }
 * val signed = signer.embed(value)
 * ```
 *
 * The signature goes into `META-INF/signatures.xml`, after those that are there (EPUB 3.3,
 * 4.2.6.3.6). It covers the bytes of each file as they lie in the container, so an encrypted file or an
 * obfuscated font is signed in that form. Every file stays as it is, and the signatures that are
 * there stay valid, apart from [brokenSignatures]. A change by an [EpubEditor] takes all signatures out.
 *
 * @param document a book that was opened as an EPUB. Save one from another format with [EpubDocument.edit] first.
 * @param certificates the certificate of the signer first, then those of its issuers, each in DER. All of them go into the signature.
 * @param signingTime when the book is signed, in seconds since 1970 in UTC, or null to state no time. KitePDF reads no clock on its own.
 * @param method how to sign, or null for the method that suits the key: see [EpubSigner.method].
 * @param files the zip paths of the files to sign, or null for all of them. Leave files out only when they may change later.
 */
public class EpubSigner(
    document: EpubDocument,
    certificates: List<ByteArray>,
    signingTime: Long? = null,
    method: KiteSignatureMethod? = null,
    files: List<String>? = null,
) {
    /** How the signature is made. By default RSA with SHA-256, or ECDSA with the hash as long as the curve. */
    public val method: KiteSignatureMethod = method ?: XmlSignatureDraft.methodFor(certificates)

    /** The signatures of the book that cover `META-INF/signatures.xml` itself, so that another one breaks them. */
    public val brokenSignatures: List<EpubSignature> = document.signatures.filter { !it.allowsMoreSignatures }

    private val zip = ZipPackage(document.zip)
    private val draft: XmlSignatureDraft

    init {
        require(!ConvertedBook.isOne(EpubBook.open(document.zip))) { "The document is no EPUB. Save it as one with edit() first" }
        require(signingTime == null || signingTime in 0..LAST_SECOND) { "The signing time $signingTime is not in the years 1970 to 9999" }
        val all = EpubSignature.filesOf(document.zip)
        val taken = files ?: all
        require(taken.isNotEmpty()) { "A signature covers one file at least" }
        val known = all.toHashSet()
        for (file in taken) require(file in known) { if (file == EpubSignature.SIGNATURES) "$file holds the signatures and is not signed" else "The book has no file $file" }
        val references = taken.distinct().joinToString("") { file ->
            val uri = EpubPaths.encode(file)
            check(EpubSignature.pathOf(uri) == file) { "The book cannot be signed: no address leads to its file $file" }
            val bytes = checkNotNull(zip.read(file)) { "The book cannot be signed: its file $file cannot be read" }
            "<Reference URI=\"${XmlEscape.attribute(uri)}\"><DigestMethod Algorithm=\"${XmlSignatureDraft.digestAlgorithm(this.method)}\"/>" +
                "<DigestValue>${XmlSignatureDraft.digest(this.method, bytes)}</DigestValue></Reference>"
        }
        val existing = if (EpubSignature.SIGNATURES in zip) existing() else null
        val ids = existing?.let { XmlInfoset.parse(it).root.descendants().flatMap { e -> e.attributes.map { a -> a.value } }.toHashSet() }.orEmpty()
        val id = generateSequence(1) { it + 1 }.map { "Signature$it" }.first { it !in ids && it + CONTENT !in ids }
        val time = signingTime?.let {
            "<SignatureProperties><SignatureProperty Target=\"#$id\"><date xmlns=\"${EpubSignature.DUBLIN_CORE}\">${CivilTime.of(it)}</date></SignatureProperty></SignatureProperties>"
        }.orEmpty()
        draft = XmlSignatureDraft(
            this.method, certificates, id, XmlCanonicalForm.Exclusive, XmlCanonicalForm.Exclusive,
            listOf(XmlSignatureDraft.SignedObject(id + CONTENT, "${XmlSignature.NAMESPACE}Object", "<Manifest>$references</Manifest>$time")),
        ) { signature ->
            if (existing == null) "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<signatures xmlns=\"${EpubSignature.CONTAINER}\">$signature</signatures>"
            // The last child, as 4.2.6.3.6.1 recommends. The ones before it keep their characters.
            else XmlDocument.parse(existing).also { it.root.appendMarkup(signature) }.toString()
        }
    }

    /** The signatures that are there, in UTF-8. */
    private fun existing(): String {
        val unusable = "The book cannot be signed: its ${EpubSignature.SIGNATURES} does not read"
        val bytes = checkNotNull(zip.read(EpubSignature.SIGNATURES)) { unusable }
        val text = XmlDocument.parse(bytes).toByteArray().decodeToString().removePrefix("\uFEFF")
        val root = try { XmlInfoset.parse(text).root } catch (e: XmlInfosetException) { throw IllegalStateException("$unusable: ${e.message}", e) }
        check(root.isNamed(EpubSignature.CONTAINER, "signatures")) { unusable }
        return text
    }

    /** The bytes to sign with the key of the first certificate, as [method] says. */
    public val signedBytes: ByteArray get() = draft.signedBytes.copyOf()

    /**
     * The signed book. [value] is the signature of [signedBytes]. One by ECDSA can be in the form of
     * ASN.1 that most libraries give, or r and s one after the other. A value that does not fit the
     * certificate is refused with an [IllegalArgumentException].
     */
    public fun embed(value: ByteArray): ByteArray = signed(value).toByteArray()

    /** [embed] that writes the book to [sink]. */
    public fun embedTo(value: ByteArray, sink: KiteByteSink): Unit = signed(value).write(sink)

    private fun signed(value: ByteArray): ZipPackage {
        zip.put(EpubSignature.SIGNATURES, draft.embed(value))
        // A reader finds the media type at a fixed place in the file (EPUB 3.3, 4.3.3). Its bytes are signed, so they stay.
        zip.read("mimetype")?.let { zip.put("mimetype", it, compress = false, index = 0) }
        return zip
    }

    private companion object {
        const val CONTENT = "-content"
        const val LAST_SECOND = 253_402_300_799L
    }
}
