package io.github.yuroyami.kitepdf.epub.css

/** The shorthands that a script's declarations split into longhands and join from them (CSSOM, 6.6.1 and 6.7.2; #1257). */
internal object CssShorthands {

    /** A shorthand, its [longhands], and what joins and splits their values. One that the layout does not read is not [written] in the text of a block. */
    class Shorthand(
        val name: String, val longhands: List<String>, val split: (String) -> List<String>?, val join: (List<String>) -> String?,
        val written: Boolean = true,
    )

    /** The values of the longhands of [shorthand] that [value] gives, in their order, or null when CSS rejects it. */
    fun split(shorthand: Shorthand, value: String): List<String>? {
        val values = shorthand.split(value) ?: return null
        return shorthand.longhands.indices.map { i -> CssGrammar.value(shorthand.longhands[i], values[i]) ?: return null }
    }

    /** The value of [shorthand] whose longhands have [values], or null when it can not say them. */
    fun join(shorthand: Shorthand, values: List<String>): String? {
        val wide = values.count { it in CssGrammar.WIDE }
        if (wide > 0) return values[0].takeIf { v -> values.all { it == v } }
        return if (values.any(CssGrammar::hasVariable)) null else shorthand.join(values)
    }

    /** The shorthands that [longhand] is part of and that a block is written with, the one with the most longhands first. */
    fun of(longhand: String): List<Shorthand> = byLonghand[longhand].orEmpty()

    private val SIDES = listOf("top", "right", "bottom", "left")
    private val PARTS = listOf("width", "style", "color")

    /** The initial width, style and colour of a border, an outline and a column rule. */
    private val LINE = listOf("medium", "none", "currentcolor")

    private fun fourSides(v: String): List<String>? = CssGrammar.words(v).let { w ->
        when (w.size) {
            1 -> List(4) { w[0] }
            2 -> listOf(w[0], w[1], w[0], w[1])
            3 -> listOf(w[0], w[1], w[2], w[1])
            4 -> w
            else -> null
        }
    }

    private fun joinSides(v: List<String>): String = when {
        v[1] != v[3] -> v.joinToString(" ")
        v[0] != v[2] -> "${v[0]} ${v[1]} ${v[2]}"
        v[0] != v[1] -> "${v[0]} ${v[1]}"
        else -> v[0]
    }

    private fun sides(name: String, longhands: List<String>, written: Boolean = true) = Shorthand(name, longhands, ::fourSides, ::joinSides, written)

    /** Up to two values, of which the second is the first when it is not there. */
    private fun pair(name: String, first: String, second: String) = Shorthand(
        name, listOf(first, second),
        split = { v -> CssGrammar.words(v).let { w -> if (w.size in 1..2) listOf(w[0], w.last()) else null } },
        join = { if (it[0] == it[1]) it[0] else "${it[0]} ${it[1]}" },
    )

    private val ALIGN_WORDS = setOf(
        "normal", "stretch", "center", "start", "end", "flex-start", "flex-end", "self-start", "self-end", "baseline",
    )
    private val SPACE_WORDS = setOf("normal", "stretch", "center", "start", "end", "flex-start", "flex-end", "baseline", "space-between", "space-around", "space-evenly")

    /** The longhands of `place-items`, `place-self` and `place-content` (CSS Box Alignment 3, 5.4, 6.3 and 6.6). */
    val PLACES: Map<String, List<String>> = listOf("items", "self", "content").associate { "place-$it" to listOf("align-$it", "justify-$it") }

    /** The value along the block axis and the one along the inline axis that [v] gives the shorthand [name], or null when it is not valid. */
    fun places(name: String, v: String): List<String>? {
        val content = name == "place-content"
        val known = (if (content) SPACE_WORDS else ALIGN_WORDS) + if (name == "place-self") setOf("auto") else emptySet()
        val parts = ArrayList<String>()
        var before = ""
        for (word in CssGrammar.words(v).map { it.lowercase() }) {
            if (before.isEmpty() && word in setOf("first", "last", "safe", "unsafe")) { before = word; continue }
            // `left`, `right` and `legacy` are of the inline axis alone.
            val inline = parts.size == 1 && (word == "left" || word == "right" || word == "legacy" && name == "place-items")
            if (word !in known && !inline) return null
            if (before.isNotEmpty() && (before == "first" || before == "last") != (word == "baseline")) return null
            parts += "$before $word".trim()
            before = ""
        }
        if (before.isNotEmpty() || parts.size !in 1..2) return null
        // The lines of a baseline have no such place along the inline axis.
        return if (parts.size == 2) parts else listOf(parts[0], if (content && parts[0].endsWith("baseline")) "start" else parts[0])
    }

