@file:OptIn(KiteRawApi::class)

package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.cbz.CbzDocument
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFileParts
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteWatchedSource
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubSettings
import io.github.yuroyami.kitepdf.svg.SvgDocument
import io.github.yuroyami.kitepdf.svg.SvgImage
import io.github.yuroyami.kitepdf.xps.XpsDocument
import io.github.yuroyami.kitepdf.core.zip.ZipReader

/**
 * The size past which the local openers of the JVM and Android, `openFile`, `open(file)`,
 * `open(stream)` and `open(context, uri)`, refuse a document with a `KiteFormatException`
 * rather than run out of memory: 128 MiB, as for a download. Pass a larger `maxBytes` to open a
 * larger document when the heap has room for it (#829).
 */
public const val DEFAULT_MAX_LOCAL_DOCUMENT_BYTES: Int = 128 * 1024 * 1024

/** A document format KitePDF can read. */
public enum class KiteDocFormat {
    Pdf,
    Epub,
    Cbz,
    /** An SVG image, an `.svg` file or an `.svgz`, which is one in gzip. */
    Svg,
    /** XPS and OpenXPS, whose package structure is defined by ECMA-388 §9. */
    Xps,
    /** FictionBook 2, an `.fb2` file or a ZIP holding one, laid out as a book (#946). */
    Fb2,
    /** A Kindle book without DRM, a `.mobi` or `.azw3`, laid out as a book (#948). */
    Mobi,
    /** An HTML or XHTML page, laid out as a book of one chapter (#947). */
    Html,
    /** Plain text, which has no signature, so [KiteDoc.formatOf] never answers it: open it by name (#947). */
    Text,
    /** A Windows help file, a `.chm`, laid out as a book (#1448). */
    Chm,
}

/**
 * Opens a document without being told which format it is.
 *
 * [PdfDocument.open] and [EpubDocument.open] are still there and still the
 * direct route when you know what you have. This is for the case where you
 * don't: a file picker, a download, a folder scan. It reads the format out of
 * the bytes and hands back a [KiteDocument], which is all the Compose viewer
 * and the shared search / selection / outline APIs ever need.
 *
 * ```kotlin
 * val doc = KiteDoc.open(bytes)          // A supported document handler
 * KiteDocView(doc, Modifier.fillMaxSize())
 * ```
 *
 * Lives in the `kitepdf` umbrella artifact, the only one that sees every
 * handler. Depending on a single handler still gets you that handler's own
 * entry points.
 *
 * The first use of `KiteDoc` registers every hyphenation set of
 * `kitepdf-hyphenation` with `Hyphenator.register`, so EPUB layout hyphenates
 * every bundled language.
 */
public object KiteDoc {

    init {
        BundledHyphenation.ensure()
    }

    /**
     * The format [bytes] are in, or null when they are none of them.
     *
     * PDF is a `%PDF-` marker in the first kilobyte (leading junk is allowed,
     * as it is in real files). EPUB is a ZIP whose first entry is the OCF
     * `mimetype`, falling back to looking for `META-INF/container.xml` in the
     * central directory for books that got the first entry wrong. CBZ is any
     * other ZIP whose real entries are all images (packaging noise like
     * `Thumbs.db` is ignored), so a photo backup with a readme inside stays
     * unrecognized. A ZIP with images and a `ComicInfo.xml` at its root is a
     * comic whatever else is in it.
     *
     * SVG is an `<svg>` element in the first half kilobyte, checked last so a
     * PDF that happens to embed the text is not mistaken for one.
     *
     * XPS and OpenXPS are OPC packages with a fixed document sequence
     * (ECMA-388 §9.1.2), checked before the comic heuristic. ZIP checks read
     * the central directory and small package metadata parts.
     */
    public fun formatOf(bytes: ByteArray): KiteDocFormat? = when {
        looksLikeZip(bytes) -> when {
            looksLikeEpub(bytes) -> KiteDocFormat.Epub
            XpsDocument.isXps(bytes) -> KiteDocFormat.Xps
            EpubDocument.isFb2(bytes) -> KiteDocFormat.Fb2
            looksLikeCbz(bytes) -> KiteDocFormat.Cbz
            else -> null
        }
        findPdfHeader(bytes) -> KiteDocFormat.Pdf
        EpubDocument.isMobi(bytes) -> KiteDocFormat.Mobi
        EpubDocument.isChm(bytes) -> KiteDocFormat.Chm
        SvgImage.isSvg(bytes) -> KiteDocFormat.Svg
        EpubDocument.isFb2(bytes) -> KiteDocFormat.Fb2
        looksLikeHtml(bytes) -> KiteDocFormat.Html
        else -> null
    }

