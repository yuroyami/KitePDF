package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.CivilTime
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteSignatureMethod
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureDraft
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureException
import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalForm

/**
 * Signs an XPS document in two steps, so that the private key stays with you: the signer gives the
 * [signedBytes], your key makes the signature of them, and [embed] puts it into the document.
 *
 * ```kotlin
 * val signer = XpsSigner(document, certificates = listOf(certificateDer), signingTime = seconds)
 * val value = java.security.Signature.getInstance("SHA256withRSA").run {
 *     initSign(privateKey)
 *     update(signer.signedBytes)
 *     sign()
 * }
 * val signed = signer.embed(value)
 * ```
 *
 * The signature covers all that the signing policy of ECMA-388, 17.2.1.1 asks for: the pages with their
 * fonts, pictures and reading order, the documents, the outline, the requests for signatures, the thumbnail
 * and the relationships between them. Print tickets are left out, because a signer may sign one only when it
 * understands every setting in it (M10.25). Every part that was there keeps its bytes, so signatures that
 * are there already stay valid, apart from [brokenSignatures].
 *
 * The constructor throws an [IllegalStateException] when no signature could cover the document as it is
 * shown: a part is missing, a page uses a font that no relationship names, or the content uses markup
 * compatibility that KitePDF does not understand (M10.12).
 *
 * @param certificates the certificate of the signer first, then those of its issuers, each in DER. All
 *   of them go into the signature, because it may not refer to a certificate elsewhere (M10.18).
 * @param signingTime when the document is signed, in seconds since 1970 in UTC. Every signature in a
 *   package states a time (ECMA-376 part 2, 10.5.14), and KitePDF reads no clock on its own.
 * @param method how to sign, or null for the method that suits the key: see [XpsSigner.method].
 * @param request the request of the document that this signature answers, one of [XpsDocument.signatureRequests].
 * @param signCoreProperties whether the title, the authors and the other core properties are signed too.
 * @param allowMoreSignatures false makes this the last signature: one that is added later breaks it (17.2.1.3).
 */
