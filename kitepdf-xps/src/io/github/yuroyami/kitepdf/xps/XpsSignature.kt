package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteCertificate
import io.github.yuroyami.kitepdf.core.KiteSignatureStatus
import io.github.yuroyami.kitepdf.core.crypto.CertificateTrust
import io.github.yuroyami.kitepdf.core.crypto.SignerTrust
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureException
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureReference

/**
 * A digital signature of an XPS document. [XpsDocument.signatures] has them, and [validate] checks one.
 *
 * What it says about itself, such as [signingTime] and [parts], is only a claim until [validate] finds it valid.
 */
public class XpsSignature internal constructor(
    /** The part that holds it. */
    internal val part: String,
    private val read: Result<OpcSignature>,
    private val sequencePart: String,
    private val open: () -> OpcParts,
    /** The request of the document that it answers, or null. */
    public val request: XpsSignatureRequest?,
    corePart: String?,
    originPart: String,
) {
    private val signature: OpcSignature? = read.getOrNull()

    /** The `Id` of the signature, or null. */
    public val id: String? get() = signature?.xml?.id

    /** When the signer says to have signed, in seconds since 1970 in UTC, or null. */
    public val signingTime: Long? get() = signature?.time

    /** The parts that the signature covers, without the parts that hold relationships. */
    public val parts: List<String>

    /** Whether the title, the authors and the other core properties are signed, so that a change of them breaks the signature. */
    public val coversCoreProperties: Boolean

    /** Whether another signature can come after this one. When it cannot, one that is added breaks this one (ECMA-388, 17.2.1.3). */
    public val allowsMoreSignatures: Boolean

    init {
        val claims = signature?.references.orEmpty().mapNotNull { e ->
            e.attribute("URI")?.substringBefore('?')?.let { resolvePart("", it) }?.let { it to e }
        }
        parts = claims.map { it.first }.filter { OpcParts.sourceOf(it) == null }
        coversCoreProperties = corePart != null && parts.any { it.sameAs(corePart) }
        allowsMoreSignatures = claims.none { (part, reference) ->
            if (OpcParts.sourceOf(part)?.sameAs(originPart) != true) return@none false
            val selections = reference.elements.firstOrNull { it.name == "Transforms" }?.elements.orEmpty().mapNotNull { t ->
                try { OpcSignatureSource.selectionOf(t) } catch (_: XmlSignatureException) { null }
            }
            selections.isEmpty() || selections.any { (_, types) -> types.any { it.sameAs(OpcNames.REL_SIGNATURE) } }
        }
    }

    /**
     * Checks the signature by the rules of XML Signature, OPC (ECMA-376 part 2, 10.9) and the signing
     * policy of XPS (ECMA-388, 17.2.1). Nothing is fetched from a network.
     *
     * @param trustAnchors the certificates in DER that you trust, such as the roots of a system. Without
     *   any, no signature gets past [XpsSignatureState.Questionable].
     * @param revocationData CRLs and OCSP responses in DER, for [KiteCertificate.revocation].
     */
    public fun validate(trustAnchors: List<ByteArray> = emptyList(), revocationData: List<ByteArray> = emptyList()): XpsSignatureValidation {
        var trust: SignerTrust? = null
        fun result(
            state: XpsSignatureState, status: KiteSignatureStatus, detail: String?,
            missing: List<String> = emptyList(), changed: List<String> = emptyList(), unsigned: List<String> = emptyList(),
        ) = XpsSignatureValidation(
            state, status, trust?.chain?.firstOrNull(), trust?.chain.orEmpty(), trust?.isTrusted == true, trust?.certificatesValidAtSigning,
            detail, missing, changed, unsigned,
        )
        return try {
            val signature = read.getOrThrow()
            val parts = open()
            val checked = signature.verify(parts)
            val holds = checked.status == KiteSignatureStatus.Valid
            val signer = checked.signer?.let { CertificateTrust(trustAnchors, revocationData).judge(it, checked.certificates, holds, signature.time) }
            trust = signer
            if (!holds) {
                fun named(state: XmlSignatureReference.State) = checked.references.filter { it.state == state }.mapNotNull { it.name }
                return result(
                    XpsSignatureState.Broken, checked.status, checked.detail,
                    missing = named(XmlSignatureReference.State.Missing), changed = named(XmlSignatureReference.State.Changed),
                )
            }
            val policy = XpsSignaturePolicy(parts, sequencePart)
            val verdict = policy.judge(signature.covered(checked))
            val doubt = when {
                signer == null || !signer.isTrusted -> signer?.problem ?: "the chain of the signer reaches no trust anchor"
                else -> policy.unknownMarkup()?.let { "KitePDF does not understand all that is signed: $it" }
                    ?: policy.unrelated.firstOrNull()?.let { "a page uses $it, which the signature does not cover because no relationship names it" }
            }
            when {
                verdict.incompliant != null -> result(XpsSignatureState.Incompliant, checked.status, verdict.incompliant, unsigned = verdict.unsigned)
                verdict.broken != null -> result(XpsSignatureState.Broken, checked.status, verdict.broken, unsigned = verdict.unsigned)
                doubt != null -> result(XpsSignatureState.Questionable, checked.status, doubt)
                else -> result(XpsSignatureState.Valid, checked.status, checked.detail ?: signer?.problem)
            }
        } catch (e: XmlSignatureException) {
            result(XpsSignatureState.Broken, e.status, e.message)
        }
    }

    override fun toString(): String = "XpsSignature($part)"
}

