package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteCertificate
import io.github.yuroyami.kitepdf.core.KiteSignatureStatus
import io.github.yuroyami.kitepdf.core.crypto.CertificateTrust
import io.github.yuroyami.kitepdf.core.crypto.SignerTrust
import io.github.yuroyami.kitepdf.core.crypto.XmlSignature
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureException
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureReference
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureSource
import io.github.yuroyami.kitepdf.core.crypto.XmlSignedContent
import io.github.yuroyami.kitepdf.core.xml.XmlInfoset
import io.github.yuroyami.kitepdf.core.xml.XmlInfosetException
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.write.PackageMetadata

/**
 * A digital signature of an EPUB book, from its `META-INF/signatures.xml` (EPUB 3.3, 4.2.6.3.6).
 * [EpubDocument.signatures] has them, and [validate] checks one.
 *
 * A signature covers the files that its signer chose, which can be all of the book or one picture. So
 * look at [EpubSignatureValidation.coversWholeBook] too. What the signature says about itself here, in
 * [signingTime] and [files], is only a claim until [validate] finds it valid.
 */
public class EpubSignature internal constructor(private val zip: ZipReader, private val read: Result<XmlSignature>) {

    /** The `Id` of the signature, or null. */
    public val id: String? get() = read.getOrNull()?.id

    /** When the signer says to have signed, in seconds since 1970 in UTC, or null. EPUB defines no place for it: this is the `dc:date` that [EpubSigner] writes. */
    public val signingTime: Long? get() = read.getOrNull()?.objects?.firstNotNullOfOrNull(::timeIn)

    /** The files of the container that the signature covers, by their zip paths. */
    public val files: List<String> get() = references().mapNotNull(::pathOf)

    /** Whether another signature can come after this one. When it cannot, one that is added breaks this one. */
    public val allowsMoreSignatures: Boolean get() = references().none { it.isEmpty() || it == "#xpointer(/)" || pathOf(it) == SIGNATURES }

    private fun references(): List<String> {
        val signature = read.getOrNull() ?: return emptyList()
        val holders = signature.element.elements.take(1) + signature.objects.flatMap { it.elements(XmlSignature.NAMESPACE, "Manifest") }
        return holders.flatMap { it.elements(XmlSignature.NAMESPACE, "Reference") }.mapNotNull { it.attribute("URI") }
    }

    /**
     * Checks the signature by the rules of XML Signature. Nothing is fetched from a network.
     *
     * @param trustAnchors the certificates in DER that you trust, such as the roots of a system.
     *   Without any, [EpubSignatureValidation.isTrusted] is false.
     * @param revocationData CRLs and OCSP responses in DER, for [KiteCertificate.revocation].
     */
    public fun validate(trustAnchors: List<ByteArray> = emptyList(), revocationData: List<ByteArray> = emptyList()): EpubSignatureValidation {
        val signature = try {
            read.getOrThrow()
        } catch (e: XmlSignatureException) {
            return EpubSignatureValidation(e.status, null, null, false, e.message, emptyList(), emptyList(), emptyList(), emptyList())
        }
        val checked = signature.verify(Container(zip))
        val holds = checked.status == KiteSignatureStatus.Valid
        // Only a time that is signed counts.
        val time = checked.signedElements.firstNotNullOfOrNull { e -> if (e in signature.objects) timeIn(e) else null }
        val trust = checked.signer?.let { CertificateTrust(trustAnchors, revocationData).judge(it, checked.certificates, holds, time) }
        fun named(state: XmlSignatureReference.State) = checked.references.filter { it.state == state }.mapNotNull { it.name }.distinct()
        val covered = named(XmlSignatureReference.State.Matches)
        val problem = checked.detail ?: trust?.problem.takeIf { trustAnchors.isNotEmpty() }
        return EpubSignatureValidation(
            checked.status, trust, time, holds && trust?.isTrusted == true, problem,
            covered, (filesOf(zip).minus(covered.toSet()) + zip.repeatedNames).distinct(),
            named(XmlSignatureReference.State.Missing), named(XmlSignatureReference.State.Changed),
        )
    }

    override fun toString(): String = "EpubSignature($id)"

    /** The files of a container as the references of a signature name them: by paths from its root. */
    private class Container(private val zip: ZipReader) : XmlSignatureSource {
        private val names = zip.names.toHashSet()

        override fun resolve(uri: String): XmlSignedContent {
            val path = pathOf(uri) ?: throw XmlSignatureException(KiteSignatureStatus.Unsupported, "the signature covers $uri, which is no file of the book")
            if (path !in names) return XmlSignedContent.Missing(path)
            return XmlSignedContent.Found(path, isSignature = path == SIGNATURES) { zip.read(path) }
        }
    }

