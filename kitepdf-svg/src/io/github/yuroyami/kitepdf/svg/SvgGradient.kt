package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.css.CssValues
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.core.render.KiteFunction
import io.github.yuroyami.kitepdf.core.render.KiteGradientSpread
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * Turns `<linearGradient>` / `<radialGradient>` into the shading every backend
 * already paints for PDF, so an SVG gradient uses the platform's own gradient
 * brush rather than a flat approximation.
 *
 * SVG stops become the same shape PDF uses: one exponential segment per pair of
 * neighbouring stops, stitched together over `t` in 0..1.
 */
internal object SvgGradient {

    /** One gradient, with the units it was declared in. */
    class Parsed(
        val shading: KiteShading,
        /** True for the default `objectBoundingBox`: coordinates are 0..1 of the shape. */
        val objectBoundingBox: Boolean,
        /** `gradientTransform`, or null. */
        val transform: String?,
        /** `spreadMethod`: how the gradient continues past its ends (SVG 1.1, 13.2.2). */
        val spread: KiteGradientSpread = KiteGradientSpread.Pad,
        /**
         * The same geometry with the opacity of each stop as a grey level, for a
         * luminosity soft mask. Null when every stop is opaque.
         */
        val opacity: KiteShading? = null,
    )

    /**
     * Read the gradient at [el], following one `href` to a gradient that holds
     * the stops (the common "same stops, different geometry" idiom). [find] gives the element that an id in an element names. In userSpaceOnUse
     * units, [length] gives the user units of a coordinate by its attribute name.
     */
    fun parse(
        el: KiteXmlNode.Element,
        find: (id: String, from: KiteXmlNode.Element) -> KiteXmlNode.Element?,
        declaration: (KiteXmlNode.Element, String) -> String? = SvgStyles::inlineValue,
        length: (raw: String, name: String) -> Double? = { raw, _ -> raw.toDoubleOrNull() },
    ): Parsed? {
        val declared = stopsOf(el, find, declaration) ?: return null
        val spread = when ((attr(el, find, "spreadmethod") ?: attr(el, find, "spreadMethod"))?.trim()) {
            "reflect" -> KiteGradientSpread.Reflect
            "repeat" -> KiteGradientSpread.Repeat
            else -> KiteGradientSpread.Pad
        }
        val units = attr(el, find, "gradientunits") ?: attr(el, find, "gradientUnits")
        val objectBox = units?.trim() != "userSpaceOnUse"
        val transform = attr(el, find, "gradienttransform") ?: attr(el, find, "gradientTransform")

        fun n(name: String, fallback: Double, least: Double = Double.NEGATIVE_INFINITY): Double {
            val raw = attr(el, find, name)
            // A share of the viewport, as the defaults are: 100% is the default of x2 (SVG 2, 14.2.2 and 8.9; #1349).
            if (!objectBox) {
                return raw?.let { length(it.trim(), name) }?.takeIf { it.isFinite() && it >= least }
                    ?: length("${fallback * 100}%", name) ?: fallback
            }
            val s = raw?.trim() ?: return fallback
            // In objectBoundingBox units a percentage IS the fraction.
            val parsed = if (s.endsWith("%")) {
                s.dropLast(1).toDoubleOrNull()?.div(100.0)
            } else {
                s.removeSuffix("px").toDoubleOrNull()
            }
            return parsed?.takeIf { it.isFinite() && it >= least } ?: fallback
        }

        // A gradient vector with no length and an end circle with no radius paint one colour, that of the
        // last stop (SVG 2, 14.2.2 and 14.2.3). A shading of such coordinates paints nothing (#1367).
        val tag = el.tag.lowercase()
        val flat = when (tag) {
            "lineargradient" -> n("x1", 0.0) == n("x2", 1.0) && n("y1", 0.0) == n("y2", 0.0)
            else -> n("r", 0.5, least = 0.0) == 0.0
        }
        val stops = if (flat) declared.takeLast(1) else declared
        val fn = functionOf(stops) { channels(it.color) } ?: return null
        // A stop's opacity multiplies into the alpha of its colour (SVG 1.1, 13.2.4).
        val opacityFn = if (stops.all { it.alpha >= 1.0 }) null else functionOf(stops) { doubleArrayOf(it.alpha, it.alpha, it.alpha) }

        fun shading(function: KiteFunction): KiteShading? = when (tag) {
            "lineargradient" -> KiteShading.Axial(
                colorSpace = KiteColorSpace.DeviceRGB,
                background = null,
                bbox = null,
                coords = if (flat) doubleArrayOf(0.0, 0.0, 1.0, 0.0) else doubleArrayOf(n("x1", 0.0), n("y1", 0.0), n("x2", 1.0), n("y2", 0.0)),
                domain = doubleArrayOf(0.0, 1.0),
                function = function,
                extendStart = true,
                extendEnd = true,
            )
            "radialgradient" -> {
                val cx = n("cx", 0.5)
                val cy = n("cy", 0.5)
                val r = if (flat) 1.0 else n("r", 0.5, least = 0.0)
                KiteShading.Radial(
                    colorSpace = KiteColorSpace.DeviceRGB,
                    background = null,
                    bbox = null,
                    // The focal circle (fx, fy, fr) is the inner circle, with a radius of 0 unless fr gives one (SVG 2, 14.3.3).
                    coords = if (flat) doubleArrayOf(cx, cy, 0.0, cx, cy, r) else doubleArrayOf(if (attr(el, find, "fx") == null) cx else n("fx", 0.5), if (attr(el, find, "fy") == null) cy else n("fy", 0.5), n("fr", 0.0).coerceAtLeast(0.0), cx, cy, r),
                    domain = doubleArrayOf(0.0, 1.0),
                    function = function,
                    extendStart = true,
                    extendEnd = true,
                )
            }
            else -> null
        }
        return Parsed(shading(fn) ?: return null, objectBox, transform, spread, opacityFn?.let(::shading))
    }

