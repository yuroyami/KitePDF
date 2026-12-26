package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteRawApi

/**
 * Cuts a font down to the glyphs that a document draws and gives a font file that stands on its own,
 * for a format that embeds OpenType files, such as XPS.
 *
 * [TrueTypeSubsetter] and [CffSubsetter] give what a PDF needs, which finds its glyphs without the
 * font's own tables. This adds the character map, the vertical metrics and the tables that a font
 * engine asks for before it opens a file (OpenType 1.9, "Required Tables").
 */
@KiteRawApi
public object OpenTypeSubsetter {

    /** A font file, and the number in it of each glyph of the font it was cut from. */
    @KiteRawApi
    public class Subset internal constructor(public val fontBytes: ByteArray, public val oldToNew: Map<Int, Int>)

    /**
     * [font] with glyph 0, [gids] and the parts that they are composed of. [codePoints] maps the
     * characters that the document wrote to their glyphs in [font], and becomes the character map.
     *
     * A font with CFF2 outlines comes out with CFF outlines, at its default instance.
     */
    public fun subset(font: TrueTypeFont, gids: Set<Int>, codePoints: Map<Int, Int>): Subset {
        val wanted = gids + codePoints.values
        val tables: MutableMap<String, ByteArray>
        val oldToNew: Map<Int, Int>
        val cffTable = font.rawTable("CFF ")
        val cff2Table = font.rawTable("CFF2")
        val isCff = font.rawTable("glyf") == null && (cffTable != null || cff2Table != null)
        if (isCff) {
            val cff = CffFont.parse(cffTable ?: Cff2Converter.toCff(CffFont.parse(cff2Table!!)))
            val cut = CffSubsetter.subset(cff, wanted, font.unitsPerEm)
            oldToNew = cut.oldToNew
            tables = HashMap()
            tables["CFF "] = cut.cff
            tables["maxp"] = ByteArrayBuilder(6).apply { appendU32BE(0x00005000); appendU16BE(oldToNew.size) }.toByteArray()
            tables["head"] = font.rawTable("head")!!.copyOf()
            tables["hhea"] = font.rawTable("hhea")!!.copyOf().also { put16(it, 34, oldToNew.size) }
            val bearings = font.rawTable("hmtx")
            tables["hmtx"] = metrics(oldToNew, font.advanceWidth) { bearing(bearings, font.hhea.numberOfHMetrics, it) }
            for (tag in listOf("name", "OS/2")) font.rawTable(tag)?.let { tables[tag] = it }
        } else {
            val cut = TrueTypeSubsetter.subset(font, wanted)
            oldToNew = cut.oldToNew
            tables = tablesOf(cut.fontBytes)
        }
        tables["cmap"] = cmapTable(codePoints.mapValues { (_, gid) -> oldToNew[gid] ?: 0 }.filterValues { it != 0 })
        // Format 3 has no glyph names, so it holds for any set of glyphs.
        tables["post"] = (font.rawTable("post")?.takeIf { it.size >= 32 }?.copyOf(32) ?: ByteArray(32)).also { put16(it, 0, 3); put16(it, 2, 0) }
        vertical(font, oldToNew, tables)
        return Subset(SfntWriter.assemble(tables, if (isCff) SfntWriter.SFNT_CFF else 0x00010000L), oldToNew)
    }

    private val TrueTypeFont.advanceWidth: (Int) -> Int get() = { advanceWidth(it) }

    /** The vertical metrics, which place sideways glyphs, for a font that has them. */
    private fun vertical(font: TrueTypeFont, oldToNew: Map<Int, Int>, tables: MutableMap<String, ByteArray>) {
        val vhea = font.rawTable("vhea")
        val vmtx = font.rawTable("vmtx")
        if (vhea != null && vmtx != null && vhea.size >= 36) {
            val long = get16(vhea, 34)
            tables["vhea"] = vhea.copyOf().also { put16(it, 34, oldToNew.size) }
            tables["vmtx"] = metrics(oldToNew, { font.advanceHeight(it) ?: 0 }) { bearing(vmtx, long, it) }
        }
        val origins = font.rawTable("VORG") ?: return
        if (origins.size < 8) return
        val kept = (0 until get16(origins, 6)).filter { 8 + it * 4 + 4 <= origins.size }
            .mapNotNull { i -> oldToNew[get16(origins, 8 + i * 4)]?.let { it to get16(origins, 10 + i * 4) } }.sortedBy { it.first }
        tables["VORG"] = ByteArrayBuilder(8 + kept.size * 4).apply {
            append(origins.copyOf(6)); appendU16BE(kept.size)
            for ((gid, y) in kept) { appendU16BE(gid); appendU16BE(y) }
        }.toByteArray()
    }

