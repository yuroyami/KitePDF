package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.epub.HtmlParser

/** Computed styles for a test: the cascade alone, with no layout. */
internal object StyleFixtures {

    /** The style of each element of [html] that has an `id`, by that id. */
    fun byId(html: String, css: String = "", width: Double = 300.0, height: Double = 500.0): Map<String, ComputedStyle> {
        val resolver = StyleResolver(CssParser.parse(css, Origin.AUTHOR), 12.0, width, refHeightPt = height)
        val out = LinkedHashMap<String, ComputedStyle>()
        fun walk(el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>, parent: ComputedStyle) {
            val style = if (el.tag == "#root") resolver.initial() else resolver.compute(el, ancestors, parent)
            el.attrs["id"]?.let { out[it] = style }
            val inner = if (el.tag == "#root") ancestors else listOf(el) + ancestors
            for (c in el.children) if (c is KiteXmlNode.Element) walk(c, inner, style)
        }
        walk(HtmlParser.parse(html), emptyList(), resolver.initial())
        return out
    }

    /** The style of `<p id="x">` with the inline [style] under the sheet [css]. */
    fun ofP(style: String, css: String = ""): ComputedStyle = byId("""<p id="x" style="$style">x</p>""", css).getValue("x")
}
