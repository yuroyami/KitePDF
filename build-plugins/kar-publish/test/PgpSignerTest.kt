package karpublish

import org.bouncycastle.openpgp.api.OpenPGPKey
import org.bouncycastle.openpgp.api.bc.BcOpenPGPApi
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.inputStream
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/** A key that exists only for the tests. */
internal class TestKey(passphrase: String? = null, signingSubkeys: Int = 1) {
    private val key: OpenPGPKey = BcOpenPGPApi().generateKey()
        .withPrimaryKey()
        .addUserId("Test <test@example.com>")
        .apply { repeat(signingSubkeys) { addSigningSubkey() } }
        .let { if (passphrase == null) it.build() else it.build(passphrase.toCharArray()) }

    val armored: String = key.toAsciiArmoredString()
    val signingKeyFingerprints: List<String> = key.signingKeys.map { it.keyIdentifier.fingerprint.toHexString() }

    /** Returns the fingerprint of the key that made [signature] for the content of [file], or null if it doesn't fit. */
    fun findSigner(file: Path, signature: Path): String? = BcOpenPGPApi().verifyDetachedSignature()
        .addVerificationCertificate(key.toCertificate())
        .addSignatures(signature.inputStream())
        .process(file.inputStream())
        .singleOrNull { it.isTestedCorrect }
        ?.issuer?.keyIdentifier?.fingerprint?.toHexString()
}

class PgpSignerTest {
    @TempDir
    lateinit var dir: Path

    private val file get() = dir.resolve("file.txt")
    private val signature get() = dir.resolve("signatures/file.txt.asc")

    @Test
    fun `signs files with the key from the environment`() {
        val key = TestKey()
        file.writeText("content")

        signer("KOTLIN_TOOLCHAIN_SIGNING_KEY" to key.armored).sign(file, signature)

        assertContains(signature.readText(), "-----BEGIN PGP SIGNATURE-----")
        assertEquals(key.signingKeyFingerprints.single(), key.findSigner(file, signature))
        file.writeText("changed")
        assertEquals(null, key.findSigner(file, signature))
    }

    @Test
    fun `unlocks a protected key`() {
        val key = TestKey(passphrase = "secret")
        file.writeText("content")

        signer(
            "KOTLIN_TOOLCHAIN_SIGNING_KEY" to key.armored,
            "KOTLIN_TOOLCHAIN_SIGNING_KEY_PASSPHRASE" to "secret",
        ).sign(file, signature)
        assertNotNull(key.findSigner(file, signature))

        val missing = assertFailsWith<KarPublishException> {
            signer("KOTLIN_TOOLCHAIN_SIGNING_KEY" to key.armored).sign(file, signature)
        }
        assertEquals("The signing key is protected, so KOTLIN_TOOLCHAIN_SIGNING_KEY_PASSPHRASE has to be set.", missing.message)
        val wrong = assertFailsWith<KarPublishException> {
            signer(
                "KOTLIN_TOOLCHAIN_SIGNING_KEY" to key.armored,
                "KOTLIN_TOOLCHAIN_SIGNING_KEY_PASSPHRASE" to "guess",
            ).sign(file, signature)
        }
        assertContains(wrong.message, "doesn't fit the signing key")
        assertFalse("guess" in wrong.message, "Messages must not reveal passphrases")
    }

    @Test
    fun `selects one of several keys by its ID`() {
        val key = TestKey(signingSubkeys = 2)
        val (first, second) = key.signingKeyFingerprints
        file.writeText("content")

        for (id in listOf(second, second.takeLast(16).uppercase(), "0x" + second.takeLast(8))) {
            signer("KOTLIN_TOOLCHAIN_SIGNING_KEY" to key.armored, "KOTLIN_TOOLCHAIN_SIGNING_KEY_ID" to id)
                .sign(file, signature)
            assertEquals(second, key.findSigner(file, signature))
        }

        val ambiguous = assertFailsWith<KarPublishException> { signer("KOTLIN_TOOLCHAIN_SIGNING_KEY" to key.armored) }
        assertContains(ambiguous.message, first)
        assertContains(ambiguous.message, second)
        assertFailsWith<KarPublishException> {
            signer("KOTLIN_TOOLCHAIN_SIGNING_KEY" to key.armored, "KOTLIN_TOOLCHAIN_SIGNING_KEY_ID" to "0123456789ABCDEF")
        }
    }

    @Test
    fun `explains what is wrong with the key`() {
        assertContains(assertFailsWith<KarPublishException> { signer() }.message, "Set KOTLIN_TOOLCHAIN_SIGNING_KEY")
        assertContains(
            assertFailsWith<KarPublishException> { signer("KOTLIN_TOOLCHAIN_SIGNING_KEY" to "nonsense") }.message,
            "doesn't contain a valid PGP private key",
        )
    }

    private fun signer(vararg environment: Pair<String, String>) = PgpSigner.fromEnvironment(mapOf(*environment)::get)
}
