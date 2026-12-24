package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
