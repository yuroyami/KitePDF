package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.Sha1
import io.github.yuroyami.kitepdf.core.font.OutlineFont
import io.github.yuroyami.kitepdf.core.font.OutlineFonts
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfString
import kotlin.math.ceil
import kotlin.math.floor

/**
 * The fonts of the drawings of one document. A canvas gets outlines and never a font program, so the
 * outlines go into CFF programs of their own ([OutlineFonts]), which a PDF embeds as composite fonts
 * whose codes are the glyph numbers (ISO 32000-1, 9.7.4.2 and 9.9). Nothing depends on a font that
 * the reader has.
 */
internal class DrawingFonts(options: () -> PdfDrawingOptions, private val alloc: () -> Long, private val emit: (Long, PdfObject) -> Unit) {

    val outlines: OutlineFonts = OutlineFonts { text, spec -> options().hostOutlines?.invoke(text, spec) }

    private class Written(val font: Long, val descendant: Long, val descriptor: Long, val program: Long, val toUnicode: Long) {
        /** The font for vertical lines (9.7.4.3), which has all but the encoding in common with the other. */
        var vertical: Long? = null
        /** How many glyphs the program in the file has. */
        var glyphs = 0
    }

    private val written = LinkedHashMap<OutlineFont, Written>()

    fun reference(font: OutlineFont, vertical: Boolean): PdfReference {
        val numbers = written.getOrPut(font) { Written(alloc(), alloc(), alloc(), alloc(), alloc()) }
        if (!vertical) return PdfReference(numbers.font, 0)
        return PdfReference(numbers.vertical ?: alloc().also { numbers.vertical = it; numbers.glyphs = 0 }, 0)
    }

    /** How far the pen moves for glyph [gid], in thousandths of the font size, as `/W` says it. */
    fun widthOf(font: OutlineFont, gid: Int): Double = font.advanceOf(gid).rounded(WIDTH_DIGITS)

    /** Writes the fonts that got glyphs since the last time. A font grows with each page, so it can only be written after them. */
    fun finish() {
        for ((font, numbers) in written) {
            if (numbers.glyphs == font.glyphCount) continue
            numbers.glyphs = font.glyphCount
            write(font, numbers)
        }
    }

    private fun write(font: OutlineFont, numbers: Written) {
        val program = font.toCff()
        // A font that holds a part of its glyphs has a tag before its name (9.6.4), which tells two parts of one font apart.
        val hash = Sha1.hash(program)
        val name = CharArray(6) { 'A' + (hash[it].toInt() and 0xFF) % 26 }.concatToString() + "+" + font.postScriptName
        val em = 1000.0 / font.unitsPerEm
        var left = 0.0; var bottom = 0.0; var right = 0.0; var top = 0.0
        val unicode = HashMap<Int, String>()
        val counts = HashMap<Double, Int>()
        var capHeight: Double? = null
        for (gid in 1 until font.glyphCount) {
            val text = font.textOf(gid)
            if (text.isNotEmpty() && text != "\u0000") unicode[gid] = text.map(::upright).toCharArray().concatToString()
            widthOf(font, gid).let { counts[it] = (counts[it] ?: 0) + 1 }
            val b = font.outlineOf(gid)?.bounds() ?: continue
            left = minOf(left, b.minX * em); bottom = minOf(bottom, b.minY * em)
            right = maxOf(right, b.maxX * em); top = maxOf(top, b.maxY * em)
            if (text == "H" || (capHeight == null && text.singleOrNull() in 'A'..'Z')) capHeight = b.maxY * em
        }
        // The width that most glyphs have goes without saying. It has to be an integer (Table 117): Poppler takes
        // a real number there as 1000. Among equals the smallest, so that the file is always the same.
        val usual = counts.entries.filter { it.key == floor(it.key) }.sortedBy { it.key }.maxByOrNull { it.value }?.key ?: 1000.0

        emit(numbers.program, PdfStreams.flate(program, linkedMapOf("Subtype" to PdfName("CIDFontType0C"))))
        emit(
            numbers.descriptor,
            PdfDictionary(
                linkedMapOf(
                    "Type" to PdfName("FontDescriptor"),
                    "FontName" to PdfName(name),
                    // Symbolic, because the glyphs are numbered in an order of their own, and italic (Table 123).
                    "Flags" to PdfInt(4L or (if (counts.size == 1 && font.glyphCount > 8) 1L else 0L) or (if (font.italic) 64L else 0L)),
                    "FontBBox" to pdfNumbers(floor(left), floor(bottom), ceil(right), ceil(top)),
                    "ItalicAngle" to PdfInt(if (font.italic) -12L else 0L),
                    "Ascent" to pdfNumber(ceil(top)),
                    "Descent" to pdfNumber(floor(bottom)),
                    "CapHeight" to pdfNumber(ceil(capHeight ?: top)),
                    "StemV" to PdfInt(if (font.bold) 140L else 80L),
                    "FontFile3" to PdfReference(numbers.program, 0),
                ),
            ),
        )
        val descendant = linkedMapOf(
            "Type" to PdfName("Font"),
            "Subtype" to PdfName("CIDFontType0"),
            "BaseFont" to PdfName(name),
            "CIDSystemInfo" to PdfDictionary(
                linkedMapOf("Registry" to PdfString("Adobe".encodeToByteArray()), "Ordering" to PdfString("Identity".encodeToByteArray()), "Supplement" to PdfInt(0L)),
            ),
            "FontDescriptor" to PdfReference(numbers.descriptor, 0),
            "DW" to pdfNumber(usual),
        )
        widths(font, usual)?.let { descendant["W"] = it }
        emit(numbers.descendant, PdfDictionary(descendant))
        emit(numbers.toUnicode, PdfStreams.flate(FontEmbedder.toUnicodeCMap(unicode)))
        for ((number, encoding) in listOf(numbers.font to "Identity-H", numbers.vertical to "Identity-V")) if (number != null) emit(
            number,
            PdfDictionary(
                linkedMapOf(
                    "Type" to PdfName("Font"),
                    "Subtype" to PdfName("Type0"),
                    // The name of the CMap follows that of a CFF font (Table 121).
                    "BaseFont" to PdfName("$name-$encoding"),
                    "Encoding" to PdfName(encoding),
                    "DescendantFonts" to PdfArray(listOf(PdfReference(numbers.descendant, 0))),
                    "ToUnicode" to PdfReference(numbers.toUnicode, 0),
                ),
            ),
        )
    }

