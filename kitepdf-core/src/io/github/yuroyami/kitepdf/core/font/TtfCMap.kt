package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitefont.SfntWriter
import io.github.yuroyami.kitefont.TtfCMap as Engine
import io.github.yuroyami.kitefont.TrueTypeFont as EngineFont

/**
 * TrueType / OpenType `cmap` table: character-code → glyph-index lookup, which KiteFont reads.
 *
 * Glyph index 0 is the special `.notdef` glyph. We return it for any
 * unmapped codepoint so callers always get something drawable.
 */
public class TtfCMap internal constructor(private val engine: Engine) {

    /**
     * The glyph of the byte [code] in a symbolic font: by the (3,0) subtable, whose codes stand in the
     * range from 0xF000, or else by the (1,0) one, or 0 when the font has neither (ISO 32000-1, 9.6.6.4; #1136).
     */
    internal fun glyphIdForSymbol(code: Int): Int = engine.glyphIdForSymbol(code and 0xFF)

    /** The glyph of the Mac OS Roman [code] by the (1,0) subtable, or 0 when the font has none (ISO 32000-1, 9.6.6.4). */
    internal fun glyphIdForMacRoman(code: Int): Int = engine.glyphIdForMacRoman(code and 0xFF)

    /**
     * The glyph that [codePoint] followed by the variation selector [selector] draws, by the
     * font's format 14 subtable (OpenType 1.9, cmap format 14; UTS #37), or 0 when the font does
     * not list the pair, in which case the base character keeps its ordinary glyph (#914). A
     * pair of the default table draws the ordinary glyph.
     */
    public fun variationGlyphIdFor(codePoint: Int, selector: Int): Int = engine.variationGlyphIdFor(codePoint, selector)

    public fun glyphIdFor(codePoint: Int): Int = engine.glyphIdFor(codePoint)

    /**
     * Whether the subtable in use is the Macintosh (1,0) one, which is keyed by Mac OS Roman
     * codes rather than Unicode, so a glyph name must go through that encoding first
     * (ISO 32000-1, 9.6.6.4; #677).
     */
    internal val isMacRoman: Boolean get() = engine.isMacRoman

    /** Whether the subtable in use is the (3,0) one, whose codes are those of the font itself. */
    internal val isSymbol: Boolean get() = engine.isSymbol

    /** Whether the font has no subtable that reads, so no code has a glyph. */
    internal val isEmpty: Boolean get() = engine.isEmpty

    public companion object {
        /** A cmap that maps every code point to `.notdef`: for CID-keyed fonts that ship no `cmap`. */
        public fun empty(): TtfCMap = of(emptyMap())

        /** The `cmap` table that [table] places in the bytes of [reader]. */
        public fun parse(reader: TtfReader, table: Table): TtfCMap =
            of(mapOf("cmap" to reader.slice(table.offset, table.length)))

        /** KiteFont reads a cmap only as part of a font, so this puts it in the smallest one. */
        private fun of(cmap: Map<String, ByteArray>): TtfCMap = readingFont {
            val metrics = mapOf("head" to ByteArray(54), "hhea" to ByteArray(36), "hmtx" to ByteArray(0), "maxp" to ByteArray(6))
            TtfCMap(EngineFont.parse(SfntWriter.assemble(metrics + cmap)).cmap)
        }
    }
}
