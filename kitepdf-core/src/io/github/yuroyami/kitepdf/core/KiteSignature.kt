package io.github.yuroyami.kitepdf.core

/** How the check of a digital signature came out, before any question of trust. */
public enum class KiteSignatureStatus {
    /** What the signature covers is unchanged, and the signer's certificate matches. */
    Valid,

    /** The signature itself holds, but something that it covers changed or is gone. */
    DigestMismatch,

    /** The signature does not match the signer's certificate, or its value cannot be a signature. */
    Invalid,

    /** The signature uses an algorithm or a form that KitePDF does not check. */
    Unsupported,

    /** The signature does not read, or it contradicts itself. */
    Malformed,
}

/** What the revocation data at hand says about a certificate. */
public enum class KiteRevocation {
    /** The issuer says that the certificate is good. */
    Good,

    /** The issuer says that the certificate was revoked. */
    Revoked,

    /** Nothing at hand says anything. KitePDF fetches nothing. */
    Unknown,
}

/**
 * A certificate of a signature in an XPS document or an EPUB book. Times are in seconds since 1970 in UTC.
 */
public class KiteCertificate internal constructor(
    /** The name of the holder, such as `CN=Example, O=Example Ltd, C=US`. */
    public val subject: String,
    /** The name of the issuer. */
    public val issuer: String,
    /** The common name of the holder, or the whole name when it has none. */
    public val commonName: String,
    /** The serial number in upper-case hexadecimal. */
    public val serialNumber: String,
    /** The start of the validity period, or null when it does not read. */
    public val notBefore: Long?,
    /** The end of the validity period, or null when it does not read. */
    public val notAfter: Long?,
    /** What the revocation data says about it at the signing time. */
    public val revocation: KiteRevocation,
    /** When it was revoked, or null. */
    public val revokedAt: Long?,
    /** The certificate in DER, for a program that shows more of it. */
    public val der: ByteArray,
) {
    override fun toString(): String = "KiteCertificate($commonName)"
}

/** How a signature in an XPS document or an EPUB book is made. SHA-1 is not offered, because it is broken. */
public enum class KiteSignatureMethod(
    internal val uri: String,
    internal val digestUri: String,
) {
    /** RSA with PKCS #1 v1.5 padding and SHA-256: `SHA256withRSA` of the JDK. */
    RsaSha256("http://www.w3.org/2001/04/xmldsig-more#rsa-sha256", "http://www.w3.org/2001/04/xmlenc#sha256"),

    /** RSA with PKCS #1 v1.5 padding and SHA-384: `SHA384withRSA` of the JDK. */
    RsaSha384("http://www.w3.org/2001/04/xmldsig-more#rsa-sha384", "http://www.w3.org/2001/04/xmldsig-more#sha384"),

    /** RSA with PKCS #1 v1.5 padding and SHA-512: `SHA512withRSA` of the JDK. */
    RsaSha512("http://www.w3.org/2001/04/xmldsig-more#rsa-sha512", "http://www.w3.org/2001/04/xmlenc#sha512"),

    /** RSASSA-PSS with SHA-256, MGF1 over SHA-256 and a salt of 32 bytes. */
    RsaPssSha256("http://www.w3.org/2007/05/xmldsig-more#sha256-rsa-MGF1", "http://www.w3.org/2001/04/xmlenc#sha256"),

    /** RSASSA-PSS with SHA-384, MGF1 over SHA-384 and a salt of 48 bytes. */
    RsaPssSha384("http://www.w3.org/2007/05/xmldsig-more#sha384-rsa-MGF1", "http://www.w3.org/2001/04/xmldsig-more#sha384"),

    /** RSASSA-PSS with SHA-512, MGF1 over SHA-512 and a salt of 64 bytes. */
    RsaPssSha512("http://www.w3.org/2007/05/xmldsig-more#sha512-rsa-MGF1", "http://www.w3.org/2001/04/xmlenc#sha512"),

    /** ECDSA with SHA-256 on P-256, P-384 or P-521: `SHA256withECDSA` of the JDK. */
    EcdsaSha256("http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha256", "http://www.w3.org/2001/04/xmlenc#sha256"),

    /** ECDSA with SHA-384: `SHA384withECDSA` of the JDK. */
    EcdsaSha384("http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha384", "http://www.w3.org/2001/04/xmldsig-more#sha384"),

    /** ECDSA with SHA-512: `SHA512withECDSA` of the JDK. */
    EcdsaSha512("http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha512", "http://www.w3.org/2001/04/xmlenc#sha512"),
}
