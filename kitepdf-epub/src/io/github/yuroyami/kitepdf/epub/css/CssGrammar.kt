package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.core.css.CssValues

/**
 * Which values CSS takes for a property, for the declarations that a script sets (#1257). A property
 * that this grammar does not know takes every value, so no declaration that a browser keeps is lost.
 * The layout itself is more lenient, and reads a value that a style sheet gives in its own way.
 */
internal object CssGrammar {

    /** The keywords that every property takes (CSS Cascade 5, 7.3). */
    val WIDE = setOf("inherit", "initial", "unset", "revert", "revert-layer")

    /** The value [v] as [property] takes it, its keywords in lower case, or null when it does not. */
    fun value(property: String, v: String): String? {
        val check = PROPERTIES[property.removePrefix("-webkit-").removePrefix("-epub-")] ?: return v
        val low = v.lowercase()
        // A keyword or a length is written in lower case. A function can hold a name or an address with a case of its own.
        if (!check(low)) return null
        if ('(' in v || '"' in v || '\'' in v) return v
        // A length of zero reads with its unit. A number, such as a `line-height` of 0, has none.
        return if (property != "line-height" && check("0px")) words(low).joinToString(" ") { if (it == "0") "0px" else it } else low
    }

    /** Whether each bracket and quote of [v] is closed. */
    fun balanced(v: String): Boolean {
        val open = ArrayList<Char>()
        var quote: Char? = null
        var i = 0
        while (i < v.length) {
            val c = v[i]
            when {
                c == '\\' -> i++
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c == '(' -> open += ')'
                c == '[' -> open += ']'
                c == ')' || c == ']' -> if (open.removeLastOrNull() != c) return false
                (c == '{' || c == '}' || c == ';' || c == '!') && open.isEmpty() -> return false
            }
            i++
        }
        return quote == null && open.isEmpty()
    }

    fun hasVariable(v: String): Boolean = v.lowercase().let { "var(" in it || "env(" in it }

    /** The words of [v], a function with its arguments as one of them. */
    fun words(v: String): List<String> = CssParser.splitTopLevel(v, ' ').filter { it.isNotEmpty() }

    /** The number that starts [v], and the unit after it, or null when [v] does not start with one. */
    private fun dimension(v: String): Pair<Double, String>? {
        var i = 0
        if (i < v.length && (v[i] == '+' || v[i] == '-')) i++
        val start = i
        while (i < v.length && v[i] in '0'..'9') i++
        var digits = i - start
        if (i + 1 < v.length && v[i] == '.' && v[i + 1] in '0'..'9') {
            i++
            while (i < v.length && v[i] in '0'..'9') { i++; digits++ }
        }
        if (digits == 0) return null
        if (i < v.length && v[i] == 'e') {
            var j = i + 1
            if (j < v.length && (v[j] == '+' || v[j] == '-')) j++
            if (j < v.length && v[j] in '0'..'9') {
                while (j < v.length && v[j] in '0'..'9') j++
                i = j
            }
        }
        return (v.substring(0, i).toDoubleOrNull() ?: return null) to v.substring(i)
    }

    private fun isMath(v: String) = v.endsWith(')') && v.substringBefore('(') in MATH

    fun number(v: String, min: Double = Double.NEGATIVE_INFINITY): Boolean =
        isMath(v) || dimension(v)?.let { (n, unit) -> unit.isEmpty() && n >= min } == true

    private fun integer(v: String) = isMath(v) || v.toIntOrNull() != null

    /** Whether [v] is a length, whose unit only zero can go without, or a percentage when [percent] allows it. */
    fun length(v: String, negative: Boolean = true, percent: Boolean = true): Boolean {
        if (isMath(v)) return true
        val (n, unit) = dimension(v) ?: return false
        if (n < 0 && !negative) return false
        return if (unit.isEmpty()) n == 0.0 else unit in LENGTH_UNITS || percent && unit == "%"
    }

    private fun angle(v: String) = isMath(v) || dimension(v)?.let { (_, unit) -> unit in ANGLE_UNITS } == true

