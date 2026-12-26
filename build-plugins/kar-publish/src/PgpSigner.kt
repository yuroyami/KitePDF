package karpublish

import org.bouncycastle.openpgp.api.KeyPassphraseProvider
import org.bouncycastle.openpgp.api.OpenPGPKey.OpenPGPSecretKey
import org.bouncycastle.openpgp.api.OpenPGPKeyReader
import org.bouncycastle.openpgp.api.bc.BcOpenPGPApi
import org.bouncycastle.openpgp.api.bc.BcOpenPGPImplementation
import org.bouncycastle.openpgp.api.exception.KeyPassphraseException
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.inputStream
import kotlin.io.path.writeText

private const val KEY = "KOTLIN_TOOLCHAIN_SIGNING_KEY"
private const val KEY_PASSPHRASE = "KOTLIN_TOOLCHAIN_SIGNING_KEY_PASSPHRASE"
private const val KEY_ID = "KOTLIN_TOOLCHAIN_SIGNING_KEY_ID"

/**
 * Creates the detached PGP signatures that Maven Central and other repositories ask for.
 */
internal class PgpSigner private constructor(
    private val api: BcOpenPGPApi,
    private val key: OpenPGPSecretKey,
    private val passphrase: CharArray?,
) {
    fun sign(file: Path, signature: Path) {
        val signatures = try {
            // The generator can't be reused for several files.
            val generator = api.createDetachedSignature().addSigningKey(key, KeyPassphraseProvider { passphrase }, null)
            file.inputStream().use { generator.sign(it) }
        } catch (_: KeyPassphraseException) {
            fail(
                if (passphrase == null) "The signing key is protected, so $KEY_PASSPHRASE has to be set."
                else "The passphrase in $KEY_PASSPHRASE doesn't fit the signing key."
            )
        }
        signature.createParentDirectories().writeText(signatures.single().toAsciiArmoredString())
    }

    companion object {
        /** Takes the key from the environment variables that the toolchain uses for its own publications. */
        fun fromEnvironment(environment: (String) -> String? = System::getenv): PgpSigner {
            val armoredKey = environment(KEY)?.takeIf { it.isNotBlank() }
                ?: fail("The files have to be signed. Set $KEY to a PGP private key in ASCII-armored format.")
            val implementation = BcOpenPGPImplementation()
            val policy = implementation.policy()
            val key = try {
                OpenPGPKeyReader(implementation, policy).parseKey(armoredKey)
            } catch (e: Exception) { // Depending on what is wrong with the key, these can be of many types.
                fail("$KEY doesn't contain a valid PGP private key: ${e.message}")
            }
            val usableKeys = key.signingKeys
                .filter { policy.isAcceptablePublicKey(it.pgpPublicKey) }
                .mapNotNull { key.getSecretKey(it) }
                // Exported keys can contain mere placeholders for keys that are kept offline.
                .filter { !it.pgpSecretKey.isPrivateKeyEmpty }
            val selectedKey = selectKey(usableKeys, environment(KEY_ID)?.takeIf { it.isNotBlank() })
            return PgpSigner(BcOpenPGPApi(implementation, policy), selectedKey, environment(KEY_PASSPHRASE)?.toCharArray())
        }

        private fun selectKey(usableKeys: List<OpenPGPSecretKey>, requestedId: String?): OpenPGPSecretKey {
            if (usableKeys.isEmpty()) fail("$KEY contains no private key that can sign.")
            val candidates = if (requestedId == null) usableKeys else {
                // Like gpg, accept the fingerprint as well as the long and short IDs, which are the end of it.
                val id = requestedId.filterNot { it.isWhitespace() }.removePrefix("0x").removePrefix("0X")
                usableKeys.filter { it.fingerprint.endsWith(id, ignoreCase = true) }
            }
            return candidates.singleOrNull() ?: fail(
                "Set $KEY_ID to the ID of the key to sign with. These are available in $KEY:\n" +
                        usableKeys.joinToString("\n") { "  ${it.fingerprint}" }
            )
        }

        private val OpenPGPSecretKey.fingerprint: String get() = keyIdentifier.fingerprint.toHexString()
    }
}
