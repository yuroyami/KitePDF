package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.difftest.CanvasScenes
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.orOracle
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Small images beside what librsvg makes of them. */
class SvgLibrsvgTest {

    private val rsvg: File? = Oracles.program("rsvg-convert")

    /** The words of an `a` in a text (#1398), in blue between black ones. */
    @Test
    fun the_words_of_a_link_are_where_librsvg_has_them() = compare(
        """<text x="10" y="25">See <a href="https://example.org" fill="#0000ff">the guide</a> first</text>""",
        """<text x="190" y="25" text-anchor="end">See <a href="https://example.org" fill="#0000ff" font-weight="bold" font-size="20">the guide</a> first</text>""",
        """<text x="10" y="25">See <a href="https://example.org" fill="#0000ff" x="100" dy="9">the <tspan dy="8">guide</tspan></a> first</text>""",
    )

    /** librsvg takes the functions of CSS in a style (#1344), with pixels only and no `transform-origin`. The numbers for the rest are from Chromium. */
    @Test
    fun the_functions_and_units_of_css_are_as_in_librsvg() = compare(
        *listOf(
            "transform:translateX(60px)", "transform:translate(20px,10px)", "transform:translateY(15px)",
            "transform:rotate(.05turn)", "transform:rotate(20grad)", "transform:rotate(.3rad)", "transform:rotate(-10deg)",
            "transform:scale(2,.5)", "transform:scaleX(2)", "transform:scaleY(.5)", "transform:skewX(10deg)", "transform:skewY(5deg)",
            "transform:matrix(1,.1,.2,1,5,5)", "transform:translate(50px,20px) rotate(90deg) scale(.5)", "transform:none",
        ).map { """<rect x="10" y="10" width="40" height="15" fill="#0000ff" style="$it"/>""" }.toTypedArray(),
    )

    private fun compare(vararg contents: String) {
        rsvg.orOracle("rsvg-convert of librsvg")
        for (content in contents) {
            val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="60" font-family="Liberation Sans" font-size="16">$content</svg>""".encodeToByteArray()
            val ours = CanvasScenes.drawn(SvgDocument.open(svg).pages.single())
            val theirs = drawn(svg, ours.width, ours.height)
            for (blue in listOf(true, false)) {
                val expected = ink(theirs, blue)
                val found = ink(ours, blue)
                assertEquals(expected.isEmpty(), found.isEmpty(), content)
                assertTrue(expected.zip(found).all { (a, b) -> abs(a - b) <= 3 }, "${if (blue) "blue" else "black"} at $found and not $expected: $content")
            }
        }
    }

    private fun drawn(svg: ByteArray, width: Int, height: Int): BufferedImage {
        val dir = File("build/svg-rsvg").apply { mkdirs() }
        val source = File(dir, "small.svg").apply { writeBytes(svg) }
        val picture = File(dir, "small.png").apply { delete() }
        val run = Oracles.run(rsvg!!.path, "-w", "$width", "-h", "$height", "-b", "white", "-o", picture.path, source.path)
        assertEquals(0, run.exitCode, run.errors)
        return ImageIO.read(picture)
    }

    /** The left, top, right and bottom of what is blue in [image], or of what is dark, or nothing. */
    private fun ink(image: BufferedImage, blue: Boolean): List<Int> {
        val xs = ArrayList<Int>()
        val ys = ArrayList<Int>()
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val p = image.getRGB(x, y)
            if (p ushr 24 < 128 || (p shr 16 and 0xFF) > 110 || (p shr 8 and 0xFF) > 110 || ((p and 0xFF) > 180) != blue) continue
            xs += x
            ys += y
        }
        return if (xs.isEmpty()) emptyList() else listOf(xs.min(), ys.min(), xs.max(), ys.max())
    }
}