    /** An HTML page: a doctype or an `<html>` element near the start, past a BOM and white space. */
    private fun looksLikeHtml(bytes: ByteArray): Boolean {
        val head = bytes.copyOf(minOf(bytes.size, 1024)).decodeToString().trimStart('\uFEFF', ' ', '\t', '\r', '\n').lowercase()
        return head.startsWith("<!doctype html") || head.startsWith("<html") || (head.startsWith("<?xml") && "<html" in head)
    }

    /**
     * Reads [bytes] as whichever format they are.
     *
     * @param password for an encrypted PDF, or an encrypted comic (a CBZ, CBR or CB7, #1431); ignored for
     *   every other format.
     * @param epubSettings page size, font size and margins for an EPUB;
     *   ignored for every other format. Re-flow later with
     *   [EpubDocument.withSettings] instead of re-opening.
     * @throws KiteFormatException when the bytes are no known format, or are
     *   a known format but unreadable. Unrecognised bytes get one last try as
     *   a damaged PDF first, because the PDF reader can rebuild a file whose
     *   header was lost. The exception's `reason` says what an app can offer (#1449).
     * @throws io.github.yuroyami.kitepdf.core.KiteWrongPasswordException when
     *   a PDF or a comic is encrypted and [password] does not open it.
     */
    @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
    public fun open(
        bytes: ByteArray,
        password: String = "",
        epubSettings: EpubSettings = EpubSettings(),
    ): KiteDocument = when (formatOf(bytes)) {
        KiteDocFormat.Pdf -> PdfDocument.open(bytes, password)
        KiteDocFormat.Epub -> EpubDocument.open(bytes, epubSettings)
        KiteDocFormat.Cbz -> CbzDocument.open(bytes, password)
        KiteDocFormat.Svg -> SvgDocument.open(bytes)
        KiteDocFormat.Xps -> XpsDocument.open(bytes)
        KiteDocFormat.Fb2 -> EpubDocument.openFb2(bytes, epubSettings)
        KiteDocFormat.Mobi -> EpubDocument.openMobi(bytes, epubSettings)
        KiteDocFormat.Chm -> EpubDocument.openChm(bytes, epubSettings)
        KiteDocFormat.Html -> EpubDocument.openHtml(bytes, epubSettings)
        KiteDocFormat.Text -> EpubDocument.openText(bytes, epubSettings)
        // One last try as a damaged PDF, by the String overload, which retries a non-ASCII password
        // as Latin-1. A wrong password stays a KiteWrongPasswordException, as the KDoc promises (#823).
        // A CBR, a CB7 or a CBT opens as a comic, and a damaged one names its archive kind (#952).
        null -> if (CbzDocument.archiveKindOf(bytes) != null) CbzDocument.open(bytes, password) else try {
            PdfDocument.open(bytes, password)
        } catch (e: KiteWrongPasswordException) {
            throw e
        } catch (e: Exception) {
            if (looksLikeZip(bytes)) failureOf(ZipReader(bytes, password))?.let { throw it }
            throw KiteFormatException(
                "not a readable PDF, EPUB, CBZ, SVG or XPS (${bytes.size} bytes, starting ${headerPreview(bytes)})",
                KiteFailureReason.Unsupported,
            )
        }
    }

