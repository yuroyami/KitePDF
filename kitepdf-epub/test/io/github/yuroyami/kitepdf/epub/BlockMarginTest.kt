package io.github.yuroyami.kitepdf.epub

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** The margins above and below a picture and a table that are blocks, which join those around them as a block's do (CSS 2.1, 8.3.1). The numbers are Chromium's. */
class BlockMarginTest {

    private fun wrap(body: String) = """<style>body{margin:0;font:16px/20px serif}p{margin:0}</style><p>z</p>$body"""

    private fun page(body: String): PageRender {
        val doc = EpubDocument.open(EpubFixtures.epub(wrap(body)), EpubSettings(pageWidth = 300.0, pageHeight = 400.0, margin = 0.0))
        doc.pages
        return doc.render(0, 0)
    }

    /** The top of the last paragraph's line, in CSS pixels: that line is 20 pixels high. */
    private fun lastLine(page: PageRender): Double = page.lines.maxOf { it.yTop } / 0.75

    private val kinds = mapOf(
        "svg" to { s: String -> """<svg xmlns="http://www.w3.org/2000/svg" width="40" height="20" style="display:block;$s"><rect width="40" height="20"/></svg>""" },
        "img" to { s: String -> """<img src="data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='40' height='20'/%3E" alt="" style="display:block;$s"/>""" },
        "table" to { s: String -> """<table cellspacing="0" cellpadding="0" style="width:40px;height:20px;$s"><tr><td style="padding:0;line-height:20px">&#160;</td></tr></table>""" },
    )

    @Test
    fun the_margins_of_a_block_picture_and_of_a_table_join_those_around_them() {
        for ((name, box) in kinds) {
            fun check(top: Double, body: String) {
                val at = lastLine(page(body))
                assertTrue(abs(at - top) < 0.5, "$name: $at, not $top, in $body")
            }
            check(72.0, """<div style="padding:20px">${box("margin:6px 0")}<p>x</p></div>""")
            check(52.0, """<div>${box("margin:6px 0")}<p>x</p></div>""")
            check(76.0, """<div><p style="margin-bottom:10px">x</p>${box("margin:6px 0")}<p style="margin-top:4px">x</p></div>""")
            check(90.0, """<div><p style="margin-bottom:10px">x</p>${box("margin:16px 0 9px")}<p style="margin-top:14px">x</p></div>""")
            check(78.0, """<div><p>x</p>${box("margin:6px 0 12px")}</div><p>x</p>""")
            check(118.0, """<div style="padding:20px"><p>x</p>${box("margin:6px 0 12px")}</div><p>x</p>""")
            check(61.0, """<div><p style="margin-bottom:10px">x</p>${box("margin:-6px 0 -3px")}<p>x</p></div>""")
        }
    }

    @Test
    fun the_margins_of_a_table_are_around_its_caption() {
        fun tops(caption: String): List<Double> = page(
            """<table cellspacing="0" cellpadding="0" style="margin:12px 0 16px"><caption style="$caption">k</caption><tr><td style="padding:0">y</td></tr></table><p style="margin-top:4px">b</p>""",
        ).lines.map { it.yTop / 0.75 }.sorted()
        for ((caption, expected) in listOf(
            "" to listOf(0.0, 32.0, 52.0, 88.0),
            "margin:3px 0 5px" to listOf(0.0, 35.0, 60.0, 96.0),
            "caption-side:bottom;margin:3px 0 5px" to listOf(0.0, 32.0, 55.0, 96.0),
        )) {
            val at = tops(caption)
            assertTrue(at.size == 4 && at.zip(expected).all { (a, b) -> abs(a - b) < 0.5 }, "$caption: $at, not $expected")
        }
    }
}
