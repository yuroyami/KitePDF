package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.css.CssValues
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * Embedded author styles, with presentation hints before rules and inline
 * declarations last (SVG 1.1, 6.4 and 6.6; CSS 2.2, 6.4, #89). The immutable
 * result is shared by concurrent renders, including referenced definitions.
 *
 * [SvgSelector] says which selectors there are (#1358). A selector list
 * containing unsupported syntax is ignored as a whole, never shortened into
 * a selector that could match a different element (CSS 2.2, 4.1.7 and 5.2).
 *
 * [host] gives what the style sheets of a document that includes the SVG declare
 * for an element (#509). The host matched its own selectors, so they may be any
 * it supports. Its declarations come before this SVG's own rules in the document,
 * so they rank above presentation hints and below those rules of any specificity,
 * unless they are important. [hostVariables] are the custom properties that [root] inherits
 * from the elements of that document around it (CSS Variables 1, 2).
 */
internal class SvgStyles(
    private val root: KiteXmlNode.Element,
    private val host: ((KiteXmlNode.Element) -> String?)? = null,
    hostVariables: Map<String, String>? = null,
    /** True over a tree that a script changes: each element cascades when it is first asked for, until [forget] (#1377). */
    private val live: Boolean = false,
    /** What the `@media` rules and the `media` of a `<style>` are asked for. */
    private val media: CssMedia = CssMedia(300.0, 150.0),
) {
    /** The custom properties that an element declares itself, their values as written. Empty over a live tree. */
    private val variables = HashMap<KiteXmlNode.Element, Map<String, String>>()
    private val values: Map<KiteXmlNode.Element, Map<String, String>> = if (live) emptyMap() else cascadeAll()

    private val liveValues = HashMap<KiteXmlNode.Element, Map<String, String>>()
    private var liveRules: List<Rule>? = null

    /** What the selectors know about a live tree until it changes. */
    private var liveRound = SelectorRound(StyledTree)

    /** Cascades [el] again the next time, after a script changed its attributes. */
    fun forget(el: KiteXmlNode.Element) {
        liveValues.remove(el)
        liveRound = SelectorRound(StyledTree)
        forgetScopes()
    }

    /** Cascades every element again the next time, after a change that a selector looks at from elsewhere. */
    fun forgetAll() {
        liveValues.clear()
        liveRound = SelectorRound(StyledTree)
        forgetScopes()
    }

    private fun rulesNow(): List<Rule> = liveRules ?: rulesOf(elements()).also { liveRules = it }

    /** Whether the style of one element can change with the [attribute] of another, or with where another is when that is null. */
    fun looksAround(attribute: String?): Boolean =
        rulesNow().any { it.selector.looksAround && (attribute == null || attribute in it.selector.attributes) }

    /** What the cascade gives [el] in a live tree, or null when only its attributes style it. */
    private fun liveCascade(el: KiteXmlNode.Element): Map<String, String>? {
        val rules = rulesNow()
        if (rules.isEmpty() && host == null && "style" !in el.attrs) return null
        return liveValues.getOrPut(el) { cascade(el, rules, host?.invoke(el)?.let(::declarations).orEmpty(), liveRound) }
    }

    private fun elements(): List<KiteXmlNode.Element> {
        val elements = ArrayList<KiteXmlNode.Element>()
        val pending = ArrayList<KiteXmlNode.Element>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val el = pending.removeAt(pending.lastIndex)
            elements.add(el)
            for (i in el.children.indices.reversed()) {
                (el.children[i] as? KiteXmlNode.Element)?.let(pending::add)
            }
        }
        return elements
    }

    private fun rulesOf(elements: List<KiteXmlNode.Element>): List<Rule> {
        val rules = ArrayList<Rule>()
        for (el in elements) {
            if (el.tag != "style") continue
            val type = el.attrs["type"] ?: root.attrs["contentstyletype"] ?: "text/css"
            if (!type.trim().equals("text/css", ignoreCase = true)) continue
            if (!media.matches(el.attrs["media"].orEmpty())) continue
            val text = el.children.filterIsInstance<KiteXmlNode.Text>().joinToString("") { it.text }
            parseRules(withoutComments(text), media, 0, rules)
        }
        return rules
    }

    private fun cascadeAll(): Map<KiteXmlNode.Element, Map<String, String>> {
        val elements = elements()
        val rules = rulesOf(elements)
        // One rule can give a long value to thousands of elements, which then share what is read of it.
        val read = HashMap<String, List<Declaration>>()
        val hosted = if (host == null) emptyMap() else elements.mapNotNull { el ->
            host(el)?.let { css -> read.getOrPut(css) { declarations(css) } }?.takeIf { it.isNotEmpty() }?.let { el to it }
        }.toMap()
        val round = SelectorRound(StyledTree)
        // Most SVGs only carry presentation attributes. Keep that common path
        // as direct map reads, without copying each element's attribute map.
        val styled = if (rules.isNotEmpty()) elements
        else elements.filter { "style" in it.attrs || it in hosted }
        // Elements with the same rules share one map of custom properties, and all the maps have a limit,
        // since a short sheet can give a thousand of them to each element (#1345).
        val shared = HashMap<Map<String, String>, Map<String, String>>()
        var room = MAX_VARIABLES
        return styled.associateWith { el ->
            val winners = cascade(el, rules, hosted[el].orEmpty(), round)
            if (winners.keys.none { it.startsWith("--") }) winners else {
                val declared = winners.filterKeys { it.startsWith("--") }
                val known = shared[declared] ?: declared.takeIf { it.size <= room }?.also { shared[it] = it; room -= it.size }
                if (known != null) variables[el] = known
                winners.filterKeys { !it.startsWith("--") }
            }
        }
    }

    /** What [root] inherits. */
    private val outer = hostVariables?.let(SvgVariables::of) ?: SvgVariables.NONE

    private val lock = KiteLock()
    private var budget = SvgVariables.Budget()

    /** The scope of each element with custom properties of its own that was asked for. */
    private val scopes = HashMap<KiteXmlNode.Element, SvgVariables>()

    private fun forgetScopes(): Unit = lock.withLock {
        scopes.clear()
        budget = SvgVariables.Budget()
    }

    /** The custom properties that [el] declares itself. */
    private fun declaredBy(el: KiteXmlNode.Element): Map<String, String>? =
        if (live) liveCascade(el)?.filterKeys { it.startsWith("--") }?.takeIf { it.isNotEmpty() } else variables[el]

    /** The custom properties of [el] where it stands in the document: its own and those of its ancestors. */
    fun scopeOf(el: KiteXmlNode.Element): SvgVariables {
        if (!live && variables.isEmpty()) return outer
        return lock.withLock {
            val missing = ArrayList<Pair<KiteXmlNode.Element, Map<String, String>>>()
            var known = outer
            var at: KiteXmlNode.Element? = el
            while (at != null) {
                val scope = scopes[at]
                if (scope != null) { known = scope; break }
                declaredBy(at)?.let { missing += at to it }
                at = if (at === root) null else at.parent
            }
            for ((e, own) in missing.asReversed()) known = known.with(own, budget).also { scopes[e] = it }
            known
        }
    }

    /**
     * The custom properties of [el] inside an instance that a `<use>` makes, whose parent has [inherited]
     * (SVG 2, 5.6: an instance inherits from the `<use>`).
     */
    fun scopeUnder(inherited: SvgVariables, el: KiteXmlNode.Element, budget: SvgVariables.Budget): SvgVariables =
        declaredBy(el)?.let { inherited.with(it, budget) } ?: inherited

    /** The value of [name] for [el], whose variables come from [scope], or from its place in the document without one. */
    fun value(el: KiteXmlNode.Element, name: String, scope: SvgVariables? = null): String? {
        val cascaded = if (live) liveCascade(el) else values[el]
        val raw = when {
            cascaded != null -> cascaded[name]
            name in CSS_ONLY -> null
            else -> el.attrs[name]?.trim()?.takeUnless { '!' in it }
        }
        // The declared transform is the same property as `transform`.
        val property = if (name == DECLARED_TRANSFORM) "transform" else name
        // Without a value for its variable the property is unset, as if nothing declared it (CSS Variables 1, 3.1).
        val value = if (raw == null || !takesVariable(raw)) raw
        else (scope ?: scopeOf(el)).substitute(raw)?.trim()?.takeIf { validValue(property, it) }?.let { normalized(property, it) }
        // Keywords are case-insensitive (CSS Values 4, 2.4), and the readers compare with these two.
        return when {
            value.equals("currentcolor", ignoreCase = true) -> "currentColor"
            value.equals("none", ignoreCase = true) -> "none"
            else -> value
        }
    }

    /** The last long value and whether it takes a variable. A rule can give one to each element. */
    private var lastLong: Pair<String, Boolean>? = null

    private fun takesVariable(raw: String): Boolean {
        if (raw.length < LONG_VALUE) return hasVariable(raw)
        lastLong?.let { (text, takes) -> if (text == raw) return takes }
        return hasVariable(raw).also { lastLong = raw to it }
    }

    private class Declaration(val name: String, val value: String, val important: Boolean)
    private class Rule(val selector: SvgSelector<KiteXmlNode.Element>, val declarations: List<Declaration>)
    private class Winner(val declaration: Declaration, val inline: Boolean, val specificity: Int) {
        fun replaces(old: Winner): Boolean = when {
            declaration.important != old.declaration.important -> declaration.important
            inline != old.inline -> inline
            else -> specificity >= old.specificity // source order breaks a tie
        }
    }

    private fun cascade(
        el: KiteXmlNode.Element, rules: List<Rule>, hosted: List<Declaration>, round: SelectorRound<KiteXmlNode.Element>,
    ): Map<String, String> {
        val out = LinkedHashMap<String, Winner>()
        // Geometry and other XML attributes remain attributes, not CSS properties.
        for ((name, value) in el.attrs) {
            if (name in PROPERTIES && name !in CSS_ONLY && '!' !in value) out[name] = Winner(Declaration(name, value.trim(), false), false, 0)
        }
        var transforms = false
        fun offer(declaration: Declaration, inline: Boolean, specificity: Int) {
            val next = Winner(declaration, inline, specificity)
            val old = out[declaration.name]
            if (old == null || next.replaces(old)) {
                out[declaration.name] = next
                if (declaration.name == "transform") transforms = true
            }
        }
        for (declaration in hosted) offer(declaration, false, 0)
        for (rule in rules) {
            val specificity = rule.selector.specificityFor(el, round)
            if (specificity < 0) continue
            for (declaration in rule.declarations) offer(declaration, false, specificity)
        }
        for (declaration in declarations(el.attrs["style"].orEmpty())) offer(declaration, true, 0)
        val values = out.mapValues { it.value.declaration.value }
        // The attribute has a grammar of its own (CSS Transforms 1, 7), so the reader has to know which one it reads.
        return if (transforms) values + (DECLARED_TRANSFORM to values.getValue("transform")) else values
    }

    /** One paint of a shape, in the order that they normally come (SVG 2, 13.8). */
    enum class PaintStep { Fill, Stroke, Markers }

    companion object {
        private const val LONG_VALUE = 1000

        /** The most custom properties that the elements of one SVG keep, those with the same ones counted once. */
        private const val MAX_VARIABLES = 200_000

        /** The parts of [s] between spaces and commas, a function such as `rgb()` kept whole. */
        fun words(s: String): List<String> {
            val out = ArrayList<String>()
            val current = StringBuilder()
            var nesting = 0
            for (c in s) {
                if (c == '(') nesting++
                if (c == ')') nesting--
                if ((c.isWhitespace() || c == ',') && nesting == 0) {
                    if (current.isNotEmpty()) { out += current.toString(); current.clear() }
                } else {
                    current.append(c)
                }
            }
            if (current.isNotEmpty()) out += current.toString()
            return out
        }

        /** Whether [value] takes a part from a custom property. */
        private fun hasVariable(value: String): Boolean = value.contains("var(", ignoreCase = true)

        /** [value] as the readers of [name] compare it, with its keywords in one case. */
        private fun normalized(name: String, value: String): String = when {
            value.equals("currentcolor", ignoreCase = true) -> "currentColor"
            name in KEYWORDS -> value.lowercase()
            value.equals("none", ignoreCase = true) -> "none"
            else -> value
        }

        private val IMPORTANT = Regex("![ \\t\\n\\u000C\\r]*important[ \\t\\n\\u000C\\r]*$", RegexOption.IGNORE_CASE)
        private val LENGTH = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?(?:px|pt|pc|in|cm|mm|q|em|rem|ex|ch|vw|vh|vmin|vmax|%)?", RegexOption.IGNORE_CASE)
        private val MATH = Regex("(?:calc|min|max|clamp)\\([\\s\\S]*\\)", RegexOption.IGNORE_CASE)
        private val MATH_START = Regex("^(?:calc|min|max|clamp)\\(", RegexOption.IGNORE_CASE)
        private val BLEND_MODES = setOf(
            "normal", "multiply", "screen", "overlay", "darken", "lighten", "color-dodge", "color-burn",
            "hard-light", "soft-light", "difference", "exclusion", "hue", "saturation", "color", "luminosity",
            "plus-lighter",
        )

        /** How deep an at-rule in an at-rule is read. */
        const val MAX_NESTING = 16

        /** The marker longhands, which the `marker` shorthand sets together (SVG 2, 13.7.5). */
        private val MARKERS = listOf("marker-start", "marker-mid", "marker-end")

        /**
         * The properties the cascade keeps. One that is missing here reads as absent on every
         * element that has a cascaded map, its presentation attribute included (#1357).
         */
        internal val PROPERTIES = setOf(
            "color", "fill", "stroke", "stroke-width", "opacity", "fill-opacity", "stroke-opacity",
            "fill-rule", "display", "visibility", "transform", "clip-path", "font-size", "font-family",
            "font-weight", "font-style", "text-anchor", "stroke-dasharray", "stroke-dashoffset",
            "stroke-linecap", "stroke-linejoin", "stroke-miterlimit", "stop-color", "stop-opacity",
            "mask", "mask-type", "filter", "flood-color", "flood-opacity", "lighting-color",
            "color-interpolation-filters", "mix-blend-mode", "isolation", "image-rendering", "pointer-events",
            "marker", "marker-start", "marker-mid", "marker-end", "clip-rule", "overflow",
            "transform-origin", "transform-box", "translate", "rotate", "scale",
            "vector-effect", "paint-order",
            "letter-spacing", "word-spacing", "dominant-baseline", "alignment-baseline", "baseline-shift",
            "text-decoration", "text-decoration-line", "white-space", "direction", "unicode-bidi",
        )

        /** The values of `white-space` that keep each space. A line break is a space, as an SVG text has one line. */
        val KEPT_SPACE = setOf("pre", "pre-wrap", "break-spaces", "preserve")

        /** The lines that `text-decoration` can ask for. */
        val TEXT_LINES = setOf("underline", "overline", "line-through")

        /** The sizes that a keyword names, in user units (CSS Fonts 4, 2.5). */
        val FONT_SIZES = mapOf("xx-small" to "9", "x-small" to "10", "small" to "13", "medium" to "16", "large" to "18", "x-large" to "24", "xx-large" to "32", "xxx-large" to "48")
        /** The words that count from the font size around an element, as shares of it (CSS Fonts 4, 2.5.1). */
        val FONT_STEPS = mapOf("smaller" to 1 / 1.2, "larger" to 1.2)
        private val FONT_WEIGHTS = setOf("bold", "bolder", "lighter")

        /**
         * The longhands that SVG reads of the `font` shorthand [value], or null when it is in error (CSS Fonts 4,
         * 2.7). What it does not name gets its initial value.
         */
        private fun fontOf(value: String): Map<String, String>? {
            if (value.lowercase() == "inherit") return listOf("font-style", "font-weight", "font-size", "font-family").associateWith { "inherit" }
            var style = "normal"
            var weight = "normal"
            var rest = value
            while (true) {
                rest = rest.trimStart()
                val word = rest.takeWhile { !it.isWhitespace() }.lowercase()
                when {
                    word == "italic" || word == "oblique" -> style = word
                    word in FONT_WEIGHTS || word.length == 3 && word.all { it in '0'..'9' } -> weight = word
                    word == "normal" || word == "small-caps" || word.endsWith("condensed") || word.endsWith("expanded") -> {}
                    else -> break
                }
                rest = rest.drop(word.length)
            }
            // The size, a line height after a slash, which has no use here, and the family.
            val size = if (MATH_START.containsMatchIn(rest)) rest.substring(0, boundary(rest, rest.indexOf(')'), " /")) else rest.takeWhile { !it.isWhitespace() && it != '/' }
            var family = rest.drop(size.length).trimStart()
            if (family.startsWith('/')) family = family.drop(1).trimStart().dropWhile { !it.isWhitespace() }.trimStart()
            val length = FONT_SIZES[size.lowercase()] ?: size.takeIf { validValue("font-size", it) } ?: return null
            if (family.isEmpty()) return null
            return mapOf("font-style" to style, "font-weight" to weight, "font-size" to length, "font-family" to family)
        }

        /** `transform` when a style declares it, and not the attribute. */
        const val DECLARED_TRANSFORM = "css transform"

        /**
         * What is no presentation attribute (SVG 2, 6.6): `rotate` and `scale` are attributes of their
         * own on a text and on `feDisplacementMap`.
         */
        internal val CSS_ONLY = setOf("transform-box", "translate", "rotate", "scale", DECLARED_TRANSFORM)

        /** Properties whose values are keywords alone, kept in lower case. */
        private val KEYWORDS = setOf(
            "display", "visibility", "fill-rule", "clip-rule", "overflow", "font-style", "font-weight",
            "text-anchor", "stroke-linecap", "stroke-linejoin", "transform-box", "vector-effect", "paint-order",
            "dominant-baseline", "alignment-baseline", "text-decoration", "white-space", "direction", "unicode-bidi",
        )

        /** A CSS `<alpha-value>`, a number or a percentage, clamped to 0..1, or null for anything else (CSS Color 4, 4.2; #1354). */
        fun alphaValue(raw: String?): Double? {
            val s = raw?.trim() ?: return null
            val value = if (s.endsWith('%')) s.dropLast(1).toDoubleOrNull()?.div(100.0) else CssValues.number(s)
            return value?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
        }

        /**
         * The order in which `paint-order` puts the three paints of a shape (SVG 2, 13.8): the ones it
         * names first, then the others as they come normally. Null for a value in error.
         */
        fun paintOrderOf(raw: String): List<PaintStep>? {
            val named = words(raw.lowercase())
            if (named == listOf("normal")) return PaintStep.entries
            val steps = named.map { name -> PaintStep.entries.firstOrNull { it.name.lowercase() == name } ?: return null }
            if (steps.isEmpty() || steps.toSet().size != steps.size) return null
            return steps + PaintStep.entries.filter { it !in steps }
        }

        /** The same declaration grammar for a standalone gradient parser. */
        fun inlineValue(el: KiteXmlNode.Element, name: String): String? {
            var selected: Declaration? = null
            for (declaration in declarations(el.attrs["style"].orEmpty())) {
                if (declaration.name != name) continue
                if (selected?.important != true || declaration.important) selected = declaration
            }
            return selected?.value ?: el.attrs[name]
        }

        /** Adds the rules of the sheet [s] to [out], with those inside `@media`, `@supports` and `@layer` that hold. */
        private fun parseRules(s: String, media: CssMedia, depth: Int, out: MutableList<Rule>) {
            var at = 0
            while (at < s.length) {
                while (at < s.length && s[at].isWhitespace()) at++
                // CSS permits legacy HTML comment delimiters between rules.
                if (s.startsWith("<!--", at)) { at += 4; continue }
                if (s.startsWith("-->", at)) { at += 3; continue }
                val end = boundary(s, at, "{;}")
                if (end >= s.length) break
                if (s[end] != '{') { at = end + 1; continue }
                val close = closingBrace(s, end + 1)
                val prelude = s.substring(at, end).trim()
                if (prelude.startsWith('@')) {
                    // The inside of any other at-rule, such as @font-face, is not a list of rules.
                    val name = prelude.drop(1).takeWhile { it.isLetterOrDigit() || it == '-' }.lowercase()
                    val condition = prelude.drop(1 + name.length).trim()
                    val holds = when (name) {
                        "media" -> media.matches(condition)
                        "supports" -> !condition.startsWith("not", ignoreCase = true)
                        "layer" -> true
                        else -> false
                    }
                    if (holds && depth < MAX_NESTING) parseRules(s.substring(end + 1, close), media, depth + 1, out)
                } else {
                    SvgSelector.orNull(prelude, StyledTree)?.let { selector ->
                        val declarations = declarations(s.substring(end + 1, close))
                        if (declarations.isNotEmpty()) out.add(Rule(selector, declarations))
                    }
                }
                at = (close + 1).coerceAtMost(s.length)
            }
        }

        private fun declarations(raw: String): List<Declaration> {
            val s = withoutComments(raw)
            val out = ArrayList<Declaration>()
            var at = 0
            while (at < s.length) {
                val end = boundary(s, at, ";")
                val part = s.substring(at, end)
                val colon = part.indexOf(':')
                if (colon > 0) {
                    // The name of a custom property keeps its case (CSS Variables 1, 2).
                    val name = part.substring(0, colon).trim().let { if (it.startsWith("--")) it else it.lowercase() }
                        // The shorthand and the longhand set the same thing here, so the later one wins.
                        .let { if (it == "text-decoration-line") "text-decoration" else it }
                    val rawValue = part.substring(colon + 1).trim()
                    val important = IMPORTANT.find(rawValue)
                    val value = (if (important == null) rawValue else rawValue.substring(0, important.range.first)).trim()
                    if (name.length > 2 && name.startsWith("--")) {
                        out.add(Declaration(name, value, important != null))
                    } else if (name == "font") {
                        fontOf(value)?.forEach { (longhand, v) -> out.add(Declaration(longhand, v, important != null)) }
                    } else if (name in PROPERTIES && (hasVariable(value) || validValue(name, value)) && boundary(value, 0, "{}!") == value.length) {
                        // A value with a variable is checked once the variable has its value.
                        val normalized = if (hasVariable(value)) value else normalized(name, value)
                        val longhands = if (name == "marker") MARKERS else listOf(name)
                        for (longhand in longhands) out.add(Declaration(longhand, normalized, important != null))
                    }
                }
                at = end + 1
            }
            return out
        }

        /** Ignore unrecognised values before they can displace a valid fallback. */
        private fun validValue(name: String, value: String): Boolean {
            if (value.isEmpty()) return false
            val lower = value.lowercase()
            if (lower == "inherit") return true
            return when (name) {
                // CSS Color 4, 6.3: transparent is a colour too, transparent black (#1360).
                "color", "stop-color", "flood-color", "lighting-color" -> lower in setOf("currentcolor", "transparent") || CssValues.color(value) != null
                "fill", "stroke" -> lower in setOf("none", "currentcolor", "transparent") || CssValues.color(value) != null ||
                    (value.startsWith("url(") && value.indexOf(')') > 4)
                "fill-rule", "clip-rule" -> lower in setOf("nonzero", "evenodd")
                "marker", "marker-start", "marker-mid", "marker-end" -> lower == "none" || (lower.startsWith("url(") && value.indexOf(')') > 4)
                "overflow" -> lower in setOf("visible", "hidden", "clip", "scroll", "auto")
                "opacity", "fill-opacity", "stroke-opacity", "stop-opacity", "flood-opacity" -> alphaValue(value) != null
                "stroke-miterlimit" -> value.toDoubleOrNull()?.isFinite() == true
                "font-size" -> lower in FONT_SIZES || lower in FONT_STEPS || validValue("stroke-width", value)
                "stroke-width", "stroke-dashoffset" -> LENGTH.matches(value) || (MATH.matches(value) && SvgImage.lengthIn(value, SvgUnits(), 1.0) != null)
                "stroke-linecap" -> lower in setOf("butt", "round", "square")
                "stroke-linejoin" -> lower in setOf("miter", "miter-clip", "arcs", "round", "bevel")
                "vector-effect" -> lower.split(' ').all { it in setOf("none", "non-scaling-stroke", "non-scaling-size", "non-rotation", "fixed-position", "viewport", "screen", "") }
                "paint-order" -> paintOrderOf(lower) != null
                "text-anchor" -> lower in setOf("start", "middle", "end")
                "letter-spacing", "word-spacing" -> lower == "normal" || LENGTH.matches(value) || MATH.matches(value)
                "baseline-shift" -> lower in setOf("baseline", "sub", "super") || LENGTH.matches(value) || MATH.matches(value)
                "dominant-baseline", "alignment-baseline" -> SvgText.baseline(lower, FontSpec.SansSerif) != null
                "text-decoration" -> lower == "none" || lower.split(' ').any { it in TEXT_LINES }
                "white-space" -> lower in KEPT_SPACE || lower in setOf("normal", "nowrap", "pre-line", "collapse", "wrap")
                "direction" -> lower == "ltr" || lower == "rtl"
                "unicode-bidi" -> lower == "normal" || lower in SvgBidiScope.KINDS
                "color-interpolation-filters" -> lower in setOf("auto", "srgb", "linearrgb")
                "isolation" -> lower in setOf("auto", "isolate")
                "image-rendering" -> lower in setOf(
                    "auto", "smooth", "high-quality", "pixelated", "crisp-edges", "optimizespeed", "optimizequality",
                    "-webkit-optimize-contrast",
                )
                "mix-blend-mode" -> lower in BLEND_MODES
                "visibility" -> lower in setOf("visible", "hidden", "collapse")
                "font-style" -> lower in setOf("normal", "italic", "oblique") || lower.startsWith("oblique ") && CssTransform.angle(lower.substring(8)) != null
                "font-weight" -> lower in setOf("normal", "bold", "bolder", "lighter") || value.toIntOrNull()?.let { it in 100..900 } == true
                "transform", "transform-origin", "transform-box", "translate", "rotate", "scale" -> CssTransform.isValid(name, value)
                else -> true // Existing property parsers own their remaining value grammar.
            }
        }

        /** Find punctuation outside strings, escapes, functions and brackets. */
        private fun boundary(s: String, start: Int, delimiters: String): Int {
            var at = start
            var quote: Char? = null
            var parentheses = 0
            var brackets = 0
            while (at < s.length) {
                val c = s[at]
                if (c == '\\') { at += 2; continue }
                if (quote != null) {
                    if (c == quote) quote = null
                } else when {
                    c == '\'' || c == '"' -> quote = c
                    c == '(' -> parentheses++
                    c == ')' -> parentheses--
                    c == '[' -> brackets++
                    c == ']' -> brackets--
                    parentheses == 0 && brackets == 0 && c in delimiters -> return at
                }
                at++
            }
            return s.length
        }

        private fun closingBrace(s: String, start: Int): Int {
            var at = start
            var depth = 1
            while (at < s.length) {
                at = boundary(s, at, "{}")
                if (at == s.length) return at
                if (s[at] == '{') depth++ else depth--
                if (depth == 0) return at
                at++
            }
            return s.length
        }

        private fun withoutComments(s: String): String = buildString(s.length) {
            var at = 0
            var quote: Char? = null
            while (at < s.length) {
                val c = s[at]
                if (c == '\\' && at + 1 < s.length) {
                    append(c); append(s[at + 1]); at += 2; continue
                }
                if (quote == null && s.startsWith("/*", at)) {
                    val end = s.indexOf("*/", at + 2)
                    if (end < 0) break
                    append(' ') // Never join identifier fragments across a comment.
                    at = end + 2
                    continue
                }
                if (c == quote) quote = null else if (quote == null && (c == '\'' || c == '"')) quote = c
                append(c)
                at++
            }
        }
    }
}
