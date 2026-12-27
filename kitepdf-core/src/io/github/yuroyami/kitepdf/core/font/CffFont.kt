package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitefont.FontFormatException
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.PdfFormatException
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitefont.CffFont as Engine

/**
 * A CFF or CFF2 font program (Adobe Technical Note 5176, OpenType 1.9), which KiteFont reads.
 *
 * Used by PDF `/FontFile3` for `/Subtype /Type1C` (CFF Type 1) and
 * `/Subtype /CIDFontType0C` (CFF CIDFont). About half the embedded fonts in
 * modern PDFs land here rather than as TrueType (which uses `/FontFile2`).
 */
public class CffFont private constructor(private val bytes: ByteArray, internal val engine: Engine) {

    public val name: String get() = engine.name
    public val numGlyphs: Int get() = engine.numGlyphs

    /** The name of each glyph, null where the program has none. */
    internal val glyphNames: List<String?> get() = engine.glyphNames

    /** True when the font uses CFF CIDFont operators (ROS / FDArray / FDSelect). */
    internal val isCidKeyed: Boolean get() = engine.isCidKeyed

    /** True for a CFF2 program (OpenType 1.8), whose charstrings run at the default instance (#199). */
    internal val isCff2: Boolean get() = engine.isCff2

    /**
     * The program's own code-to-glyph-name map, which a PDF font without `/Encoding` uses
     * (ISO 32000-1, Table 111, #469). Null for a CID-keyed or CFF2 program, or the Expert encoding.
     */
    internal val builtInEncoding: Array<String?>? by lazy { engine.builtInEncoding?.toTypedArray() }

    /** The bytes of the program that this font keeps. */
    internal val programBytes: Int get() = engine.programBytes

    /** The bytes that this font holds besides [programBytes] before an outline is drawn, for its glyph names (#711). */
    internal val glyphTableBytes: Long get() = numGlyphs * GLYPH_BYTES

    private val outlines = HashMap<Int, KitePath?>()
    private val glyphSpaceOutlines = HashMap<Int, KitePath?>()
    private val advances = HashMap<Int, Double?>()

    /** Guards the caches above; the face can be shared across documents. The outlines are made outside it. */
    private val glyphLock = KiteLock()

    private inline fun <T> HashMap<Int, T>.cached(glyphId: Int, make: () -> T): T {
        glyphLock.withLock { if (containsKey(glyphId)) return getValue(glyphId) }
        val made = make()
        return glyphLock.withLock { if (containsKey(glyphId)) getValue(glyphId) else made.also { put(glyphId, it) } }
    }

    /**
     * Returns the outline of [glyphId] in the program's own units, before its
     * `FontMatrix`, or null if it's empty / unparseable.
     */
    public fun outline(glyphId: Int): KitePath? {
        if (glyphId !in 0 until numGlyphs) return null
        // One copy of the path is enough where the matrix changes nothing.
        return outlines.cached(glyphId) { engine.programOutline(glyphId).let { p -> engine.outline(glyphId).takeIf { it == p } ?: p } }
    }

    /**
     * The advance of [glyphId] in glyph space, 1000 units an em: the width its charstring gives,
     * or the default width, through the `FontMatrix` of its FontDict. A simple font without
     * `/Widths` advances by these, as MuPDF and Poppler do (ISO 32000-1, 9.6.2.1; #916).
     */
    internal fun glyphSpaceAdvance(glyphId: Int): Double? {
        if (glyphId !in 0 until numGlyphs) return null
        return advances.cached(glyphId) { engine.advance(glyphId)?.let { it * toGlyphSpace }?.takeIf { it.isFinite() } }
    }

    /** From the units of the engine's outlines to PDF glyph space, where an em is 1000 units (ISO 32000-1, 9.2.4). */
    private val toGlyphSpace: Double get() = 1000.0 / engine.unitsPerEm

    /**
     * The outline of [glyphId] in PDF glyph space: [outline] mapped through the `FontMatrix` of its FontDict.
     * It is [outline] itself when that matrix is the default, `[0.001 0 0 0.001 0 0]`.
     */
    internal fun glyphSpaceOutline(glyphId: Int): KitePath? {
        if (glyphId !in 0 until numGlyphs) return null
        if (engine.unitsPerEm == 1000) return engine.outline(glyphId)
        val s = toGlyphSpace
        return glyphSpaceOutlines.cached(glyphId) { engine.outline(glyphId)?.mappedBy(KiteMatrix(s, 0.0, 0.0, s, 0.0, 0.0)) }
    }