    private fun place(name: String) = Shorthand(
        name, PLACES.getValue(name), split = { places(name, it) }, join = { if (it[0] == it[1]) it[0] else "${it[0]} ${it[1]}" },
    )

    /** Gives each word of [v] to the first of [longhands] that takes it and has none yet; a longhand with no word takes its [initial] value. */
    private fun anyOrder(v: String, longhands: List<String>, initial: List<String>): List<String>? {
        val out = arrayOfNulls<String>(longhands.size)
        val words = CssGrammar.words(v)
        if (words.isEmpty() || words.size > longhands.size) return null
        for (w in words) {
            val at = longhands.indices.firstOrNull { out[it] == null && CssGrammar.value(longhands[it], w) != null } ?: return null
            out[at] = w
        }
        return longhands.indices.map { out[it] ?: initial[it] }
    }

    /** The values that are not [initial], or [none] when all are. */
    private fun joinSet(values: List<String>, initial: List<String>, none: String): String =
        values.filterIndexed { i, v -> v != initial[i] }.joinToString(" ").ifEmpty { none }

    private fun line(name: String) = Shorthand(
        name, PARTS.map { "$name-$it" }, split = { anyOrder(it, PARTS.map { p -> "$name-$p" }, LINE) }, join = { joinSet(it, LINE, "none") },
    )

    private val BORDER = Shorthand(
        "border", PARTS.flatMap { part -> SIDES.map { "border-$it-$part" } },
        split = { v -> anyOrder(v, PARTS.map { "border-top-$it" }, LINE)?.flatMap { part -> List(4) { part } } },
        join = { v ->
            val parts = v.chunked(4)
            if (parts.any { side -> side.any { it != side[0] } }) null else joinSet(parts.map { it[0] }, LINE, "none")
        },
    )

    private val BACKGROUND_PARTS = listOf("image", "position", "size", "repeat", "attachment", "origin", "clip")
    private val BACKGROUND_INITIAL = listOf("none", "0% 0%", "auto", "repeat", "scroll", "padding-box", "border-box")

    /** One layer of a `background` as the values of [BACKGROUND_PARTS] and its colour, or null when CSS rejects it (CSS Backgrounds 3, 3.10). */
    private fun backgroundLayer(layer: String): List<String?>? {
        val out = arrayOfNulls<String>(BACKGROUND_PARTS.size)
        var color: String? = null
        val position = ArrayList<String>()
        val repeat = ArrayList<String>()
        val boxes = ArrayList<String>()
        val size = ArrayList<String>()
        var inSize = false
        // A slash stands between the position and the size, with or without spaces around it.
        val words = CssGrammar.words(layer).flatMap { w ->
            if ('/' !in w || '(' in w || '"' in w) listOf(w) else w.split("/").flatMapIndexed { i, p -> if (i > 0) listOf("/", p) else listOf(p) }.filter { it.isNotEmpty() }
        }
        for (w in words) {
            val low = w.lowercase()
            if (inSize && size.size < 2 && CssGrammar.value("background-size", (size + low).joinToString(" ")) != null) {
                size += low
                continue
            }
            if (inSize && size.isEmpty()) return null
            inSize = false
            when {
                w == "/" -> if (position.isEmpty() || size.isNotEmpty()) return null else inSize = true
                out[0] == null && CssGrammar.image(low) -> out[0] = w
                CssGrammar.value("background-attachment", low) != null -> if (out[4] == null) out[4] = low else return null
                CssGrammar.value("background-clip", low) != null -> boxes += low
                CssGrammar.value("background-repeat", low) != null -> repeat += low
                CssGrammar.value("background-position", low) != null -> if (size.isEmpty()) position += low else return null
                color == null && CssGrammar.color(low) -> color = low
                else -> return null
            }
        }
        if ((inSize && size.isEmpty()) || boxes.size > 2 || words.isEmpty()) return null
        if (position.isNotEmpty()) out[1] = CssGrammar.value("background-position", position.joinToString(" ")) ?: return null
        if (size.isNotEmpty()) out[2] = CssGrammar.value("background-size", size.joinToString(" "))
        if (repeat.isNotEmpty()) out[3] = repeat.joinToString(" ")
        if (boxes.isNotEmpty()) { out[5] = boxes.firstOrNull { it != "text" }; out[6] = boxes.last() }
        return out.mapIndexed { i, v -> v ?: BACKGROUND_INITIAL[i] } + color
    }

