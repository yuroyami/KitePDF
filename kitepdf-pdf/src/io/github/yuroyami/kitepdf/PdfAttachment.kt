package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.parser.NameTreeWalker
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString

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
            val size = stream?.dict?.getDict("Params", refs)
                ?.getInt("Size", refs)

            return PdfAttachment(
                name = nameKey,
                filename = filename,
                description = description,
                mimeType = mimeType,
                size = size,
                // Empty on failure, as the KDoc promises: an embedded file that does not decode threw
                // from every read, and stopped an app that read the attachments in turn (#802).
                bytesProvider = {
                    if (stream != null && (refs as? PdfDocument)?.isLocked(stream) == true) {
                        throw KiteWrongPasswordException("The file $filename is encrypted; open the document with its password to read it")
                    }
                    if (stream == null) ByteArray(0) else try {
                        FilterChain.decode(stream)
                    } catch (e: Exception) {
                        kiteWarn { "attachment: $filename cannot be decoded: ${e.message}" }
                        ByteArray(0)
                    }
                },
            ).also { if (refs is PdfDocument) it.failedReads = { refs.failedReads } }
        }
    }
}
