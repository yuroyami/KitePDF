package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.font.Cff2Converter
import io.github.yuroyami.kitepdf.core.font.CffFont
import io.github.yuroyami.kitepdf.core.font.TrueTypeFont

/**
 * A TrueType font loaded for *embedding* into a PDF the writer produces.
 *
 * This is the from-scratch writer's path to non-Latin / custom text. The whole
 * font program is embedded as a Type0 / CIDFontType2 composite font with
 * `Identity-H` encoding plus a `/ToUnicode` map, so the output renders and
 * extracts arbitrary Unicode (including CJK). Embedding the full program,
 * without subsetting, matches MuPDF's default `pdf_add_cid_font` behaviour.
 *
 * Load once and reuse the handle across pages and documents:
 * ```
 * val font = EmbeddedFont.load(myTtfBytes)
 * val pdf = PdfBuilder()
 *     .page { text(font, 24.0, 72.0, 700.0, "日本語: Hello") }
 *     .build()
 * ```
 *
 * Scope: TrueType (`glyf` outline) and OpenType/CFF (`.otf`, sfnt tag
 * "OTTO") fonts are supported, subset by default. A font with CFF2 outlines,
 * such as a variable OpenType font with PostScript outlines, embeds at its
 * default instance: its glyphs are written as CFF, without hints, and other
 * values of its axes are out of reach (#917). A TrueType collection (`.ttc`)
 * embeds one face.
 */
public class EmbeddedFont private constructor(
    internal val fontBytes: ByteArray,
    internal val ttf: TrueTypeFont,
    /** The CFF program when this is an OpenType/CFF (`.otf`) font; null for TrueType (`glyf`). */
    internal val cff: CffFont?,
    /** PostScript name written as `/BaseFont` and `/FontName`. */
    public val postScriptName: String,
    /** When true, only the glyphs the document uses are embedded (a subset tag is added). */
    public val subset: Boolean,
) : PdfTextFont {

    override val embeddedFont: EmbeddedFont get() = this

    /**
     * Whether the font has a glyph for [codePoint], so text can go to another font or be refused
     * before it is written. A character without one draws the empty box of the font, and its text
     * stays right for a reader that copies or searches it (#1091).
     */
    public fun hasGlyph(codePoint: Int): Boolean = glyphIdForCodePoint(codePoint) != 0

    /**
     * One glyph a character, in the order of the string, with no shaping. A tab or a line break is a
     * space, as in [ContentStreamBuilder.showText], and a zero width space has no glyph.
     */
    override fun layOut(text: String): PdfGlyphLine = layOutLine(PdfText.oneLine(text))

    private fun layOutLine(text: String): PdfGlyphLine {
        val glyphs = ArrayList<PdfGlyph>(text.length)
        var x = 0.0
        var i = 0
        while (i < text.length) {
            val pair = text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()
            val character = text.substring(i, i + if (pair) 2 else 1)
            val cp = if (pair) 0x10000 + ((character[0].code - 0xD800) shl 10) + (character[1].code - 0xDC00) else character[0].code
            i += character.length
            if (cp == PdfText.ZERO_WIDTH_SPACE.code) continue
            val gid = glyphIdForCodePoint(cp)
            glyphs += PdfGlyph(gid, x, text = character)
            x += kotlin.math.round(ttf.advanceWidth(gid) * 1000.0 / ttf.unitsPerEm)
        }
        return PdfGlyphLine(glyphs, x, actualText = text.takeIf { PdfText.ZERO_WIDTH_SPACE in it })
    }

    /** True for OpenType/CFF (`.otf`) fonts (embedded as CIDFontType0); false for TrueType. */
    public val isCff: Boolean get() = cff != null

    /** Map a Unicode code point to a glyph id (0 = `.notdef` when unmapped). */
    internal fun glyphIdForCodePoint(codePoint: Int): Int = ttf.glyphIdForCodePoint(codePoint)

    public companion object {
        private const val SCALER_TTCF = 0x74746366L   // TrueType Collection

        /**
         * Parse [fontBytes] (a TrueType `.ttf` or OpenType/CFF `.otf` font) for
         * embedding. [name] overrides the `/BaseFont` name; when null it is read
         * from the font's `name` table (PostScript name), falling back to
         * `"KiteFont"`. When [subset] (default) only the glyphs the document uses
         * are embedded; pass false to embed the whole program.
         *
         * A TrueType collection (`.ttc`) embeds its first face; the overload with a
         * `faceIndex` chooses another.
         */
        public fun load(fontBytes: ByteArray, name: String? = null, subset: Boolean = true): EmbeddedFont =
            load(fontBytes, name, subset, faceIndex = 0)

        /**
         * [load] for face [faceIndex] of a TrueType collection (`.ttc`), whose faces
         * [TrueTypeFont.faceCount] counts. The face is embedded as a font of its own,
         * since a PDF font program holds one font (#199).
         */
        public fun load(fontBytes: ByteArray, name: String? = null, subset: Boolean = true, faceIndex: Int): EmbeddedFont {
            require(fontBytes.size >= 12) { "Not a font file: only ${fontBytes.size} bytes" }
            val collection = scaler(fontBytes) == SCALER_TTCF
            require(collection || faceIndex == 0) { "A single font has only face 0, not $faceIndex" }
            val face = if (collection) TrueTypeFont.extractFace(fontBytes, faceIndex) else fontBytes
            val ttf = TrueTypeFont.parse(face)
            // A PDF font program holds CFF or TrueType outlines, so a CFF2 program, as a variable font with
            // PostScript outlines has, is written as CFF at its default instance and embedded as that (#917).
            val cff2 = ttf.rawTable("CFF2")?.takeIf { ttf.rawTable("CFF ") == null && ttf.rawTable("glyf") == null }
            val cff = ttf.rawTable("CFF ")?.let { CffFont.parse(it) }
                ?: cff2?.let { CffFont.parse(Cff2Converter.toCff(CffFont.parse(it))) }
            val resolved = (name ?: postScriptNameOf(ttf))?.let(::sanitizeName)?.takeIf { it.isNotEmpty() }
            return EmbeddedFont(face, ttf, cff, resolved ?: "KiteFont", subset)
        }

        private fun scaler(b: ByteArray): Long =
            ((b[0].toLong() and 0xFF) shl 24) or ((b[1].toLong() and 0xFF) shl 16) or
                ((b[2].toLong() and 0xFF) shl 8) or (b[3].toLong() and 0xFF)

        /** PostScript name (name-table nameID 6); prefers the Macintosh (ASCII) record. */
        private fun postScriptNameOf(ttf: TrueTypeFont): String? {
            val t = ttf.rawTable("name") ?: return null
            if (t.size < 6) return null
            fun u16(o: Int) = ((t[o].toInt() and 0xFF) shl 8) or (t[o + 1].toInt() and 0xFF)
            val count = u16(2)
            val storage = u16(4)
            var fallback: String? = null
            for (k in 0 until count) {
                val r = 6 + k * 12
                if (r + 12 > t.size) break
                if (u16(r + 6) != 6) continue            // nameID 6 = PostScript name
                val len = u16(r + 8)
                val start = storage + u16(r + 10)
                if (len <= 0 || start < 0 || start + len > t.size) continue
                val s = when (u16(r)) {                   // platformID
                    1 -> buildString {                    // Macintosh: single-byte ASCII
                        for (i in 0 until len) append((t[start + i].toInt() and 0xFF).toChar())
                    }
                    0, 3 -> buildString {                 // Unicode / Windows: UTF-16BE
                        var i = 0
                        while (i + 1 < len) {
                            append((((t[start + i].toInt() and 0xFF) shl 8) or (t[start + i + 1].toInt() and 0xFF)).toChar())
                            i += 2
                        }
                    }
                    else -> continue
                }
                if (u16(r) == 1) return s                 // Mac record is simplest, so use it
                fallback = s
            }
            return fallback
        }

        /** Keep only bytes legal in a PDF name token (PostScript names are ASCII). */
        private fun sanitizeName(raw: String): String = buildString {
            for (c in raw) if (c.code in 0x21..0x7E && c !in "()<>[]{}/%#") append(c)
        }.take(63)
    }
}