/** The four ways in which a signature of an XPS document can be shown (ECMA-388, 17.2.1.2). */
public enum class XpsSignatureState {
    /** The signature is whole, covers all of the document, and its signer is trusted (M10.16). */
    Valid,

    /**
     * The signature is whole and covers all of the document, and something else is open (M10.15 and
     * O10.9): the signer is not trusted or was revoked, the signed content has markup that KitePDF does
     * not understand, or a page uses a part that the signature cannot cover.
     */
    Questionable,

    /** The signature does not hold, KitePDF cannot check it, or it leaves out a part or a relationship that it must cover (M10.14). */
    Broken,

    /** The signature holds and covers something that it must not cover (M10.13). */
    Incompliant,
}

/** What [XpsSignature.validate] found. */
public class XpsSignatureValidation internal constructor(
    /** How to show the signature. This is the answer for a reader, and the rest says why. */
    public val state: XpsSignatureState,
    /** Whether what the signature covers is unchanged. It says nothing about what the signature leaves out: [state] does. */
    public val status: KiteSignatureStatus,
    /** The certificate of the signer, or null when none is at hand. */
    public val signer: KiteCertificate?,
    /** The certificate of the signer and those above it, as far as they are at hand. */
    public val chain: List<KiteCertificate>,
    /**
     * Whether [status] is valid, [chain] reaches a trust anchor by the rules of RFC 5280, 6.1, and no
     * certificate below it is known to be revoked. The validity dates of the certificates count at the
     * signing time that the signature states. When it states none, [certificatesValidAtSigning] is null, and
     * a chain with an expired certificate can be trusted: [detail] says that nothing checked the dates.
     * Compare [KiteCertificate.notAfter] with a time of your own then.
     */
    public val isTrusted: Boolean,
    /** Whether the certificates were valid at the signing time that the signature states, or null when it states none: then nothing checked their dates. */
    public val certificatesValidAtSigning: Boolean?,
    /** Why [state] is not valid, or a remark on a valid signature, such as one with SHA-1 or without a signing time. Null when there is nothing to say. */
    public val detail: String?,
    /** The signed parts that are gone. */
    public val missingParts: List<String>,
    /** The signed parts that changed. A part whose relationships changed is here by the name of its relationships part. */
    public val changedParts: List<String>,
    /** The parts of the document that the signature does not cover although it must, such as a page that was added. */
    public val unsignedParts: List<String>,
) {
    override fun toString(): String = "XpsSignatureValidation($state${detail?.let { ": $it" }.orEmpty()})"
}