    /**
     * Reads [bytes] as [format], for a format that has no signature to sniff, such as
     * [KiteDocFormat.Text], or to override the sniff (#947).
     */
    @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
    public fun open(
        bytes: ByteArray,
        format: KiteDocFormat,
        password: String = "",
        epubSettings: EpubSettings = EpubSettings(),
    ): KiteDocument = when (format) {
        KiteDocFormat.Pdf -> PdfDocument.open(bytes, password)
        KiteDocFormat.Epub -> EpubDocument.open(bytes, epubSettings)
        KiteDocFormat.Cbz -> CbzDocument.open(bytes, password)
        KiteDocFormat.Svg -> SvgDocument.open(bytes)
        KiteDocFormat.Xps -> XpsDocument.open(bytes)
        KiteDocFormat.Fb2 -> EpubDocument.openFb2(bytes, epubSettings)
        KiteDocFormat.Mobi -> EpubDocument.openMobi(bytes, epubSettings)
        KiteDocFormat.Chm -> EpubDocument.openChm(bytes, epubSettings)
        KiteDocFormat.Html -> EpubDocument.openHtml(bytes, epubSettings)
        KiteDocFormat.Text -> EpubDocument.openText(bytes, epubSettings)
    }

    /**
     * Reads [source] as whichever format it is, as [open] reads bytes, holding only what the
     * format reader asks for (#906). A PDF parses each object from [source] when it is needed,
     * and an EPUB, a CBZ or an XPS package reads each entry of its archive when a page draws it,
     * so a document larger than the heap opens. SVG, FB2, MOBI, CHM and HTML have no reader on a
     * source, so they are read whole, up to [maxWholeBytes]. The caller keeps [source] open while
     * it uses the document, and closes it after.
     *
     * @throws KiteFormatException as [open] does, and for a document of a format read whole
     *   that is larger than [maxWholeBytes] or whose [source] fails or ends before its size.
     * @throws io.github.yuroyami.kitepdf.core.KiteWrongPasswordException as [open] does.
     */
    @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
    public fun open(
        source: KiteByteSource,
        password: String = "",
        epubSettings: EpubSettings = EpubSettings(),
        maxWholeBytes: Int = DEFAULT_MAX_LOCAL_DOCUMENT_BYTES,
    ): KiteDocument = openSource(source, null, password, epubSettings, maxWholeBytes)

    /**
     * [open] for a file that can be one of several, such as `comic.part1.rar`: [parts] gives the other
     * files by their names (#1432). [source] can be any of them, and the comic opens from the one it
     * starts with. A document that is one file opens as without [parts], so an app can always pass it.
     */
    @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
    public fun open(
        source: KiteByteSource,
        parts: KiteFileParts,
        password: String = "",
        epubSettings: EpubSettings = EpubSettings(),
        maxWholeBytes: Int = DEFAULT_MAX_LOCAL_DOCUMENT_BYTES,
    ): KiteDocument =
        if (parts.startName != parts.fileName) CbzDocument.open(source, password, parts)
        else openSource(source, parts, password, epubSettings, maxWholeBytes)