    /** Whether the gradient at [el], or one its `href` chain names, has a stop. Without one it paints nothing. */
    fun hasStops(el: KiteXmlNode.Element, find: (id: String, from: KiteXmlNode.Element) -> KiteXmlNode.Element?): Boolean {
        val seen = HashSet<KiteXmlNode.Element>()
        var current: KiteXmlNode.Element? = el
        while (current != null && seen.add(current)) {
            if (current.children.any { it is KiteXmlNode.Element && it.tag.lowercase() == "stop" }) return true
            current = target(current, find)
        }
        return false
    }

    private class Stop(val offset: Double, val color: RgbColor, val alpha: Double)

    /** This gradient's stops, or the first referenced gradient that owns some. */
    private fun stopsOf(
        el: KiteXmlNode.Element,
        find: (id: String, from: KiteXmlNode.Element) -> KiteXmlNode.Element?,
        declaration: (KiteXmlNode.Element, String) -> String?,
    ): List<Stop>? {
        val seen = HashSet<KiteXmlNode.Element>()
        var current: KiteXmlNode.Element? = el
        while (current != null && seen.add(current)) {
            val own = current.children.filterIsInstance<KiteXmlNode.Element>()
                .filter { it.tag.lowercase() == "stop" }
                .mapNotNull { stop ->
                    val raw = stop.attrs["offset"]?.trim() ?: "0"
                    val parsed = if (raw.endsWith("%")) {
                        (raw.dropLast(1).toDoubleOrNull() ?: 0.0) / 100.0
                    } else {
                        raw.toDoubleOrNull() ?: 0.0
                    }
                    val offset = parsed.takeIf(Double::isFinite) ?: 0.0
                    val colorRaw = declaration(stop, "stop-color")
                        ?.let { if (it.trim().equals("currentcolor", ignoreCase = true)) currentColorOf(stop, declaration) else it }
                    val color = colorRaw?.let { CssValues.color(it) } ?: RgbColor.BLACK
                    val alpha = (colorRaw?.let { CssValues.alpha(it) } ?: 1.0) * opacityOf(declaration(stop, "stop-opacity"))
                    Stop(offset.coerceIn(0.0, 1.0), color, alpha)
                }
            if (own.isNotEmpty()) {
                // An offset below an earlier one is raised to it, and the order stays (SVG 2, 14.2.4.3; #1347).
                var largest = 0.0
                return own.map { stop -> largest = maxOf(largest, stop.offset); Stop(largest, stop.color, stop.alpha) }
            }
            current = target(current, find)
        }
        return null
    }

