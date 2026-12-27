package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitefont.FontFormatException
import kotlin.math.roundToInt
import io.github.yuroyami.kitefont.TrueTypeFont as Engine

/**
 * A TrueType or OpenType font: its metrics, its character map and the outlines of its `glyf` table.
 *
 * KiteFont reads it. This class keeps what a PDF needs beside that: the vertical advances and the glyph names
 * of the `post` table. A font whose `glyf` table is cut off still opens, and draws the glyphs that are left.
 */
public class TrueTypeFont private constructor(internal val engine: Engine) {

    public val head: Head = engine.head.let { Head(it.flags, it.unitsPerEm, it.xMin, it.yMin, it.xMax, it.yMax, it.indexToLocFormat) }
    public val maxp: Maxp = Maxp(engine.maxp.numGlyphs)
    public val hhea: Hhea = engine.hhea.let { Hhea(it.ascent, it.descent, it.lineGap, it.numberOfHMetrics) }
    public val hmtx: Hmtx by lazy { Hmtx(IntArray(numGlyphs) { engine.advanceWidth(it) }) }
    public val cmap: TtfCMap = TtfCMap(engine.cmap)

    /** The font units in an em, 1000 when the font gives a value outside 16 to 16384. */
    public val unitsPerEm: Int get() = engine.unitsPerEm
    public val numGlyphs: Int get() = engine.numGlyphs

    /** The bytes of the font program that this face keeps. */
    internal val programBytes: Int get() = engine.programBytes

    /** Convert a unicode codepoint to a glyph index, or 0 (.notdef) if unmapped. */
    public fun glyphIdForCodePoint(codePoint: Int): Int = engine.glyphIdForCodePoint(codePoint)

    private val postNames: Map<String, Int> by lazy {
        runCatching { rawTable("post")?.let { PostNames.parse(it, numGlyphs) } }.getOrNull() ?: emptyMap()
    }

    /** The glyph that the `post` table names [name], or 0 (#1140). */
    internal fun glyphIdForPostName(name: String): Int = postNames[name]?.takeIf { it < numGlyphs } ?: 0

    /** The glyph of [codePoint] followed by the variation selector [selector], or 0 when the font has none (#914). */
    public fun glyphIdForVariation(codePoint: Int, selector: Int): Int = engine.glyphIdForVariation(codePoint, selector)

    /** Glyph advance width in font design units. */
    public fun advanceWidth(glyphId: Int): Int = engine.advanceWidth(glyphId)

    /**
     * Long vertical advances from `vhea`/`vmtx` (vertical writing).
     * Glyphs past `numOfLongVerMetrics` share the last listed advance, per
     * the spec. Null when the face carries no vertical metrics.
     */
    private val vmtxAdvances: IntArray? by lazy {
        val vhea = rawTable("vhea") ?: return@lazy null
        val vmtx = rawTable("vmtx") ?: return@lazy null
        if (vhea.size < 36) return@lazy null
        val numLong = ((vhea[34].toInt() and 0xFF) shl 8) or (vhea[35].toInt() and 0xFF)
        if (numLong <= 0 || vmtx.size < numLong * 4) return@lazy null
        IntArray(numLong) { i -> ((vmtx[i * 4].toInt() and 0xFF) shl 8) or (vmtx[i * 4 + 1].toInt() and 0xFF) }
    }

    /** Glyph advance height in font design units, or null without `vhea`/`vmtx`. */
    public fun advanceHeight(glyphId: Int): Int? {
        val v = vmtxAdvances ?: return null
        if (v.isEmpty() || glyphId < 0) return null
        return if (glyphId < v.size) v[glyphId] else v[v.size - 1]
    }

    /** True when the font has the SFNT table [tag]. */
    internal fun hasTable(tag: String): Boolean = engine.hasTable(tag)

    /**
     * Raw bytes of the SFNT table [tag] (e.g. `"name"`, `"OS/2"`, `"glyf"`), or
     * null if the font has no such table. Lets the writer's font-embedding path
     * read tables the renderer itself doesn't parse.
     */
    public fun rawTable(tag: String): ByteArray? = readingFont { engine.rawTable(tag) }

    /** The points of [glyphId] rounded to whole units, or null for a glyph that draws nothing or is broken. */
    public fun outline(glyphId: Int): GlyphOutline? = engine.outline(glyphId)?.let { o ->
        GlyphOutline(
            o.contours.map { c -> Contour(c.points.map { GlyphPoint(it.x.roundToInt(), it.y.roundToInt(), it.onCurve) }) },
            o.bbox.let { GlyphBbox(it.xMin, it.yMin, it.xMax, it.yMax) },
        )
    }

    /** The path of [glyphId], or null for a glyph that draws nothing or is broken. */
    public fun outlinePath(glyphId: Int): KitePath? = engine.outlinePath(glyphId)

