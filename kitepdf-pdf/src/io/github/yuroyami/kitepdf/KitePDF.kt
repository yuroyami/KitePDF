package io.github.yuroyami.kitepdf

import io.github.yuroyami.archivekodec.crypto.CryptoProvider
import io.github.yuroyami.archivekodec.crypto.builtin.BuiltInCryptoProvider

/**
 * Library-level constants and settings.
 *
 * This used to carry a one-call `open`, which read as the entry point for the
 * whole library while only ever returning a [PdfDocument]. Use
 * [PdfDocument.open] for a PDF, `EpubDocument.open` for a book, or
 * `KiteDoc.open` from the `kitepdf` umbrella artifact when you do not know
 * which of the two you have.
 */
public object KitePDF {

    /** Library version, the same as the version of the published artifacts. */
    public const val VERSION: String = KITEPDF_VERSION

    /**
     * The code that encrypts and decrypts with AES, for every PDF that the app reads and writes (ISO 32000-2, 7.6.3).
     *
     * The one that comes with KitePDF uses the AES of the platform on the JVM and Android, and Kotlin code on every
     * other target. On Apple platforms, Linux and Windows, an app can add the artifact
     * `io.github.yuroyami:archivekodec-crypto`, which uses the AES of the system, and set it once at its start:
     *
     * ```kotlin
     * KitePDF.crypto = CryptographyKotlinProvider()
     * ```
     */
    @kotlin.concurrent.Volatile
    public var crypto: CryptoProvider = BuiltInCryptoProvider

    @Deprecated(
        "KitePDF.open only ever opened PDFs. Use PdfDocument.open for a PDF, or " +
            "KiteDoc.open (io.github.yuroyami.kitepdf.document, in the kitepdf umbrella) " +
            "to open a PDF or an EPUB without knowing which it is.",
        ReplaceWith("PdfDocument.open(bytes)", "io.github.yuroyami.kitepdf.PdfDocument"),
    )
    public fun open(bytes: ByteArray): PdfDocument = PdfDocument.open(bytes)
}
