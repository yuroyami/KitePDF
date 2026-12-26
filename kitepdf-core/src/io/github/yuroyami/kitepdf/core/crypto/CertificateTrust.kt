package io.github.yuroyami.kitepdf.core.crypto

import io.github.yuroyami.kitepdf.core.CivilTime
import io.github.yuroyami.kitepdf.core.KiteCertificate
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteRevocation

/**
 * The certificate chain of a signer and whether to trust it (RFC 5280, 6.1): one set of rules for
 * the signatures of every format. [trustAnchors] are the certificates in DER that the caller
 * trusts, and [revocationData] CRLs and OCSP responses in DER. Data that does not read is left out.
 */
@KiteRawApi
public class CertificateTrust(trustAnchors: List<ByteArray>, revocationData: List<ByteArray> = emptyList()) {

    /** The trust anchors that read. */
    public val anchors: List<X509> = trustAnchors.mapNotNull { X509.parse(it) }

    // The revocation data found so far: the caller's, then what a signature brings along.
    private val crls = ArrayList<Crl>()
    private val ocsps = ArrayList<OcspResponse>()

    init {
        for (data in revocationData) {
            Crl.parse(data)?.let { crls += it } ?: OcspResponse.parse(data)?.let { ocsps += it }
        }
    }

    /** Adds the revocation data that a signature carries itself. */
    public fun add(crls: List<Crl>, ocsps: List<OcspResponse>) {
        this.crls += crls
        this.ocsps += ocsps
    }

    /**
     * The chain from [cert] upwards through [pool], which should end with [anchors]: each next
     * certificate names the last one's issuer and signed it.
     */
    public fun chainOf(cert: X509, pool: List<X509>): List<X509> {
        val chain = mutableListOf(cert)
        while (chain.size < MAX_CHAIN) {
            val last = chain.last()
            if (last.issuerDer.contentEquals(last.subjectDer) && last.signedBy(last)) break
            val issuer = pool.firstOrNull { candidate ->
                chain.none { it.der.contentEquals(candidate.der) } && candidate.subjectDer.contentEquals(last.issuerDer) && last.signedBy(candidate)
            } ?: break
            chain += issuer
        }
        return chain
    }

    /** Where [chain] reaches its first trust anchor, or -1 when it reaches none. */
    public fun anchorIn(chain: List<X509>): Int = chain.indexOfFirst { c -> anchors.any { it.der.contentEquals(c.der) } }

    /**
     * Why the path from the signer to the trust anchor at [anchorAt] breaks RFC 5280, 6.1, or null
     * when it holds (#999). The anchor itself is exempt, as the caller chose to trust it (6.1.1 (d)).
     */
    public fun pathProblem(chain: List<X509>, anchorAt: Int): String? {
        for (i in 0 until anchorAt) {
            val cert = chain[i]
            cert.unknownCritical.firstOrNull()?.let {
                return "the chain is not trusted: ${cert.commonName} has a critical extension $it that KitePDF does not process"
            }
            if (i > 0) canIssue(chain, i, anchorAt)?.let { return it }
        }
        return null
    }

    /** Why [chain]'s certificate at [i], below the anchor at [anchorAt], may not issue the one before it, or null. */
    private fun canIssue(chain: List<X509>, i: Int, anchorAt: Int): String? {
        if (i >= anchorAt) return null
        val cert = chain[i]
        val issued = chain[i - 1].commonName
        // 6.1.4 (k): an issuer is a CA by its basicConstraints; a certificate without them is none.
        if (!cert.isCa) return "the chain is not trusted: ${cert.commonName}, which issued $issued, is not a CA"
        // 6.1.4 (n): a key usage extension must allow certificate signing.
        if (cert.hasKeyUsage && !cert.keyCertSign) {
            return "the chain is not trusted: the key usage of ${cert.commonName}, which issued $issued, does not allow certificate signing"
        }
        // 6.1.4 (l) and (m): the CAs below this one, the signer left out, may not pass its path length.
        cert.pathLength?.let { limit ->
            if (i - 1 > limit) return "the chain is not trusted: ${cert.commonName} allows $limit CAs below it and has ${i - 1}"
        }
        return null
    }

    /**
     * Why [signer]'s certificate may not sign data, or null (#1000). RFC 5280, 4.2.1.3: a key that
     * signs data has digitalSignature or nonRepudiation when the certificate limits its key usage.
     */
    public fun purposeProblem(signer: X509): String? =
        if (signer.hasKeyUsage && !signer.signsData) "the chain is not trusted: the key usage of ${signer.commonName} does not allow signing" else null

