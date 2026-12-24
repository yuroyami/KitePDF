package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.font.PdfFont
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfName

/** The codes of the signs of Symbol or ZapfDingbats, whose built-in encodings the reader knows (ISO 32000-1, Annex D.5 and D.6; #1111). */
internal class SymbolText private constructor(private val font: PdfFont, private val codes: Set<Int>, aliases: Map<Int, Int>, private val missing: Int) {

    private val codeOf: Map<Int, Int> = HashMap<Int, Int>().apply {
        for (code in codes) font.decode(byteArrayOf(code.toByte())).singleOrNull()?.let { getOrPut(it.code) { code } }
        for ((character, code) in aliases) getOrPut(character) { code }
    }

    /** The code of the sign [ch], or of the WinAnsi byte of [ch] when the font has a sign there, or null. */
    fun code(ch: Char): Int? = codeOf[ch.code] ?: PdfText.winAnsiCode(ch)?.takeIf { it in codes }

    fun codeOrDefault(ch: Char): Int = code(ch) ?: missing

    /** The width of the sign at [code], in thousandths of an em. */
    fun width(code: Int): Int = font.widthOf(code)

    companion object {
        /** The codes of [font], or null when it is a Latin one. */
        fun of(font: StandardFont): SymbolText? = when (font) {
            StandardFont.Symbol -> symbol
            StandardFont.ZapfDingbats -> dingbats
            else -> null
        }

        private val symbol by lazy {
            // The glyph list names one of two like characters, and the Greek letters are the other.
            val aliases = mapOf(0x0394 to 0x44, 0x03A9 to 0x57, 0x03BC to 0x6D, 0x27E8 to 0xE1, 0x27E9 to 0xF1, 0xAE to 0xD2, 0xA9 to 0xD3, 0x2122 to 0xD4)
            SymbolText(program(StandardFont.Symbol), (32..126).toSet() + (160..254) - 240, aliases, '?'.code)
        }

        private val dingbats by lazy {
            SymbolText(program(StandardFont.ZapfDingbats), (32..126).toSet() + (128..141) + (161..254) - 240, emptyMap(), ' '.code)
        }

        private fun program(font: StandardFont): PdfFont = PdfFont.from(
            PdfDictionary(linkedMapOf("Type" to PdfName("Font"), "Subtype" to PdfName("Type1"), "BaseFont" to PdfName(font.baseFont))),
            IndirectResolver { null },
        )
    }
}