    /** An `hmtx` or `vmtx` table with an advance and a bearing for each glyph. */
    private fun metrics(oldToNew: Map<Int, Int>, advance: (Int) -> Int, bearing: (Int) -> Int): ByteArray {
        val out = ByteArray(oldToNew.size * 4)
        for ((old, new) in oldToNew) { put16(out, new * 4, advance(old)); put16(out, new * 4 + 2, bearing(old)) }
        return out
    }

    private fun bearing(table: ByteArray?, long: Int, gid: Int): Int {
        val at = if (gid < long) gid * 4 + 2 else long * 4 + (gid - long) * 2
        return if (table == null || at + 2 > table.size) 0 else get16(table, at)
    }

    private fun tablesOf(font: ByteArray): MutableMap<String, ByteArray> {
        val tables = HashMap<String, ByteArray>()
        for (i in 0 until get16(font, 4)) {
            val at = 12 + i * 16
            val offset = (get16(font, at + 8) shl 16) or get16(font, at + 10)
            val size = (get16(font, at + 12) shl 16) or get16(font, at + 14)
            tables[font.decodeToString(at, at + 4)] = font.copyOfRange(offset, offset + size)
        }
        return tables
    }

    private fun get16(b: ByteArray, at: Int): Int = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

    private fun put16(b: ByteArray, at: Int, v: Int) { b[at] = (v ushr 8).toByte(); b[at + 1] = v.toByte() }
}

/**
 * A `cmap` table that maps each code point to its glyph: format 4 for the first plane, and format 12
 * as well when a code point is past it or format 4 cannot hold them all (OpenType 1.9, cmap).
 */
internal fun cmapTable(glyphOf: Map<Int, Int>): ByteArray {
    fun ByteArrayBuilder.i16(v: Int) = appendU16BE(v and 0xFFFF)
    val runs = ArrayList<IntArray>() // first code, last code, first glyph
    for (c in glyphOf.keys.sorted()) {
        val gid = glyphOf.getValue(c)
        val last = runs.lastOrNull()
        if (last != null && last[1] + 1 == c && last[2] + c - last[0] == gid && c != 0x10000) last[1] = c else runs += intArrayOf(c, c, gid)
    }
    // The last segment is the required one for U+FFFF. A length is 16 bits.
    val segments = runs.filter { it[1] < 0xFFFF }.take((0xFFFF - 16) / 8 - 1) + intArrayOf(0xFFFF, 0xFFFF, 0)
    val n = segments.size
    val power = 31 - n.countLeadingZeroBits()
    val format4 = ByteArrayBuilder(16 + 8 * n).apply {
        i16(4); i16(16 + 8 * n); i16(0); i16(2 * n)
        i16(2 shl power); i16(power); i16(2 * n - (2 shl power))
        for (s in segments) i16(s[1])
        i16(0)
        for (s in segments) i16(s[0])
        for (s in segments) i16(if (s[0] == 0xFFFF) 1 else s[2] - s[0])
        for (s in segments) i16(0)
    }.toByteArray()
    val both = segments.size - 1 < runs.size
    return ByteArrayBuilder(4 + 16 + format4.size + if (both) 16 + 12 * runs.size else 0).apply {
        i16(0); i16(if (both) 2 else 1)
        val first = if (both) 20 else 12
        i16(3); i16(1); appendU32BE(first)
        if (both) { i16(3); i16(10); appendU32BE(first + format4.size) }
        append(format4)
        if (both) {
            i16(12); i16(0); appendU32BE(16 + 12 * runs.size); appendU32BE(0); appendU32BE(runs.size)
            for (r in runs) { appendU32BE(r[0]); appendU32BE(r[1]); appendU32BE(r[2]) }
        }
    }.toByteArray()
}