    private fun openSource(source: KiteByteSource, parts: KiteFileParts?, password: String, epubSettings: EpubSettings, maxWholeBytes: Int): KiteDocument {
        val head = readHead(source)
        if (looksLikeZip(head)) {
            val zip = ZipReader(KiteWatchedSource(source), password, parts)
            // A damaged list of files can still end in a PDF, which the last try below finds.
            zip.failure?.let { if (it.reason != KiteFailureReason.Damaged) throw it }
            if (zip.failure == null) {
                // Each format opens over this one listing, which costs a remote file a request for each entry (#1057).
                val names = zip.names
                if (looksLikeEpubHead(head) || isEpubDirectory(zip)) return EpubDocument.open(zip, epubSettings)
                try {
                    return XpsDocument.open(zip)
                } catch (_: Exception) {
                    // No XPS package, so the archive is a book or a comic.
                }
                names.firstOrNull { it.lowercase().endsWith(".fb2") }?.let { name ->
                    zip.read(name)?.let { return EpubDocument.openFb2(it, epubSettings) }
                }
                if (isComicDirectory(names)) return CbzDocument.open(zip)
                if (zip.isCutOff) throw failureOf(zip)!!
            }
        } else if (findPdfHeader(head)) {
            return PdfDocument.open(source, password)
        }
        // The last file of a split ZIP starts anywhere in the archive, so its name has to say what it is.
        if (CbzDocument.archiveKindOf(source) != null || (!looksLikeZip(head) && parts?.nameOf(1) != null)) {
            return CbzDocument.open(source, password, parts)
        }
        // A damaged PDF can lose its header, as in [open]; the PDF reader can rebuild it from the source.
        if (source.size > maxWholeBytes) {
            return try {
                PdfDocument.open(source, password)
            } catch (e: KiteWrongPasswordException) {
                throw e
            } catch (e: Exception) {
                throw KiteFormatException(
                    "not a readable PDF, EPUB, CBZ or XPS (${source.size} bytes, starting ${headerPreview(head)}), " +
                        "and over $maxWholeBytes bytes, the most that a format read whole may take",
                    KiteFailureReason.TooLarge,
                )
            }
        }
        return open(readWhole(source), password, epubSettings)
    }

    /** [open] from a [KiteByteSource], but null instead of an exception on anything unreadable. */
    public fun openOrNull(
        source: KiteByteSource,
        password: String = "",
        epubSettings: EpubSettings = EpubSettings(),
    ): KiteDocument? = try {
        open(source, password, epubSettings)
    } catch (_: Exception) {
        null
    }

    /** The bytes the sniffing of a source reads: the PDF header window and the OCF `mimetype` entry. */
    private const val HEAD_BYTES = 4096

    /** Every byte of [source]. One that fails or ends on the way throws, since the bytes before it would open as a whole book (#1054). */
    private fun readWhole(source: KiteByteSource): ByteArray {
        val out = ByteArray(source.size.toInt())
        var got = 0
        while (got < out.size) got += readSome(source, out, got, source.size)
        return out
    }

    /** What is wrong with [zip] when it holds no document. */
    private fun failureOf(zip: ZipReader): KiteFormatException? = zip.failure ?: KiteFormatException(
        "the file is cut off, and the part that is there holds no page", KiteFailureReason.CutOff,
    ).takeIf { zip.isCutOff }

    /** The start of [source]. A source that fails here says so, since the bytes before the failure read as an unknown format. */
    private fun readHead(source: KiteByteSource): ByteArray {
        val out = ByteArray(minOf(source.size, HEAD_BYTES.toLong()).toInt())
        var got = 0
        while (got < out.size) got += readSome(source, out, got, source.size)
        return out
    }

    private fun readSome(source: KiteByteSource, out: ByteArray, at: Int, size: Long): Int {
        val n = try {
            source.read(at.toLong(), out, at, out.size - at)
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw KiteFormatException("the source failed at byte $at of $size: ${e.message ?: e::class.simpleName}", KiteFailureReason.ReadFailed, e)
        }
        if (n <= 0) throw KiteFormatException("the source ended at byte $at of $size", KiteFailureReason.ReadFailed)
        return n
    }

    /** [open], but null instead of an exception on anything unreadable. */
    public fun openOrNull(
        bytes: ByteArray,
        password: String = "",
        epubSettings: EpubSettings = EpubSettings(),
    ): KiteDocument? = try {
        open(bytes, password, epubSettings)
    } catch (_: Exception) {
        null
    }