    fun color(v: String): Boolean = v == "currentcolor" || CssValues.alpha(v) != null ||
        v in SYSTEM_COLORS || v.endsWith(')') && v.substringBefore('(') in COLOR_FUNCTIONS

    fun image(v: String): Boolean = v == "none" || v.endsWith(')') && v.substringBefore('(').let {
        it == "url" || it.endsWith("-gradient") || it.endsWith("image-set") || it == "cross-fade" || it == "element"
    }

    private fun oneOf(vararg names: String): (String) -> Boolean = names.toSet()::contains

    /** One to [max] words, each of which [check] takes. */
    private fun upTo(max: Int, check: (String) -> Boolean): (String) -> Boolean = { v -> words(v).let { it.size in 1..max && it.all(check) } }

    /** Values between commas, one for each layer. */
    private fun layers(check: (String) -> Boolean): (String) -> Boolean = { v ->
        CssParser.splitTopLevel(v, ',').map { it.trim() }.all { it.isNotEmpty() && check(it) }
    }

    /** Functions of [names] one after the other, or `none`. */
    private fun functions(names: Set<String>): (String) -> Boolean = { v ->
        v == "none" || words(v.replace(")", ") ")).let { it.isNotEmpty() && it.all { w -> w.endsWith(')') && w.substringBefore('(') in names } }
    }

    private val MATH = setOf("calc", "min", "max", "clamp", "round", "abs", "sign", "mod", "rem", "sin", "cos", "tan", "sqrt", "pow", "hypot", "exp", "log")
    private val LENGTH_UNITS = buildSet {
        addAll(listOf("px", "em", "rem", "ex", "rex", "ch", "rch", "cap", "rcap", "ic", "ric", "lh", "rlh", "cm", "mm", "q", "in", "pt", "pc"))
        for (size in listOf("", "s", "l", "d")) for (side in listOf("vw", "vh", "vi", "vb", "vmin", "vmax")) add(size + side)
        for (side in listOf("cqw", "cqh", "cqi", "cqb", "cqmin", "cqmax")) add(side)
    }
    private val ANGLE_UNITS = setOf("deg", "grad", "rad", "turn")
    private val COLOR_FUNCTIONS = setOf("rgb", "rgba", "hsl", "hsla", "hwb", "lab", "lch", "oklab", "oklch", "color", "color-mix", "light-dark")
    private val SYSTEM_COLORS = setOf(
        "accentcolor", "accentcolortext", "activetext", "buttonborder", "buttonface", "buttontext", "canvas", "canvastext", "field",
        "fieldtext", "graytext", "highlight", "highlighttext", "linktext", "mark", "marktext", "selecteditem", "selecteditemtext", "visitedtext",
    )
    val BORDER_STYLES = setOf("none", "hidden", "solid", "dotted", "dashed", "double", "groove", "ridge", "inset", "outset")
    private val TRANSFORMS = setOf(
        "matrix", "matrix3d", "translate", "translatex", "translatey", "translatez", "translate3d", "scale", "scalex", "scaley", "scalez",
        "scale3d", "rotate", "rotatex", "rotatey", "rotatez", "rotate3d", "skew", "skewx", "skewy", "perspective",
    )
    private val SIZES = setOf("min-content", "max-content", "fit-content", "stretch", "-webkit-fill-available", "-moz-available")
    private val POSITION = setOf("left", "right", "top", "bottom", "center")

    fun borderWidth(v: String): Boolean = v == "thin" || v == "medium" || v == "thick" || length(v, negative = false, percent = false)

    private fun size(vararg names: String): (String) -> Boolean = { v ->
        v in names || v in SIZES || v.startsWith("fit-content(") || length(v, negative = false)
    }

    private fun position(v: String) = words(v).let { w ->
        val names = w.filter { it in POSITION }
        w.size in 1..4 && w.all { it in POSITION || length(it) } && names.toSet().size == names.size - maxOf(0, names.count { it == "center" } - 1)
    }

    private fun backgroundSize(v: String) = v == "cover" || v == "contain" || upTo(2) { it == "auto" || length(it, negative = false) }(v)

