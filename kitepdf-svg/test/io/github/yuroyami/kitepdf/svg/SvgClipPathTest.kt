package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** The geometry of a `<clipPath>`: its own transform (#727), and the union of its children under their clip-rule (#731). */
class SvgClipPathTest {

    private fun render(clip: String): KiteRaster {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100"><defs>$clip</defs>""" +
            """<rect width="100" height="100" fill="red" clip-path="url(#c)"/></svg>"""
        val canvas = KiteRasterCanvas(100, 100)
        canvas.clear(RgbColor.WHITE)
        SvgDocument.open(svg.encodeToByteArray()).pages.single().renderTo(canvas, KiteMatrix.IDENTITY)
        return canvas.toRaster()
    }

    /** Whether the red rect shows at ([x], [y]): its green channel drops from white's 255. */
    private fun KiteRaster.red(x: Int, y: Int): Boolean = (this[x, y] shr 8) and 0xFF < 128

    @Test
    fun theClipPathsOwnTransformMovesTheClip() {
        val r = render("""<clipPath id="c" transform="translate(50,0)"><rect width="10" height="10"/></clipPath>""")
        assertEquals(true, r.red(55, 5), "the clip moved right by 50")
        assertEquals(false, r.red(5, 5), "nothing shows where the clip was before the transform")
    }

    @Test
    fun anEvenOddChildKeepsItsHole() {
        val r = render("""<clipPath id="c"><path clip-rule="evenodd" d="M0 0 H100 V100 H0 Z M25 25 H75 V75 H25 Z"/></clipPath>""")
        assertEquals(false, r.red(50, 50), "the hole")
        assertEquals(true, r.red(10, 10), "the ring")
    }

    @Test
    fun theChildrenAddUpWhateverTheirWinding() {
        // The second square runs counterclockwise; joined as one nonzero path the overlap cancelled.
        val r = render("""<clipPath id="c"><path d="M0 0 H60 V60 H0 Z"/><path d="M40 40 V100 H100 V40 Z"/></clipPath>""")
        assertEquals(true, r.red(50, 50), "in both")
        assertEquals(true, r.red(20, 20), "in the first only")
        assertEquals(true, r.red(80, 80), "in the second only")
        assertEquals(false, r.red(80, 20), "in neither")
    }

    @Test
    fun anEvenOddChildBesideAnotherKeepsItsHoleInTheUnion() {
        val r = render(
            """<clipPath id="c"><path clip-rule="evenodd" d="M0 0 H60 V60 H0 Z M15 15 H45 V45 H15 Z"/>""" +
                """<rect x="70" y="70" width="20" height="20"/></clipPath>""",
        )
        assertEquals(false, r.red(30, 30), "the hole of the even-odd child")
        assertEquals(true, r.red(5, 5), "its ring")
        assertEquals(true, r.red(80, 80), "the other child")
    }

    @Test
    fun clipRuleIsInheritedFromTheClipPath() {
        val r = render("""<clipPath id="c" clip-rule="evenodd"><path d="M0 0 H100 V100 H0 Z M25 25 H75 V75 H25 Z"/></clipPath>""")
        assertEquals(false, r.red(50, 50))
    }

    /** A clip path cuts by the clip path that it names, and that one by the next (CSS Masking 1, 5.1; #1389). */
    @Test
    fun a_clip_path_on_a_clip_path_cuts_it_further() {
        fun full(id: String, attrs: String = "") = """<clipPath id="$id" $attrs><rect width="100" height="100"/></clipPath>"""
        val low = """<clipPath id="low"><rect width="100" height="80"/></clipPath>"""
        val two = render(full("c", """clip-path="url(#low)"""") + low)
        assertEquals(true, two.red(50, 70))
        assertEquals(false, two.red(50, 90))
        val three = render(full("c", """clip-path="url(#left)"""") + """<clipPath id="left" clip-path="url(#low)"><rect width="50" height="100"/></clipPath>""" + low)
        assertEquals(true, three.red(20, 70), "in all three")
        assertEquals(false, three.red(70, 70), "outside the second")
        assertEquals(false, three.red(20, 90), "outside the third")
        val box = render(full("c", """style="clip-path:url(#half)"""") + """<clipPath id="half" clipPathUnits="objectBoundingBox"><rect width="1" height=".5"/></clipPath>""")
        assertEquals(true, box.red(50, 40))
        assertEquals(false, box.red(50, 60), "the box is that of the clipped element")
        // The transform of a clip path moves its own shapes, not those of the one that clips it.
        val moved = render("""<clipPath id="c" transform="translate(0 30)" clip-path="url(#low)"><rect width="100" height="70"/></clipPath>""" + low)
        assertEquals(false, moved.red(50, 20))
        assertEquals(true, moved.red(50, 70))
        assertEquals(false, moved.red(50, 90))
    }

    @Test
    fun a_circle_of_clip_paths_ends() {
        val r = render(
            """<clipPath id="c" clip-path="url(#d)"><rect width="100" height="80"/></clipPath>""" +
                """<clipPath id="d" clip-path="url(#c)"><rect width="50" height="100"/></clipPath>""",
        )
        assertEquals(true, r.red(20, 20))
        assertEquals(false, r.red(70, 20))
        assertEquals(false, r.red(20, 90))
        assertEquals(true, render("""<clipPath id="c" clip-path="url(#c)"><rect width="50" height="100"/></clipPath>""").red(20, 20))
    }

    /** What a 100 by 100 rect shows through [clip], a letter being a square of half its em on the baseline. */
    private fun shown(clip: String): KiteRaster =
        drawSvg("""<defs>$clip</defs><rect width="100" height="100" fill="red" clip-path="url(#c)"/>""", glyphs = { squareGlyph() })

    /** CSS Masking 1, 6.1: a child that is not displayed or not visible adds nothing (#1415). */
    @Test
    fun a_hidden_child_of_a_clip_path_does_not_clip() {
        val hidden = listOf("""visibility="hidden"""", """visibility="collapse"""", """display="none"""", """style="visibility:hidden"""", """style="display:none"""")
        for (how in hidden) for (child in listOf("""<rect width="50" height="50" $how/>""", """<text x="0" y="50" font-size="100" $how>x</text>""")) {
            val alone = shown("""<clipPath id="c">$child</clipPath>""")
            assertEquals(false, alone.red(20, 20) || alone.red(80, 80), "$child alone")
            val beside = shown("""<clipPath id="c">$child<rect x="60" y="60" width="40" height="40"/></clipPath>""")
            assertEquals(false, beside.red(20, 20), "$child beside a rect")
            assertEquals(true, beside.red(80, 80), "the rect beside $child")
        }
        val part = shown("""<clipPath id="c"><text y="50" font-size="100">x<tspan x="50" visibility="hidden">x</tspan></text></clipPath>""")
        assertEquals(true, part.red(20, 20))
        assertEquals(false, part.red(70, 20), "the hidden span of a text")
    }

    @Test
    fun visibility_is_inherited_from_the_clip_path() {
        for (child in listOf("""<rect width="50" height="50"/>""", """<text y="50" font-size="100">x</text>""")) {
            assertEquals(false, shown("""<clipPath id="c" visibility="hidden">$child</clipPath>""").red(20, 20))
            assertEquals(true, shown("""<clipPath id="c" visibility="hidden">${child.replaceFirst(" ", " visibility='visible' ")}</clipPath>""").red(20, 20))
        }
        // A clip path is never displayed itself, so `display` on it or around it changes nothing (6.1).
        assertEquals(true, shown("""<g display="none"><clipPath id="c" display="none"><rect width="50" height="50"/></clipPath></g>""").red(20, 20))
        // The rect of a use has its own say.
        assertEquals(false, shown("""<rect id="r" width="50" height="50" visibility="hidden"/><clipPath id="c"><use href="#r"/></clipPath>""").red(20, 20))
        assertEquals(false, shown("""<rect id="r" width="50" height="50" display="none"/><clipPath id="c"><use href="#r"/></clipPath>""").red(20, 20))
        assertEquals(true, shown("""<rect id="r" width="50" height="50" visibility="visible"/><clipPath id="c"><use href="#r" visibility="hidden"/></clipPath>""").red(20, 20))
    }

    private val half = """<clipPath id="half"><rect width="50" height="100"/></clipPath>"""

    /** CSS Masking 1, 6.1: the area of each child is cut by its own `clip-path` before the areas are joined (#1420). */
    @Test
    fun a_clip_on_a_child_cuts_that_child() {
        val file = """<clipPath id="half"><rect width="50" height="100"/></clipPath>
            <clipPath id="c"><rect width="100" height="100" clip-path="url(#half)"/></clipPath>
            <rect width="100" height="100" fill="#0f0" clip-path="url(#c)"/>"""
        val one = drawSvg(file)
        one.assertPixel(0x00FF00, 25, 50)
        one.assertPixel(0xFFFFFF, 75, 50)
        val used = shown("""$half<rect id="r" width="100" height="100" clip-path="url(#half)"/><clipPath id="c"><use href="#r" y="50"/></clipPath>""")
        assertEquals(listOf(false, true, false), listOf(used.red(25, 25), used.red(25, 75), used.red(75, 75)), "the clip of the shape that a use shows")
        val text = shown("""$half<clipPath id="c"><text y="50" font-size="100" clip-path="url(#half)">x<tspan x="40" y="100">x</tspan></text></clipPath>""")
        assertEquals(listOf(true, true, false), listOf(text.red(25, 25), text.red(45, 75), text.red(70, 75)), "the letters of a text")
    }

    @Test
    fun a_child_without_a_clip_shows_whole_beside_one_with_a_clip() {
        val r = shown("""$half<clipPath id="c"><rect width="100" height="40" clip-path="url(#half)"/><rect y="30" width="100" height="40"/></clipPath>""")
        assertEquals(true, r.red(25, 10))
        assertEquals(false, r.red(75, 10), "cut from the first")
        for (x in listOf(5, 45, 55, 95)) for (y in listOf(32, 38, 45, 65)) assertEquals(0xFF0000, r[x, y] and 0xFFFFFF, "the second at $x,$y")
        assertEquals(false, r.red(50, 80))
        // Curves, a hole, and two clips that differ.
        val two = shown(
            """$half<clipPath id="low"><circle cx="50" cy="100" r="50"/></clipPath><clipPath id="c">""" +
                """<path clip-rule="evenodd" d="M0 0 H100 V60 H0 Z M10 10 H90 V30 H10 Z" clip-path="url(#half)"/>""" +
                """<rect width="100" height="100" clip-path="url(#low)"/></clipPath>""",
        )
        assertEquals(listOf(true, false, true, false), listOf(two.red(5, 20), two.red(25, 20), two.red(25, 45), two.red(75, 40)))
        assertEquals(listOf(true, true, false, false), listOf(two.red(50, 55), two.red(80, 95), two.red(95, 55), two.red(5, 65)))
    }

    /** The pixels of the cut areas are those of the same areas drawn one after the other. */
    @Test
    fun the_joined_areas_are_exact() {
        val a = """<circle cx="35" cy="40" r="30""""
        val b = """<path d="M20 90 L55 5 L95 80 L10 35 Z""""
        val clips = """$half<clipPath id="tilt"><path d="M0 100 L100 20 V100 Z"/></clipPath>"""
        val joined = drawSvg("""<defs>$clips<clipPath id="c">$a clip-path="url(#half)"/>$b clip-path="url(#tilt)"/></clipPath></defs><rect width="100" height="100" clip-path="url(#c)"/>""")
        val apart = drawSvg("""<defs>$clips</defs>$a clip-path="url(#half)"/>$b clip-path="url(#tilt)"/>""")
        var off = 0
        for (y in 0 until 100) for (x in 0 until 100) if (((joined[x, y] shr 8 and 0xFF) < 128) != ((apart[x, y] shr 8 and 0xFF) < 128)) off++
        assertTrue(off <= 25, "$off pixels differ")
    }

    @Test
    fun a_clip_on_a_child_that_leads_back_ends() {
        val r = shown("""<clipPath id="c"><rect width="50" height="100" clip-path="url(#c)"/></clipPath>""")
        assertEquals(listOf(true, false), listOf(r.red(25, 50), r.red(75, 50)))
        val round = shown(
            """<clipPath id="c"><rect width="50" height="100" clip-path="url(#d)"/><rect x="60" width="10" height="10"/></clipPath>""" +
                """<clipPath id="d"><rect width="100" height="50" clip-path="url(#c)"/></clipPath>""",
        )
        assertEquals(listOf(true, false, true), listOf(round.red(25, 25), round.red(25, 75), round.red(65, 5)))
        // Ten clip paths, of which each has ten children under the next, make a finite amount of work.
        val many = (0 until 10).joinToString("") { i ->
            """<clipPath id="${if (i == 0) "c" else "c$i"}">${"""<rect width="50" height="50" clip-path="url(#c${i + 1})"/>""".repeat(10)}</clipPath>"""
        }
        shown("$many<clipPath id=\"c10\"><rect width=\"50\" height=\"50\"/></clipPath>")
    }

    private fun document(body: String) = """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100">$body</svg>"""

    /** [n] thin rects, each a little lower than the one before it, so that every one has two bands of its own. */
    private fun stairs(n: Int, own: (Int) -> String): String =
        (0 until n).joinToString("") { """<rect x="${it * 80.0 / n}" y="${it * 10.0 / n}" width="${40.0 / n}" height="80"${own(it)}/>""" }

    private fun timeOf(svg: String): Double {
        val page = SvgDocument.open(svg.encodeToByteArray()).pages.single()
        return (1..3).minOf {
            val start = TimeSource.Monotonic.markNow()
            page.renderTo(RecordingCanvas(), KiteMatrix.IDENTITY)
            start.elapsedNow().inWholeMicroseconds / 1000.0
        }
    }

    /** A child without a clip cost a look at every other child in every band, so 2,000 took 80 s (#1420). */
    @Test
    fun many_children_beside_one_with_a_clip_take_no_longer_each() {
        fun file(n: Int) = document("""$half<clipPath id="c">${stairs(n) { if (it == 0) " clip-path=\"url(#half)\"" else "" }}</clipPath><rect width="100" height="100" clip-path="url(#c)"/>""")
        timeOf(file(500))
        val small = timeOf(file(500))
        val large = timeOf(file(4_000))
        assertTrue(large < small * 40 + 50, "500 children took $small ms, 4000 took $large ms")
    }

    /** A clip that is itself made of many rects cuts in one walk down its bands, and once for all who use it. */
    @Test
    fun the_elements_that_share_a_clip_share_its_work() {
        val clips = """$half<clipPath id="many">${stairs(500) { if (it == 0) " clip-path=\"url(#half)\"" else "" }}</clipPath>""" +
            """<clipPath id="c"><rect width="100" height="100" clip-path="url(#many)"/><rect y="95" width="5" height="5"/></clipPath>"""
        fun file(n: Int) = document(clips + """<rect width="100" height="100" clip-path="url(#c)"/>""".repeat(n))
        timeOf(file(1))
        val one = timeOf(file(1))
        val all = timeOf(file(200))
        assertTrue(all < one * 20 + 50, "one element took $one ms, 200 took $all ms")
    }

    @Test
    fun a_render_that_is_stopped_leaves_the_work_on_a_clip() {
        val area = listOf(100.0, 90.0).map { w -> SvgImage.ClipRegion(KitePath.Builder().apply { for (i in 0 until 3_000) rectangle(i * w / 3_000, i / 100.0, 0.02, 60.0) }.build(), evenOdd = false) }
        var polls = 0
        val shape = ClipCut.of(listOf(area), ClipWork { ++polls > 3 })
        assertEquals(4, polls, "nothing goes on after the stop")
        assertTrue(shape.segments.isNotEmpty())
    }
}
