package io.github.yuroyami.kitepdf.svg

import kotlin.test.Test

/** Custom properties, relative units and calc() (CSS Variables 1; CSS Values 4; #1345). */
class SvgVariablesTest {
    private val rect = "width='100' height='100'"
    private val green = 0x00FF00

    @Test
    fun a_variable_gives_its_value_or_its_fallback() {
        for (body in listOf(
            "<rect $rect fill='var(--none, #0f0)'/>",
            "<rect $rect style='fill:var(--none,#0f0)'/>",
            "<rect $rect fill='var( --none , var(--no2, #0f0))'/>",
            "<rect $rect fill='var(--none, rgb(0, 255, 0))'/>",
            "<style>svg{--c:#0f0}</style><rect $rect fill='var(--c)'/>",
            "<style>svg{--c:#0f0} rect{fill:var(--c, #f00)}</style><rect $rect/>",
            "<g style='--c:#0f0'><g><rect $rect fill='var(--c)'/></g></g>",
            "<g style='--c:#f00'><g style='--c:#0f0'><rect $rect fill='var(--c)'/></g></g>",
            "<g style='--a:#0f0;--b:var(--a)'><rect $rect fill='var(--b)'/></g>",
            "<g style='--g:255'><rect $rect fill='rgb(0,var(--g),0)'/></g>",
            "<g style='--C:#0f0;--c:#f00'><rect $rect fill='var(--C)'/></g>",
            "<g style='--a:var(--a)'><rect $rect fill='var(--a, #0f0)'/></g>",
            "<g style='--a:var(--b);--b:var(--a)'><rect $rect fill='var(--a, #0f0)'/></g>",
            "<g color='#0f0'><rect $rect fill='var(--none, currentColor)'/></g>",
            "<g style='--w:100px'><path d='M0 50H100' stroke='#0f0' stroke-width='var(--w)'/></g>",
            "<linearGradient id='g'><stop stop-color='var(--none, #0f0)'/></linearGradient><rect $rect fill='url(#g)'/>",
            // Without a value the declaration is unset, so an inherited property inherits (CSS Variables 1, 3.1).
            "<g fill='#0f0'><rect $rect fill='var(--none)'/></g>",
            "<g fill='#0f0'><rect $rect style='fill:var(--none)'/></g>",
            "<g fill='#0f0' style='--a:12px'><rect $rect fill='var(--a)'/></g>",
        )) drawSvg(body).assertPixel(green, 50, 50, body)
    }

    @Test
    fun a_variable_that_grows_without_end_is_dropped() {
        val defs = (1..30).joinToString(";") { "--v$it:var(--v${it - 1}) var(--v${it - 1})" }
        val body = "<g style='--v0:aaaaaaaa;$defs'><rect $rect fill='var(--v30, #0f0)'/></g>"
        drawSvg(body).assertPixel(green, 50, 50, "the fallback")
    }

    @Test
    fun each_unit_has_its_length() {
        for ((length, end) in listOf(
            "2rem" to 40, "2em" to 60, "4ch" to 60, "4ex" to 60, "50vw" to 50, "50vh" to 50, "50vmin" to 50, "50vmax" to 50,
            "calc(1rem + 30px)" to 50, "calc(100% - 50px)" to 50, "calc(2 * 25px)" to 50, "min(50px, 90%)" to 50, "calc(40 + 10)" to 50, "50PX" to 50,
        )) {
            for (attr in listOf("width='$length'")) {
                val body = "<g font-size='30'><rect $attr height='100' fill='#0f0'/></g>"
                val r = drawSvg(body, "font-size='20'")
                r.assertPixel(green, end - 2, 50, body)
                r.assertPixel(0xFFFFFF, end + 2, 50, body)
            }
            // The same as a CSS property, centred on y 50.
            val stroke = "<g font-size='30'><path d='M0 50H100' stroke='#0f0' style='stroke-width:$length'/></g>"
            val r = drawSvg(stroke, "font-size='20'")
            r.assertPixel(green, 50, 50 + end / 2 - 2, stroke)
            r.assertPixel(0xFFFFFF, 50, 50 + end / 2 + 2, stroke)
        }
        // Without a font size on the root a rem is 16.
        val r = drawSvg("<rect y='50' width='2rem' height='5' fill='#0f0'/>")
        r.assertPixel(green, 30, 52)
        r.assertPixel(0xFFFFFF, 34, 52)
    }
}