    private val BACKGROUND = Shorthand(
        "background", BACKGROUND_PARTS.map { "background-$it" } + "background-color",
        split = split@{ v ->
            val layers = CssParser.splitTopLevel(v, ',').map { backgroundLayer(it.trim()) ?: return@split null }
            // Only the last layer has a colour.
            if (layers.isEmpty() || layers.dropLast(1).any { it.last() != null }) return@split null
            BACKGROUND_PARTS.indices.map { i -> layers.joinToString(", ") { it[i].orEmpty() } } + (layers.last().last() ?: "transparent")
        },
        join = join@{ values ->
            val lists = values.dropLast(1).map { v -> CssParser.splitTopLevel(v, ',').map { it.trim() } }
            val count = lists[0].size
            if (lists.any { it.size != count }) return@join null
            (0 until count).joinToString(", ") { k ->
                val layer = lists.map { it[k] }
                val words = ArrayList<String>()
                if (layer[0] != BACKGROUND_INITIAL[0]) words += layer[0]
                val sized = layer[2] != BACKGROUND_INITIAL[2]
                if (sized || layer[1] != BACKGROUND_INITIAL[1]) words += if (sized) "${layer[1]} / ${layer[2]}" else layer[1]
                for (i in 3..4) if (layer[i] != BACKGROUND_INITIAL[i]) words += layer[i]
                if (layer[5] != BACKGROUND_INITIAL[5] || layer[6] != BACKGROUND_INITIAL[6]) words += if (layer[5] == layer[6]) layer[5] else "${layer[5]} ${layer[6]}"
                if (k == count - 1 && values.last() != "transparent") words += values.last()
                words.joinToString(" ").ifEmpty { "none" }
            }
        },
    )

    private val FONT = Shorthand(
        "font", listOf("font-style", "font-variant", "font-weight", "font-stretch", "font-size", "line-height", "font-family"),
        split = split@{ v ->
            val out = arrayOfNulls<String>(4)
            // A slash may stand apart from the size and the line height around it.
            val words = CssGrammar.words(v.replace(SLASH, "/"))
            var i = 0
            while (i < words.size) {
                val low = words[i].lowercase()
                when {
                    low == "normal" -> {}
                    out[0] == null && CssGrammar.value("font-style", low) != null -> out[0] = low
                    out[1] == null && low == "small-caps" -> out[1] = low
                    out[2] == null && CssGrammar.value("font-weight", low) != null -> out[2] = low
                    out[3] == null && low in STRETCHES -> out[3] = low
                    else -> break
                }
                i++
            }
            // The size ends the first part, and the rest is the family, both of which a font must have.
            if (i > 4 || i >= words.size - 1) return@split null
            val size = words[i].substringBefore('/')
            val line = if ('/' in words[i]) words[i].substringAfter('/') else "normal"
            out.map { it ?: "normal" } + listOf(size, line, words.drop(i + 1).joinToString(" "))
        },
        join = { v ->
            val size = if (v[5] == "normal") v[4] else "${v[4]}/${v[5]}"
            (v.take(4).filter { it != "normal" } + size + v[6]).joinToString(" ")
        },
    )

    private val FLEX = Shorthand(
        "flex", listOf("flex-grow", "flex-shrink", "flex-basis"),
        split = split@{ v ->
            if (v.lowercase() == "none") return@split listOf("0", "0", "auto")
            val numbers = ArrayList<String>()
            var basis: String? = null
            for (w in CssGrammar.words(v)) when {
                numbers.size < 2 && CssGrammar.value("flex-grow", w) != null -> numbers += w
                basis == null -> basis = w
                else -> return@split null
            }
            if (numbers.isEmpty() && basis == null) return@split null
            listOf(numbers.getOrElse(0) { "1" }, numbers.getOrElse(1) { "1" }, basis ?: "0%")
        },
        join = { it.joinToString(" ") },
    )