    /**
     * [open] over Base64 text.
     *
     * Takes a bare Base64 payload or a whole `data:` URI
     * (`data:application/pdf;base64,JVBERi0...`), in the standard or the
     * URL-safe alphabet, with or without padding, and ignores any line breaks
     * inside it. That covers what a JSON API, an `<embed>` tag or a clipboard
     * paste will hand you.
     *
     * @throws KiteFormatException when the text is not valid Base64, or
     *   decodes to something that is neither format.
     */
    @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
    public fun openBase64(
        text: String,
        password: String = "",
        epubSettings: EpubSettings = EpubSettings(),
    ): KiteDocument = open(decodeBase64(text), password, epubSettings)

    /** [openBase64], but null instead of an exception. */
    public fun openBase64OrNull(
        text: String,
        password: String = "",
        epubSettings: EpubSettings = EpubSettings(),
    ): KiteDocument? = try {
        openBase64(text, password, epubSettings)
    } catch (_: Exception) {
        null
    }

    /* ── sniffing ─────────────────────────────────────────────────────────── */

    private const val PDF_SCAN_WINDOW = 1024

    private fun findPdfHeader(bytes: ByteArray): Boolean {
        val limit = minOf(bytes.size - 5, PDF_SCAN_WINDOW)
        var i = 0
        while (i <= limit) {
            if (bytes[i] == '%'.code.toByte() &&
                bytes[i + 1] == 'P'.code.toByte() &&
                bytes[i + 2] == 'D'.code.toByte() &&
                bytes[i + 3] == 'F'.code.toByte() &&
                bytes[i + 4] == '-'.code.toByte()
            ) return true
            i++
        }
        return false
    }

