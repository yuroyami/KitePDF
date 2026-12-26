package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.arrayAt
import io.github.yuroyami.kitepdf.core.parser.intAt
import io.github.yuroyami.kitepdf.core.parser.nameAt
import io.github.yuroyami.kitecanvas.vector.KitePath
import kotlin.math.roundToInt

/**
 * A resolved PDF font.
 *
 * The font knows how to:
 *   - [decode] show-text bytes into unicode (text extraction).
 *   - [layoutBytes] walk show-text bytes into a sequence of [TextGlyph]s,
 *     each tagged with its outline (if any), advance, and decoded text.
 *
 * Simple fonts (Type 1, TrueType, Type1C, Type 3) consume one byte per glyph.
 * Type 0 composite fonts (CIDFontType0/2 under a Type 0 parent) consume one
 * code unit per glyph: typically 2 bytes via the Identity-H CMap, sometimes
 * variable. [layoutBytes] is the unified iterator everything downstream uses.
 *
 * Embedded outlines are pulled from whichever of these is present:
 *   - `/FontFile`     → Type 1 (PostScript)
 *   - `/FontFile2`    → TrueType
 *   - `/FontFile3`    → CFF (Type1C or CIDFontType0C)
 *
 * Order tried matches what real fonts actually carry; falls back to the host
 * system font (via [baseFont]) when no outlines are available.
 */
