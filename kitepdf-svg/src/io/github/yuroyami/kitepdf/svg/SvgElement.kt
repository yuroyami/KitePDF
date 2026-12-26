package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlText

/**
 * An element of an image that an [SvgBuilder] makes or an [SvgEditor] changes. What every element can
 * have is here, and [set] is for the rest:
 *
 * ```kotlin
 * rect(0.0, 0.0, 40.0, 20.0, fill = blue).apply {
 *     id = "card"
 *     opacity = 0.8
 *     transform = KiteMatrix.translation(10.0, 5.0)
 *     this["data-price"] = "12"
 * }
 * ```
 *
 * Two of them are equal when they are the same element of the same image.
 *
 * @property xml the element in the markup, for what has no name here.
 */
public class SvgElement internal constructor(public val xml: XmlElement) {

    /** The name of the element, such as `path`, without a prefix. */
    public val tag: String get() = xml.localName

    /** The value of the attribute [name], as the markup writes it, such as `viewBox` or `xlink:href`. Null when it is not there. */
    public operator fun get(name: String): String? = xml[name]

    /** Gives the attribute [name] a [value], or takes it out when that is null. The other attributes stay as they are written. */
    public operator fun set(name: String, value: String?) { xml[name] = value }

    /** Every attribute by its name, in the order of the markup. */
    public val attributes: Map<String, String> get() = xml.attributes

    /** The `id`. A reference to the old one does not follow. */
    public var id: String?
        get() = xml["id"]
        set(value) {
            // SVG 2, 5.10.1: at least one character, and no white space.
            require(value == null || (value.isNotEmpty() && value.none { it.isWhitespace() })) { "\"$value\" cannot be an id" }
            xml["id"] = value
        }

    /** The names in `class`. An empty list takes the attribute out. */
    public var classes: List<String>
        get() = xml["class"].orEmpty().split(' ', '\t', '\n', '\r', '\u000C').filter { it.isNotEmpty() }
        set(value) {
            require(value.all { name -> name.isNotEmpty() && name.none { it.isWhitespace() } }) { "$value has a name that cannot be a class" }
            xml["class"] = value.joinToString(" ").ifEmpty { null }
        }

    /** The matrix of `transform`, or null when there is none. Setting it writes a `matrix(...)`, whatever was there. */
    public var transform: KiteMatrix?
        get() = xml["transform"]?.let(SvgImage::parseTransform)
        set(value) {
            if (value != null) for (v in doubleArrayOf(value.a, value.b, value.c, value.d, value.e, value.f)) number(v)
            xml["transform"] = value?.toTransform()
        }

    /** How much of the element shows as a whole, from 0 to 1. */
    public var opacity: Double
        get() = style("opacity")?.trim()?.let { v -> if (v.endsWith('%')) v.dropLast(1).toDoubleOrNull()?.div(100) else v.toDoubleOrNull() }?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 1.0
        set(value) {
            requireShare("opacity", value)
            setStyle("opacity", if (value == 1.0) null else number(value))
        }

    /** How the element as a whole mixes with what is under it. */
    public var blendMode: KiteBlendMode
        get() = style("mix-blend-mode")?.trim()?.lowercase()?.let { v -> KiteBlendMode.entries.firstOrNull { it.css == v } } ?: KiteBlendMode.Normal
        set(value) { setStyle("mix-blend-mode", if (value == KiteBlendMode.Normal) null else value.css) }

    /** Shows the element inside [clip] only. Null shows all of it. */
    public fun setClip(clip: SvgClip?) { setStyle("clip-path", clip?.let { "url(#${it.id})" }) }

    /** Shows the element as far as [mask] lets it through. Null shows all of it. */
    public fun setMask(mask: SvgMask?) { setStyle("mask", mask?.let { "url(#${it.id})" }) }

    /** Fills it with [paint]. Null leaves that to the elements around it. */
    public fun setFill(paint: SvgPaint?) {
        setStyle("fill", paint?.value)
        setStyle("fill-opacity", paint?.opacity?.takeIf { it < 1.0 }?.let(::number))
    }

    /** Draws a line along it. Null leaves that to the elements around it. */
    public fun setStroke(stroke: SvgStroke?) {
        setStyle("stroke", stroke?.paint?.value)
        setStyle("stroke-width", stroke?.width?.takeIf { it != 1.0 }?.let(::number))
        setStyle("stroke-opacity", stroke?.paint?.opacity?.takeIf { it < 1.0 }?.let(::number))
        setStyle("stroke-linecap", stroke?.cap?.takeIf { it != SvgLineCap.Butt }?.name?.lowercase())
        setStyle("stroke-linejoin", stroke?.join?.takeIf { it != SvgLineJoin.Miter }?.name?.lowercase())
        setStyle("stroke-miterlimit", stroke?.miterLimit?.takeIf { it != 4.0 }?.let(::number))
        setStyle("stroke-dasharray", stroke?.dashes?.takeIf { it.isNotEmpty() }?.joinToString(" ", transform = ::number))
        setStyle("stroke-dashoffset", stroke?.dashOffset?.takeIf { it != 0.0 }?.let(::number))
    }

