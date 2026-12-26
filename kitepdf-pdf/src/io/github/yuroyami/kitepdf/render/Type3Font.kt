package io.github.yuroyami.kitepdf.render

import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.font.Encodings
import io.github.yuroyami.kitecanvas.vector.KiteMatrix

import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.getInt
import io.github.yuroyami.kitepdf.getName
import io.github.yuroyami.kitepdf.missingAsNull

/**
 * The renderer-side view of a /Subtype /Type3 font (ISO 32000-1 §9.6.5): glyphs are content streams ([charProcs]) drawn in glyph space and
 * mapped by [fontMatrix]; widths live in GLYPH space (unlike every other
 * font's 1/1000 em). Text extraction still runs through the ordinary
 * [io.github.yuroyami.kitepdf.core.font.PdfFont] pipeline (its /Encoding
 * /Differences handling is shared); this class only feeds the paint path.
 */
internal class Type3Data(
    val charProcs: Map<String, PdfStream>,
    /** The object number of each procedure in [charProcs] that has one, for the operation cache. */
    val charProcObjects: Map<String, Long>,
    val fontMatrix: KiteMatrix,
    val resources: PdfDictionary?,
    /** Glyph name per byte code, from /Encoding /Differences. */
    val nameForCode: Array<String?>,
    private val widths: DoubleArray,
    private val hasWidth: BooleanArray,
) {

    /** Glyph-space width for [code]; 0 when /Widths doesn't define one. */
    fun widthFor(code: Int): Double = if (code in 0..255 && hasWidth[code]) widths[code] else 0.0

    companion object {

        fun parse(dict: PdfDictionary, refs: IndirectResolver): Type3Data? {
            val cpDict = dict.getDict("CharProcs", refs) ?: return null
            val procs = cpDict.map.mapNotNull { (name, raw) ->
                (raw.resolve(refs) as? PdfStream)?.let { name to it }
            }.toMap()
            if (procs.isEmpty()) return null
            val procObjects = cpDict.map.mapNotNull { (name, raw) -> (raw as? PdfReference)?.let { name to it.objectNumber } }.toMap()

            val fm = missingAsNull { dict.getArray("FontMatrix", refs) }?.let { arr ->
                if (arr.size >= 6) KiteMatrix(arr.num(0, refs), arr.num(1, refs), arr.num(2, refs), arr.num(3, refs), arr.num(4, refs), arr.num(5, refs))
                else null
            } ?: KiteMatrix(0.001, 0.0, 0.0, 0.001, 0.0, 0.0)

            // A name selects a base encoding and a dictionary's /BaseEncoding seeds
            // the table before /Differences, as for simple fonts (ISO 32000-1,
            // 9.6.6.1, #145). /Differences: integers set the next code, names assign.
            val names = arrayOfNulls<String>(256)
            val encodingObj = dict["Encoding"]?.resolve(refs)
            val encoding = encodingObj as? PdfDictionary
            val baseName = when (encodingObj) {
                is PdfName -> encodingObj.value
                is PdfDictionary -> encodingObj.getName("BaseEncoding", refs)
                else -> null
            }
            baseEncoding(baseName)?.forEachIndexed { code, name -> if (code < 256) names[code] = name }
            val differences = encoding?.getArray("Differences", refs)
            if (differences != null) {
                var code = 0
                for (raw in differences) {
                    when (val item = missingAsNull { raw.resolve(refs) }) {
                        is PdfInt, is PdfReal -> item.asLongOrNull()?.let { code = it.toInt() }
                        is PdfName -> if (code in 0..255) names[code++] = item.value
                        else -> Unit
                    }
                }
            }

            val widths = DoubleArray(256)
            val hasWidth = BooleanArray(256)
            val firstChar = dict.getInt("FirstChar", refs)?.toInt() ?: 0
            dict.getArray("Widths", refs)?.let { arr ->
                for (i in 0 until arr.size) {
                    val code = firstChar + i
                    if (code in 0..255) {
                        widths[code] = arr.num(i, refs)
                        hasWidth[code] = true
                    }
                }
            }
            return Type3Data(procs, procObjects, fm, dict.getDict("Resources", refs), names, widths, hasWidth)
        }

        private fun baseEncoding(name: String?): Array<String?>? = when (name) {
            "StandardEncoding" -> Encodings.standardEncoding
            "WinAnsiEncoding" -> Encodings.winAnsiEncoding
            "MacRomanEncoding" -> Encodings.macRomanEncoding
            "MacExpertEncoding" -> Encodings.macExpertEncoding
            else -> null
        }

        private fun PdfArray.num(i: Int, refs: IndirectResolver): Double = when (val v = missingAsNull { this[i].resolve(refs) }) {
            is PdfReal -> v.value
            is PdfInt -> v.value.toDouble()
            else -> 0.0
        }
    }
}