    /** Why [authority] may not stamp time (RFC 3161, 2.3), or null. */
    public fun timeStampingProblem(authority: X509): String? {
        if (authority.extendedKeyUsages == listOf(TIME_STAMPING) && authority.extendedKeyUsageCritical) return null
        return "the timestamp is not trusted: ${authority.commonName} is not a time stamping authority, " +
            "whose certificate has the one critical extended key usage id-kp-timeStamping"
    }

    /**
     * The first certificate of [chain] that was not valid at [time], in seconds since 1970 in UTC, or
     * null (RFC 5280, 6.1.3 (a)(2), #634). The anchor at [anchorAt] and what is above it do not count.
     */
    public fun expiredIn(chain: List<X509>, anchorAt: Int, time: Long): X509? =
        (if (anchorAt >= 0) chain.subList(0, anchorAt) else chain).firstOrNull { !validAt(it, time) }

    /**
     * What a result has to say about a trusted chain when the signature states no [time], or null when
     * it states one. RFC 5280, 6.1.3 (a)(2) checks the dates at the current time then, and ETSI
     * EN 319 102-1, 5.2.6 finds a certificate that has expired by now indeterminate. KitePDF judges no
     * date by the clock of the device, so that a file gives the same answer on every day: it leaves the
     * dates out of the verdict and says so.
     */
    public fun undatedRemark(time: Long?): String? =
        if (time == null) "the signature states no signing time, so the validity dates of its certificates were not checked" else null

    /** Whether [time] lies inside [cert]'s validity period; a date that does not read limits nothing. */
    private fun validAt(cert: X509, time: Long): Boolean {
        val from = asn1Seconds(cert.notBefore)
        val until = asn1Seconds(cert.notAfter)
        return (from == null || time >= from) && (until == null || time <= until)
    }

    /**
     * What the revocation data says about each certificate of [chain] at the time [at]. Data counts
     * only from an issuer that may issue: a false issuer signs no CRL. [pathHolds] says that
     * [pathProblem] found nothing for the anchor at [anchorAt].
     */
    public fun revocationsOf(chain: List<X509>, anchorAt: Int, pathHolds: Boolean, at: Long?): List<RevocationResult> = chain.mapIndexed { i, cert ->
        val issuer = chain.getOrNull(i + 1)?.takeIf { pathHolds || i + 1 <= anchorAt && canIssue(chain, i + 1, anchorAt) == null }
        revocationOf(cert, issuer, at)
    }

    /**
     * What the revocation data says about [cert], issued by [issuer]. Only data that the issuer
     * signed counts, or an OCSP responder that the issuer delegated to. A revocation outweighs
     * a good status from another source, and of two revocations the earlier one counts. Without an issuer, as for a root, nothing is known.
     */
    public fun revocationOf(cert: X509, issuer: X509?, at: Long?): RevocationResult {
        issuer ?: return RevocationResult.UNKNOWN
        val results = crls.filter { it.issuerDer.contentEquals(cert.issuerDer) && it.signedBy(issuer) }.mapNotNull { it.check(cert, at) } +
            ocsps.mapNotNull { it.check(cert, issuer, at) }
        val revoked = results.filter { it.state == RevocationState.REVOKED }
        // A time that does not read may be any time, so it is the earliest.
        val earliest = revoked.minByOrNull { it.countsFrom ?: Long.MIN_VALUE }
        return earliest?.let { RevocationResult(it.state, it.revokedAt, it.countsFrom, isHarmless = revoked.all { r -> r.isHarmless }) }
            ?: results.firstOrNull { it.state == RevocationState.GOOD }
            ?: RevocationResult.UNKNOWN
    }

