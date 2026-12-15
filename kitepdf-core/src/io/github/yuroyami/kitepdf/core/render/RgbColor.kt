package io.github.yuroyami.kitepdf.core.render

/** Simple RGB colour in [0,1]³. Greyscale collapses to all-equal channels. */
public data class RgbColor(val r: Double, val g: Double, val b: Double) {
    public companion object {
        public val BLACK: RgbColor = RgbColor(0.0, 0.0, 0.0)
        public val WHITE: RgbColor = RgbColor(1.0, 1.0, 1.0)
        public fun gray(g: Double): RgbColor = RgbColor(g, g, g)
    }
}
