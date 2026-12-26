package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.archivekodec.Codecs
import io.github.yuroyami.archivekodec.codec.brotli.BrotliOptions
import io.github.yuroyami.archivekodec.codec.deflate.DeflateOptions
import io.github.yuroyami.archivekodec.wrapper.Zlib
import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfNull
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString

/** Makes the streams of a rewrite smaller, as [compression] and [jpegs] ask. Each result decodes to what the stream held before. */
internal class StreamPacker(private val compression: PdfCompression, private val jpegs: PdfJpegPacking) {

    /** The smallest form of [stream], or [stream] itself when nothing is smaller. */
    fun pack(stream: PdfStream): PdfStream {
        if (compression == PdfCompression.Keep && jpegs == PdfJpegPacking.Keep) return stream
        // The data of a stream with /F is in another file (ISO 32000-1, 7.3.8.2).
        if ("F" in stream.dict) return stream
        // Packing holds the data whole, and a save of a large attachment must not (#1440).
        if (stream.rawSource().size > MAX_PACKED) return stream
        val open = FilterChain.unwrap(stream) ?: return stream
        val filtered = stream.dict["Filter"].let { it != null && it != PdfNull }
        if (!filtered && stream.dict.getName("Type") == "Metadata") return stream

        val isJpeg = open.filters.singleOrNull().let { it == "DCTDecode" || it == "DCT" }
        val data = if (isJpeg) smallerJpeg(open.bytes) else open.bytes
        val forms = ArrayList<PdfStream>()
        // Without byte filters: a JPEG under ASCII85, or a stream too short to compress.
        if (open.predictor == null && (compression != PdfCompression.Keep || data !== open.bytes)) {
            forms += form(stream.dict, data, open.filters, open.filterParams)
        }
        // What an image codec made does not compress, so it is only tried where the file has it that way.
        if (compression != PdfCompression.Keep && (open.filters.isEmpty() || data.size > stream.rawBytes.size)) {
            val (name, compressed) = compress(data)
            forms += form(stream.dict, compressed, listOf(name) + open.filters, listOf(open.predictor) + open.filterParams)
        }
        val best = forms.minByOrNull(::sizeOf) ?: return stream
        return if (sizeOf(best) < sizeOf(stream)) best else stream
    }

    private fun compress(data: ByteArray): Pair<String, ByteArray> = when (compression) {
        PdfCompression.Brotli -> "BrotliDecode" to Codecs.BROTLI.compress(data, BrotliOptions { quality = 11 })
        else -> "FlateDecode" to Zlib.compress(data, DeflateOptions { level = 12 })
    }

    /** [jpeg] with the same coefficients in fewer bytes, or [jpeg] itself, which ImageKodec gives back for one that is damaged. */
    private fun smallerJpeg(jpeg: ByteArray): ByteArray {
        if (jpegs == PdfJpegPacking.Keep) return jpeg
        val forms = buildList {
            add(jpeg)
            add(ImageKodec.repackJpeg(jpeg))
            if (jpegs == PdfJpegPacking.Progressive) add(ImageKodec.repackJpeg(jpeg, progressive = true))
        }
        return forms.minBy { it.size }
    }

    private fun form(dict: PdfDictionary, data: ByteArray, filters: List<String>, params: List<PdfDictionary?>): PdfStream {
        val out = LinkedHashMap(dict.map)
        out.remove("DecodeParms")
        out["Length"] = PdfInt(data.size.toLong())
        when (filters.size) {
            0 -> out.remove("Filter")
            1 -> out["Filter"] = PdfName(filters[0])
            else -> out["Filter"] = PdfArray(filters.map { PdfName(it) })
        }
        if (params.any { it != null }) out["DecodeParms"] = if (params.size == 1) params[0]!! else PdfArray(params.map { it ?: PdfNull })
        return PdfStream(PdfDictionary(out), data)
    }

    private companion object {
        const val MAX_PACKED = 64L shl 20
    }

    private fun sizeOf(stream: PdfStream): Long = PdfObjectWriter.toBytes(stream.dict).size.toLong() + stream.rawBytes.size
}

/**
 * The [catalog] of a file with Brotli streams: its `/Extensions` name the extension (ISO 32000-2, 7.12), next to the ones
 * that it had.
 */
internal fun withBrotliExtension(catalog: PdfDictionary, extensions: PdfDictionary?): PdfDictionary {
    val entry = PdfDictionary(
        linkedMapOf(
            "Type" to PdfName("DeveloperExtensions"),
            "BaseVersion" to PdfName("2.0"),
            "ExtensionLevel" to PdfInt(1),
            "ExtensionRevision" to PdfString("2026".encodeToByteArray()),
            "URL" to PdfString(BROTLI_EXTENSION_URL.encodeToByteArray()),
        ),
    )
    // A prefix can have an array of extensions (7.12.2).
    val others = when (val own = extensions?.get("PDFa")) {
        null, PdfNull -> emptyList()
        is PdfArray -> own.items
        else -> listOf(own)
    }.filterNot { ((it as? PdfDictionary)?.get("URL") as? PdfString)?.bytes?.decodeToString() == BROTLI_EXTENSION_URL }
    val prefixes = LinkedHashMap<String, PdfObject>(extensions?.map.orEmpty())
    prefixes["PDFa"] = if (others.isEmpty()) entry else PdfArray(others + entry)
    return PdfDictionary(LinkedHashMap(catalog.map).apply { put("Extensions", PdfDictionary(prefixes)) })
}

private const val BROTLI_EXTENSION_URL = "https://pdfa.org/resource/extension-brotli/"
