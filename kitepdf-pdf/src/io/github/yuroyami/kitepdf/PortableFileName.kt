package io.github.yuroyami.kitepdf

import io.github.yuroyami.archivekodec.security.PortableNames
import io.github.yuroyami.kitepdf.core.KiteMediaType

/** The longest extension that [portableFileName] keeps when it cuts a name. A longer one is part of the name. */
private const val MAX_EXTENSION_BYTES = 32

/** Types that attachments often have and that [KiteMediaType] does not know, because no book or page holds them. */
private val ATTACHMENT_EXTENSIONS = mapOf(
    "text/xml" to "xml",
    "text/markdown" to "md",
    "text/rtf" to "rtf",
    "application/rtf" to "rtf",
    "application/zip" to "zip",
    "application/x-zip-compressed" to "zip",
    "application/msword" to "doc",
    "application/vnd.ms-excel" to "xls",
    "application/vnd.ms-powerpoint" to "ppt",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
    "application/vnd.oasis.opendocument.text" to "odt",
    "application/vnd.oasis.opendocument.spreadsheet" to "ods",
    "application/epub+zip" to "epub",
)

/**
 * [name] as a file name that Windows, macOS and Linux accept: no folders, nothing that Windows refuses, and
 * at most [PortableNames.MAX_COMPONENT_BYTES] bytes. A name with nothing left becomes `attachment` with the
 * extension of [mimeType].
 */
internal fun portableFileName(name: String, mimeType: String?): String {
    // Windows drops the dots and spaces at the end. PortableNames makes the last one a `_`, which would
    // turn `report.pdf.` into a file with the extension `pdf_`.
    val last = wellFormed(name).substringAfterLast('/').substringAfterLast('\\').trimStart().trimEnd { it == '.' || it.isWhitespace() }
    if (last.isEmpty()) return "attachment." + extensionOf(mimeType)
    val escaped = PortableNames.escape(last)
    if (escaped.encodeToByteArray().size <= PortableNames.MAX_COMPONENT_BYTES) return escaped

    val dot = escaped.lastIndexOf('.')
    val extension = if (dot > 0) escaped.substring(dot).takeIf { it.encodeToByteArray().size <= MAX_EXTENSION_BYTES }.orEmpty() else ""
    val stem = cut(escaped.dropLast(extension.length), PortableNames.MAX_COMPONENT_BYTES - extension.encodeToByteArray().size)
    return stem.trimEnd { it == '.' || it.isWhitespace() } + extension
}

private fun extensionOf(mimeType: String?): String {
    val type = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    return KiteMediaType.extensionOf(type) ?: ATTACHMENT_EXTENSIONS[type] ?: when {
        type.endsWith("+xml") -> "xml"
        type.endsWith("+json") -> "json"
        type.startsWith("text/") -> "txt"
        else -> "bin"
    }
}

/** [text] with `_` for each control character and for each half of a surrogate pair that stands alone: no file system stores that as UTF-8. */
private fun wellFormed(text: String): String = buildString(text.length) {
    for ((i, c) in text.withIndex()) {
        val whole = when {
            c.isHighSurrogate() -> i + 1 < text.length && text[i + 1].isLowSurrogate()
            c.isLowSurrogate() -> i > 0 && text[i - 1].isHighSurrogate()
            else -> !c.isISOControl()
        }
        append(if (whole) c else '_')
    }
}

/** The longest start of [text] that has at most [maxBytes] bytes of UTF-8 and ends between two characters. */
private fun cut(text: String, maxBytes: Int): String {
    var bytes = 0
    var i = 0
    while (i < text.length) {
        val length = if (text[i].isHighSurrogate()) 2 else 1
        bytes += when {
            length == 2 -> 4
            text[i].code < 0x80 -> 1
            text[i].code < 0x800 -> 2
            else -> 3
        }
        if (bytes > maxBytes) break
        i += length
    }
    return text.substring(0, i)
}
