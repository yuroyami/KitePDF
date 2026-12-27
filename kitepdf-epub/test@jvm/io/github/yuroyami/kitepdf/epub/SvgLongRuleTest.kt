package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.epub.css.CssParser
import io.github.yuroyami.kitepdf.epub.css.Origin
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import kotlin.test.Test
import kotlin.test.assertNotNull

/** One long value on many shapes is kept once. Kept for each shape, the 160 KB here would take 6 GB. */
class SvgLongRuleTest {

    @Test
    fun shapes_of_one_rule_share_its_text() {
        val points = (0 until 20_000).joinToString(",") { "${it % 100}px ${it % 90}px" }
        val rules = CssParser.parse("rect{clip-path:polygon($points)}", Origin.AUTHOR)
        val document = HtmlParser.parse("<body><svg>${"<rect/>".repeat(40_000)}</svg></body>")
        assertNotNull(StyleResolver(rules, 12.0, 300.0, refHeightPt = 400.0).svgSiblings(document))
    }
}
