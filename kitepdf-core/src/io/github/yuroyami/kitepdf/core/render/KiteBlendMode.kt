package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode

/** The blend modes moved to KiteCanvas. This alias keeps source compatibility for one release cycle. */
@Deprecated(
    "Moved to KiteCanvas",
    ReplaceWith("KiteBlendMode", "io.github.yuroyami.kitecanvas.vector.KiteBlendMode"),
)
public typealias KiteBlendMode = io.github.yuroyami.kitecanvas.vector.KiteBlendMode

/** Parses a PDF `/BM` name. A name this reader does not recognize is [KiteBlendMode.Normal]. */
public fun KiteBlendMode.Companion.parse(name: String?): KiteBlendMode = parseOrNull(name) ?: KiteBlendMode.Normal

/** The mode [name] names, or null for a name this reader does not recognize (ISO 32000-1, Table 58; #782). */
internal fun KiteBlendMode.Companion.parseOrNull(name: String?): KiteBlendMode? = when (name) {
    "Normal", "Compatible" -> KiteBlendMode.Normal
    "Multiply" -> KiteBlendMode.Multiply
    "Screen" -> KiteBlendMode.Screen
    "Overlay" -> KiteBlendMode.Overlay
    "Darken" -> KiteBlendMode.Darken
    "Lighten" -> KiteBlendMode.Lighten
    "ColorDodge" -> KiteBlendMode.ColorDodge
    "ColorBurn" -> KiteBlendMode.ColorBurn
    "HardLight" -> KiteBlendMode.HardLight
    "SoftLight" -> KiteBlendMode.SoftLight
    "Difference" -> KiteBlendMode.Difference
    "Exclusion" -> KiteBlendMode.Exclusion
    "Hue" -> KiteBlendMode.Hue
    "Saturation" -> KiteBlendMode.Saturation
    "Color" -> KiteBlendMode.Color
    "Luminosity" -> KiteBlendMode.Luminosity
    else -> null
}
