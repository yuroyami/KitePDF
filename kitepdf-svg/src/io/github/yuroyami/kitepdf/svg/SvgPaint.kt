package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.toPathData
import io.github.yuroyami.kitepdf.core.toPlainDecimal

/**
 * What fills a shape or colours a line: a colour with [of], or a gradient or a pattern, which
 * [SvgScope.linearGradient], [SvgScope.radialGradient] and [SvgScope.pattern] make.
 *
 * @property opacity how much of it shows, from 0 to 1.
 */
public class SvgPaint internal constructor(internal val value: String, public val opacity: Double = 1.0) {

    /** The same paint with another [opacity]. */
    public fun withOpacity(opacity: Double): SvgPaint {
        requireShare("opacity", opacity)
        return SvgPaint(value, opacity)
    }

    override fun toString(): String = value

    public companion object {
        /** Paints nothing. */
        public val None: SvgPaint = SvgPaint("none")

        /** The `color` of the element, which a page around the image can set. */
        public val CurrentColor: SvgPaint = SvgPaint("currentColor")

        /** One [color]. */
        public fun of(color: RgbColor, opacity: Double = 1.0): SvgPaint {
            requireShare("opacity", opacity)
            require(color.r.isFinite() && color.g.isFinite() && color.b.isFinite()) { "$color is no colour" }
            return SvgPaint(color.toHex(), opacity)
        }
    }
}

/** How a line ends (SVG 2, 13.5.4). */
public enum class SvgLineCap { Butt, Round, Square }

/** How two lines meet (SVG 2, 13.5.5). */
public enum class SvgLineJoin { Miter, Round, Bevel }

/**
 * The line along a shape.
 *
 * @property dashes the lengths of the dashes and the gaps between them, in turn. Empty for a whole line.
 * @property dashOffset how far into [dashes] the line starts.
 * @property miterLimit how many times the width of the line a pointed corner can stand out before it is cut.
 */
public class SvgStroke(
    public val paint: SvgPaint,
    public val width: Double = 1.0,
    public val cap: SvgLineCap = SvgLineCap.Butt,
    public val join: SvgLineJoin = SvgLineJoin.Miter,
    public val miterLimit: Double = 4.0,
    public val dashes: List<Double> = emptyList(),
    public val dashOffset: Double = 0.0,
) {
    /** A line in one [color]. */
    public constructor(
        color: RgbColor, width: Double = 1.0, cap: SvgLineCap = SvgLineCap.Butt, join: SvgLineJoin = SvgLineJoin.Miter,
        miterLimit: Double = 4.0, dashes: List<Double> = emptyList(), dashOffset: Double = 0.0,
    ) : this(SvgPaint.of(color), width, cap, join, miterLimit, dashes, dashOffset)

    init {
        requireSize("The width of a stroke", width)
        require(miterLimit.isFinite() && miterLimit >= 1.0) { "The miter limit is $miterLimit, and it has to be 1 or more" }
        require(dashes.all { it.isFinite() && it >= 0.0 }) { "The dashes are $dashes, and none can be below 0" }
        require(dashOffset.isFinite()) { "The dash offset is $dashOffset" }
    }
}

/** A clip path, which [SvgScope.clipPath] makes, to give to an element. */
public class SvgClip internal constructor(internal val id: String)

/** A mask, which [SvgScope.mask] makes, to give to an element. */
public class SvgMask internal constructor(internal val id: String)

/** A mark for the points of a line, which [SvgScope.marker] makes. */
public class SvgMarker internal constructor(internal val id: String)

/** A drawing to use many times, which [SvgScope.symbol] makes and [SvgScope.use] places. */
public class SvgSymbol internal constructor(internal val id: String)

/** What a gradient does past its ends (SVG 2, 14.2.2.2). */
public enum class SvgSpread(internal val value: String) {
    /** The colours at its ends go on. */
    Pad("pad"),

    /** It goes back and forth. */
    Reflect("reflect"),

    /** It starts again. */
    Repeat("repeat"),
}

/** The space of the numbers of a gradient, a pattern, a clip path or a mask. */
public enum class SvgSpace(internal val value: String) {
    /** The space of the element that it is on. */
    User("userSpaceOnUse"),

    /** The box of the element that it is on, from (0, 0) to (1, 1). */
    Box("objectBoundingBox"),
}

/** Where a part of a drawing goes along one axis when there is room to spare. */
public enum class SvgAlign { Min, Mid, Max }

