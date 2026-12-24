package io.github.yuroyami.kitepdf.svg

import kotlin.test.Test

/** Gradients on real pixels: stops, units, fill rule, box and fallback (SVG 2, 14.2 and 13.2). */
class SvgGradientPaintTest {
    private val full = "<rect width='100' height='100' fill='url(#g)'/>"
    private val redBlue = "<stop offset='0' stop-color='#f00'/><stop offset='1' stop-color='#00f'/>"

    /** #1347: an offset smaller than an earlier one is raised to it, and the order stays (SVG 2, 14.2.4.3). */
    @Test
    fun a_stop_that_goes_back_takes_the_offset_before_it() {
        val r = drawSvg("<linearGradient id='g'><stop offset='0' stop-color='#f00'/><stop offset='0.6' stop-color='#0f0'/><stop offset='0.3' stop-color='#00f'/></linearGradient>$full")
        r.assertPixel(0x7D8200, 30, 50)
        r.assertPixel(0x06F900, 58, 50)
        r.assertPixel(0x0000FF, 90, 50)
        // A stop without an offset has the offset 0, so it takes the one before it too.
        val bare = drawSvg("<linearGradient id='g'><stop offset='0.5' stop-color='#f00'/><stop stop-color='#00f'/></linearGradient>$full")
        bare.assertPixel(0xFF0000, 40, 50, "hard edge")
        bare.assertPixel(0x0000FF, 60, 50, "hard edge")
    }
}
