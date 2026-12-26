package io.github.yuroyami.kitepdf.nativerenderer

import kotlin.test.Test

/**
 * Shadings on Canvas2D: the /Extend flags decide whether an axial shading paints past
 * its ends (#70), and a radial shading under a stretched matrix paints an ellipse (#69).
 * The expected pixels are mutool's for the same pages.
 */
class Canvas2dShadingTest {

    /** A page that paints the shading [shading] with `sh` under the matrix [cm]. */
    private fun page(shading: String, cm: String = "") = testPage("$cm /Sh1 sh", "/Shading << /Sh1 5 0 R >>", listOf(shading))

    private val redToBlue = "<< /FunctionType 2 /Domain [0 1] /C0 [1 0 0] /C1 [0 0 1] /N 1 >>"

    private fun axial(extend: Boolean) =
        "<< /ShadingType 2 /ColorSpace /DeviceRGB /Coords [50 0 150 0] /Function $redToBlue /Extend [$extend $extend] >>"

    @Test
    fun an_axial_shading_without_extend_paints_nothing_past_its_ends() {
        val ctx = renderOnCanvas(page(axial(extend = false)))
        ctx.assertPixel(20, 100, listOf(255, 255, 255))
        ctx.assertPixel(100, 100, listOf(126, 0, 128), tolerance = 4)
        ctx.assertPixel(180, 100, listOf(255, 255, 255))
    }

    @Test
    fun an_axial_shading_with_extend_pads_with_its_end_colours() {
        val ctx = renderOnCanvas(page(axial(extend = true)))
        ctx.assertPixel(20, 100, listOf(255, 0, 0))
        ctx.assertPixel(180, 100, listOf(0, 0, 255))
    }

    /**
     * ISO 32000-1, 8.7.4.5.4: between two circles that lie apart a point takes the largest value that the
     * shading paints, so without /Extend the end circle of a cylinder shows (#1337).
     */
    @Test
    fun a_radial_shading_between_separate_circles_keeps_its_end_circle() {
        fun cylinder(extend: String) = page("<< /ShadingType 3 /ColorSpace /DeviceRGB /Coords [130 150 20 170 150 20] /Function $redToBlue /Extend [$extend] >>")
        for (extend in listOf("false false", "true false")) {
            val ctx = renderOnCanvas(cylinder(extend))
            // The circles through (170, 150) have s = 0.5 and 1.5, and the second is past the end.
            ctx.assertPixel(170, 150, listOf(126, 0, 129), tolerance = 6)
            ctx.assertPixel(185, 150, listOf(30, 0, 225), tolerance = 6)
        }
        // With an extended end the larger value wins.
        renderOnCanvas(cylinder("false true")).assertPixel(170, 150, listOf(0, 0, 255), tolerance = 3)
    }

    @Test
    fun a_radial_shading_under_a_stretched_matrix_paints_an_ellipse() {
        // A circle of radius 40, stretched twice as wide: 80 across, 40 up.
        val shading = "<< /ShadingType 3 /ColorSpace /DeviceRGB /Coords [50 100 0 50 100 40] /Function $redToBlue /Extend [false false] >>"
        val ctx = renderOnCanvas(page(shading, "2 0 0 1 0 0 cm"))
        ctx.assertPixel(160, 100, listOf(61, 0, 193), tolerance = 6)
        ctx.assertPixel(100, 160, listOf(255, 255, 255))
    }

    /** #1367: ISO 32000-1, 8.7.4.5.3 and 8.7.4.5.4. */
    @Test
    fun a_shading_between_one_point_or_two_equal_circles_paints_nothing() {
        for (geometry in listOf("/ShadingType 2 /Coords [50 50 50 50]", "/ShadingType 3 /Coords [150 50 20 150 50 20]")) {
            val ctx = renderOnCanvas(page("<< $geometry /ColorSpace /DeviceRGB /Function $redToBlue /Extend [true true] >>"))
            for ((x, y) in listOf(5 to 5, 50 to 150, 150 to 150, 190 to 190)) ctx.assertPixel(x, y, listOf(255, 255, 255))
        }
    }
}