    /** Puts marks at the first point, at the points between, and at the last point of a line. Null takes one away. */
    public fun setMarkers(start: SvgMarker? = null, middle: SvgMarker? = null, end: SvgMarker? = null) {
        // One for all three points, which would win over the attributes.
        setStyle("marker", null)
        xml["marker"] = null
        setStyle("marker-start", start?.let { "url(#${it.id})" })
        setStyle("marker-mid", middle?.let { "url(#${it.id})" })
        setStyle("marker-end", end?.let { "url(#${it.id})" })
    }

    /**
     * The value of the CSS property [name] that the element itself has: from its `style`, or else from
     * the attribute of that name. Null when it has none, and it may then have one from a style sheet or from an
     * element around it.
     */
    public fun style(name: String): String? =
        StyleText.find(xml["style"].orEmpty(), name)?.value ?: if (name in PRESENTATION) xml[name] else null

    /**
     * Gives the CSS property [name] a [value], or takes it out when that is null: in `style` where it
     * is there already, else in the attribute of that name. A property that has no attribute, such
     * as `mix-blend-mode`, goes into `style`.
     *
     * A rule of a `<style>` in the image wins over an attribute (SVG 2, 6.6). [inStyle] writes to
     * `style`, which wins over such a rule, and [important] adds `!important`, which wins over one that
     * has it too.
     */
    public fun setStyle(name: String, value: String?, inStyle: Boolean = false, important: Boolean = false) {
        require(StyleText.isName(name)) { "\"$name\" is no name of a CSS property" }
        require(value == null || StyleText.isValue(value)) { "\"$value\" is no value of a CSS property" }
        val style = xml["style"].orEmpty()
        if (value == null) {
            StyleText.without(style, name).let { if (it != style) xml["style"] = it.ifBlank { null } }
            if (name in PRESENTATION) xml[name] = null
            return
        }
        if (inStyle || important || name !in PRESENTATION || StyleText.find(style, name) != null) {
            xml["style"] = StyleText.with(style, name, value, important)
        } else {
            xml[name] = value
        }
    }

    /** The title of the element, which a browser shows as a tooltip and a screen reader reads. Null takes it out. */
    public var title: String?
        get() = xml.child("title")?.text
        set(value) = setNote("title", value)

    /** A longer text about the element, for those who cannot see it. Null takes it out. */
    public var description: String?
        get() = xml.child("desc")?.text
        set(value) = setNote("desc", value)

    private fun setNote(name: String, value: String?) {
        val there = xml.child(name)
        when {
            value == null -> there?.remove(ownLine = true)
            there != null -> there.text = value
            else -> {
                val note = XmlElement(prefixed(name)).also { it.text = value }
                // SVG 2, 5.7: the title comes first for the programs of SVG 1.1. A style rule can count the
                // children from the front, such as `:nth-child(2)`, and then the note goes behind them (#1412).
                if (SvgCss.countsChildren(xml)) return xml.append(note, ownLine = xml.elements.any())
                val before = if (name == "desc") xml.child("title") else null
                val first = xml.children.firstOrNull()
                when {
                    before != null -> xml.insertAfter(note, before, ownLine = true)
                    first == null -> xml.append(note)
                    else -> (xml.elements.firstOrNull() ?: first).let { xml.insertBefore(note, it, ownLine = true) }
                }
            }
        }
    }

    /** The name in the prefix that the element itself has, for a file that writes `svg:path`. */
    internal fun prefixed(name: String): String = if (xml.prefix.isEmpty()) name else "${xml.prefix}:$name"

    /** The text of the element and of those in it. Setting it replaces everything in the element. */
    public var text: String
        get() = xml.text
        set(value) {
            val only = xml.children.singleOrNull() as? XmlText
            if (only != null) only.text = value else xml.text = value
        }

    /** The element around this one, or null for the outermost. */
    public val parent: SvgElement? get() = xml.parent?.let(::SvgElement)

    /** The elements right inside this one, in order. */
    public val elements: List<SvgElement> get() = xml.elements.map(::SvgElement)

    /** Every element inside this one, in the order of the markup. */
    public fun descendants(): Sequence<SvgElement> = xml.descendants().map(::SvgElement)

    override fun equals(other: Any?): Boolean = other is SvgElement && other.xml === xml
    override fun hashCode(): Int = xml.hashCode()

    /** The markup of the element. */
    override fun toString(): String = xml.markup