public class PdfFont private constructor(
    public val baseFont: String,
    public val subtype: String,
    /** /Differences-aware glyph-name table for byte codes 0..255 (simple fonts). */
    private val glyphNameForByte: Array<String?>,
    /** The text of each byte's glyph name, such as the three letters of `f_f_i`, or null when it has none. */
    private val textForByte: Array<String?>,
    /** /ToUnicode CMap on this font dict, if any. */
    private val toUnicode: CMap?,
    /** /Widths-derived per-byte widths (simple fonts), 1/1000 em. */
    private val simpleWidths: DoubleArray,
    /**
     * Presence flag paralleling [simpleWidths]: true when a width is DEFINED for
     * this code (from /Widths or standard-14 metrics), even if that width is 0.
     * Distinguishes a real 0 (combining marks) from "absent → use fallback".
     */
    private val hasSimpleWidth: BooleanArray,
    private val defaultWidth: Double,
    /** Embedded TrueType (/FontFile2): for simple TrueType subtypes. */
    private val embeddedTtf: TrueTypeFont?,
    /** Embedded CFF (/FontFile3): for simple Type1C subtypes. */
    private val embeddedCff: CffFont?,
    /** Embedded Type 1 (/FontFile): for simple Type1 subtypes. */
    private val embeddedType1: Type1Font?,
    /** Type 0 composite descendant chain (CIDFontType0/2 under a Type0 parent). */
    private val composite: CompositeFont?,
    /** The bundled program of a standard 14 font that the file names and does not embed. */
    private val builtinCff: CffFont? = null,
    /** The `/Flags` of the font descriptor (ISO 32000-1, 9.8.2), or 0 without one. */
    private val flags: Int = 0,
    /** The names of [glyphNameForByte] that the `/Encoding` of an embedded TrueType font gives, without the assumed ones. */
    private val givenNameForByte: Array<String?>? = null,
) {

    public val isComposite: Boolean get() = composite != null

    /**
     * An estimate of the memory that this font holds, in bytes: twice its embedded program, for
     * the program and the outlines parsed from it, the glyph names of a CFF program, the
     * ToUnicode CMap, and for a composite font its CID maps, widths and CMaps (#711). A cache of
     * fonts stays within its budget by this number. A bundled standard 14 program is shared by
     * every document, so it does not count.
     */
    public val retainedBytes: Long
        get() {
            val cff = embeddedCff ?: composite?.cff
            val program = embeddedTtf?.programBytes ?: embeddedCff?.programBytes ?: embeddedType1?.programBytes
                ?: composite?.let { it.ttf?.programBytes ?: it.cff?.programBytes } ?: 0
            val tables = composite?.tableBytes ?: (toUnicode?.retainedBytes ?: 0)
            return TABLE_BYTES + 2L * program + (cff?.glyphTableBytes ?: 0) + tables
        }

    public val hasEmbeddedOutlines: Boolean
        get() = embeddedTtf != null || embeddedCff != null || embeddedType1 != null ||
            composite?.let { it.ttf != null || it.cff != null } == true

    /**
     * True when the glyphs of this font have outlines: from the program the file embeds,
     * or, for a standard 14 font that the file does not embed, from the metric-compatible
     * program that KitePDF bundles (ISO 32000-1, 9.6.2.2). False when a canvas has to stand
     * a host typeface in for the font, as [fontSpec] describes.
     */
    public val hasOutlines: Boolean get() = hasEmbeddedOutlines || builtinCff != null

    /**
     * The units per em of this font's outlines, or null without embedded outlines. A
     * TrueType font reports its own. CFF and Type 1 outlines are already mapped through
     * the program's `FontMatrix` into glyph space, where an em is 1000 units
     * (ISO 32000-1, 9.2.4), so they report 1000.
     */
    public val unitsPerEm: Int?
        get() = embeddedTtf?.unitsPerEm
            ?: composite?.ttf?.unitsPerEm
            ?: (embeddedCff ?: embeddedType1 ?: composite?.cff ?: builtinCff)?.let { 1000 }

    /**
     * Platform-neutral substitute-font descriptor, derived from [baseFont], the
     * font descriptor's Serif flag and a CIDFont's character collection, for
     * canvases that render non-embedded fonts through a host typeface.
     * Centralises the family/style choice the render backends used to each make
     * inline.
     */
    public val fontSpec: FontSpec
        get() = FontSpec(
            family = when {
                baseFont.startsWith("Times") -> KiteFontFamily.Serif
                baseFont.startsWith("Courier") -> KiteFontFamily.Monospace
                CJK_SERIF.any { it in baseFont } -> KiteFontFamily.Serif
                // ISO 32000-1, 9.8.2, Table 123: the Serif flag, which MuPDF also reads to pick its substitute (#472).
                (flags and FLAG_SERIF) != 0 -> KiteFontFamily.Serif
                else -> KiteFontFamily.SansSerif
            },
            bold = "Bold" in baseFont,
            italic = "Italic" in baseFont || "Oblique" in baseFont,
            name = baseFont,
            // The collection picks a face that draws its own Han forms (ISO 32000-1, 9.7.3, #472).
            language = FontSpec.languageOfOrdering(composite?.ordering),
        )

    /* ─── Decoding + layout ──────────────────────────────────────────────── */

    /** Decode show-text bytes (from a `Tj` / `TJ` operand) to unicode text. */
    public fun decode(bytes: ByteArray): String {
        composite?.let { return it.decode(bytes) }
        // A simple font has one-byte codes, whatever codespace its ToUnicode declares (ISO 32000-1, 9.6.1, #466).
        return buildString(bytes.size) { for (b in bytes) append(decodeSingle(b.toInt() and 0xFF)) }
    }

    /**
     * Walk [bytes] one glyph at a time, dispatching to the right code-unit
     * width (1 for simple fonts, usually 2 for Identity-H composites).
     */
    public fun layoutBytes(bytes: ByteArray, resolveOutlines: Boolean = true): List<TextGlyph> {
        composite?.let { return layoutComposite(it, bytes, resolveOutlines) }
        return layoutSimple(bytes, resolveOutlines)
    }

    private fun layoutSimple(bytes: ByteArray, resolveOutlines: Boolean): List<TextGlyph> {
        val out = ArrayList<TextGlyph>(bytes.size)
        for ((offset, byteVal) in bytes.withIndex()) {
            val code = byteVal.toInt() and 0xFF
            val gid = simpleGid(code)
            val outline = if (resolveOutlines) simpleOutline(code) else null
            val width = simpleWidth(code, gid)
            val text = decodeSingle(code)
            out.add(TextGlyph(
                byteOffset = offset, byteCount = 1, gid = gid,
                text = text, advanceWidth = width, outline = outline,
                isWordSpace = code == 0x20,
            ))
        }
        return out
    }

    private fun layoutComposite(c: CompositeFont, bytes: ByteArray, resolveOutlines: Boolean): List<TextGlyph> {
        val out = ArrayList<TextGlyph>(bytes.size / 2 + 1)
        for (unit in c.codeUnits(bytes)) {
            val outline = if (resolveOutlines) c.outline(unit.cid) else null
            val gid = c.gidFor(unit.cid)
            val width = c.widthOf(unit.cid)
            // A font without outlines draws this text with a system font (#309).
            val text = c.textOf(bytes, unit.byteOffset, unit.byteCount, unit.cid)
            out.add(TextGlyph(
                byteOffset = unit.byteOffset, byteCount = unit.byteCount, gid = gid,
                text = text, advanceWidth = width, outline = outline,
                // ISO 32000-1 §9.3.3: word spacing (Tw) applies ONLY to a
                // SINGLE-byte code equal to 32, never to a 2-byte CID 0x20.
                isWordSpace = unit.byteCount == 1 && (bytes[unit.byteOffset].toInt() and 0xFF) == 0x20,
            ))
        }
        return out
    }

    /**
     * Invoke [action] once per glyph with its advance width (1/1000 em) and
     * word-space flag, WITHOUT resolving any glyph outline or allocating a
     * [TextGlyph] list. The fast path for advance/measurement (text positioning,
     * width sums) where glyph shapes aren't needed. The renderer's advance
     * calculation, text extraction, and redaction layout all use it.
     */
    public fun forEachGlyphAdvance(bytes: ByteArray, action: (advanceWidth: Double, isWordSpace: Boolean) -> Unit) {
        composite?.let { c ->
            var offset = 0
            while (offset < bytes.size) {
                val unit = c.nextCodeUnit(bytes, offset) ?: break
                val cid = unit.first
                val consumed = unit.second
                // Tw applies ONLY to single-byte code 32 (ISO 32000-1 §9.3.3).
                val isWordSpace = consumed == 1 && (bytes[offset].toInt() and 0xFF) == 0x20
                action(c.widthOf(cid), isWordSpace)
                offset += consumed
            }
            return
        }
        for (b in bytes) {
            val code = b.toInt() and 0xFF
            action(simpleWidth(code, simpleGid(code)), code == 0x20)
        }
    }

    /**
     * True when this font writes top to bottom: a Type 0 font whose CMap has writing
     * mode 1, such as `Identity-V` (ISO 32000-1, 9.7.4.3 and 9.7.5.3). Each glyph then
     * moves the pen down by its [verticalMetrics], not right by its width.
     */
    public val isVertical: Boolean get() = composite?.vertical == true

    /**
     * The vertical metrics of each glyph in [bytes], in the order [layoutBytes] lays
     * them out, or null when this font is not [isVertical]. ISO 32000-1, 9.7.4.3 reads
     * them from the CIDFont's `/W2` array, else from `/DW2`, whose default is
     * `[880 -1000]`.
     */
    public fun verticalMetrics(bytes: ByteArray): List<PdfVerticalMetrics>? {
        val c = composite?.takeIf { it.vertical } ?: return null
        return c.codeUnits(bytes).map { c.verticalMetricsOf(it.cid) }.toList()
    }

    /* ─── Width-only fast paths (kept for callers that already had byte codes) ─── */

    /**
     * Width (1/1000 em) for a single byte code in a simple font, without its decimals. Composite use
     * [layoutBytes]. [forEachGlyphAdvance] and [layoutBytes] give the width as the file has it (#1282).
     */
    public fun widthOf(byteCode: Int): Int {
        val code = byteCode and 0xFF
        // A DEFINED width wins even when it is exactly 0 (e.g. combining marks);
        // only a truly absent entry falls back to /MissingWidth (defaultWidth).
        // A code with none takes the embedded program's advance before /MissingWidth (#916).
        return (if (hasSimpleWidth[code]) simpleWidths[code] else if (composite == null) simpleWidth(code, simpleGid(code)) else defaultWidth).toInt()
    }

    /** True iff the underlying embedded font has its own advance metrics. */
    public fun embeddedAdvanceWidth(byteCode: Int): Int? =
        embeddedTtf?.advanceWidth(simpleGid(byteCode))

    /**
     * Per-byte outline lookup. Kept for backward compat with callers that
     * pre-date the [layoutBytes] iterator; [layoutBytes] is the right path
     * for any new code so composite Type 0 fonts work correctly.
     */
    public fun outlineForByte(code: Int): KitePath? = simpleOutline(code)

    /**
     * Glyph id for a single byte code in a simple font. Returns 0 for
     * composite fonts (their glyph IDs come from CIDs, not byte codes).
     */
    public fun glyphIdForByte(byteCode: Int): Int = simpleGid(byteCode)

    /* ─── Simple-font helpers (Type 1 / TrueType / Type1C subtypes) ──────── */

    private val gidCache = HashMap<Int, Int>()

    /** Guards [gidCache]: a document shares one font between the threads that render its pages (#383). */
    private val gidLock = KiteLock()

    private fun simpleGid(code: Int): Int {
        if (composite != null) return 0
        gidLock.withLock { gidCache[code] }?.let { return it }
        val gid = when {
            embeddedTtf != null -> {
                val ttf = embeddedTtf
                val cmap = ttf.cmap
                // The order of ISO 32000-1, 9.6.6.4, then guesses for subset fonts, as in MuPDF: the
                // glyph name through a Unicode or a (1,0) subtable, the raw code in a (3,0) one, the name
                // in `post`, the raw code in any subtable, and last the code as the glyph number, which
                // some subset fonts rely on.
                val symbolic = (flags and FLAG_SYMBOLIC) != 0 && (flags and FLAG_NONSYMBOLIC) == 0
                val name = glyphNameForByte[code and 0xFF]
                // A symbolic font whose dictionary names no glyph looks its codes up in the (3,0) or
                // the (1,0) subtable, whatever a Unicode one says (#1136). Many files set the flag on a
                // font that has an /Encoding, and mean the names, as Poppler reads them. But the codes of
                // a (3,0) subtable that has no Unicode one beside it are all that such a font says.
                var g = if (symbolic && (cmap.isSymbol || glyphNameForByte.all { it == null })) cmap.glyphIdForSymbol(code) else 0
                // A (1,0) subtable is keyed by Mac OS Roman codes: a nonsymbolic font maps the
                // code's glyph name to its Mac code first (#677), also when it has a (3,0) one (#1406).
                if (g == 0 && !symbolic && (cmap.isMacRoman || cmap.isSymbol)) g = name?.let { macRomanCodeOf(it) }?.let(cmap::glyphIdForMacRoman) ?: 0
                if (g == 0) g = when {
                    cmap.isMacRoman && !symbolic -> 0
                    // The glyph of the raw code is a guess, so a name that has no Unicode value asks `post` first.
                    name != null && textForByte[code and 0xFF]?.let(::singleCodePoint) == null -> 0
                    else -> ttf.glyphIdForCodePoint(resolveByteToUnicode(code))
                }
                if (g == 0 && cmap.isSymbol) g = cmap.glyphIdForSymbol(code)
                // A name that the cmap does not find may be in the `post` table (#1140). An encoding that the
                // font leaves out is only assumed, and counts where no subtable says better (#1406).
                val named = givenNameForByte?.get(code and 0xFF) ?: if (cmap.isEmpty) name ?: Encodings.standardEncoding[code and 0xFF] else null
                if (g == 0 && named != null && named != ".notdef") g = ttf.glyphIdForPostName(named)
                if (g == 0) g = ttf.glyphIdForCodePoint(code and 0xFF)
                if (g == 0) g = ttf.glyphIdForCodePoint(0xF000 or (code and 0xFF))
                if (g == 0 && (code and 0xFF) in 1 until ttf.numGlyphs) g = code and 0xFF
                g
            }
            else -> (embeddedCff ?: builtinCff)?.let { cff ->
                val gn = glyphNameForByte[code and 0xFF]
                val byName = gn?.let { cff.glyphIdForName(it) } ?: -1
                if (byName >= 0) byName else cff.glyphIdForCodePoint(resolveByteToUnicode(code)).coerceAtLeast(0)
            } ?: 0
        }
        gidLock.withLock { gidCache[code] = gid }
        return gid
    }

    private fun simpleOutline(code: Int): KitePath? {
        if (composite != null) return null
        embeddedTtf?.let { ttf -> return ttf.outlinePath(simpleGid(code)) }
        (embeddedCff ?: builtinCff)?.let { cff -> return cff.glyphSpaceOutline(simpleGid(code)) }
        embeddedType1?.let { t1 ->
            val gn = glyphNameForByte[code and 0xFF] ?: return null
            return t1.outlineForGlyphName(gn) ?: t1.outlineForByte(code)
        }
        return null
    }

    private fun simpleWidth(code: Int, gid: Int): Double {
        // ISO 32000-1 §9.6.2.1 / MuPDF: the font dictionary's /Widths array is
        // AUTHORITATIVE. A width defined there (or by standard-14 metrics) wins
        // over the embedded font's own advance. The embedded hmtx/CFF advance is
        // consulted ONLY as a fallback for codes with no dictionary width.
        val c = code and 0xFF
        if (hasSimpleWidth[c]) return simpleWidths[c]
        embeddedTtf?.let { ttf ->
            val w = ttf.advanceWidth(gid)
            if (w > 0) return scaleToEm(w, ttf.unitsPerEm).toDouble()
        }
        // A CFF or Type 1 program gives the advance its charstring sets (#916).
        embeddedCff?.glyphSpaceAdvance(gid)?.let { if (it > 0.0) return it.roundToInt().toDouble() }
        embeddedType1?.let { t1 ->
            glyphNameForByte[c]?.let { t1.advanceForGlyphName(it) }?.let { if (it > 0.0) return it.roundToInt().toDouble() }
        }
        return defaultWidth
    }

    private fun scaleToEm(advance: Int, upm: Int): Int {
        if (upm == 1000) return advance
        return (advance.toDouble() * 1000.0 / upm).toInt()
    }

    private fun resolveByteToUnicode(code: Int): Int {
        // A name of several letters is no one character of a cmap.
        return textForByte[code and 0xFF]?.let(::singleCodePoint) ?: (code and 0xFF)
    }

    private fun decodeSingle(code: Int): String =
        toUnicode?.textFor(code and 0xFF) ?: textForByte[code and 0xFF] ?: (code and 0xFF).toChar().toString()

    public companion object {

        /** The share of [retainedBytes] for the fixed tables of a font: its byte encoding and simple widths. */
        private const val TABLE_BYTES = 16L * 1024

        /**
         * Name parts of CJK fonts in a serif style, such as MS-Mincho, PMingLiU, STSong, SimSun and Batang,
         * and the Japanese Mincho faces HiraMinProN-W3, Ryumin-Light and KozMinPro-Regular.
         */
        private val CJK_SERIF = listOf("Mincho", "Ming", "Song", "SimSun", "Batang", "Myungjo", "HiraMin", "Ryumin", "KozMin")

        /**
         * Build a [PdfFont] from one resource entry. [refs] resolves indirect
         * references inside font / encoding / ToUnicode / descendant dicts.
         */
        public fun from(fontObj: Any, refs: IndirectResolver): PdfFont {
            val dict: PdfDictionary = when (fontObj) {
                is PdfDictionary -> fontObj
                is PdfReference -> refs.resolve(fontObj) as? PdfDictionary ?: return fallback()
                else -> return fallback()
            }

            val subtype = dict.nameAt("Subtype", refs) ?: "Type1"
            val rawName = dict.nameAt("BaseFont", refs) ?: dict.nameAt("Name", refs) ?: "Helvetica"
            val baseFont = stripSubsetTag(rawName)

            // Type 0 composite fonts get their own pipeline (Identity-H + descendants).
            if (subtype == "Type0") {
                val comp = CompositeFont.from(dict, refs) ?: return fallback()
                return PdfFont(
                    baseFont, subtype,
                    glyphNameForByte = Array(256) { null },
                    textForByte = Array(256) { null },
                    toUnicode = null,
                    simpleWidths = DoubleArray(256),
                    hasSimpleWidth = BooleanArray(256),
                    defaultWidth = 1000.0,
                    embeddedTtf = null, embeddedCff = null, embeddedType1 = null,
                    composite = comp,
                    flags = comp.flags,
                )
            }

            // Simple-font pipeline (Type 1 / TrueType / Type1C / Type 3).
            val descriptor = dict["FontDescriptor"]?.resolve(refs) as? PdfDictionary
            val flags = descriptor?.intAt("Flags", refs)?.toInt() ?: 0

            // /FontFile3 holds a bare CFF program or, since PDF 1.6, a whole OpenType font.
            val fontFile2 = descriptor?.let { loadEmbeddedTtf(it, refs) }
            val fontFile3 = if (fontFile2 == null) descriptor?.let { loadFontFile3(it, refs) } else null
            val embeddedTtf = fontFile2 ?: fontFile3?.let { FontFile3.trueType(it) }
            val embeddedCff = if (embeddedTtf == null) fontFile3?.let { FontFile3.cff(it) } else null
            val embeddedType1 = if (embeddedTtf == null && embeddedCff == null)
                descriptor?.let { loadEmbeddedType1(it, refs) } else null

            // An embedded program's own encoding is the base when the font names none (ISO 32000-1,
            // Tables 111 and 114, #469). A standard 14 font that is not embedded keeps the default.
            val builtIn = embeddedCff?.builtInEncoding ?: embeddedType1?.builtInEncoding
            val nameTable = resolveEncoding(dict, refs, default = builtIn ?: defaultEncodingFor(baseFont, subtype, flags))
            // ZapfDingbats names its glyphs a1 to a206, which only its own list maps (#305).
            val dingbats = Standard14Widths.canonicalName(baseFont) == "ZapfDingbats"
            val textTable = Array(256) { i ->
                nameTable[i]?.let { name -> (if (dingbats) ZapfDingbatsGlyphList.unicodeFor(name)?.let(::codePointText) else null) ?: GlyphList.textFor(name) }
            }
            val toUnicode = loadToUnicode(dict, refs)
            val wt = resolveWidths(dict, baseFont, nameTable, refs)

            // A standard 14 font that the file does not embed draws from the bundled program
            // (ISO 32000-1, 9.6.2.2). A Type 3 font draws from its own glyph procedures.
            val builtinCff = if (subtype != "Type3" && embeddedTtf == null && embeddedCff == null && embeddedType1 == null)
                Standard14Fonts.program(baseFont) else null

            return PdfFont(
                baseFont, subtype, nameTable, textTable, toUnicode,
                wt.widths, wt.present, wt.missingWidth,
                embeddedTtf, embeddedCff, embeddedType1, composite = null, builtinCff = builtinCff, flags = flags,
                givenNameForByte = if (embeddedTtf == null) null else resolveEncoding(dict, refs, default = arrayOfNulls(256)),
            )
        }

        /* ─── Embedded outline loaders ───────────────────────────────────── */

        private fun loadEmbeddedTtf(descriptor: PdfDictionary, refs: IndirectResolver): TrueTypeFont? {
            val stream = (descriptor["FontFile2"]?.resolve(refs) as? PdfStream) ?: return null
            return runCatching { TrueTypeFont.parse(FilterChain.decode(stream)) }.getOrNull()
        }

        /** The decoded `/FontFile3` stream, or null. [FontFile3] reads what it holds. */
        private fun loadFontFile3(descriptor: PdfDictionary, refs: IndirectResolver): ByteArray? {
            val stream = (descriptor["FontFile3"]?.resolve(refs) as? PdfStream) ?: return null
            return runCatching { FilterChain.decode(stream) }.getOrNull()
        }

        private fun loadEmbeddedType1(descriptor: PdfDictionary, refs: IndirectResolver): Type1Font? {
            val stream = (descriptor["FontFile"]?.resolve(refs) as? PdfStream) ?: return null
            // The lengths are hints: the parse finds the eexec token itself (#672).
            val length1 = stream.dict.intAt("Length1", refs)?.toInt() ?: 0
            val length2 = stream.dict.intAt("Length2", refs)?.toInt() ?: 0
            // A program that yields no charstring is no program, so a host face stands in for it in
            // every render mode, not only in a canvas that falls back for filled text.
            return runCatching {
                Type1Font.parse(FilterChain.decode(stream), length1, length2)
            }.getOrNull()?.takeIf { it.hasCharStrings }
        }

        /* ─── /Encoding + /Differences ───────────────────────────────────── */

        /** /Flags bit 2 (value 2): a serif font (ISO 32000-1, 9.8.2, Table 123). */
        private const val FLAG_SERIF = 1 shl 1
        /** /Flags bit 3 (value 4): symbolic font (ISO 32000-1 Table 121). */
        private const val FLAG_SYMBOLIC = 1 shl 2
        /** /Flags bit 6 (value 32): non-symbolic. */
        private const val FLAG_NONSYMBOLIC = 1 shl 5

        /** Glyph name to its code in Mac OS Roman, for a (1,0) cmap subtable (ISO 32000-1, Annex D; #677). */
        private val MAC_ROMAN_CODES: Map<String, Int> by lazy {
            HashMap<String, Int>().also { m -> Encodings.macRomanEncoding.forEachIndexed { code, name -> if (name != null) m.getOrPut(name) { code } } }
        }

        private fun macRomanCodeOf(glyphName: String): Int? = MAC_ROMAN_CODES[glyphName]

        private fun resolveEncoding(
            dict: PdfDictionary,
            refs: IndirectResolver,
            /** What stands where the file names no base: the encoding of the embedded program, or an assumed one. */
            default: Array<String?>,
        ): Array<String?> {
            val raw = dict["Encoding"]?.resolve(refs)
            return when {
                raw is PdfName -> namedEncoding(raw.value) ?: default
                raw is PdfDictionary -> {
                    val baseArr = raw.nameAt("BaseEncoding", refs)?.let(::namedEncoding) ?: default
                    applyDifferences(baseArr.copyOf(), raw.arrayAt("Differences", refs))
                }
                else -> default
            }
        }

        private fun namedEncoding(name: String): Array<String?>? = when (name) {
            "WinAnsiEncoding" -> Encodings.winAnsiEncoding
            "MacRomanEncoding" -> Encodings.macRomanEncoding
            "StandardEncoding" -> Encodings.standardEncoding
            "MacExpertEncoding" -> Encodings.macExpertEncoding
            else -> null
        }

        /**
         * Default byte→glyph-name table when /Encoding is absent or unnamed.
         *
         * - Symbol / ZapfDingbats: their built-in Adobe encoding vectors (so the
         *   standard-14 metrics and glyph names resolve instead of collapsing to
         *   500-wide, name-less glyphs).
         * - Symbolic TrueType (ISO 32000-1 §9.6.6.4): NO standard encoding is
         *   imposed. The embedded font's own cmap ((3,0)/(1,0)) drives glyph
         *   selection, so we return an all-null table and let [simpleGid] fall
         *   through to the raw-code / 0xF000 cmap paths.
         * - Everything else: StandardEncoding.
         */
        private fun defaultEncodingFor(baseFont: String, subtype: String, flags: Int): Array<String?> = when {
            baseFont == "Symbol" -> symbolEncoding
            baseFont == "ZapfDingbats" -> zapfDingbatsEncoding
            subtype == "TrueType" &&
                (flags and FLAG_SYMBOLIC) != 0 && (flags and FLAG_NONSYMBOLIC) == 0 ->
                Array(256) { null }
            else -> Encodings.standardEncoding
        }

        /**
         * Build a code→glyph-name table from a whitespace-separated
         * "code=name" spec (octal-free, decimal codes). Codes not listed are null.
         */
        private fun encodingFromSpec(spec: String): Array<String?> {
            val out = arrayOfNulls<String>(256)
            for (tok in spec.trim().split(Regex("[ \\t\\n\\u000B\\u000C\\r]+"))) {
                if (tok.isEmpty()) continue
                val eq = tok.indexOf('=')
                if (eq <= 0) continue
                val code = tok.substring(0, eq).toIntOrNull() ?: continue
                if (code in 0..255) out[code] = tok.substring(eq + 1)
            }
            return out
        }

        /** Adobe Symbol built-in encoding (AFM StartCharMetrics ordering). */
        private val symbolEncoding: Array<String?> by lazy {
            encodingFromSpec(
                "32=space 33=exclam 34=universal 35=numbersign 36=existential 37=percent " +
                "38=ampersand 39=suchthat 40=parenleft 41=parenright 42=asteriskmath 43=plus " +
                "44=comma 45=minus 46=period 47=slash 48=zero 49=one 50=two 51=three 52=four " +
                "53=five 54=six 55=seven 56=eight 57=nine 58=colon 59=semicolon 60=less 61=equal " +
                "62=greater 63=question 64=congruent 65=Alpha 66=Beta 67=Chi 68=Delta 69=Epsilon " +
                "70=Phi 71=Gamma 72=Eta 73=Iota 74=theta1 75=Kappa 76=Lambda 77=Mu 78=Nu 79=Omicron " +
                "80=Pi 81=Theta 82=Rho 83=Sigma 84=Tau 85=Upsilon 86=sigma1 87=Omega 88=Xi 89=Psi " +
                "90=Zeta 91=bracketleft 92=therefore 93=bracketright 94=perpendicular 95=underscore " +
                "96=radicalex 97=alpha 98=beta 99=chi 100=delta 101=epsilon 102=phi 103=gamma 104=eta " +
                "105=iota 106=phi1 107=kappa 108=lambda 109=mu 110=nu 111=omicron 112=pi 113=theta " +
                "114=rho 115=sigma 116=tau 117=upsilon 118=omega1 119=omega 120=xi 121=psi 122=zeta " +
                "123=braceleft 124=bar 125=braceright 126=similar 160=Euro 161=Upsilon1 162=minute " +
                "163=lessequal 164=fraction 165=infinity 166=florin 167=club 168=diamond 169=heart " +
                "170=spade 171=arrowboth 172=arrowleft 173=arrowup 174=arrowright 175=arrowdown " +
                "176=degree 177=plusminus 178=second 179=greaterequal 180=multiply 181=proportional " +
                "182=partialdiff 183=bullet 184=divide 185=notequal 186=equivalence 187=approxequal " +
                "188=ellipsis 189=arrowvertex 190=arrowhorizex 191=carriagereturn 192=aleph " +
                "193=Ifraktur 194=Rfraktur 195=weierstrass 196=circlemultiply 197=circleplus " +
                "198=emptyset 199=intersection 200=union 201=propersuperset 202=reflexsuperset " +
                "203=notsubset 204=propersubset 205=reflexsubset 206=element 207=notelement 208=angle " +
                "209=gradient 210=registerserif 211=copyrightserif 212=trademarkserif 213=product " +
                "214=radical 215=dotmath 216=logicalnot 217=logicaland 218=logicalor 219=arrowdblboth " +
                "220=arrowdblleft 221=arrowdblup 222=arrowdblright 223=arrowdbldown 224=lozenge " +
                "225=angleleft 226=registersans 227=copyrightsans 228=trademarksans 229=summation " +
                "230=parenlefttp 231=parenleftex 232=parenleftbt 233=bracketlefttp 234=bracketleftex " +
                "235=bracketleftbt 236=bracelefttp 237=braceleftmid 238=braceleftbt 239=braceex " +
                "241=angleright 242=integral 243=integraltp 244=integralex 245=integralbt " +
                "246=parenrighttp 247=parenrightex 248=parenrightbt 249=bracketrighttp " +
                "250=bracketrightex 251=bracketrightbt 252=bracerighttp 253=bracerightmid " +
                "254=bracerightbt",
            )
        }

        /** Adobe ZapfDingbats built-in encoding. */
        private val zapfDingbatsEncoding: Array<String?> by lazy {
            val sb = StringBuilder("32=space ")
            // Codes 33..126 map to a1..a94 with a couple of gaps folded into the
            // AFM ordering; use the canonical ZapfDingbats vector.
            val low = intArrayOf(
                1, 2, 202, 3, 4, 5, 119, 118, 117, 11, 12, 13, 14, 15, 16, 105, 17, 18, 19, 20, 21, 22,
                23, 24, 25, 26, 27, 28, 6, 7, 8, 9, 10, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40,
                41, 42, 43, 44, 45, 46, 47, 48, 49, 50, 51, 52, 53, 54, 55, 56, 57, 58, 59, 60, 61, 62,
                63, 64, 65, 66, 67, 68, 69, 70, 71, 72, 73, 74, 203, 75, 204, 76, 77, 78, 79, 81, 82, 83,
                84, 97, 98, 99, 100,
            )
            for ((i, n) in low.withIndex()) sb.append("${33 + i}=a$n ")
            // Codes 128 to 141 hold the bracket ornaments, and codes 161 to 254 the rest, with 240
            // unused (ISO 32000-1, Annex D.6, and the Dingbats AFM, #304).
            val high = intArrayOf(
                89, 90, 93, 94, 91, 92, 205, 85, 206, 86, 87, 88, 95, 96, 101, 102, 103, 104, 106, 107,
                108, 112, 111, 110, 109, 120, 121, 122, 123, 124, 125, 126, 127, 128, 129, 130, 131, 132,
                133, 134, 135, 136, 137, 138, 139, 140, 141, 142, 143, 144, 145, 146, 147, 148, 149, 150,
                151, 152, 153, 154, 155, 156, 157, 158, 159, 160, 161, 163, 164, 196, 165, 192, 166, 167,
                168, 169, 170, 171, 172, 173, 162, 174, 175, 176, 177, 178, 179, 193, 180, 199, 181, 200,
                182, 201, 183, 184, 197, 185, 194, 198, 186, 195, 187, 188, 189, 190, 191,
            )
            for (i in 0 until 14) sb.append("${128 + i}=a${high[i]} ")
            var code = 161
            for (i in 14 until high.size) {
                if (code == 240) code++
                sb.append("${code++}=a${high[i]} ")
            }
            encodingFromSpec(sb.toString())
        }

        private fun applyDifferences(table: Array<String?>, diffs: PdfArray?): Array<String?> {
            if (diffs == null) return table
            var code = 0
            for (item in diffs) {
                when (item) {
                    is PdfInt, is PdfReal -> item.asLongOrNull()?.let { code = it.toInt() }
                    is PdfName -> {
                        if (code in 0..255) table[code] = item.value
                        code++
                    }
                    else -> { /* ignore */ }
                }
            }
            return table
        }

        private fun loadToUnicode(dict: PdfDictionary, refs: IndirectResolver): CMap? {
            val ref = dict["ToUnicode"] ?: return null
            val resolved = ref.resolve(refs) as? PdfStream ?: return null
            return runCatching { CMap.parse(FilterChain.decode(resolved)) }.getOrNull()
        }

        private fun resolveWidths(
            dict: PdfDictionary,
            baseFont: String,
            nameTable: Array<String?>,
            refs: IndirectResolver,
        ): WidthTable {
            val widths = DoubleArray(256)
            val present = BooleanArray(256)
            val arr = dict.arrayAt("Widths", refs) // /Widths is often an indirect reference
            // Table 111 requires /FirstChar, but a writer may leave it out: with /Widths present it
            // reads as 0, as Poppler reads it, so the widths are kept (#657).
            val firstChar = dict.intAt("FirstChar", refs)?.toInt() ?: if (arr != null) 0 else -1
            // Standard-14 metrics seed the table (a real, defined width) for the
            // built-in fonts; these count as "present" so we don't fall back. With
            // no /Widths, a Windows core-font name borrows the metrics of the
            // Standard 14 face it stands for, as other readers do (#120).
            val metricsName = if (arr == null) Standard14Widths.canonicalName(baseFont) else baseFont
            for (i in 0..255) {
                val gn = nameTable[i] ?: continue
                val w = Standard14Widths.widthOf(metricsName, gn) ?: continue
                widths[i] = w.toDouble()
                present[i] = true
            }
            if (firstChar in 0..255 && arr != null) {
                for ((idx, w) in arr.withIndex()) {
                    val code = firstChar + idx
                    if (code !in 0..255) break
                    // A width present in /Widths is authoritative, even a 0 (which
                    // is a real advance for combining marks), so mark it present.
                    when (w) {
                        is PdfInt -> { widths[code] = w.value.toInt().toDouble(); present[code] = true }
                        // A width is a number, whose decimals add up along a line (#1282).
                        is PdfReal -> if (w.value.isFinite()) { widths[code] = w.value; present[code] = true }
                        else -> { /* keep any standard-14 seed */ }
                    }
                }
            }
            // /MissingWidth defaults to 0 per ISO 32000-1 Table 122; but for a
            // standard-14 font with NO /Widths at all we keep a sane 500 so text
            // doesn't collapse (we can't know the real metric for unseeded codes).
            val hasWidthsArray = firstChar in 0..255 && arr != null
            // /MissingWidth is a number of the font descriptor (ISO 32000-1, 9.8.1, Table 122; #655).
            val missing = dict.getDict("FontDescriptor", refs)?.let { fd ->
                when (val v = fd["MissingWidth"]?.let { runCatching { it.resolve(refs) }.getOrNull() }) {
                    is PdfInt -> v.value.toDouble()
                    is PdfReal -> v.value
                    else -> null
                }
            }?.takeIf { it.isFinite() }
            val fallback = missing ?: if (hasWidthsArray) 0.0 else 500.0
            return WidthTable(widths, present, fallback)
        }

        private class WidthTable(
            val widths: DoubleArray,
            val present: BooleanArray,
            val missingWidth: Double,
        )

        private fun stripSubsetTag(name: String): String {
            val plus = name.indexOf('+')
            return if (plus == 6) name.substring(plus + 1) else name
        }

        private fun fallback(): PdfFont = PdfFont(
            baseFont = "Helvetica",
            subtype = "Type1",
            glyphNameForByte = Encodings.standardEncoding,
            textForByte = Array(256) { i -> if (i in 32..126) i.toChar().toString() else null },
            toUnicode = null,
            simpleWidths = DoubleArray(256),
            hasSimpleWidth = BooleanArray(256),
            defaultWidth = 500.0,
            embeddedTtf = null, embeddedCff = null, embeddedType1 = null,
            composite = null,
        )
    }
}