    /**
     * What `currentColor` means in [stop]: the `color` of the nearest element from the stop up that
     * declares one, since `color` inherits, and black, its initial value, without one (SVG 2, 13.3; #1382).
     */
    private fun currentColorOf(stop: KiteXmlNode.Element, declaration: (KiteXmlNode.Element, String) -> String?): String {
        var at: KiteXmlNode.Element? = stop
        while (at != null) {
            // CssValues.alpha answers null for inherit, currentColor and junk, which all leave the inherited colour.
            declaration(at, "color")?.takeIf { CssValues.alpha(it) != null }?.let { return it }
            at = at.parent
        }
        return "black"
    }

    /** A `stop-opacity` from 0 to 1, as a number or a percentage. Anything else is opaque. */
    private fun opacityOf(raw: String?): Double = SvgStyles.alphaValue(raw) ?: 1.0

    /** Stops to a stitched exponential function, PDF's own multi-stop shape, with [values] of each stop. */
    private fun functionOf(own: List<Stop>, values: (Stop) -> DoubleArray): KiteFunction? {
        if (own.isEmpty()) return null
        if (own.size == 1) {
            val c = values(own[0])
            return KiteFunction.Type2(doubleArrayOf(0.0, 1.0), null, c, c, 1.0)
        }
        // The colours of the first and the last stop hold outside them, whatever their offsets
        // (SVG 2, 14.2.2.1 and 14.2.3.1; #1348). The function covers 0 to 1, so it needs a stop at each end.
        val stops = buildList {
            own.first().let { if (it.offset > 0.0) add(Stop(0.0, it.color, it.alpha)) }
            addAll(own)
            own.last().let { if (it.offset < 1.0) add(Stop(1.0, it.color, it.alpha)) }
        }
        val subs = ArrayList<KiteFunction>(stops.size - 1)
        val bounds = ArrayList<Double>(stops.size - 2)
        val encode = ArrayList<Double>((stops.size - 1) * 2)
        for (i in 0 until stops.size - 1) {
            subs.add(
                KiteFunction.Type2(
                    doubleArrayOf(0.0, 1.0), null,
                    values(stops[i]), values(stops[i + 1]), 1.0,
                ),
            )
            // The function reads 0 and 1 past the ends of the gradient, where the first and the last stop
            // hold. Another stop at that very offset lies just inside, so it cannot take their place.
            if (i > 0) bounds.add(stops[i].offset.coerceIn(INSIDE, 1.0 - INSIDE))
            encode.add(0.0); encode.add(1.0)
        }
        return KiteFunction.Type3(
            domain = doubleArrayOf(0.0, 1.0),
            range = null,
            functions = subs,
            bounds = bounds.toDoubleArray(),
            encode = encode.toDoubleArray(),
        )
    }

    /** How far inside the gradient a stop at one of its ends stands, too little to see. */
    private const val INSIDE = 1e-6

    private fun channels(c: RgbColor) = doubleArrayOf(c.r, c.g, c.b)

    /** An attribute of this gradient, or of the one it references. */
    private fun attr(el: KiteXmlNode.Element, find: (id: String, from: KiteXmlNode.Element) -> KiteXmlNode.Element?, name: String): String? {
        val seen = HashSet<KiteXmlNode.Element>()
        var current: KiteXmlNode.Element? = el
        while (current != null && seen.add(current)) {
            current.attrs[name]?.let { return it }
            current = target(current, find)
        }
        return null
    }

    /** The gradient that the `href` of [el] names, if any. */
    private fun target(el: KiteXmlNode.Element, find: (id: String, from: KiteXmlNode.Element) -> KiteXmlNode.Element?): KiteXmlNode.Element? =
        hrefOf(el)?.let { find(it, el) }

    /** `href` / `xlink:href` as a bare id; the XML reader has dropped the prefix. */
    private fun hrefOf(el: KiteXmlNode.Element): String? =
        el.attrs["href"]?.trim()?.removePrefix("#")?.takeIf { it.isNotEmpty() }

}