    /**
     * The widths that are not [usual] (9.7.4.3): `first last width` for glyphs in a row that share one,
     * as in a font of one width, and the others after the number of their first.
     */
    private fun widths(font: OutlineFont, usual: Double): PdfArray? {
        val items = ArrayList<PdfObject>()
        var open: ArrayList<PdfObject>? = null
        var gid = 1
        while (gid < font.glyphCount) {
            val width = widthOf(font, gid)
            var end = gid + 1
            while (end < font.glyphCount && widthOf(font, end) == width) end++
            if (width == usual) {
                open = null
            } else if (end - gid >= 4) {
                open = null
                items.add(PdfInt(gid.toLong()))
                items.add(PdfInt(end - 1L))
                items.add(pdfNumber(width))
            } else {
                val run = open ?: ArrayList<PdfObject>().also { new ->
                    open = new
                    items.add(PdfInt(gid.toLong()))
                    items.add(PdfArray(new))
                }
                repeat(end - gid) { run.add(pdfNumber(width)) }
            }
            gid = end
        }
        return if (items.isEmpty()) null else PdfArray(items)
    }

    private companion object {
        const val WIDTH_DIGITS = 2
    }
}

/**
 * [text], the characters of one glyph, in the order that they would stand in on the page. A reader
 * turns the characters of a line that runs right to left around, those of a ligature with the others,
 * so lam-alef goes into the file as alef-lam (#945).
 */
internal fun displayOrder(text: String): String {
    if (text.length < 2 || text.none(::isRightToLeft)) return text
    val out = StringBuilder(text.length)
    var i = text.length
    while (i > 0) {
        val pair = i > 1 && text[i - 1].isLowSurrogate() && text[i - 2].isHighSurrogate()
        val from = if (pair) i - 2 else i - 1
        out.append(text, from, i)
        i = from
    }
    return out.toString()
}

/**
 * The character that [c] is a form of for vertical text, as the compatibility mappings of Unicode have it,
 * or [c]. A page set in a font that it does not carry asks for such forms, and its text has the plain ones.
 */
private fun upright(c: Char): Char = when (c) {
    in '\uFE10'..'\uFE16' -> ",、。:;!?"[c - '\uFE10']
    in '\uFE17'..'\uFE18' -> "〖〗"[c - '\uFE17']
    '\uFE19' -> '…'
    in '\uFE30'..'\uFE34' -> "\u2025\u2014\u2013__"[c - '\uFE30']
    in '\uFE35'..'\uFE44' -> "(){}〔〕【】《》〈〉「」『』"[c - '\uFE35']
    in '\uFE47'..'\uFE48' -> "[]"[c - '\uFE47']
    else -> c
}

/** The letters of the scripts that run right to left, their presentation forms, and the high surrogates of the planes with more of them. */
private fun isRightToLeft(c: Char): Boolean = c in '\u0590'..'\u08FF' || c in '\uFB1D'..'\uFDFF' || c in '\uFE70'..'\uFEFE' || c in '\uD802'..'\uD803' || c in '\uD83A'..'\uD83B'
