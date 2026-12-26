package io.github.yuroyami.kitepdf.svg

/**
 * Whether a media query list holds for a picture of [width] by [height] pixels on a light screen (Media
 * Queries 5). A feature that is not known leaves its query false, also after `not`. A query for reduced
 * motion does not hold: a viewer that follows that wish plays nothing at all.
 */
internal class CssMedia(private val width: Double, private val height: Double) {

    fun matches(list: String): Boolean = list.isBlank() || CssMotionSheet.split(list.lowercase(), ',').any(::holds)

    private fun holds(query: String): Boolean {
        var words = query.trim()
        val negated = words.startsWith("not ")
        if (negated) words = words.substring(4)
        var all = true
        for (part in AND.split(words.trim().removePrefix("only ").trim())) all = (test(part) ?: return false) && all
        return all != negated
    }

    private fun test(part: String): Boolean? {
        if (!part.startsWith('(')) return if (part in TYPES) part == "screen" || part == "all" else null
        val feature = part.trim('(', ')', ' ')
        val name = feature.substringBefore(':').trim()
        val value = feature.substringAfter(':', "").trim()
        fun length(): Double? = SvgImage.lengthOrNull(value, SvgUnits())
        return when (name) {
            "prefers-color-scheme" -> value == "light"
            "prefers-reduced-motion", "prefers-reduced-data", "prefers-reduced-transparency", "prefers-contrast" -> value == "no-preference"
            "forced-colors", "inverted-colors" -> value == "none"
            "min-width" -> length()?.let { width >= it }
            "max-width" -> length()?.let { width <= it }
            "min-height" -> length()?.let { height >= it }
            "max-height" -> length()?.let { height <= it }
            "orientation" -> value == if (width > height) "landscape" else "portrait"
            else -> null
        }
    }

    private companion object {
        val AND = Regex("\\s+and\\s+")
        val TYPES = setOf("all", "screen", "print", "speech", "tty", "tv", "projection", "handheld", "braille", "embossed", "aural")
    }
}
