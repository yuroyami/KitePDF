package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.write
import io.github.yuroyami.kitepdf.crypto.Md5
import io.github.yuroyami.kitepdf.parser.NameTreeWalker
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString

/** What [PdfAttachment.writeTo] wrote. */
public class PdfAttachmentCopy internal constructor(
    /** The bytes of the file. */
    public val size: Long,
    /** False when the data in the PDF is damaged or a read of the PDF failed. The file then has the part that was readable. */
    public val isComplete: Boolean,
    /** Whether the MD5 of the file is the one that the PDF gives in `/CheckSum` (ISO 32000-1, 7.11.4), or null when it gives none. */
    public val checksumMatches: Boolean?,
)

/**
 * One embedded file attachment from the document (ISO 32000-1 §7.11.4).
 *
 * An attachment lives in the catalog's `/Names /EmbeddedFiles` name tree
 * (PDF 1.4+), which [PdfDocument.attachments] lists, or on a page as a file
 * attachment annotation, which [PdfAnnotation.attachment] and
 * [PdfDocument.pageAttachments] give. A file can be in both places. Each one is a
 * FileSpec dict pointing at one or more embedded-file streams; the
 * preferred one is keyed by `/UF` (Unicode filename) with `/F` as fallback.
 *
 * We resolve the bytes lazily. We decode a large attachment only when
 * the caller asks for it.
 */