    private fun repeat(v: String) = v == "repeat-x" || v == "repeat-y" || upTo(2) { it in REPEATS }(v)

    private val REPEATS = setOf("repeat", "no-repeat", "space", "round")

    /** What each property takes, given in lower case. */
    private val PROPERTIES: Map<String, (String) -> Boolean> = buildMap {
        for (p in listOf("width", "height", "min-width", "min-height", "inline-size", "block-size")) put(p, size("auto"))
        for (p in listOf("max-width", "max-height")) put(p, size("none"))
        put("flex-basis", size("auto", "content"))
        for (side in listOf("top", "right", "bottom", "left")) {
            put("margin-$side") { it == "auto" || length(it) }
            put("padding-$side") { length(it, negative = false) }
            put(side) { it == "auto" || length(it) }
            put("border-$side-width", ::borderWidth)
            put("border-$side-style", BORDER_STYLES::contains)
            put("border-$side-color", ::color)
        }
        for (p in listOf("color", "background-color", "text-decoration-color", "text-emphasis-color", "column-rule-color")) put(p, ::color)
        put("outline-color") { it == "auto" || it == "invert" || color(it) }
        put("caret-color") { it == "auto" || color(it) }
        put("outline-width", ::borderWidth)
        put("outline-style") { it == "auto" || it != "hidden" && it in BORDER_STYLES }
        put("outline-offset") { length(it, percent = false) }
        for (corner in listOf("top-left", "top-right", "bottom-right", "bottom-left")) put("border-$corner-radius", upTo(2) { length(it, negative = false) })
        put("border-spacing", upTo(2) { length(it, negative = false, percent = false) })
        put("border-collapse", oneOf("collapse", "separate"))
        put("font-size") { it in FONT_SIZES || length(it, negative = false) }
        put("font-weight") { it in FONT_WEIGHTS || isMath(it) || it.toDoubleOrNull()?.let { n -> n in 1.0..1000.0 } == true }
        put("font-style") { it == "normal" || it == "italic" || it == "oblique" || it.startsWith("oblique ") && angle(it.substring(8)) }
        put("line-height") { it == "normal" || number(it, min = 0.0) || length(it, negative = false) }
        for (p in listOf("letter-spacing", "word-spacing")) put(p) { it == "normal" || length(it) }
        put("text-indent") { v -> words(v).let { w -> w.count { length(it) } == 1 && w.all { length(it) || it == "hanging" || it == "each-line" } } }
        put("opacity") { number(it) || it.endsWith('%') && length(it) }
        put("z-index") { it == "auto" || integer(it) }
        put("order", ::integer)
        for (p in listOf("flex-grow", "flex-shrink")) put(p) { number(it, min = 0.0) }
        for (p in listOf("row-gap", "column-gap")) put(p) { it == "normal" || length(it, negative = false) }
        put("display") { v -> v in DISPLAYS || words(v).let { w -> w.size in 2..3 && w.all { it in DISPLAY_PARTS } } }
        put("position", oneOf("static", "relative", "absolute", "fixed", "sticky", "-webkit-sticky"))
        put("float", oneOf("left", "right", "none", "inline-start", "inline-end"))
        put("clear", oneOf("left", "right", "both", "none", "inline-start", "inline-end"))
        put("visibility", oneOf("visible", "hidden", "collapse"))
        for (p in listOf("overflow-x", "overflow-y")) put(p, oneOf("visible", "hidden", "clip", "scroll", "auto", "overlay"))
        put("text-align", oneOf("start", "end", "left", "right", "center", "justify", "match-parent", "-webkit-left", "-webkit-right", "-webkit-center"))
        put("text-align-last", oneOf("auto", "start", "end", "left", "right", "center", "justify", "match-parent"))
        put("text-transform", upTo(3, oneOf("none", "capitalize", "uppercase", "lowercase", "full-width", "full-size-kana", "math-auto")))
        put("white-space", upTo(3, oneOf("normal", "pre", "nowrap", "pre-wrap", "pre-line", "break-spaces", "collapse", "preserve", "preserve-breaks", "wrap")))
        put("vertical-align") { it in VERTICAL_ALIGNS || length(it) }
        put("box-sizing", oneOf("content-box", "border-box"))
        put("direction", oneOf("ltr", "rtl"))
        put("unicode-bidi", oneOf("normal", "embed", "isolate", "bidi-override", "isolate-override", "plaintext"))
        put("writing-mode", oneOf("horizontal-tb", "vertical-rl", "vertical-lr", "sideways-rl", "sideways-lr", "lr", "lr-tb", "rl", "rl-tb", "tb", "tb-rl"))
        put("flex-direction", oneOf("row", "row-reverse", "column", "column-reverse"))
        put("flex-wrap", oneOf("nowrap", "wrap", "wrap-reverse"))
        put("table-layout", oneOf("auto", "fixed"))
        put("caption-side", oneOf("top", "bottom", "block-start", "block-end", "inline-start", "inline-end"))
        put("empty-cells", oneOf("show", "hide"))
        put("box-decoration-break", oneOf("slice", "clone"))
        put("backface-visibility", oneOf("visible", "hidden"))
        put("transform-style", oneOf("flat", "preserve-3d"))
        put("object-fit", oneOf("fill", "contain", "cover", "none", "scale-down"))
        put("word-break", oneOf("normal", "break-all", "keep-all", "break-word", "auto-phrase"))
        for (p in listOf("overflow-wrap", "word-wrap")) put(p, oneOf("normal", "break-word", "anywhere"))
        put("hyphens", oneOf("none", "manual", "auto"))
        put("list-style-position", oneOf("inside", "outside"))
        put("list-style-image", ::image)
        put("text-decoration-line") { v -> v == "none" || words(v).let { w -> w.size == w.toSet().size && w.all { it in DECORATION_LINES } } }
        put("text-decoration-style", oneOf("solid", "double", "dotted", "dashed", "wavy"))
        put("text-decoration-thickness") { it == "auto" || it == "from-font" || length(it) }
        put("background-image", layers(::image))
        put("background-position", layers(::position))
        put("background-size", layers(::backgroundSize))
        put("background-repeat", layers(::repeat))
        put("background-attachment", layers(oneOf("scroll", "fixed", "local")))
        put("background-origin", layers(oneOf("border-box", "padding-box", "content-box")))
        put("background-clip", layers(oneOf("border-box", "padding-box", "content-box", "text", "border-area")))
        put("transform", functions(TRANSFORMS))
        put("pointer-events", oneOf("auto", "none", "visiblepainted", "visiblefill", "visiblestroke", "visible", "painted", "fill", "stroke", "bounding-box", "all"))
        put("user-select", oneOf("auto", "text", "none", "contain", "all"))
    }

    private val FONT_SIZES = setOf(
        "xx-small", "x-small", "small", "medium", "large", "x-large", "xx-large", "xxx-large", "smaller", "larger", "math", "-webkit-xxx-large",
    )
    private val FONT_WEIGHTS = setOf("normal", "bold", "bolder", "lighter")
    private val VERTICAL_ALIGNS = setOf("baseline", "sub", "super", "top", "middle", "bottom", "text-top", "text-bottom", "-webkit-baseline-middle")
    private val DECORATION_LINES = setOf("underline", "overline", "line-through", "blink")
    private val DISPLAY_PARTS = setOf("block", "inline", "run-in", "flow", "flow-root", "table", "flex", "grid", "ruby", "math", "list-item")
    private val DISPLAYS = DISPLAY_PARTS + setOf(
        "none", "contents", "inline-block", "inline-table", "inline-flex", "inline-grid", "block ruby", "table-row-group", "table-header-group",
        "table-footer-group", "table-row", "table-cell", "table-column-group", "table-column", "table-caption", "ruby-base", "ruby-text",
        "ruby-base-container", "ruby-text-container", "-webkit-box", "-webkit-inline-box", "-webkit-flex", "-webkit-inline-flex",
    )
}