    internal companion object {
        /** The properties that SVG has as attributes too (SVG 2, 6.6), except the geometry, which is an attribute first. */
        val PRESENTATION: Set<String> = setOf(
            "alignment-baseline", "baseline-shift", "clip", "clip-path", "clip-rule", "color", "color-interpolation", "color-interpolation-filters",
            "color-rendering", "cursor", "direction", "display", "dominant-baseline", "fill", "fill-opacity", "fill-rule", "filter", "flood-color",
            "flood-opacity", "font-family", "font-size", "font-size-adjust", "font-stretch", "font-style", "font-variant", "font-weight",
            "glyph-orientation-horizontal", "glyph-orientation-vertical", "image-rendering", "letter-spacing", "lighting-color",
            "marker-end", "marker-mid", "marker-start", "mask", "mask-type", "opacity", "overflow", "paint-order", "pointer-events",
            "shape-rendering", "stop-color", "stop-opacity", "stroke", "stroke-dasharray", "stroke-dashoffset", "stroke-linecap",
            "stroke-linejoin", "stroke-miterlimit", "stroke-opacity", "stroke-width", "text-anchor", "text-decoration", "text-overflow",
            "text-rendering", "transform-origin", "unicode-bidi", "vector-effect", "visibility", "white-space", "word-spacing", "writing-mode",
        )
    }
}

/** The text of a `style` attribute: a list of declarations, of which one changes and the others stay as they are written. */
internal object StyleText {

    /** A declaration and where it stands, up to its semicolon. */
    class Declaration(val name: String, val value: String, val important: Boolean, val start: Int, val end: Int)

    private val NAME = Regex("-{0,2}[A-Za-z_][A-Za-z0-9_-]*")
    private val IMPORTANT = Regex("\\s*!\\s*important\\s*$", RegexOption.IGNORE_CASE)

    fun isName(name: String): Boolean = NAME.matches(name)

    /** Whether [value] stays inside its declaration. */
    fun isValue(value: String): Boolean = value.isNotBlank() && endOf(value, 0) == value.length && '{' !in value && '}' !in value && '!' !in value

    /** Where the declaration that holds [from] ends: at a semicolon outside strings, comments and brackets. */
    private fun endOf(s: String, from: Int): Int {
        var i = from
        var quote = ' '
        var depth = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' -> i++
                quote != ' ' -> if (c == quote) quote = ' '
                c == '"' || c == '\'' -> quote = c
                s.startsWith("/*", i) -> { i = s.indexOf("*/", i + 2).let { if (it < 0) s.length else it + 1 } }
                c == '(' || c == '[' -> depth++
                c == ')' || c == ']' -> if (depth > 0) depth--
                c == ';' && depth == 0 -> return i
            }
            i++
        }
        // Something that is still open would take in what follows.
        return if (quote != ' ' || depth > 0) s.length + 1 else s.length
    }

    fun declarations(s: String): List<Declaration> {
        val out = ArrayList<Declaration>()
        var at = 0
        while (at < s.length) {
            val end = endOf(s, at).coerceAtMost(s.length)
            var start = at
            while (start < end && (s[start].isWhitespace() || s.startsWith("/*", start))) {
                if (s[start].isWhitespace()) start++ else start = s.indexOf("*/", start + 2).let { if (it < 0) end else it + 2 }
            }
            val colon = s.indexOf(':', start)
            if (colon in start until end) {
                val name = s.substring(start, colon).trim().lowercase()
                val raw = s.substring(colon + 1, end)
                val important = IMPORTANT.find(raw)
                out.add(Declaration(name, (if (important == null) raw else raw.substring(0, important.range.first)).trim(), important != null, start, end))
            }
            at = end + 1
        }
        return out
    }

    /** The declaration of [name] that counts: the last one, or the last important one. */
    fun find(s: String, name: String): Declaration? {
        val all = declarations(s).filter { it.name == name.lowercase() }
        return all.lastOrNull { it.important } ?: all.lastOrNull()
    }

    fun with(s: String, name: String, value: String, important: Boolean): String {
        val there = find(s, name)
        val text = "$name:$value${if (important || there?.important == true) " !important" else ""}"
        if (there != null) return s.substring(0, there.start) + text + s.substring(there.end)
        val before = s.trimEnd()
        return if (before.isEmpty()) text else if (before.endsWith(';')) "$before$text" else "$before;$text"
    }

    fun without(s: String, name: String): String {
        var out = s
        for (d in declarations(s).filter { it.name == name.lowercase() }.asReversed()) {
            out = out.substring(0, d.start) + out.substring((d.end + 1).coerceAtMost(out.length)).let { if (d.start == 0) it.trimStart() else it }
        }
        return if (out == s) s else out.trim().let { if (s.trimEnd().endsWith(';')) it else it.removeSuffix(";") }
    }
}