public data class PdfAttachment(
    /** Name-tree key (often the same as [filename] but not always). For a file on a page, the filename. */
    val name: String,
    /** Author-supplied filename. */
    val filename: String,
    /** Optional user-readable description (/Desc). */
    val description: String?,
    /** MIME type (/EF /F /Subtype). null if not declared. */
    val mimeType: String?,
    /** Reported size in bytes. May be `null` if /Params /Size is absent. */
    val size: Long?,
    /**
     * Pulls and decodes the embedded stream lazily. Empty array on failure. Throws
     * [KiteWrongPasswordException] when the file is encrypted and the document was opened without its
     * password, which a document that encrypts only its attachments allows (ISO 32000-1, 7.6.5).
     */
    val bytesProvider: () -> ByteArray,
) {
    /**
     * [filename] as a name to save the file under. The PDF's author chose [filename], so it can name
     * folders (7.11.2 allows a path), hold characters that Windows refuses, or be `CON.txt`.
     *
     * This one is the last part of that path, with `_` for each character that a file system refuses, and
     * it has at most 255 bytes of UTF-8. A name that is too long loses the end of its stem and keeps its
     * extension. Without a name it is `attachment`, with an extension that fits [mimeType]. Two attachments
     * can have the same one.
     */
    public val portableFilename: String
        get() = portableFileName(filename, mimeType)

    /** How many reads of the document's source have failed, so that [bytes] keeps no result of a failed one (#1053). */
    private var failedReads: () -> Int = { 0 }

    @kotlin.concurrent.Volatile
    private var kept: ByteArray? = null

    /** Convenience for callers who want eager-but-cached bytes. Bytes that a failed read of the source left empty are read again. */
    val bytes: ByteArray
        get() = kept ?: run {
            val since = failedReads()
            bytesProvider().also { if (failedReads() == since) kept = it }
        }

    /** The embedded stream, or null for a file specification that has none. */
    private var stream: PdfStream? = null

    /** The MD5 of the file that the PDF gives, `/CheckSum` (ISO 32000-1, Table 46). */
    private var checksum: ByteArray? = null

    /** Throws for a file that needs a password the document was opened without. */
    private var requireOpen: () -> Unit = {}

    /**
     * Writes the file to [sink], a piece at a time, such as to a file on disk:
     *
     * ```kotlin
     * FileOutputStream(File(folder, attachment.portableFilename)).use { out ->
     *     attachment.writeTo { bytes, offset, length -> out.write(bytes, offset, length) }
     * }
     * ```
     *
     * With no filter or with Flate, as almost every PDF stores a file, the memory it needs does not grow with the
     * file, also in an encrypted PDF, so a file larger than the heap comes out whole, and one of more than 512 MiB
     * too, for which [bytes] is empty. Open the document from a [io.github.yuroyami.kitepdf.core.KiteByteSource],
     * or the PDF itself is in memory. Other filters decode the file whole first.
     *
     * The file has no size limit here, and a small PDF can hold a file of many gigabytes, so check [size] or stop in
     * the sink. What the sink throws reaches the caller.
     *
     * @throws KiteWrongPasswordException as [bytes] does.
     */
    public fun writeTo(sink: KiteByteSink): PdfAttachmentCopy {
        requireOpen()
        val hash = Md5.State()
        var written = 0L
        val counted = KiteByteSink { bytes, offset, length ->
            sink.write(bytes, offset, length)
            hash.update(bytes, offset, length)
            written += length
        }
        val since = failedReads()
        val data = stream
        // One that an app made has only its provider.
        val whole = if (data != null) FilterChain.decodeTo(data, counted) else bytes.let { counted.write(it); it.isNotEmpty() || size == 0L }
        hash.finish()
        return PdfAttachmentCopy(written, whole && failedReads() == since, checksum?.contentEquals(hash.digest()))
    }

    public companion object {
        internal fun parseAll(
            catalog: PdfDictionary,
            refs: IndirectResolver,
        ): List<PdfAttachment> {
            val names = catalog.getDict("Names", refs) ?: return emptyList()
            val embeddedFiles = names.getDict("EmbeddedFiles", refs) ?: return emptyList()
            val entries = NameTreeWalker.collect(embeddedFiles, refs)
            val out = mutableListOf<PdfAttachment>()
            for ((key, value) in entries) {
                val fileSpec = when (value) {
                    is PdfReference -> refs.resolve(value) as? PdfDictionary
                    is PdfDictionary -> value
                    else -> null
                } ?: continue
                out += build(key, fileSpec, refs)
            }
            return out
        }

        /** The file of the `/FS` of a file attachment annotation: a file specification, or a name alone (7.11.2). */
        internal fun ofAnnotation(annotation: PdfDictionary, refs: IndirectResolver): PdfAttachment? =
            when (val spec = annotation.resolved("FS", refs)) {
                is PdfDictionary -> build(spec.getText("UF", refs) ?: spec.getText("F", refs) ?: "", spec, refs)
                is PdfString -> build(spec.asText(), PdfDictionary(emptyMap()), refs)
                else -> null
            }

        private fun build(
            nameKey: String,
            fileSpec: PdfDictionary,
            refs: IndirectResolver,
        ): PdfAttachment {
            val filename = fileSpec.getText("UF", refs)
                ?: fileSpec.getText("F", refs)
                ?: nameKey
            val description = fileSpec.getText("Desc", refs)

            // /EF carries the actual stream(s). Preferred order: UF, F, DOS, Mac, Unix.
            val efDict = fileSpec.getDict("EF", refs)
            val streamObj = efDict?.let {
                it["UF"] ?: it["F"] ?: it["DOS"] ?: it["Mac"] ?: it["Unix"]
            }
            val stream = when (streamObj) {
                is PdfReference -> refs.resolve(streamObj) as? PdfStream
                is PdfStream -> streamObj
                else -> null
            }
            val mimeType = stream?.dict?.getName("Subtype", refs)?.replace("#2F", "/")
            val params = stream?.dict?.getDict("Params", refs)
            val size = params?.getInt("Size", refs)
            val requireOpen = {
                if (stream != null && (refs as? PdfDocument)?.isLocked(stream) == true) {
                    throw KiteWrongPasswordException("The file $filename is encrypted; open the document with its password to read it")
                }
            }

            return PdfAttachment(
                name = nameKey,
                filename = filename,
                description = description,
                mimeType = mimeType,
                size = size,
                // Empty on failure, as the KDoc promises: an embedded file that does not decode threw
                // from every read, and stopped an app that read the attachments in turn (#802).
                bytesProvider = {
                    requireOpen()
                    if (stream == null) ByteArray(0) else try {
                        FilterChain.decode(stream)
                    } catch (e: Exception) {
                        kiteWarn { "attachment: $filename cannot be decoded: ${e.message}" }
                        ByteArray(0)
                    }
                },
            ).also {
                it.stream = stream
                it.checksum = ((params?.get("CheckSum")?.resolve(refs)) as? PdfString)?.bytes?.takeIf { sum -> sum.size == 16 }
                it.requireOpen = requireOpen
                if (refs is PdfDocument) it.failedReads = { refs.failedReads }
            }
        }
    }
}
