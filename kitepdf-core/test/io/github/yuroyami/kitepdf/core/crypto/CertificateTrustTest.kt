package io.github.yuroyami.kitepdf.core.crypto

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Which revocations count, on every platform (#1397). The certificates, the CRLs and the OCSP
 * response were made once with pyca/cryptography: Root issued Issuer, and Issuer issued Signer.
 */
class CertificateTrustTest {
    private val root = Base64.decode(ROOT)
    private val issuer = assertNotNull(X509.parse(Base64.decode(ISSUER)))
    private val signer = assertNotNull(X509.parse(Base64.decode(SIGNER)))

    /** The certificate whose revocation in [data] counts when a trusted timestamp gives the time [provenAt]. */
    private fun revoked(vararg data: String, provenAt: String? = null, anchor: ByteArray = root): String? {
        val trust = CertificateTrust(listOf(anchor), data.map { Base64.decode(it) })
        val chain = trust.chainOf(signer, listOf(issuer, assertNotNull(X509.parse(root))))
        assertEquals(listOf("Signer", "Issuer", "Root"), chain.map { it.commonName })
        val at = asn1Seconds(provenAt)
        return trust.revokedIn(chain, trust.anchorIn(chain), trust.revocationsOf(chain, trust.anchorIn(chain), pathHolds = true, at), at)?.commonName
    }

    @Test
    fun a_revocation_after_the_proven_time_does_not_count_and_one_at_or_before_it_does() {
        assertEquals(null, revoked(SIGNER_REVOKED, provenAt = "20260531235959Z"))
        assertEquals("Signer", revoked(SIGNER_REVOKED, provenAt = "20260601000000Z"))
        assertEquals("Signer", revoked(SIGNER_REVOKED, provenAt = "20260701000000Z"))
        assertEquals(null, revoked(SIGNER_OCSP, provenAt = "20260601000000Z"))
        assertEquals("Signer", revoked(SIGNER_OCSP, provenAt = "20260701000000Z"))
    }

    @Test
    fun without_a_proven_time_every_revocation_counts() {
        for (data in listOf(SIGNER_REVOKED, SIGNER_COMPROMISED, SIGNER_OCSP)) assertEquals("Signer", revoked(data))
        assertEquals("Issuer", revoked(ISSUER_SUPERSEDED))
        assertEquals(null, revoked(), "nothing is known")
    }

    @Test
    fun an_invalidity_date_counts_in_place_of_a_later_revocation_date() {
        assertEquals(null, revoked(SIGNER_COMPROMISED, provenAt = "20260401000000Z"))
        assertEquals("Signer", revoked(SIGNER_INVALID_EARLIER, provenAt = "20260401000000Z"))
        assertEquals(null, revoked(SIGNER_INVALID_EARLIER, provenAt = "20260201000000Z"))
    }

    @Test
    fun the_earlier_of_two_revocations_counts_in_either_order() {
        assertEquals("Signer", revoked(SIGNER_REVOKED_LATER, SIGNER_REVOKED, provenAt = "20260701000000Z"))
        assertEquals("Signer", revoked(SIGNER_REVOKED, SIGNER_REVOKED_LATER, provenAt = "20260701000000Z"))
        assertEquals(null, revoked(SIGNER_REVOKED_LATER, provenAt = "20260701000000Z"))
    }

    @Test
    fun a_revoked_issuer_counts_at_any_time_unless_its_reason_rules_out_a_stolen_key() {
        assertEquals("Issuer", revoked(ISSUER_REVOKED, provenAt = "20260301000000Z"), "no reason")
        assertEquals("Issuer", revoked(ISSUER_COMPROMISED, provenAt = "20260301000000Z"))
        assertEquals(null, revoked(ISSUER_SUPERSEDED, provenAt = "20260301000000Z"))
        assertEquals("Issuer", revoked(ISSUER_SUPERSEDED, provenAt = "20260701000000Z"))
        assertEquals("Issuer", revoked(ISSUER_SUPERSEDED, ISSUER_COMPROMISED, provenAt = "20260301000000Z"), "one source knows of a compromise")
    }

    @Test
    fun the_revocation_of_an_anchor_does_not_count() {
        assertEquals(null, revoked(ISSUER_REVOKED, anchor = Base64.decode(ISSUER)))
    }

    @Test
    fun a_time_that_only_the_signer_states_does_not_excuse_a_revocation() {
        val trust = CertificateTrust(listOf(root), listOf(Base64.decode(SIGNER_REVOKED))).judge(signer, listOf(issuer), holds = true, asn1Seconds("20260301000000Z"))
        assertEquals(false, trust.isTrusted)
        assertEquals("the chain is not trusted: the certificate of Signer was revoked", trust.problem)
        assertEquals(true, trust.certificatesValidAtSigning)
    }

    @Test
    fun a_trusted_chain_without_a_signing_time_says_that_nobody_checked_its_dates() {
        fun judge(time: String?, holds: Boolean = true, anchor: ByteArray = root) = CertificateTrust(listOf(anchor)).judge(signer, listOf(issuer), holds, asn1Seconds(time))
        val undated = judge(null)
        assertEquals(true, undated.isTrusted)
        assertEquals(null, undated.certificatesValidAtSigning)
        assertEquals("the signature states no signing time, so the validity dates of its certificates were not checked", undated.problem)
        assertEquals(null, judge("20260301000000Z").problem)
        // The certificates run from 2025 to 2035.
        val expired = judge("20360101000000Z")
        assertEquals(false, expired.isTrusted)
        assertEquals(false, expired.certificatesValidAtSigning)
        assertEquals(null, judge(null, holds = false).problem, "nobody trusts it, so there is nothing to add")
        assertEquals(null, judge(null, anchor = Base64.decode(SIGNER_REVOKED)).problem)
    }

    private companion object {
        const val ROOT = "MIIBIDCBxqADAgECAgEBMAoGCCqGSM49BAMCMA8xDTALBgNVBAMMBFJvb3QwHhcNMjUwMTAxMDAwMDAwWhcNMzUwMTAxMDAwMDAwWjAPMQ0wCwYDVQQDDARSb290MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAENLKVRXwDc/8tEByjN9ZalGpTioUZKml/WDa27BJ1wm68GiZGpKXeGxB4ZFri2DVTQmg8MbpY+GPsgBF0Hqv/EqMTMBEwDwYDVR0TAQH/BAUwAwEB/zAKBggqhkjOPQQDAgNJADBGAiEA2EQ0gSpmey1I1Bbf2eJ2Pw4uzwxvFwsYmczD4jFgIAQCIQDjiMezzR3LzgVEXgVap4OR6Zwjz6VlOGHqOKxkNvWlXw=="
        const val ISSUER = "MIIBIjCByKADAgECAgECMAoGCCqGSM49BAMCMA8xDTALBgNVBAMMBFJvb3QwHhcNMjUwMTAxMDAwMDAwWhcNMzUwMTAxMDAwMDAwWjARMQ8wDQYDVQQDDAZJc3N1ZXIwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAATTSV27iDbno5nxdkkEvJsT6zVuuMTqGrY51AbaaDADUxZTtBT1eKSvyT3rkFx9iNKJpBR6G1Our+bDuxKgQqxEoxMwETAPBgNVHRMBAf8EBTADAQH/MAoGCCqGSM49BAMCA0kAMEYCIQCmwvSApepYf3eBEqskJuxGlc/3jXFbL4Z0dK5oA573NQIhAIAw5eEa3e028Tcpk882ywW4/t4qTHLC0cu4ZDhV+pE3"
        const val SIGNER = "MIIBITCBx6ADAgECAgEDMAoGCCqGSM49BAMCMBExDzANBgNVBAMMBklzc3VlcjAeFw0yNTAxMDEwMDAwMDBaFw0zNTAxMDEwMDAwMDBaMBExDzANBgNVBAMMBlNpZ25lcjBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABElxAqyYKeDHdLry6vCcEIRgQroMslOv/d59rVsDVzX07BTuPHLj0tFkvPI1E6OXzU4vd7zW5hF7zox1jOnrrBWjEDAOMAwGA1UdEwEB/wQCMAAwCgYIKoZIzj0EAwIDSQAwRgIhANhIqVfA2YCPF6zCtt9gvQl7vnwDLkUNjHt4rW4hWtUSAiEAiBEF2wfMN0i6Ot5+ALkFxNveeiejekRr0ztC274D6fo="
        const val SIGNER_REVOKED = "MIGtMFYCAQEwCgYIKoZIzj0EAwIwETEPMA0GA1UEAwwGSXNzdWVyFw0yNjA5MDEwMDAwMDBaFw0yNzA5MDEwMDAwMDBaMBQwEgIBAxcNMjYwNjAxMDAwMDAwWjAKBggqhkjOPQQDAgNHADBEAiAr+frLMYKm0KpriunUG7Fz6DGJ7k5f0SNEq0BVnQ12vgIgUo3nOCq+x63R5D4l3/RDdZiuqjgOEcm3k2UKqn7XnUc="
        const val SIGNER_REVOKED_LATER = "MIGuMFYCAQEwCgYIKoZIzj0EAwIwETEPMA0GA1UEAwwGSXNzdWVyFw0yNjA5MDEwMDAwMDBaFw0yNzA5MDEwMDAwMDBaMBQwEgIBAxcNMjYwODAxMDAwMDAwWjAKBggqhkjOPQQDAgNIADBFAiA4upxQh8VdHGHlFelARvhNXNHY/cVh3X/Cji+Q/viv8gIhAIENtVCXe2UHD/eTGey02+33//SIwQKcv8flsdqOihjD"
        const val SIGNER_COMPROMISED = "MIG9MGQCAQEwCgYIKoZIzj0EAwIwETEPMA0GA1UEAwwGSXNzdWVyFw0yNjA5MDEwMDAwMDBaFw0yNzA5MDEwMDAwMDBaMCIwIAIBAxcNMjYwNjAxMDAwMDAwWjAMMAoGA1UdFQQDCgEBMAoGCCqGSM49BAMCA0kAMEYCIQDKyq0OCJvaGTdHRgXL9bzfRpVxY7NrA3o5h3pqsdqI0wIhANaPp6mUY0F6wBLqqxzEqnrMHRTdPeIGoH/iQvY0gsPT"
        const val SIGNER_INVALID_EARLIER = "MIHXMH4CAQEwCgYIKoZIzj0EAwIwETEPMA0GA1UEAwwGSXNzdWVyFw0yNjA5MDEwMDAwMDBaFw0yNzA5MDEwMDAwMDBaMDwwOgIBAxcNMjYwNjAxMDAwMDAwWjAmMAoGA1UdFQQDCgEBMBgGA1UdGAQRGA8yMDI2MDMwMTAwMDAwMFowCgYIKoZIzj0EAwIDSQAwRgIhAOdiX9AISMVa9ZNtFtfQtoDAgOBaWRq7JqdAEhov0cB7AiEAtOLQDXqYFQZBfPiWDFljVKLlJLn/GMn+J8ycnBLKSYU="
        const val SIGNER_OCSP = "MIIBHAoBAKCCARUwggERBgkrBgEFBQcwAQEEggECMIH/MIGlohYEFCcCT8Vr+keCxtdj0xaPh+Au7X09GA8yMDI2MTIyNDIwMTkyMVowejB4MDowCQYFKw4DAhoFAAQUSxNPEOnCHw1l1ov1YFwjgbBJm2gEFCcCT8Vr+keCxtdj0xaPh+Au7X09AgEDoRYYDzIwMjYwNzAxMDAwMDAwWqADCgEBGA8yMDI2MDkwMTAwMDAwMFqgERgPMjAyNzA5MDEwMDAwMDBaMAoGCCqGSM49BAMCA0kAMEYCIQCg1sPg043HfmMd0ZF92CX/Zxy86f4uybI1r3iIepQVMwIhAM6JKcmZenlNlOBIzYChHkPz3mPW7cdWgBA6vmpTLuM4"
        const val ISSUER_REVOKED = "MIGrMFQCAQEwCgYIKoZIzj0EAwIwDzENMAsGA1UEAwwEUm9vdBcNMjYwOTAxMDAwMDAwWhcNMjcwOTAxMDAwMDAwWjAUMBICAQIXDTI2MDYwMTAwMDAwMFowCgYIKoZIzj0EAwIDRwAwRAIgOeNGjQBOpDWV3ZQIcUZdpbOh5lEjGKNpkRJtemd0VVACIC4u+vIeLN+8r1Al1V86lJUTHCPZCyLH452J1Ggjzq/X"
        const val ISSUER_COMPROMISED = "MIG6MGICAQEwCgYIKoZIzj0EAwIwDzENMAsGA1UEAwwEUm9vdBcNMjYwOTAxMDAwMDAwWhcNMjcwOTAxMDAwMDAwWjAiMCACAQIXDTI2MDYwMTAwMDAwMFowDDAKBgNVHRUEAwoBAjAKBggqhkjOPQQDAgNIADBFAiBZU5/J8TuK6ykuXBDKgz+psuP596xHWOhhCJtElQDurAIhAOfwz+dibciyntqb0q9OwPPT6yw32nGrIqRNU8VcRUuc"
        const val ISSUER_SUPERSEDED = "MIG7MGICAQEwCgYIKoZIzj0EAwIwDzENMAsGA1UEAwwEUm9vdBcNMjYwOTAxMDAwMDAwWhcNMjcwOTAxMDAwMDAwWjAiMCACAQIXDTI2MDYwMTAwMDAwMFowDDAKBgNVHRUEAwoBBDAKBggqhkjOPQQDAgNJADBGAiEAyfimtA7edxqXgV4wcSzLgW2eJ3kxpX/CFMX1NYqk6asCIQC3vZU+by3kEgOwaDbvGx01isMU67wT03RtvXHZZPZO3A=="
    }
}
