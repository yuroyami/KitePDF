package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitefont.SfntWriter
import io.github.yuroyami.kitefont.Cff2Converter as CffWriter
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteRawApi
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * A font made from glyph outlines. A canvas is given outlines and text and never the font program
 * they came from, so a canvas that writes a PDF, an XPS or an SVG file puts the outlines into a font
 * of its own. Text then stays text there: it can be searched and copied, and a letter that a
 * book draws ten thousand times is stored once.
 *
 * ```kotlin
 * val font = OutlineFont(unitsPerEm = 1000, name = "Kite Serif")
 * val gid = font.glyph(outline, advance = 500.0, text = "a")
 * val file = font.toOpenType()
 * ```
 *
 * Glyph 0 is the empty `.notdef`. The font has CFF outlines (Adobe Technical Notes 5176 and 5177),
 * which hold cubic curves as they are, with a CID for each glyph equal to its number. There is no
 * hinting, because outlines carry none.
 *
 * A font cannot hold every outline: a charstring ends at 65,535 bytes and a coordinate at 32,767 units.
 * A glyph beyond that is empty in the file and keeps its text and its advance. [holds] is false for it,
 * and what writes the font has to draw [outlineOf] as a path of its own.
 */
@KiteRawApi
public class OutlineFont(
    /** How many units of the outlines make the font size, from 16 to 16384. */
    public val unitsPerEm: Int,
    /** The family name. Letters and digits of ASCII go into the PostScript name. */
    public val name: String,
    public val bold: Boolean = false,
    public val italic: Boolean = false,
) {
    init {
        require(unitsPerEm in 16..16384) { "A font has 16 to 16384 units per em, not $unitsPerEm" }
    }

    private class Glyph(val outline: KitePath?, val advance: Double, val text: String, val codePoint: Int) {
        val fits = outline == null || fitsCharString(outline)

        /** What the font file draws. */
        val written: KitePath? get() = if (fits) outline else null
    }

    private val glyphs = ArrayList<Glyph>().apply { add(Glyph(null, 0.0, "", 0)) }

    /** The glyphs that each text has. Usually one, and more where a document has two shapes for one letter. */
    private val byText = HashMap<String, MutableList<Int>>()
    private val byCodePoint = HashMap<Int, Int>()
    private var nextPrivate = 0xE000

    /** How many glyphs there are, `.notdef` included. */
    public val glyphCount: Int get() = glyphs.size

    /** Whether [more] new glyphs still fit. A font holds 65,535. */
    public fun hasRoomFor(more: Int): Boolean = glyphs.size + more <= 0xFFFF

    /**
     * The number of the glyph that draws [outline] and means [text], added when it is new. [outline]
     * has y up and [unitsPerEm] units to the em, and is null for one that draws nothing, such as a
     * space. [advance] is in thousandths of the font size, as [TextGlyph.advanceWidth] is, and 0 when it
     * is no finite number; a glyph that is there already keeps the advance it was added with.
     */
    public fun glyph(outline: KitePath?, advance: Double, text: String): Int {
        val shape = outline?.takeIf { !it.isEmpty() }
        val known = byText.getOrPut(text) { ArrayList(1) }
        // A document's font hands out one path object for each glyph, so the first look nearly always finds it.
        for (gid in known) if (glyphs[gid].outline === shape) return gid
        for (gid in known) if (glyphs[gid].outline == shape) return gid
        check(hasRoomFor(1)) { "A font holds 65,535 glyphs" }
        val gid = glyphs.size
        val codePoint = singleCodePoint(text)?.takeIf { it !in byCodePoint } ?: freePrivateUse()
        byCodePoint[codePoint] = gid
        glyphs.add(Glyph(shape, if (advance.isFinite()) advance else 0.0, text, codePoint))
        known.add(gid)
        return gid
    }

    /** The outline of glyph [gid], or null when it draws nothing. */
    public fun outlineOf(gid: Int): KitePath? = glyphs[gid].outline

    /** Whether the font file draws glyph [gid] as [outlineOf] has it. False for an outline that is too long or too large for a font. */
    public fun holds(gid: Int): Boolean = glyphs[gid].fits

    /** The advance of glyph [gid], in thousandths of the font size. */
    public fun advanceOf(gid: Int): Double = glyphs[gid].advance

    /** The text that glyph [gid] stands for. */
    public fun textOf(gid: Int): String = glyphs[gid].text

    /**
     * The code point that the font maps to glyph [gid]: the character it stands for, or one of the
     * private use areas for a glyph of several characters or of none, and for a second shape of a
     * character.
     */
    public fun codePointOf(gid: Int): Int = glyphs[gid].codePoint

    /** The PostScript name: [name] in ASCII letters and digits, and the style. */
    public val postScriptName: String
        get() {
            val base = name.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.ifEmpty { "Kite" }.take(50)
            return base + when {
                bold && italic -> "-BoldItalic"
                bold -> "-Bold"
                italic -> "-Italic"
                else -> ""
            }
        }

    /** The glyphs of the file. The OpenType Sanitizer refuses a CFF program of one glyph, so an empty font gets another empty one. */
    private fun inFile(): List<Glyph> = if (glyphs.size > 1) glyphs else glyphs + Glyph(null, 0.0, "", 0)

    /** The bare CFF program, which a PDF embeds as `CIDFontType0C` (ISO 32000-1, Table 126). Each CID is its glyph's number. */
    public fun toCff(): ByteArray = CffWriter.cidKeyed(
        postScriptName,
        inFile().map { CffWriter.charString(it.written?.reopened(), units(it.advance).toDouble()) },
        unitsPerEm,
    )

    /** An OpenType font file, for `@font-face` and for XPS. It allows embedding, and holds no time, so equal glyphs give equal bytes. */
    public fun toOpenType(): ByteArray {
        val glyphs = inFile()
        // An empty glyph has an empty box, which takes no part in the box of the font.
        val boxes = glyphs.map { it.written?.bounds() }
        val drawn = boxes.filterNotNull()
        val left = floor(drawn.minOfOrNull { it.minX } ?: 0.0).toInt()
        val bottom = floor(drawn.minOfOrNull { it.minY } ?: 0.0).toInt()
        val right = ceil(drawn.maxOfOrNull { it.maxX } ?: 0.0).toInt()
        val top = ceil(drawn.maxOfOrNull { it.maxY } ?: 0.0).toInt()
        val advances = IntArray(glyphs.size) { units(glyphs[it].advance) }
        // The line that a text engine selects and spaces by: what the glyphs fill, but at least that of a common font.
        val ascent = maxOf(top, unitsPerEm * 3 / 4).coerceAtMost(unitsPerEm * 3 / 2)
        val descent = minOf(bottom, -unitsPerEm / 5).coerceAtLeast(-unitsPerEm * 3 / 4)

        val head = table(54) {
            appendU32BE(0x00010000); appendU32BE(0x00010000); appendU32BE(0) // the version, the revision, and the checksum that is set last
            appendU32BE(0x5F0F3CF5); i16(3); i16(unitsPerEm)
            repeat(2) { appendU32BE(0); appendU32BE(FIXED_TIME) } // created and modified
            i16(left); i16(bottom); i16(right); i16(top)
            i16((if (bold) 1 else 0) or (if (italic) 2 else 0)); i16(8); i16(2); i16(0); i16(0)
        }
        val hhea = table(36) {
            appendU32BE(0x00010000); i16(ascent); i16(descent); i16(0); i16(advances.max())
            i16(left)
            i16(glyphs.indices.minOf { i -> boxes[i]?.let { advances[i] - ceil(it.maxX).toInt() } ?: 0 })
            i16(right)
            i16(1); i16(0); i16(0); repeat(4) { i16(0) }; i16(0); i16(glyphs.size)
        }
        val hmtx = table(glyphs.size * 4) {
            for (i in glyphs.indices) { i16(advances[i]); i16(boxes[i]?.let { floor(it.minX).toInt() } ?: 0) }
        }
        val codes = byCodePoint.keys.sorted()
        val os2 = table(96) {
            i16(4); i16(advances.average().roundToInt()); i16(if (bold) 700 else 400); i16(5); i16(0)
            i16(unitsPerEm * 65 / 100); i16(unitsPerEm * 60 / 100); i16(0); i16(unitsPerEm * 75 / 1000)
            i16(unitsPerEm * 65 / 100); i16(unitsPerEm * 60 / 100); i16(0); i16(unitsPerEm * 35 / 100)
            i16(unitsPerEm / 20); i16(unitsPerEm / 4); i16(0)
            append(ByteArray(10)); repeat(4) { appendU32BE(0) }
            append("KITE".encodeToByteArray())
            i16(if (bold || italic) (if (italic) 1 else 0) or (if (bold) 0x20 else 0) else 0x40)
            i16(minOf(codes.firstOrNull() ?: 0xFFFF, 0xFFFF)); i16(minOf(codes.lastOrNull() ?: 0xFFFF, 0xFFFF))
            i16(ascent); i16(descent); i16(0); i16(maxOf(top, ascent)); i16(maxOf(-bottom, -descent))
            appendU32BE(1); appendU32BE(0)
            i16(unitsPerEm / 2); i16(unitsPerEm * 7 / 10); i16(0); i16(0x20); i16(0)
        }
        val post = table(32) {
            appendU32BE(0x00030000); appendU32BE(if (italic) -12 shl 16 else 0); i16(-unitsPerEm / 10); i16(unitsPerEm / 20)
            repeat(5) { appendU32BE(0) }
        }
        val maxp = table(6) { appendU32BE(0x00005000); i16(glyphs.size) }
        return SfntWriter.assemble(
            mapOf("CFF " to toCff(), "OS/2" to os2, "cmap" to cmapTable(byCodePoint), "head" to head, "hhea" to hhea, "hmtx" to hmtx, "maxp" to maxp, "name" to nameTable(), "post" to post),
        )
    }

    private fun units(advance: Double): Int = (advance * unitsPerEm / 1000.0).roundToInt().coerceIn(0, 0x7FFF)

    private fun freePrivateUse(): Int {
        while (nextPrivate in byCodePoint) advancePrivate()
        return nextPrivate.also { advancePrivate() }
    }

    /** The private use area of the first plane, then plane 15. */
    private fun advancePrivate() { nextPrivate = if (nextPrivate == 0xF8FF) 0xF0000 else nextPrivate + 1 }

    /** The one code point of [text], or null when it has none, several, or one that no text holds. */
    private fun singleCodePoint(text: String): Int? {
        val high = text.firstOrNull() ?: return null
        if (text.length == 1) return if (high.isSurrogate() || high < ' ' || high >= '\uFFFE') null else high.code
        if (text.length != 2 || !high.isHighSurrogate() || !text[1].isLowSurrogate()) return null
        return 0x10000 + ((high.code - 0xD800) shl 10) + (text[1].code - 0xDC00)
    }

    private fun nameTable(): ByteArray {
        val style = if (bold && italic) "Bold Italic" else if (bold) "Bold" else if (italic) "Italic" else "Regular"
        val names = listOf(1 to name, 2 to style, 3 to postScriptName, 4 to (if (style == "Regular") name else "$name $style"), 5 to "Version 1.000", 6 to postScriptName)
        val texts = names.map { (_, text) -> ByteArray(text.length * 2) { (text[it / 2].code ushr (8 - 8 * (it % 2))).toByte() } }
        return table(6 + 12 * names.size + texts.sumOf { it.size }) {
            i16(0); i16(names.size); i16(6 + 12 * names.size)
            var offset = 0
            for ((i, entry) in names.withIndex()) {
                i16(3); i16(1); i16(0x409); i16(entry.first); i16(texts[i].size); i16(offset)
                offset += texts[i].size
            }
            for (t in texts) append(t)
        }
    }

    private inline fun table(size: Int, write: ByteArrayBuilder.() -> Unit): ByteArray = ByteArrayBuilder(size).apply(write).toByteArray()

    /** The low 16 bits of [v], signed or not. */
    private fun ByteArrayBuilder.i16(v: Int) = appendU16BE(v and 0xFFFF)

    private companion object {
        /** The start of 2000 in seconds since 1904. A font needs a time, and the same glyphs have to give the same file. */
        const val FIXED_TIME = 0xB492F400.toInt()

        /** The longest charstring that the OpenType Sanitizer takes, which every browser runs over a web font. */
        const val MAX_CHAR_STRING = 65_535

        /** The bytes of the longest segment: six numbers of five bytes and an operator, after a moveto that a close can make necessary. */
        const val MAX_SEGMENT = 31 + 11

        /**
         * Whether a charstring can hold [path]. Every point has to fit the 16 bits of the font's box. A
         * charstring has the steps between the points (Technical Note 5177, 3.2), and no step is longer
         * than the path is wide or high.
         */
        fun fitsCharString(path: KitePath): Boolean {
            var left = 0.0; var right = 0.0; var bottom = 0.0; var top = 0.0
            fun fits(x: Double, y: Double): Boolean {
                left = minOf(left, x); right = maxOf(right, x); bottom = minOf(bottom, y); top = maxOf(top, y)
                // False for what is not a number too.
                return right - left <= 32767.0 && top - bottom <= 32767.0
            }
            for (s in path.segments) {
                val fits = when (s) {
                    is KitePath.Segment.MoveTo -> fits(s.x, s.y)
                    is KitePath.Segment.LineTo -> fits(s.x, s.y)
                    is KitePath.Segment.QuadTo -> fits(s.x1, s.y1) && fits(s.x2, s.y2)
                    is KitePath.Segment.CurveTo -> fits(s.x1, s.y1) && fits(s.x2, s.y2) && fits(s.x3, s.y3)
                    KitePath.Segment.Close -> true
                }
                if (!fits) return false
            }
            // The width is one more number in front.
            return path.segments.size <= (MAX_CHAR_STRING - 6) / MAX_SEGMENT || CffWriter.charString(path.reopened()).size + 5 <= MAX_CHAR_STRING
        }
    }
}

/** This path with a move after each close that a line or a curve follows, which goes on from where the closed contour began. */
private fun KitePath.reopened(): KitePath {
    var start: KitePath.Segment.MoveTo? = null
    var closed = false
    val out = ArrayList<KitePath.Segment>(segments.size)
    for (s in segments) {
        if (s is KitePath.Segment.MoveTo) start = s
        else if (closed && s != KitePath.Segment.Close) start?.let { out += it }
        closed = s == KitePath.Segment.Close
        out += s
    }
    return if (out.size == segments.size) this else KitePath(out)
}