    public companion object {

        /** Parse a font from a raw `.ttf` / `.otf` byte buffer; the first face of a `.ttc` collection. */
        public fun parse(bytes: ByteArray): TrueTypeFont = parse(bytes, faceIndex = 0)

        /**
         * Parse face [faceIndex] of [bytes]. A TrueType collection (`ttcf`) holds several
         * faces that share tables, and a single font has only face 0 (#199).
         */
        public fun parse(bytes: ByteArray, faceIndex: Int): TrueTypeFont =
            readingFont { TrueTypeFont(Engine.parse(bytes, faceIndex, allowCutGlyphs = true)) }

        /** The number of faces in [bytes]: the count of a TrueType collection, else 1. */
        public fun faceCount(bytes: ByteArray): Int = readingFont { Engine.faceCount(bytes) }

        /**
         * Face [faceIndex] of [bytes] as a font of its own: the tables of that face in a new
         * sfnt, for a writer that must embed one font program. A single font comes back as it is.
         */
        public fun extractFace(bytes: ByteArray, faceIndex: Int): ByteArray = readingFont { Engine.extractFace(bytes, faceIndex) }
    }
}

/** Runs [block], and gives a damaged font the exception that KitePDF throws for one. */
internal inline fun <T> readingFont(block: () -> T): T = try {
    block()
} catch (e: FontFormatException) {
    throw TtfFormatException(e.message ?: "The font is damaged")
}

public data class Table(val tag: String, val offset: Int, val length: Int)

public data class Head(
    val flags: Int,
    val unitsPerEm: Int,
    val xMin: Int, val yMin: Int, val xMax: Int, val yMax: Int,
    /** 0 = short loca (uint16 × 2), 1 = long loca (uint32). */
    val indexToLocFormat: Int,
)

public data class Maxp(val numGlyphs: Int)

public data class Hhea(val ascent: Int, val descent: Int, val lineGap: Int, val numberOfHMetrics: Int)

public class Hmtx(private val widths: IntArray) {
    public fun advanceWidth(glyphId: Int): Int =
        if (glyphId < 0 || glyphId >= widths.size) 0 else widths[glyphId]
}

/** A single glyph point in font design units. */
public data class GlyphPoint(val x: Int, val y: Int, val onCurve: Boolean)

/** One contour = sequence of points around a closed loop. */
public data class Contour(val points: List<GlyphPoint>)

public data class GlyphBbox(val xMin: Int, val yMin: Int, val xMax: Int, val yMax: Int)

/**
 * Parsed glyph outline. TrueType outlines are sequences of contours, where
 * each contour is points with on/off-curve flags. Off-curve points are
 * quadratic Bézier control points; consecutive off-curve points imply an
 * implied on-curve point at their midpoint.
 *
 * [toKitePath] is the canonical interpretation that turns these into a
 * sequence of `moveTo`, `lineTo`, `quadTo`, `close` commands.
 *
 * The outline is in font design units (multiply by `fontSize / unitsPerEm`
 * to get PDF user-space units). Y is positive-up, the typical TrueType convention.
 */
public data class GlyphOutline(val contours: List<Contour>, val bbox: GlyphBbox) {

    @Deprecated("Renamed to toKitePath", ReplaceWith("toKitePath()"))
    public fun toPdfPath(): KitePath = toKitePath()

    public fun toKitePath(): KitePath {
        val b = KitePath.Builder()
        for (contour in contours) {
            renderContour(contour.points, b)
        }
        return b.build()
    }

    private fun renderContour(points: List<GlyphPoint>, b: KitePath.Builder) {
        if (points.isEmpty()) return

        // Find a starting on-curve point: if the first point is off-curve we
        // either use the last point (if it's on-curve) or generate an implied
        // midpoint at the start.
        val first = points.first()
        var startIdx = 0
        var startX = first.x.toDouble()
        var startY = first.y.toDouble()
        if (!first.onCurve) {
            val last = points.last()
            if (last.onCurve) {
                startX = last.x.toDouble(); startY = last.y.toDouble()
                startIdx = 0
            } else {
                // Both first and last off-curve: implied midpoint.
                startX = (first.x + last.x) / 2.0
                startY = (first.y + last.y) / 2.0
                startIdx = 0
            }
        } else {
            startIdx = 1
        }

        b.moveTo(startX, startY)

        var ctrlX = Double.NaN
        var ctrlY = Double.NaN

        // Wrap around: we visit |points| points starting at startIdx.
        for (k in 0 until points.size) {
            val p = points[(startIdx + k) % points.size]
            val px = p.x.toDouble()
            val py = p.y.toDouble()
            if (p.onCurve) {
                if (!ctrlX.isNaN()) {
                    b.quadTo(ctrlX, ctrlY, px, py)
                    ctrlX = Double.NaN
                } else {
                    b.lineTo(px, py)
                }
            } else {
                if (!ctrlX.isNaN()) {
                    // Two consecutive off-curve: emit a curve to the midpoint.
                    val mx = (ctrlX + px) / 2.0
                    val my = (ctrlY + py) / 2.0
                    b.quadTo(ctrlX, ctrlY, mx, my)
                }
                ctrlX = px; ctrlY = py
            }
        }
        // Close the contour. If we ended on an off-curve point, finish back
        // to the start.
        if (!ctrlX.isNaN()) {
            b.quadTo(ctrlX, ctrlY, startX, startY)
        }
        b.close()
    }
}
