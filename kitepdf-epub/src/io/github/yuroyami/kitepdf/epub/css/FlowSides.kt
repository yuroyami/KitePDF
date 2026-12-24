package io.github.yuroyami.kitepdf.epub.css

/**
 * Where each side and size that a rule names lies in the layout's own axes.
 *
 * The layout runs every chapter in one set of axes: lines stack from its top to its bottom and run
 * between its left and its right, whatever the writing mode. So the top of a [ComputedStyle] is the
 * start of the block axis, its left is the line-left end of a line, and its width is the inline
 * size. In a horizontal chapter these are the page's own sides. In a vertical one a column is a
 * line, so the page's top is the layout's left, and the page's width is the layout's height (CSS
 * Writing Modes 3, 6.4 and 7.2; #1237).
 *
 * A flow-relative name, such as `margin-inline-start`, names the same place as a physical one, and
 * the later declaration of the two wins, so both take one slot here before the cascade applies
 * them (CSS Logical Properties 1, 2.1 and 4; #1181).
 */
internal object FlowSides {

    private const val TOP = "top"
    private const val RIGHT = "right"
    private const val BOTTOM = "bottom"
    private const val LEFT = "left"

    private val tables: Map<Pair<WritingMode, Direction>, Map<String, String>> by lazy {
        buildMap { for (mode in WritingMode.entries) for (direction in Direction.entries) put(mode to direction, table(mode, direction)) }
    }

    /** The property that holds [property] in a chapter of [mode], for an element that reads in [direction]. */
    fun slot(property: String, mode: WritingMode, direction: Direction): String =
        tables.getValue(mode to direction)[property] ?: property

    /** The layout's side for each side of the page in [mode]. */
    private fun turned(mode: WritingMode): Map<String, String> = when (mode) {
        WritingMode.HORIZONTAL -> mapOf(TOP to TOP, RIGHT to RIGHT, BOTTOM to BOTTOM, LEFT to LEFT)
        WritingMode.VERTICAL_RL -> mapOf(TOP to LEFT, BOTTOM to RIGHT, RIGHT to TOP, LEFT to BOTTOM)
        WritingMode.VERTICAL_LR -> mapOf(TOP to LEFT, BOTTOM to RIGHT, LEFT to TOP, RIGHT to BOTTOM)
    }

    private fun table(mode: WritingMode, direction: Direction): Map<String, String> = buildMap {
        val sides = turned(mode)
        val rtl = direction == Direction.RTL
        val flow = mapOf(
            "block-start" to TOP, "block-end" to BOTTOM,
            "inline-start" to if (rtl) RIGHT else LEFT, "inline-end" to if (rtl) LEFT else RIGHT,
        )
        fun side(name: String, to: String) {
            put("margin-$name", "margin-$to")
            put("padding-$name", "padding-$to")
            for (part in listOf("width", "style", "color")) put("border-$name-$part", "border-$to-$part")
        }
        for ((name, to) in sides) { side(name, to); put(name, to) }
        for ((name, to) in flow) { side(name, to); put("inset-$name", to) }
        val vertical = mode != WritingMode.HORIZONTAL
        for (bound in listOf("", "min-", "max-")) {
            put("${bound}inline-size", "${bound}width")
            put("${bound}block-size", "${bound}height")
            if (vertical) { put("${bound}width", "${bound}height"); put("${bound}height", "${bound}width") }
        }
        // The corners stay the page's own, as the painter draws them (CSS Backgrounds 3, 5.1).
        val page = sides.entries.associate { (name, to) -> to to name }
        for (block in listOf("start", "end")) for (inline in listOf("start", "end")) {
            val a = page.getValue(flow.getValue("block-$block"))
            val b = page.getValue(flow.getValue("inline-$inline"))
            val (y, x) = if (a == TOP || a == BOTTOM) a to b else b to a
            put("border-$block-$inline-radius", "border-$y-$x-radius")
        }
    }.filter { (name, to) -> name != to }
}