/**
 * Accumulates the glyphs a document actually shows from one [EmbeddedFont], so
 * the embedder emits `/W` widths and a `/ToUnicode` map only for glyphs in use.
 */
internal class EmbeddedFontUsage {
    val usedGids = HashSet<Int>()

    /**
     * The first text seen for each gid, which drives the `/ToUnicode` map: one character, or
     * every character of a cluster that a shaped glyph stands for, such as a ligature (#945).
     * Glyph 0, the box of a character that the font lacks, stands for many and is not in it (#1091).
     */
    val gidToUnicode = HashMap<Int, String>()

    /** The glyphs that were first drawn for no text of their own. They stay so in the map, for the runs already drawn (#1409). */
    private val textless = HashSet<Int>()

    /** The text that a reader takes [gid] for by the map, empty for a glyph without one of its own, or null when it was not drawn yet. */
    fun textOf(gid: Int): String? = gidToUnicode[gid] ?: if (gid in textless) "" else null

    fun record(gid: Int, codePoint: Int) {
        if (codePoint > 0) record(gid, codePointString(codePoint)) else usedGids.add(gid)
    }

    /** [gid] drawn for [text]; an empty [text] is a later glyph of a cluster and maps to nothing. */
    fun record(gid: Int, text: String) {
        usedGids.add(gid)
        if (gid == 0 || text == "\u0000" || textOf(gid) != null) return
        if (text.isEmpty()) textless += gid else gidToUnicode[gid] = text
    }

    /**
     * The `/ToUnicode` text of every glyph drawn. A glyph that never starts a cluster has the empty
     * text: PDF/UA-1, 7.21.7 wants an entry for each glyph, and the first glyph gives the text of the
     * whole cluster (#1112).
     */
    fun texts(): Map<Int, String> = usedGids.filter { it != 0 }.associateWith { gidToUnicode[it].orEmpty() }

    fun codePointString(cp: Int): String =
        if (cp < 0x10000) cp.toChar().toString()
        else charArrayOf((0xD800 + ((cp - 0x10000) ushr 10)).toChar(), (0xDC00 + ((cp - 0x10000) and 0x3FF)).toChar()).concatToString()
}

/** Per-builder binding of an [EmbeddedFont] to its `/Resources` name and usage sink. */
internal class EmbeddedBinding(
    val resourceName: String,
    val font: EmbeddedFont,
    val usage: EmbeddedFontUsage,
)
