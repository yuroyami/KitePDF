package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.imagekodec.ImageFormat
import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.kitepdf.core.text.TextEncoding

/** The media types of the files that a document holds, by their first bytes and by their names. */
@KiteRawApi
public object KiteMediaType {

    public const val XHTML: String = "application/xhtml+xml"
    public const val SVG: String = "image/svg+xml"
    public const val UNKNOWN: String = "application/octet-stream"

    /**
     * The type of a file that starts with [bytes], or null when they do not tell. The bytes decide
     * over a name, because a JPEG called `cover.png` is a JPEG for every reader.
     */
    public fun ofBytes(bytes: ByteArray): String? = image(bytes) ?: font(bytes) ?: media(bytes) ?: markup(bytes)

    /** The type that the extension of [name] stands for, or null for one that is not known. */
    public fun ofName(name: String): String? = BY_EXTENSION[name.substringAfterLast('/').substringAfterLast('.', "").lowercase()]

    /** [ofBytes], or [ofName] when the bytes do not tell, or [UNKNOWN]. */
    public fun of(name: String, bytes: ByteArray): String = ofBytes(bytes) ?: ofName(name) ?: UNKNOWN

    /** The usual extension of a file of [mediaType], without a dot, or null for a type that is not known. */
    public fun extensionOf(mediaType: String): String? = BY_TYPE[mediaType.substringBefore(';').trim().lowercase()]

    private fun image(b: ByteArray): String? = when (ImageKodec.detect(b)) {
        ImageFormat.PNG -> "image/png"
        ImageFormat.JPEG -> "image/jpeg"
        ImageFormat.GIF -> "image/gif"
        ImageFormat.BMP -> "image/bmp"
        ImageFormat.WEBP -> "image/webp"
        ImageFormat.TIFF -> "image/tiff"
        ImageFormat.JP2 -> "image/jp2"
        ImageFormat.AVIF -> "image/avif"
        ImageFormat.JXL -> "image/jxl"
        ImageFormat.JXR -> "image/vnd.ms-photo"
        ImageFormat.HEIC -> "image/heic"
        else -> null
    }

    private fun font(b: ByteArray): String? {
        if (b.size < 12) return null
        return when (b.decodeToString(0, 4)) {
            "OTTO" -> "font/otf"
            "\u0000\u0001\u0000\u0000", "true" -> "font/ttf"
            "ttcf" -> "font/collection"
            "wOFF" -> "font/woff"
            "wOF2" -> "font/woff2"
            else -> null
        }
    }

    private fun media(b: ByteArray): String? {
        if (b.size < 12) return null
        fun at(i: Int) = b[i].toInt() and 0xFF
        fun ascii(from: Int, text: String) = text.indices.all { from + it < b.size && at(from + it) == text[it].code }
        return when {
            ascii(0, "ID3") || (at(0) == 0xFF && at(1) and 0xE6 == 0xE2) -> "audio/mpeg"
            // An Ogg page of an Opus stream starts with OpusHead, after a header of 28 bytes (RFC 7845, 5.1).
            ascii(0, "OggS") -> if (ascii(28, "OpusHead")) "audio/ogg; codecs=opus" else if (ascii(28, "\u0080theora")) "video/ogg" else "audio/ogg"
            ascii(0, "fLaC") -> "audio/flac"
            ascii(0, "RIFF") && ascii(8, "WAVE") -> "audio/wav"
            ascii(4, "ftyp") -> if (ascii(8, "M4A") || ascii(8, "M4B")) "audio/mp4" else "video/mp4"
            at(0) == 0x1A && at(1) == 0x45 && at(2) == 0xDF && at(3) == 0xA3 -> "video/webm"
            ascii(0, "%PDF-") -> "application/pdf"
            else -> null
        }
    }

    /** Markup by its first element, past the declaration, comments and the document type. */
    private fun markup(b: ByteArray): String? {
        val head = TextEncoding.decode(if (b.size > 8192) b.copyOf(8192) else b)
        var i = 0
        var declared = false
        while (true) {
            while (i < head.length && (head[i].isWhitespace() || head[i] == '\uFEFF')) i++
            i = when {
                head.startsWith("<?", i) -> { declared = declared || head.startsWith("<?xml", i); head.indexOf("?>", i).takeIf { it >= 0 }?.plus(2) }
                head.startsWith("<!--", i) -> head.indexOf("-->", i).takeIf { it >= 0 }?.plus(3)
                head.startsWith("<!DOCTYPE", i, ignoreCase = true) -> {
                    val close = head.indexOf('>', i)
                    val subset = head.indexOf('[', i)
                    if (subset in i until close) head.indexOf(']', subset).takeIf { it >= 0 }?.let { head.indexOf('>', it) }?.takeIf { it >= 0 }?.plus(1)
                    else close.takeIf { it >= 0 }?.plus(1)
                }
                head.startsWith("<", i) -> break
                else -> null
            } ?: return null
        }
        val end = head.indexOfAny(charArrayOf('>', '/', ' ', '\t', '\r', '\n'), i + 1).let { if (it < 0) head.length else it }
        return when (head.substring(i + 1, end).substringAfterLast(':').lowercase()) {
            "svg" -> SVG
            "html" -> if (declared || "http://www.w3.org/1999/xhtml" in head) XHTML else "text/html"
            "package" -> "application/oebps-package+xml"
            "ncx" -> "application/x-dtbncx+xml"
            "smil" -> "application/smil+xml"
            "lexicon" -> "application/pls+xml"
            else -> if (declared) "application/xml" else null
        }
    }

    private val TYPES = listOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "jpe" to "image/jpeg", "png" to "image/png", "gif" to "image/gif",
        "webp" to "image/webp", "bmp" to "image/bmp", "tif" to "image/tiff", "tiff" to "image/tiff", "jp2" to "image/jp2",
        "avif" to "image/avif", "jxl" to "image/jxl", "wdp" to "image/vnd.ms-photo", "jxr" to "image/vnd.ms-photo", "heic" to "image/heic",
        "svg" to SVG, "xhtml" to XHTML, "html" to "text/html", "htm" to "text/html", "css" to "text/css", "js" to "text/javascript",
        "mjs" to "text/javascript", "json" to "application/json", "xml" to "application/xml", "txt" to "text/plain", "csv" to "text/csv",
        "opf" to "application/oebps-package+xml", "ncx" to "application/x-dtbncx+xml", "smil" to "application/smil+xml",
        "pls" to "application/pls+xml", "ttf" to "font/ttf", "otf" to "font/otf", "ttc" to "font/collection", "woff" to "font/woff",
        "woff2" to "font/woff2", "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "m4b" to "audio/mp4", "ogg" to "audio/ogg", "oga" to "audio/ogg",
        "opus" to "audio/ogg; codecs=opus", "flac" to "audio/flac", "wav" to "audio/wav", "mp4" to "video/mp4", "m4v" to "video/mp4",
        "webm" to "video/webm", "ogv" to "video/ogg", "pdf" to "application/pdf",
    )
    private val BY_EXTENSION = TYPES.toMap()

    /** The first extension of each type. */
    private val BY_TYPE = HashMap<String, String>().apply { for ((extension, type) in TYPES) type.substringBefore(';').let { if (it !in this) put(it, extension) } }
}
