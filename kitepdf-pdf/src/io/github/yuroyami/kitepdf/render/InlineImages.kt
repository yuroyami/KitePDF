package io.github.yuroyami.kitepdf.render

import io.github.yuroyami.kitepdf.content.ContentStreamParser
import io.github.yuroyami.kitepdf.core.ByteReader
import io.github.yuroyami.kitepdf.core.parser.Lexer
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.Token
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.parser.Parser

/** Inline images (ISO 32000-1, 8.9.7), for the renderer and [PageImages]. */
internal object InlineImages {

    /**
     * The image XObject that the source `BI ... ID <data> EI` in [blob] stands for, with the full
     * names of its entries, or null when its dictionary cannot be read. [colorSpaces] are the ones
     * of the resources, which tell how long unfiltered data is.
     */
    fun read(blob: ByteArray, colorSpaces: Map<String, KiteColorSpace>): PdfStream? {
        if (blob.size < 4) return null
        val reader = ByteReader(blob)
        reader.seek(2) // skip "BI"
        val lexer = Lexer(reader)
        val parser = Parser(lexer)
        val entries = LinkedHashMap<String, PdfObject>()
        while (true) {
            val tok = lexer.nextToken()
            if (tok is Token.Keyword && tok.value == "ID") break
            if (tok == Token.EndOfFile) return null
            if (tok !is Token.Name) return null
            entries[fullKey(tok.value)] = runCatching { parser.readObject() }.getOrNull() ?: return null
        }
        var dataStart = reader.pos()
        val w0 = if (dataStart < blob.size) blob[dataStart].toInt() and 0xFF else -1
        if (w0 == ' '.code || w0 == '\n'.code || w0 == '\r'.code || w0 == '\t'.code) dataStart++
        var dataEnd = blob.size - 2 // before the trailing "EI"
        while (dataEnd > dataStart) {
            val c = blob[dataEnd - 1].toInt() and 0xFF
            if (c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code) dataEnd-- else break
        }
        if (dataEnd < dataStart) return null
        // Exact sample length preserves whitespace-valued final samples as well
        // as embedded EI bytes in resource-named spaces (ISO 32000-1, 8.9.7).
        val exactLength = ContentStreamParser.unfilteredDataLength(PdfDictionary(entries), colorSpaces)
        if (exactLength != null && exactLength <= blob.size - 2 - dataStart) {
            dataEnd = dataStart + exactLength
        }
        val data = blob.copyOfRange(dataStart, dataEnd)
        entries["Length"] = PdfInt(data.size.toLong())
        return PdfStream(PdfDictionary(entries), data)
    }

    private fun fullKey(k: String): String = when (k) {
        "W" -> "Width"; "H" -> "Height"; "BPC" -> "BitsPerComponent"
        "CS" -> "ColorSpace"; "F" -> "Filter"; "IM" -> "ImageMask"
        "D" -> "Decode"; "DP" -> "DecodeParms"; "I" -> "Interpolate"
        else -> k
    }
}