    /**
     * The first certificate of [chain] whose revocation stops the trust in the signer, or null
     * (RFC 5280, 6.1.3 (a)(3), #1397). [revocations] is what [revocationsOf] gives for [chain]. The
     * anchor at [anchorAt] and what is above it do not count, as the caller chose to trust the anchor.
     *
     * [provenAt] is a time, in seconds since 1970 in UTC, by which a trusted timestamp proves that the
     * signature existed, or null without one: then every revocation counts, as a time that only the
     * signer states proves nothing. A certificate that was revoked after [provenAt] was good when it
     * signed (ETSI EN 319 102-1, 5.5.4, step 4 a). This reads the rule on the safe side in two ways:
     * - The invalidity date of a revocation counts in place of its later date, because the key was
     *   known or suspected to be compromised by then (RFC 5280, 5.3.2).
     * - A revoked CA counts whatever its date, unless the reason rules out a stolen key. Who holds
     *   that key can issue a certificate with an old date for a signature stamped long before, and a
     *   timestamp of the signature does not show that the certificate existed (ETSI EN 319 102-1,
     *   5.6.2.4 and A.3.6).
     */
    public fun revokedIn(chain: List<X509>, anchorAt: Int, revocations: List<RevocationResult>, provenAt: Long?): X509? {
        for (i in 0 until if (anchorAt >= 0) anchorAt else chain.size) {
            val revocation = revocations[i]
            if (revocation.state != RevocationState.REVOKED) continue
            val from = revocation.countsFrom
            val wasGood = provenAt != null && from != null && from > provenAt && (i == 0 || revocation.isHarmless)
            if (!wasGood) return chain[i]
        }
        return null
    }

    /**
     * The chain of [signer] through [pool] and [anchors], and whether to trust it. [holds] says that the
     * signature is valid: an invalid one claims nothing, so nobody trusts it. [time] is the signing
     * time in seconds since 1970 in UTC, or null when the signature states none. The signer states it,
     * so it proves nothing, and every revocation counts. Without a time the validity dates of the
     * certificates are not checked, and the result says so ([undatedRemark]).
     */
    public fun judge(signer: X509, pool: List<X509>, holds: Boolean, time: Long?): SignerTrust {
        val chain = chainOf(signer, pool + anchors)
        val anchorAt = anchorIn(chain)
        val pathProblem = if (holds && anchorAt >= 0) pathProblem(chain, anchorAt) ?: purposeProblem(signer) else null
        val expired = time?.let { expiredIn(chain, anchorAt, it) }
        val revocations = revocationsOf(chain, anchorAt, pathHolds = pathProblem == null, time)
        val certificates = revocations.mapIndexed { i, revocation ->
            val cert = chain[i]
            KiteCertificate(
                cert.subject, cert.issuer, cert.commonName, cert.serialHex, asn1Seconds(cert.notBefore), asn1Seconds(cert.notAfter),
                when (revocation.state) {
                    RevocationState.GOOD -> KiteRevocation.Good
                    RevocationState.REVOKED -> KiteRevocation.Revoked
                    RevocationState.UNKNOWN -> KiteRevocation.Unknown
                },
                asn1Seconds(revocation.revokedAt), cert.der,
            )
        }
        val revoked = revokedIn(chain, anchorAt, revocations, provenAt = null)
        val isTrusted = holds && anchorAt >= 0 && pathProblem == null && expired == null && revoked == null
        return SignerTrust(
            certificates,
            isTrusted = isTrusted,
            certificatesValidAtSigning = if (time == null) null else expired == null,
            problem = pathProblem ?: revoked?.let { "the chain is not trusted: the certificate of ${it.commonName} was revoked" }
                ?: expired?.let { "the chain is not trusted: ${it.commonName} was not valid at the signing time ${CivilTime.of(time)}" }
                ?: if (isTrusted) undatedRemark(time) else null,
        )
    }

    private companion object {
        const val TIME_STAMPING = "1.3.6.1.5.5.7.3.8"

        const val MAX_CHAIN = 10
    }
}

/** What [CertificateTrust.judge] says about a signer. */
@KiteRawApi
public class SignerTrust internal constructor(
    /** The signer's certificate and those above it, as far as they are at hand. */
    public val chain: List<KiteCertificate>,
    /**
     * Whether the chain reaches a trust anchor by the rules of RFC 5280, 6.1, and nothing at hand says that a
     * certificate below it was revoked. The validity dates of the certificates count at the signing time.
     * When [certificatesValidAtSigning] is null there is none, and a chain with an expired certificate can be trusted.
     */
    public val isTrusted: Boolean,
    /** Whether every certificate below the anchor was valid at the signing time, or null without one: then nothing checked their dates. */
    public val certificatesValidAtSigning: Boolean?,
    /**
     * Why the chain is not trusted although it reaches an anchor or states a time, or for a trusted chain
     * that the dates of its certificates were not checked, or null.
     */
    public val problem: String?,
)
