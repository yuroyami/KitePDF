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
            "<style>:root{--c:#0f0}</style><rect $rect fill='var(--c)'/>",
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

    /** An instance inherits from its use (SVG 2, 5.6), as an icon of a sprite takes its colour. */
    @Test
    fun a_variable_inherits_through_a_use() {
        val shape = "<rect id='i' $rect fill='var(--c, #f00)'/>"
        for (body in listOf(
            "<defs>$shape</defs><use href='#i' style='--c:#0f0'/>",
            "<defs>$shape</defs><g style='--c:#0f0'><use href='#i'/></g>",
            "<symbol id='i'><rect $rect fill='var(--c, #f00)'/></symbol><use href='#i' style='--c:#0f0'/>",
            "<symbol id='i' style='--c:#0f0'><rect $rect fill='var(--c, #f00)'/></symbol><use href='#i' style='--c:#f00'/>",
            "<symbol id='i'><g style='fill:var(--c, #f00)'><rect $rect/></g></symbol><g style='--c:#0f0'><use href='#i'/></g>",
            "<symbol id='i'><rect $rect fill='var(--d)' style='--d:var(--c, #f00)'/></symbol><use href='#i' style='--c:#0f0'/>",
            "<defs>$shape<use id='u' href='#i'/></defs><use href='#u' style='--c:#0f0'/>",
            "<defs><g id='i' style='opacity:var(--o, 0)'><rect $rect fill='#0f0'/></g></defs><use href='#i' style='--o:1'/>",
            // The place of the definition gives nothing.
            "<g style='--c:#f00'><defs><rect id='i' $rect fill='var(--c, #0f0)'/></defs></g><use href='#i'/>",
        )) drawSvg(body).assertPixel(green, 50, 50, body)
        val two = drawSvg("<defs><rect id='i' width='50' height='100' fill='var(--c)'/></defs><use href='#i' style='--c:#0f0'/><use href='#i' x='50' style='--c:#00f'/>")
        two.assertPixel(green, 25, 50)
        two.assertPixel(0x0000FF, 75, 50)
    }

    /** 47 KB that ran 192 MB full: each element with a variable of its own held a copy of all the others. */
    @Test
    fun many_variables_on_many_elements_stay_small() {
        val vars = (1..5000).joinToString(";") { "--v$it:$it" }
        val body = "<g style='--c:#0f0;$vars'><rect $rect fill='var(--c)'/>${"<g style='--x:1'/>".repeat(20_000)}</g>"
        drawSvg(body).assertPixel(green, 50, 50, "shared")
        val long = "a".repeat(8000)
        val big = "<g style='--big:$long'>${"<g style='--x:var(--big)'><rect $rect fill='var(--none, #0f0)'/></g>".repeat(3000)}</g>"
        drawSvg(big).assertPixel(green, 50, 50, "capped")
    }

    /** Rules that give every element a thousand properties keep them once, and differing ones have a limit (#1345). */
    @Test
    fun many_variables_of_one_rule_on_many_elements_stay_small() {
        val vars = (1..1000).joinToString(";") { "--v$it:$it" }
        val shown = "<rect $rect fill='var(--c)'/>"
        for ((name, more) in listOf("the same" to "<g/>".repeat(10_000), "one differs" to (1..10_000).joinToString("") { "<g style='--x:$it'/>" })) {
            for (css in listOf("*{--c:#0f0;$vars}", "*{--c:#0f0;$vars;--y:var(--v1)}")) {
                drawSvg("<style>$css</style>$more$shown").assertPixel(green, 50, 50, "$name: ${css.takeLast(20)}")
            }
        }
    }

    @Test
    fun the_root_font_size_in_rem_counts_once() {
        val r = drawSvg("<rect width='1rem' height='100' fill='#0f0'/>", "font-size='2rem'")
        r.assertPixel(green, 30, 50)
        r.assertPixel(0xFFFFFF, 34, 50)
        val em = drawSvg("<rect width='1em' height='100' fill='#0f0'/>", "font-size='2rem'")
        em.assertPixel(green, 30, 50)
        em.assertPixel(0xFFFFFF, 34, 50)
    }

    /** A calc() that is no valid value leaves the declaration before it (CSS Values 4, 10). */
    @Test
    fun an_invalid_calc_keeps_the_weaker_rule() {
        for (bad in listOf("calc(20px+30px)", "calc(20px + )", "min()")) {
            val r = drawSvg("<style>path{stroke-width:40px} path{stroke-width:$bad}</style><path d='M0 50H100' stroke='#0f0'/>")
            r.assertPixel(green, 50, 65, bad)
        }
        drawSvg("<style>path{stroke-width:calc(20px +\n 20px)}</style><path d='M0 50H100' stroke='#0f0'/>").assertPixel(green, 50, 65)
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
