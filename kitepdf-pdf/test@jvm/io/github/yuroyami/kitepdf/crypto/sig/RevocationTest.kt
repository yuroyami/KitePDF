package io.github.yuroyami.kitepdf.crypto.sig

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfRevocation
import io.github.yuroyami.kitepdf.PdfSignatureValidation
import io.github.yuroyami.kitepdf.PdfSignatureValidation.Status
import io.github.yuroyami.kitepdf.crypto.sig.SigFixtures.CmsOptions
import io.github.yuroyami.kitepdf.crypto.sig.SigFixtures.OcspStatus
import io.github.yuroyami.kitepdf.crypto.sig.SigFixtures.PdfOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Revocation from the CRLs and OCSP responses that a signed PDF carries or the caller gives (#447), and the trust it takes away (#1397). */
class RevocationTest {

    private companion object {
        val root = SigFixtures.certificate("KitePDF Test Root", SigFixtures.rsaKeys(), issuer = null, ca = true, serial = 1)
        val signer = SigFixtures.certificate("KitePDF Test Signer", SigFixtures.rsaKeys(), issuer = root, ca = false, serial = 0x5151)
        val responder = SigFixtures.certificate("KitePDF OCSP Responder", SigFixtures.ecKeys(), issuer = root, ca = false, serial = 7, ocspSigning = true)
        val plain = SigFixtures.certificate("KitePDF Not A Responder", SigFixtures.ecKeys(), issuer = root, ca = false, serial = 8)
        // The root's name on another key: its lists and responses must not count.
        val impostor = SigFixtures.certificate("KitePDF Test Root", SigFixtures.rsaKeys(), issuer = null, ca = true, serial = 1)
        // A responder for OCSP signing, but issued by the impostor.
        val rogue = SigFixtures.certificate("KitePDF Rogue Responder", SigFixtures.ecKeys(), issuer = impostor, ca = false, serial = 9, ocspSigning = true)
        // The root's key under another name, and a certificate of that name with the signer's serial number.
        val renamed = SigFixtures.certificate("KitePDF Other Root", root.keys, issuer = null, ca = true, serial = 2)
        val twin = SigFixtures.certificate("KitePDF Twin", SigFixtures.ecKeys(), issuer = renamed, ca = false, serial = 0x5151)

        private fun eku(oid: String) = SigFixtures.seq(SigFixtures.oid("2.5.29.37"), byteArrayOf(0x01, 0x01, -1), SigFixtures.octets(SigFixtures.seq(SigFixtures.oid(oid))))
        val tsa = SigFixtures.certificate("KitePDF Test TSA", SigFixtures.ecKeys(), root, ca = false, serial = 20, extra = listOf(eku("1.3.6.1.5.5.7.3.8")))
        val notTsa = SigFixtures.certificate("KitePDF Not A TSA", SigFixtures.ecKeys(), root, ca = false, serial = 21)
        val ca = SigFixtures.certificate("KitePDF Test CA", SigFixtures.ecKeys(), root, ca = true, serial = 22)
        val signerOfCa = SigFixtures.certificate("KitePDF Signer Of CA", SigFixtures.ecKeys(), ca, ca = false, serial = 23)
        // Expired in June 2026.
        val expired = SigFixtures.certificate("KitePDF Expired Signer", SigFixtures.ecKeys(), root, ca = false, serial = 24, notAfter = "260601000000Z")
    }

    private fun validate(
        pdf: PdfOptions = PdfOptions(),
        cms: CmsOptions = CmsOptions(),
        revocationData: List<ByteArray> = emptyList(),
    ): PdfSignatureValidation {
        val bytes = SigFixtures.signedPdf(pdf) { SigFixtures.cms(signer, listOf(signer, root), it, o = cms) }
        val result = PdfDocument.open(bytes).signatures.single().validate(listOf(root.cert), revocationData)
        assertEquals(Status.Valid, result.status, result.detail)
        assertEquals(PdfRevocation.Unknown, result.chain.last().revocation, "a root has no issuer to revoke it")
        return result
    }

    @Test
    fun withoutRevocationDataNothingIsKnown() {
        assertEquals(PdfRevocation.Unknown, validate().signer?.revocation)
    }

    @Test
    fun aCrlInTheSecurityStoreRevokesTheSigner() {
        val result = validate(PdfOptions(dssCrls = listOf(SigFixtures.crl(root, listOf(signer.serial)))))
        assertEquals(PdfRevocation.Revoked, result.signer?.revocation)
        val at = result.signer?.revokedAt
        assertEquals(listOf(2026, 9, 1), listOf(at?.year, at?.month, at?.day))
    }

    @Test
    fun aCrlThatDoesNotListTheSignerSaysItIsGood() {
        val result = validate(PdfOptions(dssCrls = listOf(SigFixtures.crl(root, listOf(signer.serial + java.math.BigInteger.ONE)))))
        assertEquals(PdfRevocation.Good, result.signer?.revocation)
        assertNull(result.signer?.revokedAt)
    }

    @Test
    fun aCrlSignedByAnotherKeyDoesNotCount() {
        val forged = SigFixtures.crl(root, listOf(signer.serial), signer = impostor)
        assertEquals(PdfRevocation.Unknown, validate(PdfOptions(dssCrls = listOf(forged))).signer?.revocation)
    }

    @Test
    fun aCrlOfAnotherIssuerNameDoesNotCount() {
        val other = SigFixtures.crl(renamed, listOf(signer.serial), signer = renamed)
        assertEquals(PdfRevocation.Unknown, validate(PdfOptions(dssCrls = listOf(other))).signer?.revocation)
    }

    @Test
    fun anOcspStatusCountsOnlyForTheCertificateItNames() {
        for ((what, status) in listOf(
            "another serial number" to OcspStatus(plain, root),
            "another issuer key" to OcspStatus(signer, impostor),
            "another issuer name" to OcspStatus(twin, root),
        )) {
            val response = SigFixtures.ocsp(root, listOf(status))
            assertEquals(PdfRevocation.Unknown, validate(PdfOptions(dssOcsps = listOf(response))).signer?.revocation, what)
        }
    }

    @Test
    fun aRevocationOutweighsAGoodStatus() {
        val good = SigFixtures.ocsp(root, listOf(OcspStatus(signer, root)))
        val revoked = SigFixtures.crl(root, listOf(signer.serial))
        assertEquals(PdfRevocation.Revoked, validate(PdfOptions(dssOcsps = listOf(good), dssCrls = listOf(revoked))).signer?.revocation)
    }

    @Test
    fun anOcspResponseOfTheIssuerSaysGoodOrRevoked() {
        val good = SigFixtures.ocsp(root, listOf(OcspStatus(signer, root)))
        assertEquals(PdfRevocation.Good, validate(PdfOptions(dssOcsps = listOf(good))).signer?.revocation)
        val revoked = SigFixtures.ocsp(root, listOf(OcspStatus(signer, root, revokedAt = "20260915000000Z")), byKey = true)
        val result = validate(PdfOptions(dssOcsps = listOf(revoked)))
        assertEquals(PdfRevocation.Revoked, result.signer?.revocation)
        assertEquals(15, result.signer?.revokedAt?.day)
    }

    @Test
    fun aDelegatedResponderCountsOnlyForOcspSigning() {
        val delegated = SigFixtures.ocsp(responder, listOf(OcspStatus(signer, root)), certs = listOf(responder))
        assertEquals(PdfRevocation.Good, validate(PdfOptions(dssOcsps = listOf(delegated))).signer?.revocation)
        val notDelegated = SigFixtures.ocsp(plain, listOf(OcspStatus(signer, root)), certs = listOf(plain))
        assertEquals(PdfRevocation.Unknown, validate(PdfOptions(dssOcsps = listOf(notDelegated))).signer?.revocation)
        val forged = SigFixtures.ocsp(impostor, listOf(OcspStatus(signer, root)))
        assertEquals(PdfRevocation.Unknown, validate(PdfOptions(dssOcsps = listOf(forged))).signer?.revocation)
        val rogueResponse = SigFixtures.ocsp(rogue, listOf(OcspStatus(signer, root)), certs = listOf(rogue))
        assertEquals(PdfRevocation.Unknown, validate(PdfOptions(dssOcsps = listOf(rogueResponse))).signer?.revocation, "a responder that the issuer did not issue")
    }

    @Test
    fun theSignatureCarriesRevocationDataInItsOwnFields() {
        // A CRL and an OCSP response in the revocation field of the SignedData (RFC 5652 and RFC 5940).
        val crl = SigFixtures.crl(root, listOf(signer.serial))
        assertEquals(PdfRevocation.Revoked, validate(cms = CmsOptions(revocation = listOf(crl))).signer?.revocation)
        val other = SigFixtures.seq(SigFixtures.oid("1.3.6.1.5.5.7.16.2"), SigFixtures.ocsp(root, listOf(OcspStatus(signer, root))))
        val ocsp = byteArrayOf(0xA1.toByte()) + other.copyOfRange(1, other.size)
        assertEquals(PdfRevocation.Good, validate(cms = CmsOptions(revocation = listOf(ocsp))).signer?.revocation)
        // Acrobat's signed attribute adbe-revocationInfoArchival, with a CRL.
        val archive = SigFixtures.seq(
            SigFixtures.oid("1.2.840.113583.1.1.8"),
            SigFixtures.set(SigFixtures.seq(SigFixtures.tagged(0xA0, SigFixtures.seq(crl)))),
        )
        assertEquals(PdfRevocation.Revoked, validate(cms = CmsOptions(extraAttributes = listOf(archive))).signer?.revocation)
    }

    @Test
    fun theCallerCanGiveRevocationData() {
        val good = SigFixtures.ocsp(root, listOf(OcspStatus(signer, root)))
        assertEquals(PdfRevocation.Good, validate(revocationData = listOf(good)).signer?.revocation)
        val crl = SigFixtures.crl(root, listOf(signer.serial))
        assertEquals(PdfRevocation.Revoked, validate(revocationData = listOf(crl)).signer?.revocation)
    }

    @Test
    fun revocationDataCountsOnlyWhenCurrentAtTheSigningAndCoveringTheCertificate() {
        // The table of #1001: the signer signs at 2026-09-28.
        fun crl(vararg extensions: ByteArray, thisUpdate: String = "260920000000Z", nextUpdate: String = "261020000000Z", revoked: Boolean = false) =
            SigFixtures.crl(root, if (revoked) listOf(signer.serial) else emptyList(), revokedAt = "260301000000Z",
                thisUpdate = thisUpdate, nextUpdate = nextUpdate, extensions = extensions.toList())
        fun revocation(data: ByteArray, ocsp: Boolean = false) =
            validate(if (ocsp) PdfOptions(dssOcsps = listOf(data)) else PdfOptions(dssCrls = listOf(data))).signer?.revocation
        assertEquals(PdfRevocation.Good, revocation(crl()), "a list current at the signing")
        assertEquals(PdfRevocation.Revoked, revocation(crl(revoked = true)))
        assertEquals(PdfRevocation.Unknown, revocation(crl(thisUpdate = "250601000000Z", nextUpdate = "250701000000Z")), "a list that expired before the signing")
        // RFC 5280, 5.2.5: an issuing distribution point of CA certificates only, critical.
        val onlyCa = SigFixtures.seq(
            SigFixtures.oid("2.5.29.28"), byteArrayOf(0x01, 0x01, -1),
            SigFixtures.octets(SigFixtures.seq(byteArrayOf(0x82.toByte(), 0x01, -1))),
        )
        assertEquals(PdfRevocation.Unknown, revocation(crl(onlyCa)), "a list whose scope leaves the signer out")
        // RFC 5280, 5.2: a critical extension KitePDF does not process stops the list.
        val unknown = SigFixtures.seq(SigFixtures.oid("1.3.6.1.4.1.99999.2"), byteArrayOf(0x01, 0x01, -1), SigFixtures.octets(byteArrayOf(0x05, 0x00)))
        assertEquals(PdfRevocation.Unknown, revocation(crl(unknown)))
        // RFC 6960, 4.2.2.1: a response whose next update passed before the signing is unreliable.
        val stale = SigFixtures.ocsp(root, listOf(SigFixtures.OcspStatus(signer, root)), thisUpdate = "20250601000000Z", nextUpdate = "20250608000000Z")
        assertEquals(PdfRevocation.Unknown, revocation(stale, ocsp = true))
        val fresh = SigFixtures.ocsp(root, listOf(SigFixtures.OcspStatus(signer, root)))
        assertEquals(PdfRevocation.Good, revocation(fresh, ocsp = true))
        // With no next update, a response counts as good only when produced after the signing.
        val early = SigFixtures.ocsp(root, listOf(SigFixtures.OcspStatus(signer, root)), nextUpdate = null)
        assertEquals(PdfRevocation.Unknown, revocation(early, ocsp = true))
        val later = SigFixtures.ocsp(root, listOf(SigFixtures.OcspStatus(signer, root)), thisUpdate = "20261001000000Z", nextUpdate = null)
        assertEquals(PdfRevocation.Good, revocation(later, ocsp = true))
    }

    /** A signature time-stamp token by [by] that states [time]; [corrupt] makes it stamp another signature. */
    private fun stamp(time: String, by: SigFixtures.Identity = tsa, corrupt: Boolean = false): (ByteArray) -> ByteArray = { signature ->
        val stamped = if (corrupt) signature.reversedArray() else signature
        SigFixtures.cms(by, listOf(by, root), SigFixtures.tstInfo(stamped, genTime = time), encapsulate = true, o = CmsOptions(contentType = CmsSignedData.TST_INFO))
    }

    /** The validation of a signature by [by], which claims [signingTime], with revocation [data] and the token [timestamp]. */
    private fun judge(
        vararg data: ByteArray, timestamp: ((ByteArray) -> ByteArray)? = null, signingTime: String = "260928120000Z",
        by: SigFixtures.Identity = signer, issuers: List<SigFixtures.Identity> = listOf(root),
    ): PdfSignatureValidation {
        val bytes = SigFixtures.signedPdf { SigFixtures.cms(by, listOf(by) + issuers, it, o = CmsOptions(signingTime = signingTime, timestamp = timestamp)) }
        val result = PdfDocument.open(bytes).signatures.single().validate(listOf(root.cert), data.toList())
        assertEquals(Status.Valid, result.status, result.detail)
        return result
    }

    private fun assertRevoked(result: PdfSignatureValidation, name: String, message: String? = null) {
        assertFalse(result.isTrusted, message)
        assertEquals("the chain is not trusted: the certificate of $name was revoked", result.detail, message)
    }

    private fun assertTrusted(result: PdfSignatureValidation, message: String? = null) {
        assertTrue(result.isTrusted, message ?: result.detail)
        assertNull(result.detail, message)
    }

    // The CRL gives the signer's revocation as 2026-09-01.
    private val crl = SigFixtures.crl(root, listOf(signer.serial))
    private val ocsp = SigFixtures.ocsp(root, listOf(OcspStatus(signer, root, revokedAt = "20260901000000Z")))

    @Test
    fun a_revoked_signer_is_not_trusted_and_the_detail_names_it() {
        assertRevoked(judge(crl), "KitePDF Test Signer", "a CRL")
        assertRevoked(judge(ocsp), "KitePDF Test Signer", "an OCSP response")
        assertRevoked(validate(PdfOptions(dssCrls = listOf(crl))), "KitePDF Test Signer", "a CRL of the document")
        assertTrusted(judge(), "an unknown status")
        assertTrusted(judge(SigFixtures.crl(root, emptyList())), "a good status")
        assertTrusted(judge(SigFixtures.crl(root, listOf(signer.serial), signer = impostor)), "a CRL of a false issuer")
    }

    @Test
    fun a_revocation_after_a_trusted_timestamp_does_not_count() {
        for (data in listOf(crl, ocsp)) {
            val result = judge(data, timestamp = stamp("20260301120000Z"))
            assertTrusted(result)
            assertEquals(PdfRevocation.Revoked, result.signer?.revocation, "the revocation stays in sight")
            assertRevoked(judge(data, timestamp = stamp("20260901000000Z")), "KitePDF Test Signer", "revoked at the stamped second")
            assertRevoked(judge(data, timestamp = stamp("20260915120000Z")), "KitePDF Test Signer", "revoked before the timestamp")
        }
    }

    @Test
    fun without_a_trusted_timestamp_a_revocation_counts_whatever_the_signer_claims() {
        val early = "260301120000Z"
        assertRevoked(judge(crl, signingTime = early), "KitePDF Test Signer", "the claimed time")
        assertRevoked(judge(crl, signingTime = early, timestamp = stamp("20260301120000Z", corrupt = true)), "KitePDF Test Signer", "a token of another signature")
        assertRevoked(judge(crl, signingTime = early, timestamp = stamp("20260301120000Z", by = notTsa)), "KitePDF Test Signer", "a token of no authority")
    }

    @Test
    fun a_timestamp_of_a_revoked_authority_proves_nothing() {
        // Revoked half a year after the time that the token states, which only the token itself says.
        val both = SigFixtures.crl(root, listOf(signer.serial, tsa.serial))
        val result = judge(both, timestamp = stamp("20260301120000Z"))
        assertRevoked(result, "KitePDF Test Signer")
        val stamp = assertNotNull(result.timestamp)
        assertTrue(stamp.isValid)
        assertFalse(stamp.isTrusted)
        assertEquals("the time-stamp authority is not trusted: the certificate of KitePDF Test TSA was revoked", stamp.detail)
        assertTrusted(judge(SigFixtures.crl(root, listOf(tsa.serial)), timestamp = stamp("20260301120000Z")), "the signer is not revoked")
    }

    @Test
    fun a_revoked_timestamp_authority_gives_no_trust_that_was_not_there() {
        // The token says that the signer had expired, and the signer claims an earlier time.
        val late = stamp("20260701120000Z")
        assertFalse(judge(timestamp = late, signingTime = "260301120000Z", by = expired).isTrusted)
        val result = judge(SigFixtures.crl(root, listOf(tsa.serial)), timestamp = late, signingTime = "260301120000Z", by = expired)
        assertFalse(result.isTrusted)
        assertEquals(false, result.certificatesValidAtSigning)
        // And the other way round: only the token had put the signature inside the validity dates.
        assertTrue(judge(timestamp = stamp("20260301120000Z"), by = expired).isTrusted)
        assertFalse(judge(SigFixtures.crl(root, listOf(tsa.serial)), timestamp = stamp("20260301120000Z"), by = expired).isTrusted)
    }

    @Test
    fun a_revoked_document_timestamp_is_not_trusted_whatever_its_date() {
        val bytes = SigFixtures.signedPdf(PdfOptions(subFilter = "ETSI.RFC3161", type = "DocTimeStamp")) {
            SigFixtures.cms(tsa, listOf(tsa, root), SigFixtures.tstInfo(it, genTime = "20260301120000Z"), encapsulate = true, o = CmsOptions(contentType = CmsSignedData.TST_INFO))
        }
        val signature = PdfDocument.open(bytes).signatures.single()
        assertTrusted(signature.validate(listOf(root.cert)))
        assertRevoked(signature.validate(listOf(root.cert), listOf(SigFixtures.crl(root, listOf(tsa.serial)))), "KitePDF Test TSA")
    }

    @Test
    fun an_invalidity_date_before_the_timestamp_counts() {
        val stamped = stamp("20260301120000Z")
        val compromise = SigFixtures.reason(1)
        fun list(vararg extensions: ByteArray) = SigFixtures.crl(root, listOf(signer.serial), entryExtensions = extensions.toList())
        assertTrusted(judge(list(compromise), timestamp = stamped), "a compromise after the timestamp, as ETSI EN 319 102-1, 5.5.4 compares the times")
        assertTrusted(judge(list(compromise, SigFixtures.invalidityDate("20260401000000Z")), timestamp = stamped))
        assertRevoked(judge(list(compromise, SigFixtures.invalidityDate("20260201000000Z")), timestamp = stamped), "KitePDF Test Signer")
        assertRevoked(judge(list(SigFixtures.invalidityDate("", value = byteArrayOf(5, 0))), timestamp = stamped), "KitePDF Test Signer", "a date that does not read")
        val response = SigFixtures.ocsp(root, listOf(OcspStatus(signer, root, "20260901000000Z", reason = 1, extensions = listOf(SigFixtures.invalidityDate("20260201000000Z")))))
        assertRevoked(judge(response, timestamp = stamped), "KitePDF Test Signer", "an OCSP response")
    }

    @Test
    fun a_revoked_ca_counts_unless_its_reason_rules_out_a_stolen_key() {
        fun trust(data: ByteArray, time: String = "20260301120000Z") = judge(data, timestamp = stamp(time), by = signerOfCa, issuers = listOf(ca, root))
        fun list(vararg extensions: ByteArray) = SigFixtures.crl(root, listOf(ca.serial), entryExtensions = extensions.toList())
        assertRevoked(trust(list()), "KitePDF Test CA", "no reason")
        for (code in listOf(0, 1, 2, 6)) assertRevoked(trust(list(SigFixtures.reason(code))), "KitePDF Test CA", "reason $code")
        for (code in listOf(3, 4, 5, 9)) assertTrusted(trust(list(SigFixtures.reason(code))), "reason $code")
        assertRevoked(trust(list(SigFixtures.reason(4)), time = "20260915120000Z"), "KitePDF Test CA", "superseded before the timestamp")
        assertTrusted(trust(SigFixtures.ocsp(root, listOf(OcspStatus(ca, root, "20260901000000Z", reason = 5)))), "an OCSP response")
        assertRevoked(trust(SigFixtures.ocsp(root, listOf(OcspStatus(ca, root, "20260901000000Z", reason = 2)))), "KitePDF Test CA", "an OCSP response")
    }
}
