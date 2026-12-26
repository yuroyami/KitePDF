package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.contentUuid
import io.github.yuroyami.kitepdf.core.font.OpenTypeKern
import io.github.yuroyami.kitepdf.core.font.OpenTypeMarks
import io.github.yuroyami.kitepdf.core.font.OpenTypePositioning
import io.github.yuroyami.kitepdf.core.font.OpenTypeSubsetter
import io.github.yuroyami.kitepdf.core.font.OutlineFont
import io.github.yuroyami.kitepdf.core.font.TrueTypeFont

/**
 * A font to write text with: a TrueType or OpenType file, or one face of a collection. Load it once
 * and use it on every page. The document gets the glyphs that its text uses.
 *
 * ```kotlin
 * val font = XpsTypeface.load(ttfBytes)
 * ```
 */
public class XpsTypeface private constructor(
    internal val bytes: ByteArray,
    internal val ttf: TrueTypeFont,
    internal val subset: Boolean,
    /** The font may be used to view and to print, and a document with it must not be edited (ECMA-388, 9.1.7.4). */
    internal val previewOnly: Boolean,
) {
    internal val kern: OpenTypeKern? by lazy { OpenTypeKern.from(ttf.rawTable("kern"), ttf.rawTable("GPOS")) }
    internal val positioning: OpenTypePositioning? by lazy { OpenTypePositioning.from(ttf.rawTable("GPOS"), ttf.rawTable("GDEF")) }
    internal val marks: OpenTypeMarks? by lazy { OpenTypeMarks.from(ttf.rawTable("GPOS"), ttf.rawTable("GDEF")) }

    /** How many glyphs the font has. */
    public val glyphCount: Int get() = ttf.numGlyphs

    /** The glyph that draws [codePoint], or 0, which draws an empty box, when the font has none. */
    public fun glyphOf(codePoint: Int): Int = ttf.glyphIdForCodePoint(codePoint)

    /** The width of glyph [gid], in thousandths of the font size. */
    public fun advanceOf(gid: Int): Double = ttf.advanceWidth(gid) * 1000.0 / ttf.unitsPerEm

    public companion object {
        /**
         * Reads a font file.
         *
         * @param faceIndex which face of a collection (`.ttc`), counted from 0.
         * @param subset whether a document gets only the glyphs it uses. A font that forbids to be cut
         *   goes in whole either way.
         * @throws IllegalArgumentException for anything but a font, and for one whose licence forbids to
         *   embed it (`fsType` of its `OS/2` table; ECMA-388, table 9-7).
         */
        public fun load(bytes: ByteArray, faceIndex: Int = 0, subset: Boolean = true): XpsTypeface {
            require(bytes.size >= 12) { "Not a font file: it has only ${bytes.size} bytes" }
            val collection = bytes.decodeToString(0, 4) == "ttcf"
            val faces = if (collection) TrueTypeFont.faceCount(bytes) else 1
            require(faceIndex in 0 until faces) { "The font file has $faces faces, so there is no face $faceIndex" }
            val ttf = try {
                TrueTypeFont.parse(if (collection) TrueTypeFont.extractFace(bytes, faceIndex) else bytes)
            } catch (e: Exception) {
                throw IllegalArgumentException("Not a TrueType or OpenType font: ${e.message}", e)
            }
            // A viewer reads a damaged font as far as it goes, and a document needs all of it.
            for (table in listOf("head", "hhea", "hmtx", "maxp")) require(ttf.rawTable(table) != null) { "The font has no $table table, so other programs cannot read it" }
            val rights = fontRights(ttf)
            require(rights and 0x000E != 0x0002) { "The licence of the font forbids to embed it" }
            require(rights and 0x0200 == 0) { "The font allows to embed its bitmaps only, and XPS draws outlines" }
            val face = if (collection) TrueTypeFont.extractFace(bytes, faceIndex) else bytes
            // XPS has no axes for a variable font, so it goes in cut, which leaves its default instance.
            val cut = rights and 0x0100 == 0 && (subset || ttf.rawTable("fvar") != null || ttf.rawTable("CFF2") != null)
            return XpsTypeface(face, ttf, cut, rights and 0x000E == 0x0004)
        }
    }
}

/** The `fsType` field of a font: how it may be embedded. 0, which allows everything, when the font does not say. */
internal fun fontRights(ttf: TrueTypeFont): Int =
    ttf.rawTable("OS/2")?.takeIf { it.size >= 10 }?.let { ((it[8].toInt() and 0xFF) shl 8) or (it[9].toInt() and 0xFF) } ?: 0

/** A font that a document under construction embeds. Its part is known when every page is. */
internal abstract class XpsFontPart {
    /** The part name without a leading slash. Set by [XpsPool.finish]. */
    var part: String = ""

    /** The font file, which [XpsPool.finish] obfuscates. */
    abstract fun file(): ByteArray

    /** The number in [file] of glyph [gid]. Right once [file] ran. */
    abstract fun numberOf(gid: Int): Int

    /** The natural advance of glyph [gid], in hundredths of the font size, exactly as a reader finds it in the file. */
    abstract fun advanceOf(gid: Int): Double

    /** Whether a reader that looks up [codePoint] finds [gid]. */
    abstract fun maps(codePoint: Int, gid: Int): Boolean
    open val previewOnly: Boolean get() = false
}

internal class XpsTypefacePart(val face: XpsTypeface) : XpsFontPart() {
    private val gids = HashSet<Int>()
    private val codePoints = HashMap<Int, Int>()
    private var numbers: Map<Int, Int>? = null

    fun use(gid: Int, codePoint: Int?) {
        gids += gid
        // The first glyph that a character is written with is the one in the character map.
        if (codePoint != null && codePoint !in codePoints && face.ttf.glyphIdForCodePoint(codePoint) == gid) codePoints[codePoint] = gid
    }

    override fun file(): ByteArray {
        if (!face.subset) return face.bytes
        val subset = OpenTypeSubsetter.subset(face.ttf, gids, codePoints)
        numbers = subset.oldToNew
        return subset.fontBytes
    }

    override fun numberOf(gid: Int): Int = if (face.subset) numbers?.get(gid) ?: 0 else gid
    override fun advanceOf(gid: Int): Double = face.ttf.advanceWidth(gid) * 100.0 / face.ttf.unitsPerEm
    // A whole font can have a character map of another kind than Unicode, where readers differ, so its glyphs are always named.
    override fun maps(codePoint: Int, gid: Int): Boolean = face.subset && gid != 0 && codePoints[codePoint] == gid
    override val previewOnly: Boolean get() = face.previewOnly
}

/** A font made of the outlines that pages drew. */
internal class XpsOutlinePart(val font: OutlineFont) : XpsFontPart() {
    override fun file(): ByteArray = font.toOpenType()
    override fun numberOf(gid: Int): Int = gid
    override fun advanceOf(gid: Int): Double =
        kotlin.math.round(font.advanceOf(gid) * font.unitsPerEm / 1000.0).coerceIn(0.0, 32767.0) * 100.0 / font.unitsPerEm
    override fun maps(codePoint: Int, gid: Int): Boolean = font.codePointOf(gid) == codePoint
}

/** The font [file] with its first 32 bytes changed by the GUID that names its part (ECMA-388, 9.1.7.3), and that GUID. */
internal fun obfuscateFont(file: ByteArray): Pair<String, ByteArray> {
    val guid = contentUuid(file)
    // The change is an exclusive or, so it undoes itself.
    return guid to requireNotNull(deobfuscateFont(file, "$guid.odttf")) { "The font is too short" }
}