public class XpsSigner(
    document: XpsDocument,
    certificates: List<ByteArray>,
    signingTime: Long,
    method: KiteSignatureMethod? = null,
    request: XpsSignatureRequest? = null,
    signCoreProperties: Boolean = true,
    allowMoreSignatures: Boolean = true,
) {
    /** How the signature is made. By default RSA with SHA-256, or ECDSA with the hash as long as the curve. */
    public val method: KiteSignatureMethod = method ?: XmlSignatureDraft.methodFor(certificates)

    /** The signatures of the document that do not allow another one, so that this one breaks them. Tell the user before you go on (S10.11). */
    public val brokenSignatures: List<XpsSignature> = document.signatures.filter { !it.allowsMoreSignatures }

    private val files = XpsFiles(document.zip)
    private val part: String
    private val draft: XmlSignatureDraft

    init {
        require(signingTime in 0..XpsSignatureRequest.LAST_SECOND) { "The signing time $signingTime is not in the years 1970 to 9999" }
        if (request != null) {
            require(document.signatureRequests.any { it.id == request.id }) { "The document has no signature request ${request.id}" }
            require(document.signatures.none { it.id == request.id }) { "The signature request ${request.id} is answered already" }
            request.check()
        }
        val origin = files.relations("").firstOrNull { it.type == OpcNames.REL_ORIGIN }?.target ?: free { "$FOLDER/origin${if (it == 1) "" else "$it"}.psdsor" }
        if (origin !in files) files.put(origin, ByteArray(0))
        files.type(origin, OpcNames.TYPE_ORIGIN)
        files.relate("", OpcNames.REL_ORIGIN, origin)
        part = free { "$FOLDER/xml-signature/kite$it.psdsxs" }
        // The part itself comes last. Its relationship may be signed, so it is there now.
        files.put(part, ByteArray(0))
        files.type(part, OpcNames.TYPE_SIGNATURE)
        files.relate(origin, OpcNames.REL_SIGNATURE, part)
        files.flush()
        val taken = document.signatureRequests.map { it.id } + document.signatures.mapNotNull { it.id }
        val id = request?.id ?: generateSequence(1) { it + 1 }.map { "Signature$it" }.first { it !in taken }
        val references = try {
            references(OpcParts(files.zip.names, files::read), document.sequencePart, signCoreProperties, allowMoreSignatures)
        } catch (e: XmlSignatureException) {
            throw IllegalStateException("The document cannot be signed: ${e.message}", e)
        }
        val content = packageObjectMarkup(references, id, CivilTime.of(signingTime).toString())
        draft = XmlSignatureDraft(
            this.method, certificates, id, XmlCanonicalForm.Xml10, XmlCanonicalForm.Xml10,
            listOf(XmlSignatureDraft.SignedObject(OpcNames.PACKAGE_OBJECT, OpcNames.TYPE_OBJECT, content)),
        ) { XML_HEAD + it }
    }

    /** The bytes to sign with the key of the first certificate, as [method] says. */
    public val signedBytes: ByteArray get() = draft.signedBytes.copyOf()

    /**
     * The signed document. [value] is the signature of [signedBytes]. One by ECDSA can be in the form of
     * ASN.1 that most libraries give, or r and s one after the other. A value that does not fit the
     * certificate is refused with an [IllegalArgumentException].
     */
    public fun embed(value: ByteArray): ByteArray {
        files.put(part, draft.embed(value))
        return files.zip.toByteArray()
    }

    /** [embed] that writes the document to [sink]. */
    public fun embedTo(value: ByteArray, sink: KiteByteSink) {
        files.put(part, draft.embed(value))
        files.zip.write(sink)
    }

    private fun free(name: (Int) -> String): String = generateSequence(1) { it + 1 }.map(name).first { it !in files }

    /** A reference for each part and each group of relationships to sign. */
    private fun references(parts: OpcParts, sequencePart: String, signCoreProperties: Boolean, allowMoreSignatures: Boolean): List<String> {
        parts.problem?.let { throw IllegalStateException("The document cannot be signed: $it") }
        val policy = XpsSignaturePolicy(parts, sequencePart)
        check(policy.hasStart) { "The document cannot be signed: no relationship of the package says where it starts" }
        policy.unrelated.firstOrNull()?.let { throw IllegalStateException("The document cannot be signed: a page uses $it, and no relationship names it") }
        policy.unknownMarkup()?.let { throw IllegalStateException("The document cannot be signed: $it, which KitePDF does not understand") }
        val signed = LinkedHashSet(policy.required)
        val relations = ArrayList(policy.requiredRelations)
        if (signCoreProperties) for (r in policy.conditionalRelations) {
            val target = r.relationship.target ?: continue
            if (!XpsNames.isCoreProperties(r.relationship.type) || target !in parts) continue
            signed += parts.nameOf(target)
            relations += r
        }
        if (!allowMoreSignatures) relations += policy.signatureRelations
        fun reference(name: String, relationshipTypes: Set<String>?, bytes: ByteArray): String {
            val type = checkNotNull(parts.typeOf(name)) { "The document cannot be signed: the package gives $name no type" }
            return partReferenceMarkup(name, type, XmlSignatureDraft.digestAlgorithm(method), XmlSignatureDraft.digest(method, bytes), relationshipTypes)
        }
        return signed.map { name ->
            reference(name, null, checkNotNull(parts.read(name)) { "The document cannot be signed: $name is not in it" })
        } + policy.selections(relations).map { (source, types) ->
            reference(parts.nameOf(XpsRelationships.partOf(source)), types, parts.relationshipsOf(source).transformed(emptySet(), types))
        }
    }

    private companion object {
        const val FOLDER = "package/services/digital-signature"
    }
}