    private fun looksLikeZip(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()

    private const val EPUB_MIMETYPE = "application/epub+zip"

    private fun looksLikeEpub(bytes: ByteArray): Boolean {
        if (looksLikeEpubHead(bytes)) return true
        // Books that ordered the archive wrong still have to carry the OCF
        // container, so fall back to the central directory.
        return runCatching { isEpubDirectory(ZipReader(bytes)) }.getOrDefault(false)
    }

    /**
     * Conformant OCF: "mimetype" is the first entry, stored, so its content sits at a fixed offset
     * behind the local file header. Cheapest check, and it reads only the start of the file.
     */
    private fun looksLikeEpubHead(bytes: ByteArray): Boolean {
        if (readAscii(bytes, 30, 8) != "mimetype") return false
        val nameLen = readU16(bytes, 26)
        val extraLen = readU16(bytes, 28)
        return readAscii(bytes, 30 + nameLen + extraLen, EPUB_MIMETYPE.length) == EPUB_MIMETYPE
    }

    /** An archive that carries the OCF container and a package file or the EPUB `mimetype`. */
    private fun isEpubDirectory(zip: ZipReader): Boolean = runCatching {
        zip.entry("META-INF/container.xml") != null &&
            (zip.readText("mimetype")?.trim() == EPUB_MIMETYPE || zip.names.any { it.endsWith(".opf", ignoreCase = true) })
    }.getOrDefault(false)

    /** The page extensions of `CbzDocument`, which keeps the same set (#755). */
    private val cbzImageExtensions = setOf("jpg", "jpeg", "jfif", "png", "gif", "bmp", "webp", "tif", "tiff", "avif", "jxl", "jp2", "jxr", "wdp", "heic", "heif")

    private fun looksLikeCbz(bytes: ByteArray): Boolean = runCatching { isComicDirectory(ZipReader(bytes).names) }.getOrDefault(false)

    /**
     * Every real entry is an image: the strict CBZ definition, so a photo backup with a readme stays
     * unrecognized. The `ComicInfo.xml` that `CbzDocument` reads the metadata from says that the archive
     * is a comic, so one with an image beside it can hold other files too, as an edited comic does (#1374).
     */
    private fun isComicDirectory(entries: Collection<String>): Boolean = runCatching {
        val names = entries.filterNot { name ->
            val base = name.substringAfterLast('/')
            name.endsWith("/") || base.startsWith(".") ||
                base.equals("Thumbs.db", ignoreCase = true) ||
                base.equals("desktop.ini", ignoreCase = true) ||
                base.equals("ComicInfo.xml", ignoreCase = true)
        }
        fun isImage(name: String) = name.substringAfterLast('.').lowercase() in cbzImageExtensions
        val saysSo = entries.any { it.removePrefix("./").equals("ComicInfo.xml", ignoreCase = true) }
        names.isNotEmpty() && if (saysSo) names.any(::isImage) else names.all(::isImage)
    }.getOrDefault(false)

    private fun readU16(bytes: ByteArray, at: Int): Int =
        if (at + 1 >= bytes.size) 0
        else (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun readAscii(bytes: ByteArray, at: Int, length: Int): String? {
        if (at < 0 || length < 0 || at + length > bytes.size) return null
        return buildString(length) { for (i in 0 until length) append(bytes[at + i].toInt().toChar()) }
    }

    private fun headerPreview(bytes: ByteArray): String =
        bytes.take(8).joinToString(" ") { b ->
            (b.toInt() and 0xFF).toString(16).padStart(2, '0')
        }.ifEmpty { "(empty)" }

    /* ── Base64 ───────────────────────────────────────────────────────────── */

    /**
     * Base64 with a deliberately tolerant surface and a strict core: whitespace,
     * URL-safe characters and omitted padding are accepted, while malformed
     * padding, impossible lengths and non-zero discarded bits are rejected.
     */
    private fun decodeBase64(text: String): ByteArray {
        val payload = if (text.startsWith("data:", ignoreCase = true)) {
            val comma = text.indexOf(',')
            if (comma < 0 || text.substring(5, comma).split(';').none { it.equals("base64", true) }) {
                throw KiteFormatException("not Base64: data URI has no base64 marker")
            }
            text.substring(comma + 1)
        } else {
            text
        }

        var symbols = 0
        var padding = 0
        var sawPadding = false
        for (c in payload) {
            if (c == '\n' || c == '\r' || c == ' ' || c == '\t') continue
            if (c == '=') {
                sawPadding = true
                padding++
                if (padding > 2) throw KiteFormatException("not Base64: too much padding")
                continue
            }
            if (sawPadding) throw KiteFormatException("not Base64: data follows padding")
            if (base64Value(c) < 0) {
                val code = c.code.toString(16).uppercase().padStart(4, '0')
                throw KiteFormatException("not Base64: unexpected character U+$code")
            }
            symbols++
        }
        if (symbols == 0) throw KiteFormatException("not Base64: decoded to nothing")
        val remainder = symbols and 3
        if (remainder == 1) throw KiteFormatException("not Base64: impossible payload length")
        if (padding > 0) {
            val expected = when (remainder) {
                2 -> 2
                3 -> 1
                else -> 0
            }
            if (padding != expected) throw KiteFormatException("not Base64: malformed padding")
        }

        val out = ByteArray((symbols.toLong() * 6L / 8L).toInt())
        var outAt = 0
        var acc = 0
        var bits = 0
        for (c in payload) {
            if (c == '=') break
            if (c == '\n' || c == '\r' || c == ' ' || c == '\t') continue
            val v = base64Value(c)
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[outAt++] = ((acc shr bits) and 0xFF).toByte()
            }
            if (bits == 0) acc = 0
        }
        if (bits > 0 && (acc and ((1 shl bits) - 1)) != 0) {
            throw KiteFormatException("not Base64: non-zero discarded bits")
        }
        return out
    }

    private fun base64Value(c: Char): Int = when (c) {
        in 'A'..'Z' -> c - 'A'
        in 'a'..'z' -> c - 'a' + 26
        in '0'..'9' -> c - '0' + 52
        '+', '-' -> 62
        '/', '_' -> 63
        else -> -1
    }
}
