package io.github.yuroyami.kitepdf.svg

/**
 * What the relative units of CSS resolve to at one element, in user units (CSS Values 4, 6.1): [em]
 * is its font size, [rem] that of the root element, and [width] by [height] the viewport of the
 * whole picture, which `vw`, `vh`, `vmin` and `vmax` measure.
 */
internal class SvgUnits(
    val em: Double = INITIAL_FONT, val rem: Double = INITIAL_FONT, val width: Double = 0.0, val height: Double = 0.0,
) {
    fun withFont(size: Double): SvgUnits = SvgUnits(size, rem, width, height)

    companion object {
        /** The initial `font-size`. */
        const val INITIAL_FONT = 16.0
    }
}
