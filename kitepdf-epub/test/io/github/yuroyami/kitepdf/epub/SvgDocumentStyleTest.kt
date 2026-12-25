package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An SVG embedded by inclusion is part of its XHTML document, so the document's style sheets
 * style its elements, as in a browser. One embedded by reference, through `img`, stays apart
 * (EPUB 3.3, SVG embedded in XHTML) (#509).
 */
class SvgDocumentStyleTest {

    private val green = RgbColor(0.0, 1.0, 0.0)

    private fun fills(body: String, extra: List<Pair<String, ByteArray>> = emptyList()): List<RgbColor> {
        val pages = EpubDocument.open(EpubFixtures.epub(body, extra), EpubSettings(pageWidth = 400.0, pageHeight = 640.0)).pages
        return pages.flatMap { page -> RecordingCanvas().also { page.renderTo(it) }.calls }
            .filterIsInstance<RecordingCanvas.Call.Fill>().map { it.color }
            .filter { it != RgbColor(1.0, 1.0, 1.0) }
    }

    private fun svg(inner: String, attrs: String = "") =
        """<svg xmlns="http://www.w3.org/2000/svg" width="20" height="20" $attrs>$inner</svg>"""

    @Test
    fun a_class_rule_of_the_document_fills_an_inline_svg_path() {
        val body = """<style>.fil0 { fill: #00ff00 }</style><p>${svg("<path class='fil0' d='M0 0H20V20H0Z'/>")}</p>"""
        assertEquals(listOf(green), fills(body))
    }

    @Test
    fun the_document_selectors_match_across_the_svg_and_its_host() {
        val css = "<style>figure.cover svg .leaf { fill: #00ff00 } #art rect { fill: #00ff00 }</style>"
        val body = """$css<figure class="cover">${svg("<path class='leaf' d='M0 0H20V20H0Z'/>")}</figure>""" +
            """<p>${svg("<rect width='20' height='20'/>", "id='art'")}</p>"""
        assertEquals(listOf(green, green), fills(body))
    }

    @Test
    fun a_document_rule_outranks_a_presentation_attribute() {
        val body = """<style>.a { fill: #00ff00 }</style><p>${svg("<rect class='a' width='20' height='20' fill='#ff0000'/>")}</p>"""
        assertEquals(listOf(green), fills(body))
    }

    @Test
    fun the_svg_own_style_and_inline_style_still_win() {
        val own = """<style>.a { fill: #ff0000 }</style><p>${svg("<style>.a { fill: #00ff00 }</style><rect class='a' width='20' height='20'/>")}</p>"""
        assertEquals(listOf(green), fills(own), "the svg's own rule comes later in the document")
        val inline = """<style>.a { fill: #ff0000 }</style><p>${svg("<rect class='a' style='fill: #00ff00' width='20' height='20'/>")}</p>"""
        assertEquals(listOf(green), fills(inline), "a style attribute beats any rule")
        val important = """<style>.a { fill: #00ff00 !important }</style><p>${svg("<style>.a { fill: #ff0000 }</style><rect class='a' width='20' height='20'/>")}</p>"""
        assertEquals(listOf(green), fills(important), "an important rule of the document beats a normal one of the svg")
    }

    /** `marker` sets its three longhands, so it takes its place in the cascade as each of them (CSS Cascade 4, 3.1). */
    @Test
    fun the_marker_shorthand_and_its_longhands_keep_their_order() {
        val inner = "<marker id='m' markerUnits='userSpaceOnUse' markerWidth='4' markerHeight='4'><rect width='4' height='4' fill='#00ff00'/></marker>" +
            "<path class='a' d='M2 2H12' fill='none' stroke='none'/>"
        fun marks(css: String) = fills("<style>$css</style><p>${svg(inner)}</p>").count { it == green }
        assertEquals(1, marks("path { marker: none } .a { marker-end: url(#m) }"), "a longhand after the shorthand")
        assertEquals(1, marks("path { marker: url(#m) } .a { marker-start: none }"), "only the end is left")
        assertEquals(0, marks(".a { marker-end: url(#m) } path.a { marker: none }"), "a shorthand after the longhand")
        assertEquals(2, marks("path { marker: url(#m) !important } .a { marker-start: none }"), "an important shorthand")
        assertEquals(1, marks(".a { marker: none; marker-end: url(#m) }"), "one rule")
    }

    /** The layout does not blend a box, so the SVG applies what the book gives its outermost element. */
    @Test
    fun a_blend_mode_of_the_document_reaches_the_outermost_svg() {
        for ((css, blend) in listOf("mix-blend-mode: multiply" to KiteBlendMode.Multiply, "isolation: isolate" to KiteBlendMode.Normal)) {
            val body = """<style>svg { $css }</style><p>${svg("<rect width='20' height='20'/>")}</p>"""
            val page = EpubDocument.open(EpubFixtures.epub(body), EpubSettings(pageWidth = 400.0, pageHeight = 640.0)).pages.first()
            val groups = RecordingCanvas().also { page.renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.PushGroup>()
            assertEquals(listOf(blend), groups.map { it.blendMode }, css)
        }
    }

    /** Ids are the document's, so a gradient of one inline SVG paints in another, also when the first is not displayed. */
    @Test
    fun an_inline_svg_uses_the_gradient_of_another() {
        val css = "<style>.s { stop-color: #00ff00 }</style>"
        val gradient = "<linearGradient id='g'><stop class='s' offset='0'/><stop class='s' offset='1'/></linearGradient>"
        for (attrs in listOf("", "style='display:none'")) {
            val body = """$css<p>${svg(gradient, attrs)}</p><p>${svg("<rect width='20' height='20' fill='url(#g)'/>")}</p>"""
            // This canvas records a gradient as a fill with its middle colour.
            assertEquals(listOf(green), fills(body), attrs)
        }
    }

    /** An inline svg is a child of its HTML parent in the cascade, so it inherits from it (SVG 2, 13.2; CSS Cascade 4, 7.2; #1385). */
    @Test
    fun an_inline_svg_inherits_the_svg_properties_of_its_html_ancestors() {
        val rect = "<rect width='20' height='20'/>"
        val props = "fill: #00ff00; stroke: #0000ff; stroke-width: 4; fill-opacity: .5"
        fun calls(body: String) = EpubDocument.open(EpubFixtures.epub(body), EpubSettings(pageWidth = 400.0, pageHeight = 640.0)).pages
            .flatMap { page -> RecordingCanvas().also { page.renderTo(it) }.calls }
        fun paints(body: String) = calls(body).filterIsInstance<RecordingCanvas.Call.Fill>().map { Triple(it.color, it.alpha, 0.0) }.filter { it.first != RgbColor(1.0, 1.0, 1.0) } +
            calls(body).filterIsInstance<RecordingCanvas.Call.Stroke>().map { Triple(it.color, it.alpha, it.lineWidth) }
        val direct = paints("<div><p>${svg("<rect width='20' height='20' style='$props'/>")}</p></div>")
        assertEquals(2, direct.size)
        assertEquals(direct, paints("<div style='$props'><p>${svg(rect)}</p></div>"), "a style attribute")
        assertEquals(direct, paints("<style>.a { $props }</style><div class='a'><p>${svg(rect)}</p></div>"), "a rule")
        assertEquals(direct, paints("<style>.a { fill: #ff0000; stroke: #0000ff } p { $props }</style><div class='a'><p>${svg(rect)}</p></div>"), "the nearest ancestor")
        for (body in listOf(
            "<div style='fill:#ff0000'>${svg(rect, "fill='#00ff00'")}</div>",
            "<div style='fill:#ff0000'>${svg(rect, "style='fill:#00ff00'")}</div>",
            "<div style='fill:#ff0000 !important'>${svg("<rect width='20' height='20' fill='#00ff00'/>")}</div>",
            "<style>svg { fill: #00ff00 } .a { fill: #ff0000 }</style><div class='a'>${svg(rect)}</div>",
            "<div style='fill:#ff0000'>${svg("<style>svg { fill: #00ff00 }</style>$rect")}</div>",
        )) assertEquals(listOf(green), fills(body), body)
        val file = svg(rect).encodeToByteArray()
        assertEquals(listOf(RgbColor.BLACK), fills("<div style='$props'><img src='pic.svg' alt=''/></div>", listOf("OEBPS/pic.svg" to file)), "a file inherits nothing")
    }

    /** The custom properties of the book reach an inline SVG, also into an icon of another one (CSS Variables 1, 2; #1345). */
    @Test
    fun an_inline_svg_inherits_the_custom_properties_of_the_book() {
        val rect = "<rect width='20' height='20' fill='var(--c, #ff0000)'/>"
        for (body in listOf(
            "<style>:root { --c: #00ff00 }</style><p>${svg(rect)}</p>",
            "<style>p { --c: #00ff00 }</style><p>${svg(rect)}</p>",
            "<style>svg { --c: #00ff00 }</style><p>${svg(rect)}</p>",
            "<style>rect { --c: #00ff00 }</style><p>${svg(rect)}</p>",
            "<style>rect { fill: var(--c) !important } p { --c: #00ff00 }</style><p>${svg(rect)}</p>",
            "<p style='--c: #00ff00'>${svg(rect)}</p>",
            "<style>body { --d: #00ff00 } p { --c: var(--d) }</style><p>${svg(rect)}</p>",
            "<style>p { --c: #ff0000 }</style><p>${svg(rect, "style='--c: #00ff00'")}</p>",
            "<style>p { --d: #00ff00; fill: var(--d) }</style><p>${svg("<rect width='20' height='20'/>")}</p>",
            "<style>p { --c: #00ff00 }</style><div>${svg("<symbol id='i'>$rect</symbol>", "style='display:none'")}</div><p>${svg("<use href='#i'/>")}</p>",
        )) assertEquals(listOf(green), fills(body), body)
        val file = svg(rect).encodeToByteArray()
        assertEquals(listOf(RgbColor(1.0, 0.0, 0.0)), fills("<p style='--c: #00ff00'><img src='pic.svg' alt=''/></p>", listOf("OEBPS/pic.svg" to file)), "a file inherits nothing")
    }

    /** Most icons take their colour this way: `color` of the HTML around them, through `currentColor` (CSS Color 4, 6.2; #1385). */
    @Test
    fun current_color_in_an_inline_svg_is_the_color_of_the_text_around_it() {
        val rect = "<rect width='20' height='20'/>"
        val current = "fill='currentColor'"
        for (body in listOf(
            "<div style='color:#0f0'>${svg(rect, current)}</div>",
            "<div style='color:#0f0'><p style='color:currentColor'>${svg("<rect width='20' height='20' $current/>")}</p></div>",
            "<div style='color:#0f0'><p style='color:inherit'>${svg(rect, "style='fill:currentColor'")}</p></div>",
            "<style>.a { color: #0f0 } svg { fill: currentColor }</style><div class='a'><p>${svg(rect)}</p></div>",
            "<style>.a { --c: #0f0; color: var(--c) }</style><div class='a'><p>${svg(rect, current)}</p></div>",
            "<div style='color:#f00'>${svg(rect, "color='#0f0' $current")}</div>",
            "<div style='color:#f00'>${svg("<style>svg { color: #0f0 }</style>$rect", current)}</div>",
        )) assertEquals(listOf(green), fills(body), body)
    }

    @Test
    fun an_svg_embedded_by_reference_keeps_its_own_style() {
        val file = svg("<rect class='a' width='20' height='20' fill='#00ff00'/>").encodeToByteArray()
        val body = """<style>.a { fill: #ff0000 }</style><p><img src="pic.svg" alt=""/></p>"""
        assertEquals(listOf(green), fills(body, listOf("OEBPS/pic.svg" to file)))
    }
}