    internal companion object {
        const val SIGNATURES = "META-INF/signatures.xml"
        const val CONTAINER = "urn:oasis:names:tc:opendocument:xmlns:container"
        const val DUBLIN_CORE = "http://purl.org/dc/elements/1.1/"
        private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

        /** Every file of the container but the one with the signatures. */
        fun filesOf(zip: ZipReader): List<String> = zip.names.filter { !it.endsWith("/") && it != SIGNATURES }.distinct()

        /** The file that [uri] names from the root of the container, or null when it names none or a place inside one. */
        fun pathOf(uri: String): String? {
            if (uri.isEmpty() || '#' in uri || '?' in uri || uri.startsWith("//") || SCHEME.containsMatchIn(uri)) return null
            val steps = uri.removePrefix("/").split('/').map { decoded(it) ?: return null }
            return if (steps.any { it.isEmpty() || it == "." || it == ".." || '/' in it }) null else steps.joinToString("/")
        }

        private fun decoded(step: String): String? {
            if ('%' !in step) return step
            val bytes = step.encodeToByteArray()
            val out = ByteArray(bytes.size)
            var size = 0
            var at = 0
            while (at < bytes.size) {
                if (bytes[at] != '%'.code.toByte()) { out[size++] = bytes[at++]; continue }
                if (at + 2 >= bytes.size) return null
                val high = bytes[at + 1].toInt().toChar().digitToIntOrNull(16) ?: return null
                val low = bytes[at + 2].toInt().toChar().digitToIntOrNull(16) ?: return null
                out[size++] = (high * 16 + low).toByte()
                at += 3
            }
            return try { out.decodeToString(0, size, throwOnInvalidSequence = true) } catch (_: CharacterCodingException) { null }
        }

        private fun timeIn(element: XmlInfoset.Element): Long? = element.elements(XmlSignature.NAMESPACE, "SignatureProperties")
            .flatMap { it.elements(XmlSignature.NAMESPACE, "SignatureProperty") }
            .flatMap { it.elements(DUBLIN_CORE, "date") }.firstNotNullOfOrNull { PackageMetadata.epochSecondsOf(it.text) }

        /** The signatures of [zip]. A file of signatures that does not read gives one, which says so when it is checked. */
        fun of(zip: ZipReader): List<EpubSignature> {
            if (SIGNATURES !in zip.names) return emptyList()
            fun malformed(message: String, status: KiteSignatureStatus = KiteSignatureStatus.Malformed) =
                listOf(EpubSignature(zip, Result.failure(XmlSignatureException(status, message))))
            val document = try {
                XmlInfoset.parse(zip.read(SIGNATURES) ?: return malformed("$SIGNATURES cannot be read"))
            } catch (e: XmlInfosetException) {
                return malformed("$SIGNATURES: ${e.message}", if (e.unsupported) KiteSignatureStatus.Unsupported else KiteSignatureStatus.Malformed)
            }
            val root = document.root
            if (!root.isNamed(CONTAINER, "signatures")) return malformed("$SIGNATURES holds no signatures")
            return root.elements.map { e ->
                EpubSignature(zip, try { Result.success(XmlSignature(document, e)) } catch (error: XmlSignatureException) { Result.failure(error) })
            }
        }
    }
}

/** What [EpubSignature.validate] found. */
public class EpubSignatureValidation internal constructor(
    /** Whether what the signature covers is unchanged. [coversWholeBook] says how much that is, and [isTrusted] whose signature it is. */
    public val status: KiteSignatureStatus,
    trust: SignerTrust?,
    /** The signing time that the signature covers, in seconds since 1970 in UTC, or null. The signer states it, and nobody else confirms it. */
    public val signingTime: Long?,
    /**
     * Whether [status] is valid, [chain] reaches a trust anchor by the rules of RFC 5280, 6.1, and no
     * certificate below it is known to be revoked. The validity dates of the certificates count at the
     * signing time that the signature states. When it states none, [certificatesValidAtSigning] is null, and
     * a chain with an expired certificate can be trusted: [detail] says that nothing checked the dates.
     * Compare [KiteCertificate.notAfter] with a time of your own then.
     */
    public val isTrusted: Boolean,
    /** What is wrong, or a remark on a valid signature, such as one with SHA-1 or without a signing time. Null when there is nothing to say. */
    public val detail: String?,
    /** The files that the signature covers and that are unchanged, by their zip paths. It is empty when the signature itself does not hold. */
    public val coveredFiles: List<String>,
    /**
     * The files of the book that the signature says nothing about, such as one that was added after signing.
     * A name that the container lists more than once is here too, since the signature is of one of its files.
     */
    public val uncoveredFiles: List<String>,
    /** The signed files that are gone. */
    public val missingFiles: List<String>,
    /** The signed files that changed. */
    public val changedFiles: List<String>,
) {
    /** The certificate of the signer and those above it, as far as the signature holds them or the trust anchors have them. */
    public val chain: List<KiteCertificate> = trust?.chain.orEmpty()

    /** The certificate of the signer, or null when none is at hand. */
    public val signer: KiteCertificate? get() = chain.firstOrNull()

    /** Whether the certificates were valid at [signingTime], or null without one: then nothing checked their dates. */
    public val certificatesValidAtSigning: Boolean? = trust?.certificatesValidAtSigning

    /** Whether the signature holds and covers every file of the container but `META-INF/signatures.xml`. */
    public val coversWholeBook: Boolean get() = status == KiteSignatureStatus.Valid && uncoveredFiles.isEmpty()

    override fun toString(): String = "EpubSignatureValidation($status${detail?.let { ": $it" }.orEmpty()})"
}