    private val CORNERS = listOf("top-left", "top-right", "bottom-right", "bottom-left").map { "border-$it-radius" }

    private val RADIUS = Shorthand(
        "border-radius", CORNERS,
        split = split@{ v ->
            val halves = v.split('/').map { fourSides(it.trim()) ?: return@split null }
            when (halves.size) {
                1 -> halves[0]
                2 -> List(4) { "${halves[0][it]} ${halves[1][it]}" }
                else -> null
            }
        },
        join = { v ->
            val across = v.map { CssGrammar.words(it)[0] }
            val down = v.map { CssGrammar.words(it).last() }
            if (across == down) joinSides(across) else "${joinSides(across)} / ${joinSides(down)}"
        },
    )

    private fun set(name: String, longhands: List<String>, initial: List<String>, none: String = initial[0]) =
        Shorthand(name, longhands, split = { anyOrder(it, longhands, initial) }, join = { joinSet(it, initial, none) })

    /** `list-style`, whose one `none` is of the type and of the image (CSS Lists 3, 3.4). */
    private val LIST_STYLE = Shorthand(
        "list-style", listOf("list-style-position", "list-style-image", "list-style-type"),
        split = split@{ v ->
            val words = CssGrammar.words(v)
            val rest = words.filter { it.lowercase() != "none" }
            if (words.size > 3 || words.size - rest.size > 2) return@split null
            if (rest.isEmpty()) return@split listOf("outside", "none", "none")
            val out = anyOrder(rest.joinToString(" "), listOf("list-style-position", "list-style-image", "list-style-type"), listOf("outside", "none", "disc"))
            if (out == null || rest.size == words.size) out
            else if (rest.any { it == out[2] }) out else listOf(out[0], out[1], "none")
        },
        join = { v ->
            if (v[2] == "none" && v[1] == "none") if (v[0] == "outside") "none" else "${v[0]} none"
            else joinSet(v, listOf("outside", "none", "disc"), "disc")
        },
    )

    /** `text-decoration`, whose lines are more than one word. */
    private val TEXT_DECORATION = Shorthand(
        "text-decoration", listOf("text-decoration-line", "text-decoration-style", "text-decoration-color", "text-decoration-thickness"),
        split = split@{ v ->
            val words = CssGrammar.words(v)
            val lines = words.filter { CssGrammar.value("text-decoration-line", it) != null }
            val rest = words - lines.toSet()
            val names = listOf("text-decoration-style", "text-decoration-color", "text-decoration-thickness")
            val others = if (rest.isEmpty()) DECORATION.drop(1) else anyOrder(rest.joinToString(" "), names, DECORATION.drop(1)) ?: return@split null
            listOf(lines.joinToString(" ").ifEmpty { "none" }) + others
        },
        join = { joinSet(it, DECORATION, "none") },
    )

    private val DECORATION get() = listOf("none", "solid", "currentcolor", "auto")
    private val SLASH = Regex(" ?/ ?")
    private val STRETCHES = setOf(
        "ultra-condensed", "extra-condensed", "condensed", "semi-condensed", "semi-expanded", "expanded", "extra-expanded", "ultra-expanded",
    )

    val all: Map<String, Shorthand> = (
        listOf(
            sides("margin", SIDES.map { "margin-$it" }), sides("padding", SIDES.map { "padding-$it" }), sides("inset", SIDES, written = false),
            BORDER, BACKGROUND, FONT, FLEX, RADIUS, LIST_STYLE, TEXT_DECORATION, line("outline"),
            pair("overflow", "overflow-x", "overflow-y"), pair("gap", "row-gap", "column-gap"),
            place("place-items"), place("place-self"), place("place-content"),
            set("flex-flow", listOf("flex-direction", "flex-wrap"), listOf("row", "nowrap")),
        ) + PARTS.map { part -> sides("border-$part", SIDES.map { "border-$it-$part" }) } + SIDES.map { line("border-$it") }
        ).associateBy { it.name }

    private val byLonghand: Map<String, List<Shorthand>> = buildMap<String, MutableList<Shorthand>> {
        for (s in all.values.filter { it.written }.sortedByDescending { it.longhands.size }) for (l in s.longhands) getOrPut(l) { ArrayList() }.add(s)
    }
}