/** How a view box fits into the width and the height it gets, which is `preserveAspectRatio` (SVG 2, 8.10). */
public class SvgFit private constructor(internal val value: String) {
    /** Keeps the shape of the drawing. It is as large as the room lets it be, or fills the room and is cut when [cover]. */
    public constructor(x: SvgAlign = SvgAlign.Mid, y: SvgAlign = SvgAlign.Mid, cover: Boolean = false) :
        this("x${x.name}Y${y.name}${if (cover) " slice" else ""}")

    public companion object {
        /** In the middle, all of it. What SVG does when nothing is said. */
        public val Contain: SvgFit = SvgFit()

        /** In the middle, with no room left. */
        public val Cover: SvgFit = SvgFit(cover = true)

        /** Fills the room and changes its shape for that. */
        public val Stretch: SvgFit = SvgFit("none")
    }
}

/** Where text stands from its position (SVG 2, 11.10.2.1). */
public enum class SvgTextAnchor(internal val value: String) { Start("start"), Middle("middle"), End("end") }

/** The stops of a gradient. */
public class SvgStops internal constructor() {
    internal class Stop(val offset: Double, val color: RgbColor, val opacity: Double)
    internal val stops = ArrayList<Stop>()

    /** The gradient has [color] at [offset], from 0 to 1. The offsets go up. */
    public fun stop(offset: Double, color: RgbColor, opacity: Double = 1.0) {
        requireShare("The offset of a stop", offset)
        requireShare("opacity", opacity)
        val last = stops.lastOrNull()?.offset ?: 0.0
        require(offset >= last) { "A stop at $offset comes after one at $last, and the offsets have to go up" }
        stops.add(Stop(offset, color, opacity))
    }
}

/* Checks and text that the builder and the editor share. */

internal fun requireShare(what: String, v: Double) {
    require(v in 0.0..1.0) { "$what is $v, and it has to be from 0 to 1" }
}

internal fun requireSize(what: String, v: Double) {
    require(v.isFinite() && v >= 0.0) { "$what is $v, and it cannot be below 0" }
}

/** [v] in digits, which a file can only have for a finite number. */
internal fun number(v: Double): String {
    require(v.isFinite()) { "$v is no number that an SVG image can have" }
    return v.toPlainDecimal()
}

internal fun checkedPathData(path: KitePath): String {
    require(path.bounds(KiteMatrix.IDENTITY)?.let { (it.minX + it.minY + it.maxX + it.maxY).isFinite() } ?: true) { "The path has a number that is not finite" }
    return path.toPathData(fractionDigits = 6)
}

/** [d] when it is path data in full (SVG 2, 9.3.9). A reader draws bad data up to the mistake and says nothing. */
internal fun checkedPathData(d: String): String {
    var i = 0
    fun bad(why: String): Nothing = throw IllegalArgumentException("The path data \"${d.take(60)}\" is not valid: $why at ${i + 1}")
    fun separator(): Boolean {
        val from = i
        while (i < d.length && d[i] in " \t\r\n\u000C") i++
        if (i < d.length && d[i] == ',' && from != 0) { i++; while (i < d.length && d[i] in " \t\r\n\u000C") i++; return true }
        return false
    }
    fun value(flag: Boolean) {
        if (flag) { if (i < d.length && (d[i] == '0' || d[i] == '1')) i++ else bad("a flag of an arc, 0 or 1, is missing"); return }
        val m = PATH_NUMBER.matchAt(d, i) ?: bad("a number is missing")
        i += m.value.length
        if (!m.value.toDouble().isFinite()) bad("a number is too large")
    }
    separator()
    var first = true
    while (i < d.length) {
        val command = d[i]
        val count = when (command.lowercaseChar()) {
            'm', 'l', 't' -> 2; 'h', 'v' -> 1; 'c' -> 6; 's', 'q' -> 4; 'a' -> 7; 'z' -> 0
            else -> bad("\"$command\" is no command")
        }
        if (first && command.lowercaseChar() != 'm') bad("the first command is not M")
        first = false
        i++
        if (count == 0) { if (separator()) bad("a comma stands"); continue }
        while (d.getOrNull(i)?.let { it in " \t\r\n\u000C" } == true) i++
        do {
            for (n in 0 until count) {
                value(flag = count == 7 && (n == 3 || n == 4))
                if (separator() && (i >= d.length || d[i].isLetter())) bad("a number is missing")
            }
        } while (i < d.length && !d[i].isLetter())
    }
    return d.trim()
}

private val PATH_NUMBER = Regex("[+-]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)([eE][+-]?[0-9]+)?")