    /**
     * The glyph that draws [cid] in a Type 0 CIDFont. A CID-keyed program selects it
     * through its charset, and any other program uses the CID as the glyph id
     * (ISO 32000-1, 9.7.4.2). -1 when a CID-keyed charset does not hold [cid].
     */
    internal fun glyphIdForCid(cid: Int): Int = if (isCidKeyed) engine.glyphIdForCid(cid) else cid

    /** Glyph id for a PostScript glyph name; -1 if unknown. The glyphs of a CID-keyed font are called `cid` and their number. */
    public fun glyphIdForName(name: String): Int {
        if (!isCidKeyed || !name.startsWith("cid")) return engine.glyphIdForName(name)
        return name.substring(3).toIntOrNull()?.takeIf { "cid$it" == name }?.let(engine::glyphIdForCid) ?: -1
    }

    /** Glyph id for a Unicode codepoint. Uses Adobe Glyph List → name → gid. */
    public fun glyphIdForCodePoint(codePoint: Int): Int {
        // Try standard glyph name lookups for ASCII range.
        if (codePoint in 0..127) {
            standardGlyphNameForAscii(codePoint)?.let { glyphIdForName(it) }?.let { if (it >= 0) return it }
        }
        // CID-keyed: name encoding is "cidNNN".
        glyphIdForName("cid$codePoint").let { if (it >= 0) return it }
        // Adobe uniXXXX fallback.
        return glyphIdForName("uni" + codePoint.toString(16).uppercase().padStart(4, '0'))
    }

    private fun standardGlyphNameForAscii(cp: Int): String? = when (cp) {
        0x20 -> "space"; 0x21 -> "exclam"; 0x22 -> "quotedbl"; 0x23 -> "numbersign"
        0x24 -> "dollar"; 0x25 -> "percent"; 0x26 -> "ampersand"; 0x27 -> "quoteright"
        0x28 -> "parenleft"; 0x29 -> "parenright"; 0x2A -> "asterisk"; 0x2B -> "plus"
        0x2C -> "comma"; 0x2D -> "hyphen"; 0x2E -> "period"; 0x2F -> "slash"
        in 0x30..0x39 -> arrayOf("zero","one","two","three","four","five","six","seven","eight","nine")[cp - 0x30]
        0x3A -> "colon"; 0x3B -> "semicolon"; 0x3C -> "less"; 0x3D -> "equal"
        0x3E -> "greater"; 0x3F -> "question"; 0x40 -> "at"
        in 0x41..0x5A -> ('A' + (cp - 0x41)).toString()
        0x5B -> "bracketleft"; 0x5C -> "backslash"; 0x5D -> "bracketright"
        0x5E -> "asciicircum"; 0x5F -> "underscore"; 0x60 -> "quoteleft"
        in 0x61..0x7A -> ('a' + (cp - 0x61)).toString()
        0x7B -> "braceleft"; 0x7C -> "bar"; 0x7D -> "braceright"; 0x7E -> "asciitilde"
        else -> null
    }

    /** This program inside a font file whose em has [unitsPerEm] units. 1000 is that of a program on its own. */
    internal fun withUnits(unitsPerEm: Int): CffFont =
        if (unitsPerEm == 1000 || unitsPerEm == engine.unitsPerEm || unitsPerEm <= 0) this else parse(bytes, unitsPerEm)

    public companion object {

        /**
         * The share of [glyphTableBytes] for one glyph: a glyph name and its entry in the name map.
         * Measured on the JVM with a CID-keyed font of 57,394 glyphs.
         */
        private const val GLYPH_BYTES = 160L

        public fun parse(bytes: ByteArray): CffFont = parse(bytes, unitsPerEm = 1000)

        /**
         * Parse a CFF program whose units per em default to [unitsPerEm] when its Top DICT
         * has no `FontMatrix`. A bare program has 1000. The `CFF ` table of an OpenType font
         * takes the `head` value, as FreeType does.
         */
        internal fun parse(bytes: ByteArray, unitsPerEm: Int): CffFont = readingCff {
            val engine = Engine.parse(bytes, unitsPerEm.takeIf { it > 0 } ?: 1000)
            // The matrix of a program with glyph names gives the size of its em only when no font file does. Each FontDict
            // of a CID-keyed program has a matrix of its own, which counts either way.
            CffFont(bytes, if (unitsPerEm != 1000 || engine.isCidKeyed || engine.isCff2) engine else Engine.parse(bytes, null))
        }
    }
}

/** Runs [block], and gives a damaged CFF program the exception that KitePDF throws for one. */
internal inline fun <T> readingCff(block: () -> T): T = try {
    block()
} catch (e: FontFormatException) {
    throw PdfFormatException(e.message ?: "CFF: damaged program")
}
