package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.toRaster
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The clip, the mask and the filter of an `<svg>` of a book apply to its background, its border and its padding too, and
 * count from its border box (#1468). The numbers are those of Chromium: how many pixels are red, the drawing, lime, the
 * background, and blue, the border, and the box around each.
 */
class SvgFrameEffectTest {

    private val defs = """<defs>""" +
        """<mask id="m" maskContentUnits="objectBoundingBox"><rect width=".5" height="1" fill="#fff"/></mask>""" +
        """<mask id="mu" maskUnits="userSpaceOnUse" x="0" y="0" width="60" height="50"><rect width="300" height="300" fill="#fff"/></mask>""" +
        """<mask id="mc"><rect width="60" height="50" fill="#fff"/></mask>""""" +
        """<filter id="f"><feOffset dx="7" dy="3"/></filter>""""" +
        """<filter id="fu" filterUnits="userSpaceOnUse" x="0" y="0" width="60" height="50"><feOffset/></filter>""""" +
        """<filter id="fl" x="0" y="0" width="1" height="1"><feFlood flood-color="#00f"/></filter>""" +
        """<clipPath id="c"><rect width="60" height="50"/></clipPath>""" +
        """<clipPath id="cb" clipPathUnits="objectBoundingBox"><rect width=".5" height=".5"/></clipPath></defs>"""

    /** An effect, what else the style has, and the pixels. FRAME stands for a background, a padding and a border. */
    private val cases = listOf(
        Triple("clip-path:circle()", "", "red 2465 40 20 80 100 | lime 0 | blue 0"),
        Triple("clip-path:circle()", "FRAME", "red 3861 40 34 94 114 | lime 5016 59 24 148 124 | blue 212 75 20 113 128"),
        Triple("clip-path:circle()", "padding:10px", "red 3499 40 30 90 110 | lime 0 | blue 0"),
        Triple("clip-path:circle()", "FRAME;margin:6px", "red 3861 46 40 100 120 | lime 5016 65 30 154 130 | blue 212 81 26 119 134"),
        Triple("clip-path:inset(5px)", "", "red 3850 25 25 80 95 | lime 0 | blue 0"),
        Triple("clip-path:inset(5px)", "FRAME", "red 4800 34 34 94 114 | lime 8724 25 25 163 123 | blue 0"),
        Triple("clip-path:inset(5px)", "padding:10px", "red 4800 30 30 90 110 | lime 0 | blue 0"),
        Triple("clip-path:inset(5px)", "FRAME;margin:6px", "red 4800 40 40 100 120 | lime 8724 31 31 169 129 | blue 0"),
        Triple("clip-path:inset(5px) content-box", "", "red 3850 25 25 80 95 | lime 0 | blue 0"),
        Triple("clip-path:inset(5px) content-box", "FRAME", "red 3850 39 39 94 109 | lime 3850 94 39 149 109 | blue 0"),
        Triple("clip-path:inset(5px) content-box", "padding:10px", "red 3850 35 35 90 105 | lime 0 | blue 0"),
        Triple("clip-path:inset(5px) content-box", "FRAME;margin:6px", "red 3850 45 45 100 115 | lime 3850 100 45 155 115 | blue 0"),
        Triple("clip-path:inset(5px) padding-box", "", "red 3850 25 25 80 95 | lime 0 | blue 0"),
        Triple("clip-path:inset(5px) padding-box", "FRAME", "red 4800 34 34 94 114 | lime 6900 29 29 159 119 | blue 0"),
        Triple("clip-path:inset(5px) padding-box", "padding:10px", "red 4800 30 30 90 110 | lime 0 | blue 0"),
        Triple("clip-path:inset(5px) padding-box", "FRAME;margin:6px", "red 4800 40 40 100 120 | lime 6900 35 35 165 125 | blue 0"),
        Triple("clip-path:inset(5px) margin-box", "", "red 3850 25 25 80 95 | lime 0 | blue 0"),
        Triple("clip-path:inset(5px) margin-box", "FRAME", "red 4800 34 34 94 114 | lime 8724 25 25 163 123 | blue 0"),
        Triple("clip-path:inset(5px) margin-box", "padding:10px", "red 4800 30 30 90 110 | lime 0 | blue 0"),
        Triple("clip-path:inset(5px) margin-box", "FRAME;margin:6px", "red 4800 40 40 100 120 | lime 9200 30 30 170 130 | blue 1984 26 26 174 134"),
        Triple("clip-path:url(#c)", "", "red 3000 20 20 80 70 | lime 0 | blue 0"),
        Triple("clip-path:url(#c)", "FRAME", "red 1656 34 34 80 70 | lime 920 24 24 80 70 | blue 424 20 20 80 70"),
        Triple("clip-path:url(#c)", "padding:10px", "red 2000 30 30 80 70 | lime 0 | blue 0"),
        Triple("clip-path:url(#c)", "FRAME;margin:6px", "red 1656 40 40 86 76 | lime 920 30 30 86 76 | blue 424 26 26 86 76"),
        Triple("clip-path:url(#cb)", "", "red 2400 20 20 80 60 | lime 0 | blue 0"),
        Triple("clip-path:url(#cb)", "FRAME", "red 2400 34 34 94 74 | lime 1100 24 24 94 74 | blue 496 20 20 94 74"),
        Triple("clip-path:url(#cb)", "padding:10px", "red 2400 30 30 90 70 | lime 0 | blue 0"),
        Triple("clip-path:url(#cb)", "FRAME;margin:6px", "red 2400 40 40 100 80 | lime 1100 30 30 100 80 | blue 496 26 26 100 80"),
        Triple("mask:url(#m)", "", "red 4800 20 20 80 100 | lime 0 | blue 0"),
        Triple("mask:url(#m)", "FRAME", "red 4800 34 34 94 114 | lime 2200 24 24 94 124 | blue 992 20 20 94 128"),
        Triple("mask:url(#m)", "padding:10px", "red 4800 30 30 90 110 | lime 0 | blue 0"),
        Triple("mask:url(#m)", "FRAME;margin:6px", "red 4800 40 40 100 120 | lime 2200 30 30 100 130 | blue 992 26 26 100 134"),
        Triple("mask:url(#mu)", "", "red 3000 20 20 80 70 | lime 0 | blue 0"),
        Triple("mask:url(#mu)", "FRAME", "red 1656 34 34 80 70 | lime 920 24 24 80 70 | blue 424 20 20 80 70"),
        Triple("mask:url(#mu)", "padding:10px", "red 2000 30 30 80 70 | lime 0 | blue 0"),
        Triple("mask:url(#mu)", "FRAME;margin:6px", "red 1656 40 40 86 76 | lime 920 30 30 86 76 | blue 424 26 26 86 76"),
        Triple("mask:url(#mc)", "", "red 3000 20 20 80 70 | lime 0 | blue 0"),
        Triple("mask:url(#mc)", "FRAME", "red 1656 34 34 80 70 | lime 920 24 24 80 70 | blue 424 20 20 80 70"),
        Triple("mask:url(#mc)", "padding:10px", "red 2000 30 30 80 70 | lime 0 | blue 0"),
        Triple("mask:url(#mc)", "FRAME;margin:6px", "red 1656 40 40 86 76 | lime 920 30 30 86 76 | blue 424 26 26 86 76"),
        Triple("filter:url(#f)", "", "red 4800 27 23 87 103 | lime 0 | blue 0"),
        Triple("filter:url(#f)", "FRAME", "red 4800 41 37 101 117 | lime 9200 31 27 171 127 | blue 1984 27 23 175 131"),
        Triple("filter:url(#f)", "padding:10px", "red 4800 37 33 97 113 | lime 0 | blue 0"),
        Triple("filter:url(#f)", "FRAME;margin:6px", "red 4800 47 43 107 123 | lime 9200 37 33 177 133 | blue 1984 33 29 181 137"),
        Triple("filter:url(#fu)", "", "red 3000 20 20 80 70 | lime 0 | blue 0"),
        Triple("filter:url(#fu)", "FRAME", "red 1656 34 34 80 70 | lime 920 24 24 80 70 | blue 424 20 20 80 70"),
        Triple("filter:url(#fu)", "padding:10px", "red 2000 30 30 80 70 | lime 0 | blue 0"),
        Triple("filter:url(#fu)", "FRAME;margin:6px", "red 1656 40 40 86 76 | lime 920 30 30 86 76 | blue 424 26 26 86 76"),
        Triple("filter:url(#fl)", "", "red 0 | lime 0 | blue 9600 20 20 140 100"),
        Triple("filter:url(#fl)", "FRAME", "red 0 | lime 0 | blue 15984 20 20 168 128"),
        Triple("filter:url(#fl)", "padding:10px", "red 0 | lime 0 | blue 14000 20 20 160 120"),
        Triple("filter:url(#fl)", "FRAME;margin:6px", "red 0 | lime 0 | blue 15984 26 26 174 134"),
        Triple("clip-path:inset(5px);mask:url(#m);filter:url(#f)", "", "red 3710 27 25 80 95 | lime 0 | blue 0"),
        Triple("clip-path:inset(5px);mask:url(#m);filter:url(#f)", "FRAME", "red 4240 41 37 94 117 | lime 1808 31 27 94 123 | blue 518 27 25 94 123"),
        Triple("clip-path:inset(5px);mask:url(#m);filter:url(#f)", "padding:10px", "red 4240 37 33 90 113 | lime 0 | blue 0"),
        Triple("clip-path:inset(5px);mask:url(#m);filter:url(#f)", "FRAME;margin:6px", "red 4240 47 43 100 123 | lime 1808 37 33 100 129 | blue 518 33 31 100 129"),
        Triple("clip-path:circle()", "background:lime", "red 2465 40 20 80 100 | lime 2463 80 20 120 100 | blue 0"),
        Triple("filter:url(#f)", "background:lime;border-radius:20px;padding:10px", "red 4743 37 33 97 113 | lime 8865 27 23 167 123 | blue 0"),
        // A filter function has no region of its own, so it keeps the shadow.
        Triple("filter:opacity(1)", "box-shadow:6px 6px 0 #00f", "red 4800 20 20 80 100 | lime 0 | blue 1164 26 26 146 106"),
        Triple("filter:drop-shadow(8px 6px 0 #0f0)", "box-shadow:6px 6px 0 #00f", "red 4800 20 20 80 100 | lime 1756 34 26 154 112 | blue 1164 26 26 146 106"),
    )

    @Test
    fun an_effect_of_an_svg_applies_to_all_that_its_box_paints() {
        val wrong = ArrayList<String>()
        for ((effect, frame, expected) in cases) for (block in listOf(false, true)) {
            val style = frame.replace("FRAME", "background:lime;padding:10px;border:4px solid #00f") + ";$effect" + if (block) ";display:block" else ""
            val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="120" height="80" style="$style">$defs<rect x="-20" y="-20" width="80" height="140" fill="#f00"/></svg>"""
            val page = EpubDocument.open(
                EpubFixtures.epub("""<style>body{margin:0;font:16px/20px serif}</style><div style="padding:20px">$svg</div>"""),
                EpubSettings(pageWidth = 165.0, pageHeight = 150.0, margin = 0.0),
            ).pages[0]
            val raster = page.toRaster(scale = 96.0 / 72.0)
            fun part(name: String, test: (Int, Int, Int) -> Boolean): Pair<String, List<Int>> {
                var n = 0; var left = 999; var top = 999; var right = 0; var bottom = 0
                for (y in 0 until raster.height) for (x in 0 until raster.width) {
                    val p = raster[x, y]
                    if (!test(p shr 16 and 255, p shr 8 and 255, p and 255)) continue
                    n++; left = minOf(left, x); top = minOf(top, y); right = maxOf(right, x + 1); bottom = maxOf(bottom, y + 1)
                }
                return name to if (n == 0) listOf(0) else listOf(n, left, top, right, bottom)
            }
            val actual = listOf(
                part("red") { r, g, b -> r > 200 && g < 60 && b < 60 }, part("lime") { r, g, b -> g > 200 && r < 60 && b < 60 }, part("blue") { r, g, b -> b > 200 && r < 60 && g < 60 },
            )
            val wanted = expected.split(" | ").map { it.split(' ').drop(1).map(String::toInt) }
            // Edges that are smoothed count one way or the other.
            val same = actual.map { it.second }.zip(wanted).all { (a, w) ->
                a.size == w.size && abs(a[0] - w[0]) <= maxOf(40, w[0] / 50) && a.drop(1).zip(w.drop(1)).all { (x, y) -> abs(x - y) <= 1 }
            }
            if (!same) wrong += "${if (block) "block" else "line"} $effect; $frame: ${actual.joinToString(" | ") { "${it.first} ${it.second.joinToString(" ")}" }}, not $expected"
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n", prefix = "${wrong.size} wrong\n"))
    }
}
