package io.github.yuroyami.kitepdf.render

import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.missingAsNull

/**
 * The `/Font [font size]` entry of a graphics state parameter dictionary, which a `gs` applies as
 * `Tf` would (ISO 32000-1, 8.4.5, Table 58). The renderer, text extraction and redaction read it here,
 * so they place the same text (#1070). [font] is the entry as written, usually a reference.
 */
internal class ExtGStateFont(val font: PdfObject, val size: Double) {

    companion object {
        /** The entry of [dict], or null when it has none that reads; the font then stays as it is. */
        fun of(dict: PdfDictionary, refs: IndirectResolver): ExtGStateFont? {
            val entry = missingAsNull { dict.getArray("Font", refs) } as? PdfArray ?: return null
            val font = entry.getOrNull(0) ?: return null
            if (missingAsNull { font.resolve(refs) } !is PdfDictionary) return null
            val size = when (val n = entry.getOrNull(1)?.let { missingAsNull { it.resolve(refs) } }) {
                is PdfInt -> n.value.toDouble()
                is PdfReal -> n.value
                else -> return null
            }
            return ExtGStateFont(font, size)
        }

        /** The entries of all graphics states of [resources] that set a font, by name. */
        fun allOf(resources: PdfDictionary?, refs: IndirectResolver): Map<String, ExtGStateFont> {
            val states = missingAsNull { resources?.getDict("ExtGState", refs) } ?: return emptyMap()
            return states.map.mapNotNull { (name, value) ->
                (missingAsNull { value.resolve(refs) } as? PdfDictionary)?.let { of(it, refs) }?.let { name to it }
            }.toMap()
        }
    }
}
