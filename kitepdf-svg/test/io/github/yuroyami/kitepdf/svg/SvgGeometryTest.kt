package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The numbers here are those of Chromium 159 for the same file, except where a comment names the rule it does not follow. */
@OptIn(KiteRawApi::class)
class SvgGeometryTest {

    private class Drawing(xml: String) {
        val root = KiteXml.parse(xml).children.filterIsInstance<KiteXmlNode.Element>().first()
        val geometry = SvgGeometry(root)

        operator fun get(id: String): KiteXmlNode.Element {
            val pending = arrayListOf(root)
            while (pending.isNotEmpty()) {
                val e = pending.removeAt(pending.lastIndex)
                if (e.attrs["id"] == id) return e
                pending += e.children.filterIsInstance<KiteXmlNode.Element>()
            }
            error("no element $id")
        }

        fun box(id: String, fill: Boolean = true, stroke: Boolean = false, markers: Boolean = false, clipped: Boolean = false): String =
            say(geometry.boundingBox(this[id], fill, stroke, markers, clipped))
    }

    private val shapes = Drawing(SHAPES)

    /** A rule may look at the parent or at the place of an element, so a change there moves others too (#1358). */
    @Test
    fun a_change_reaches_the_elements_whose_selectors_look_at_it() {
        val root = assertNotNull(SvgImage.parse("""<svg width="100" height="100"><style>.on rect { visibility: hidden } rect:first-child { stroke-width: 9 }</style><g><rect width="5" height="5"/><rect width="6" height="6"/></g></svg>""".encodeToByteArray())).root
        val geometry = SvgGeometry(root)
        val group = root.children.filterIsInstance<KiteXmlNode.Element>().first { it.tag == "g" }
        val (first, second) = group.children.filterIsInstance<KiteXmlNode.Element>()
        assertEquals(listOf(null, "9", null), listOf(geometry.styleOf(second, "visibility"), geometry.styleOf(first, "stroke-width"), geometry.styleOf(second, "stroke-width")))
        group.attrs += "class" to "on"
        geometry.attributeChanged(group, "class")
        assertEquals("hidden", geometry.styleOf(second, "visibility"))
        group.children.remove(first)
        geometry.childChanged(group, first)
        assertEquals("9", geometry.styleOf(second, "stroke-width"))
    }

    @Test fun the_box_of_each_element_kind_is_that_of_the_browser() {
        val wrong = ArrayList<String>()
        for (line in BOXES.trim().lines()) {
            val (id, box) = line.trim().split(": ")
            val got = shapes.box(id)
            // The curves here and those of Skia stand for an arc each with its own small error.
            if (!near(got, box, 0.04)) wrong += "$id: $got, not $box"
        }
        assertEquals(emptyList(), wrong)
    }

    @Test fun the_matrices_go_to_the_nearest_viewport_and_to_the_image() {
        fun check(id: String, viewport: String, image: String) {
            assertTrue(near(say(shapes.geometry.viewportMatrix(shapes[id])), viewport, 0.001), "$id ${shapes.geometry.viewportMatrix(shapes[id])}")
            assertTrue(near(say(shapes.geometry.imageMatrix(shapes[id])), image, 0.001), "$id ${shapes.geometry.imageMatrix(shapes[id])}")
        }
        check("rect", "0.5 0 0 0.5 0 0", "0.5 0 0 0.5 0 0")
        check("indefs", "0.5 0 0 0.5 0 0", "0.5 0 0 0.5 0 0")
        check("insym", "1 0 0 1 0 0", "0.5 0 0 0.5 0 0")
        check("ellipse", "0.433 0.25 -0.25 0.433 0 0", "0.433 0.25 -0.25 0.433 0 0")
        check("ingroup2", "1 0 0 1 55 30", "1 0 0 1 55 30")
        check("gone", "1 0 0 1 50 25", "1 0 0 1 50 25")
        check("nested", "0.5 0 0 0.5 50 20", "0.5 0 0 0.5 50 20")
        check("innested", "1 0 0 1 100 40", "0.5 0 0 0.5 50 20")
    }

    @Test fun the_box_in_the_image_is_around_the_moved_corners() {
        assertTrue(near(say(shapes.geometry.imageBox(shapes["ellipse"])), "-15.67 19.821 44.641 37.321", 0.01))
        assertEquals("55 25 75 10", say(shapes.geometry.imageBox(shapes["innested"])))
        assertNull(shapes.geometry.imageBox(shapes["gone"]))
    }

    @Test fun the_length_and_the_quarter_points_of_an_outline() {
        val wrong = ArrayList<String>()
        for (line in LENGTHS.trim().lines()) {
            val (id, length, points) = line.trim().split(" | ")
            val el = shapes[id]
            val got = shapes.geometry.length(el)
            if (abs(got - length.toDouble()) > 0.04) wrong += "$id: length $got, not $length"
            points.split(" ").forEachIndexed { i, p ->
                val (x, y) = p.split(",").map { it.toDouble() }
                val at = shapes.geometry.pointAt(el, got * i / 4) ?: (Double.NaN to Double.NaN)
                if (!(abs(at.first - x) <= 0.03 && abs(at.second - y) <= 0.03)) wrong += "$id: point $i is $at, not $p"
            }
        }
        assertEquals(emptyList(), wrong)
    }

    @Test fun a_distance_outside_the_path_is_held_at_its_ends() {
        assertEquals(10.0 to 10.0, shapes.geometry.pointAt(shapes["line"], -5.0))
        assertEquals(110.0 to 60.0, shapes.geometry.pointAt(shapes["line"], 1e9))
        assertNull(shapes.geometry.pointAt(shapes["empty"], 0.0))
    }

    @Test fun a_point_in_the_fill_goes_by_the_fill_rule() {
        fun inside(id: String, x: Double, y: Double) = shapes.geometry.isInFill(shapes[id], x, y)
        assertTrue(inside("two", 50.0, 50.0))
        assertTrue(!inside("twoeven", 50.0, 50.0))
        assertTrue(inside("twoeven", 10.0, 10.0))
        assertTrue(inside("circle", 50.0, 99.0))
        assertTrue(!inside("circle", 85.0, 95.0))
        assertTrue(inside("cubic", 50.0, 60.0))
        assertTrue(inside("rect", 10.0, 20.0))
        assertTrue(inside("rect", 110.0, 70.0))
        assertTrue(inside("polyline", 30.0, 20.0))
    }

    @Test fun a_point_in_the_stroke_goes_by_width_caps_joins_and_dashes() {
        fun inside(id: String, x: Double, y: Double) = shapes.geometry.isInStroke(shapes[id], x, y)
        assertTrue(inside("dashed", 10.0, 3.0))
        assertTrue(!inside("dashed", 25.0, 3.0))
        assertTrue(!inside("dashed", -3.0, 0.0))
        assertTrue(inside("roundcap", -4.0, 0.0))
        assertTrue(!inside("roundcap", -4.0, 4.0))
        assertTrue(inside("line", 60.0, 35.0))
        assertTrue(!inside("line", 60.0, 45.0))
        assertTrue(inside("rect", 10.0, 30.0))
        assertTrue(inside("polyline", 30.0, 44.0))
    }

    @Test fun the_box_takes_the_parts_that_are_asked_for() {
        assertEquals("8 18 104 54", shapes.box("round", stroke = true))
        // SVG 2, 8.10: the stroke of a shape with no stroke is empty, and so is a box of nothing.
        assertEquals("10 20 100 50", shapes.box("rect", stroke = true))
        assertEquals("none", shapes.box("rect", fill = false, stroke = true))
        assertEquals("0 -5 100 10", shapes.box("dashed", fill = false, stroke = true))
        // The marker is as wide as its 4 units times the stroke width of 2.
        val marked = Drawing(
            "<svg width='99' height='99'><marker id='arrow' markerWidth='4' markerHeight='4' refX='2' refY='2'><rect width='9' height='9'/></marker>" +
                "<path id='marked' d='M10 10L60 10' stroke-width='2' marker-end='url(#arrow)'/></svg>",
        )
        assertEquals("10 6 54 8", marked.box("marked", markers = true))
        assertEquals("56 6 8 8", marked.box("marked", fill = false, markers = true))
        assertEquals("0 0 100 100", shapes.box("clipped"))
        assertEquals("0 0 30 30", shapes.box("clipped", clipped = true))
        // The viewport of 200 by 100 shows 150 units of the box from -50 on, so the end of the bar at 160 is cut off.
        assertEquals("10 10 140 20", shapes.box("nested", clipped = true))
    }

    @Test fun the_characters_of_a_text_are_where_they_are_drawn() {
        val g = shapes.geometry
        assertEquals(13, g.charCount(shapes["text"]))
        assertEquals(143.4, g.textLength(shapes["text"]), 0.2)
        assertEquals(31.12, g.textLength(shapes["text"], 1, 4), 0.1)
        assertEquals(3, g.charCount(shapes["tspan"]))
        assertEquals(53.4, g.textLength(shapes["tspan"]), 0.1)
        assertEquals(0, g.charCount(shapes["blank"]))
        val middle = assertNotNull(g.charPlace(shapes["middle"], 0))
        assertEquals(77.2, middle.startX, 0.05)
        assertEquals(200.0, middle.startY)
        assertEquals(91.65, middle.endX, 0.05)
        val a = assertNotNull(g.charPlace(shapes["turned"], 0))
        assertEquals("10 50 10 61.12 90", listOf(a.startX, a.startY, a.endX, a.endY, a.rotation).joinToString(" ") { short(it) })
        val c = assertNotNull(g.charPlace(shapes["turned"], 2))
        assertEquals("70 50 77.07 57.07 45", listOf(c.startX, c.startY, c.endX, c.endY, c.rotation).joinToString(" ") { short(it) })
        assertNull(g.charPlace(shapes["turned"], 3))
        assertEquals(1, g.charAt(shapes["middle"], 95.0, 195.0))
        assertEquals(-1, g.charAt(shapes["middle"], 95.0, 100.0))
    }

    @Test fun a_text_leaves_out_the_part_that_is_not_displayed() {
        val d = Drawing("""<svg viewBox="0 0 100 100"><text id="t" x="1" y="20">a<tspan display="none">b</tspan>c  d </text></svg>""")
        assertEquals(4, d.geometry.charCount(d["t"]))
    }

    @Test fun every_element_at_a_point_comes_topmost_first() {
        val wrong = ArrayList<String>()
        for (line in HITS.trim().lines()) {
            val at = line.substringBefore('|').trim()
            val ids = line.substringAfter('|').trim()
            val (x, y) = at.split(",").map { it.toDouble() }
            val got = shapes.geometry.elementsAt(x, y).joinToString(" ") { it.attrs["id"] ?: it.tag }
            if (got != ids) wrong += "$at: $got, not $ids"
            val first = shapes.geometry.elementAt(x, y)?.attrs?.get("id").orEmpty()
            if (first != ids.substringBefore(' ')) wrong += "$at: $first is first, not that of $ids"
        }
        assertEquals(emptyList(), wrong)
    }

    @Test fun pointer_events_say_what_takes_a_tap() {
        fun hits(attributes: String, x: Double = 50.0, y: Double = 50.0): Boolean {
            val d = Drawing("""<svg width="100" height="100"><rect id="r" x="20" y="20" width="60" height="60" stroke-width="10" $attributes/></svg>""")
            return d.geometry.elementAt(x, y) != null
        }
        assertTrue(hits(""))
        assertTrue(!hits("fill='none'"))
        assertTrue(hits("fill='none' pointer-events='all'"))
        assertTrue(hits("fill='none' pointer-events='visible'"))
        assertTrue(hits("fill='none' pointer-events='bounding-box'"))
        assertTrue(!hits("pointer-events='none'"))
        assertTrue(!hits("pointer-events='stroke'"))
        assertTrue(hits("pointer-events='stroke'", x = 20.0))
        assertTrue(!hits("visibility='hidden'"))
        assertTrue(!hits("visibility='hidden' pointer-events='visibleFill'"))
        assertTrue(hits("visibility='hidden' pointer-events='fill'"))
        assertTrue(!hits("display='none' pointer-events='all'"))
        assertTrue(!hits("", x = 16.0))
        assertTrue(hits("stroke='red'", x = 16.0))
        assertTrue(hits("style='fill:none;pointer-events:all'"))
    }

    @Test fun a_shape_under_a_parent_that_takes_no_taps_can_take_them_itself() {
        val d = Drawing(
            """<svg width="100" height="100"><g pointer-events="none"><rect id="a" width="50" height="100"/>""" +
                """<rect id="b" x="50" width="50" height="100" pointer-events="auto"/></g></svg>""",
        )
        assertNull(d.geometry.elementAt(25.0, 50.0))
        assertEquals("b", d.geometry.elementAt(75.0, 50.0)?.attrs?.get("id"))
    }

    @Test fun a_change_moves_what_depends_on_it_and_nothing_else() {
        val d = Drawing(
            """<svg width="200" height="200"><defs><rect id="shown" width="10" height="10"/></defs>""" +
                """<g id="g"><rect id="a" width="10" height="10"/><rect id="b" x="50" width="10" height="10"/></g><use id="u" href="#shown"/></svg>""",
        )
        assertEquals("0 0 60 10", d.box("g"))
        assertEquals("0 0 10 10", d.box("u"))
        fun set(id: String, name: String, value: String) {
            val el = d[id]
            (el.attrs as MutableMap<String, String>)[name] = value
            d.geometry.attributeChanged(el, name)
        }
        set("b", "width", "30")
        assertEquals("0 0 80 10", d.box("g"))
        set("g", "transform", "translate(5 6)")
        assertEquals("0 0 80 10", d.box("g"))
        assertEquals("1 0 0 1 5 6", say(d.geometry.viewportMatrix(d["a"])))
        set("shown", "height", "44")
        assertEquals("0 0 10 44", d.box("u"))
        set("a", "id", "other")
        set("u", "href", "#other")
        assertEquals("0 0 10 10", d.box("u"))
    }

    @Test fun a_nested_viewport_cuts_a_tap_off_unless_its_overflow_shows() {
        val d = Drawing("""<svg width="100" height="100"><svg id="in" width="20" height="20"><rect id="r" width="60" height="60"/></svg></svg>""")
        fun hit(x: Double) = d.geometry.elementAt(x, x)?.attrs?.get("id")
        fun set(name: String, value: String) {
            (d["in"].attrs as MutableMap<String, String>)[name] = value
            d.geometry.attributeChanged(d["in"], name)
        }
        assertEquals(listOf("r", null), listOf(hit(10.0), hit(40.0)))
        assertEquals("0 0 20 20", d.box("in", clipped = true))
        set("overflow", "Visible")
        assertEquals(listOf("r", "r"), listOf(hit(10.0), hit(40.0)))
        assertEquals("0 0 60 60", d.box("in", clipped = true))
        // A viewport without a size shows nothing, whatever its overflow says (SVG 2, 5.5).
        set("width", "0")
        assertEquals(listOf(null, null), listOf(hit(10.0), hit(40.0)))
    }

    @Test fun a_keyword_that_a_change_brings_counts_in_any_case() {
        val d = Drawing("""<svg width="100" height="100"><rect id="r" width="60" height="60"/></svg>""")
        fun hits(name: String, value: String): Boolean {
            val before = d["r"].attrs[name]
            val attrs = d["r"].attrs as MutableMap<String, String>
            attrs[name] = value
            d.geometry.attributeChanged(d["r"], name)
            val hit = d.geometry.elementAt(30.0, 30.0) != null
            if (before == null) attrs.remove(name) else attrs[name] = before
            d.geometry.attributeChanged(d["r"], name)
            return hit
        }
        assertTrue(!hits("fill", "None"))
        assertTrue(!hits("display", "NONE"))
        assertTrue(!hits("style", "display: None"))
        assertTrue(hits("fill", "CurrentColor"))
        assertTrue(hits("display", "Inline"))
    }

    @Test fun an_area_meets_or_holds_a_shape_by_its_box() {
        val d = Drawing("""<svg id="s" width="100" height="100"><rect id="r" x="20" y="20" width="20" height="20"/><g id="g"><circle id="c" cx="80" cy="80" r="5"/></g></svg>""")
        fun check(l: Double, t: Double, r: Double, b: Double, enclosed: Boolean) =
            d.geometry.isIn(KiteRectangle(l, t, r, b), d["s"], d["r"], enclosed)
        assertTrue(check(0.0, 0.0, 25.0, 25.0, false))
        assertTrue(!check(0.0, 0.0, 25.0, 25.0, true))
        assertTrue(check(10.0, 10.0, 50.0, 50.0, true))
        assertTrue(!check(50.0, 50.0, 60.0, 60.0, false))
        assertTrue(!d.geometry.isIn(KiteRectangle(0.0, 0.0, 100.0, 100.0), d["s"], d["g"], false))
    }

    @Test fun a_use_that_shows_itself_ends() {
        val d = Drawing("""<svg width="100" height="100"><g id="g"><rect width="5" height="5"/><use id="u" href="#g"/></g></svg>""")
        assertEquals("0 0 5 5", d.box("g"))
        assertEquals(null, d.geometry.elementAt(50.0, 50.0))
    }

    @Test fun ten_thousand_paths_stay_cheap() {
        val d = Drawing(
            buildString {
                append("""<svg width="1000" height="1000"><g id="map">""")
                for (i in 0 until 10_000) append("""<path id="p$i" d="M${i % 100 * 10} ${i / 100 * 10}q4 1 8 0t0 8h-8z"/>""")
                append("</g></svg>")
            },
        )
        val last = d["p9999"]
        repeat(2_000) { i ->
            (last.attrs as MutableMap<String, String>)["transform"] = "translate($i 0)"
            d.geometry.attributeChanged(last, "transform")
            assertEquals(990.0, assertNotNull(d.geometry.boundingBox(last)).left)
            assertEquals("p5050", d.geometry.elementAt(504.0, 504.0)?.attrs?.get("id"))
        }
    }

    @Test fun the_root_is_an_svg() {
        assertFailsWith<IllegalArgumentException> { SvgGeometry(KiteXmlNode.Element("g", emptyMap())) }
    }

    private companion object {
        fun say(r: KiteRectangle?): String = r?.let { listOf(it.left, it.bottom, it.right - it.left, it.top - it.bottom).joinToString(" ", transform = ::short) } ?: "none"
        fun say(m: KiteMatrix): String = listOf(m.a, m.b, m.c, m.d, m.e, m.f).joinToString(" ") { (it * 10000).roundToLong().let { n -> if (n % 10000 == 0L) "${n / 10000}" else "${n / 10000.0}" } }

        fun short(d: Double): String {
            val n = (d * 100).roundToLong()
            val rest = abs(n % 100)
            return (if (n < 0) "-" else "") + abs(n / 100) + (if (rest == 0L) "" else "." + rest.toString().padStart(2, '0').trimEnd('0'))
        }

        fun near(a: String, b: String, by: Double): Boolean {
            if (a == "none" || b == "none") return a == b
            val x = a.split(" ").map { it.toDouble() }
            val y = b.split(" ").map { it.toDouble() }
            return x.size == y.size && x.indices.all { abs(x[it] - y[it]) <= by }
        }

        const val SHAPES = """<svg xmlns="http://www.w3.org/2000/svg" width="400" height="300" viewBox="0 0 800 600">
<style>.thick { stroke-width: 12 } .gone { display: none }</style>
<defs><rect id="indefs" x="5" y="6" width="7" height="8"/><path id="curve" d="M0 0C50 0 50 50 100 50"/>
<symbol id="sym" viewBox="0 0 10 10"><rect id="insym" x="2" y="2" width="4" height="4"/></symbol>
<clipPath id="clip"><rect x="0" y="0" width="30" height="30"/></clipPath>
<marker id="arrow" markerWidth="4" markerHeight="4" refX="2" refY="2"><rect id="mark" width="4" height="4"/></marker></defs>
<rect id="rect" x="10" y="20" width="100" height="50"/>
<rect id="round" x="10" y="20" width="100" height="50" rx="10" ry="20" stroke="red" stroke-width="4"/>
<rect id="flat" x="10" y="20" width="0" height="50"/>
<rect id="percent" x="10%" y="10%" width="50%" height="25%"/>
<circle id="circle" cx="50" cy="60" r="40"/>
<ellipse id="ellipse" cx="50" cy="60" rx="40" ry="20" transform="rotate(30)"/>
<line id="line" x1="10" y1="10" x2="110" y2="60" stroke="blue" stroke-width="10"/>
<line id="level" x1="10" y1="10" x2="110" y2="10" stroke="blue"/>
<polyline id="polyline" points="0,0 30,40 60,0" fill="none" stroke="black" stroke-width="6"/>
<polygon id="polygon" points="0,0 30,40 60,0"/>
<path id="cubic" d="M10 80C40 10 65 10 95 80S150 150 180 80"/>
<path id="quad" d="M10 80Q95 10 180 80"/>
<path id="arc" d="M10 80A45 45 0 0 0 125 125L125 80Z"/>
<path id="two" d="M0 0H100V100H0ZM25 25H75V75H25Z"/>
<path id="twoeven" fill-rule="evenodd" d="M0 0H100V100H0ZM25 25H75V75H25Z"/>
<path id="dot" d="M10 10"/><path id="empty"/><path id="trail" d="M0 0L10 0M50 50"/>
<path id="dashed" d="M0 0H100" stroke="black" stroke-width="10" stroke-dasharray="20 10" fill="none"/>
<path id="roundcap" d="M0 0H100" stroke="black" stroke-width="10" stroke-linecap="round" fill="none"/>
<path id="marked" d="M10 10L60 10" stroke="black" stroke-width="2" marker-end="url(#arrow)"/>
<g id="group" transform="translate(100 50) scale(2)"><rect id="ingroup" width="10" height="20"/><circle id="ingroup2" cx="30" cy="10" r="5" transform="translate(5 5)"/><rect class="gone" id="gone" x="500" width="10" height="10"/><rect visibility="hidden" id="hidden" x="-50" width="10" height="10"/></g>
<g id="nogroup"/>
<g id="flatgroup"><rect x="100" y="100" width="0" height="0"/><rect x="10" y="10" width="5" height="5"/></g>
<g id="clipped" clip-path="url(#clip)"><rect id="inclip" width="100" height="100"/></g>
<use id="use" href="#rect" x="5" y="7"/>
<use id="usesym" href="#sym" x="100" y="100" width="50" height="50"/>
<svg id="nested" x="50" y="40" width="200" height="100" viewBox="0 0 100 100"><rect id="innested" x="10" y="10" width="150" height="20"/></svg>
<image id="image" x="3" y="4" width="50" height="60" href="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="/>
<foreignObject id="foreign" x="7" y="8" width="70" height="80"/>
<text id="text" x="100" y="200" font-family="Helvetica" font-size="20">Hello <tspan id="tspan" font-size="40">big</tspan> one</text>
<text id="middle" x="100" y="200" font-family="Helvetica" font-size="20" text-anchor="middle">Hello</text>
<text id="turned" x="10 40 70" y="50" rotate="90 0 45" font-family="Helvetica" font-size="20">abc</text>
<text id="serif" x="10" y="50" font-family="Times" font-size="20">Serif</text>
<text id="mono" x="10" y="50" font-family="Courier" font-size="20">Mono</text>
<text id="blank" x="10" y="50"/>
<a id="link" href="#x"><rect id="inlink" x="1" y="2" width="3" height="4" stroke="red" class="thick"/></a>
</svg>
"""

        // An element that is not displayed has no box here. The DOM answers a rectangle of zeros for it.
        const val BOXES = """
            indefs: 5 6 7 8
            curve: 0 0 100 50
            sym: 2 2 4 4
            insym: 2 2 4 4
            mark: 0 0 4 4
            rect: 10 20 100 50
            round: 10 20 100 50
            flat: 10 20 0 50
            percent: 80 60 400 150
            circle: 10 20 80 80
            ellipse: 10 40 80 40
            line: 10 10 100 50
            level: 10 10 100 0
            polyline: 0 0 60 40
            polygon: 0 0 60 40
            cubic: 10 27.5 170 105
            quad: 10 45 170 35
            arc: 5.762 80 119.238 84.226
            two: 0 0 100 100
            twoeven: 0 0 100 100
            dot: 10 10 0 0
            empty: none
            trail: 0 0 10 0
            dashed: 0 0 100 0
            roundcap: 0 0 100 0
            marked: 10 10 50 0
            group: -50 0 90 20
            ingroup: 0 0 10 20
            ingroup2: 25 5 10 10
            gone: none
            hidden: -50 0 10 10
            nogroup: none
            flatgroup: 10 10 5 5
            clipped: 0 0 100 100
            inclip: 0 0 100 100
            use: 15 27 100 50
            usesym: 110 110 20 20
            nested: 10 10 150 20
            innested: 10 10 150 20
            image: 3 4 50 60
            foreign: 7 8 70 80
            blank: none
            link: 1 2 3 4
            inlink: 1 2 3 4
        """

        // Skia measures an arc by a few chords, up to 1 in 40 short, so those of round, circle, ellipse and ingroup2 are the exact ones.
        const val LENGTHS = """
            indefs | 30 | 5,6 12,6.5 12,14 5,13.5 5,6
            curve | 115.551 | 0,0 27.773,6.714 50,25 72.227,43.286 100,50
            insym | 16 | 2,2 6,2 6,6 2,6 2,2
            mark | 16 | 0,0 4,0 4,4 0,4 0,0
            rect | 300 | 10,20 85,20 110,70 35,70 10,20
            round | 276.884 | 20,20 89.221,20 100,70 30.779,70 20,20
            flat | 100 | 10,20 10,45 10,70 10,45 10,20
            percent | 1100 | 80,60 355,60 480,210 205,210 80,60
            circle | 251.327 | 90,60 50,100 10,60 50,20 90,60
            ellipse | 193.769 | 90,60 50,80 10,60 50,40 90,60
            line | 111.803 | 10,10 35,22.5 60,35 85,47.5 110,60
            level | 100 | 10,10 35,10 60,10 85,10 110,10
            polyline | 100 | 0,0 15,20 30,40 45,20 60,0
            polygon | 160 | 0,0 24,32 48,16 40,0 0,0
            cubic | 282.01 | 10,80 52.5,27.5 95,80 137.5,132.5 180,80
            quad | 187.621 | 10,80 49.526,55.018 95,45 140.474,55.018 180,80
            arc | 353.977 | 10,80 37.329,156.364 116.735,139.781 98.494,80 10,80
            two | 600 | 0,0 100,50 0,100 75,25 25,25
            twoeven | 600 | 0,0 100,50 0,100 75,25 25,25
            dot | 0 | 10,10 10,10 10,10 10,10 10,10
            trail | 10 | 0,0 2.5,0 5,0 7.5,0 10,0
            dashed | 100 | 0,0 25,0 50,0 75,0 100,0
            roundcap | 100 | 0,0 25,0 50,0 75,0 100,0
            marked | 50 | 10,10 22.5,10 35,10 47.5,10 60,10
            ingroup | 60 | 0,0 10,5 10,20 0,15 0,0
            ingroup2 | 31.416 | 35,10 30,15 25,10 30,5 35,10
            gone | 40 | 500,0 510,0 510,10 500,10 500,0
            hidden | 40 | -50,0 -40,0 -40,10 -50,10 -50,0
            inclip | 400 | 0,0 100,0 100,100 0,100 0,0
            innested | 340 | 10,10 95,10 160,30 75,30 10,10
            inlink | 14 | 1,2 4,2.5 4,6 1,5.5 1,2
        """

        // Chromium's lists, without the foreignObject, which the renderer does not draw.
        const val HITS = """
            8,12 | image inclip twoeven two polyline round rect
            30,30 | use two quad cubic circle round rect
            55,30 | innested use ingroup quad line percent round rect
            60,30 | innested ingroup quad percent
            8,20 | mono serif image use twoeven two circle round rect
            4,5 | inlink image inclip twoeven two polygon polyline
            80,55 | cubic percent
            62,88 | percent
            399,299 |
            500,200 |
            26,90 |
            70,95 | text percent
            115,30 | innested percent
            1.25,2.75 | inlink inclip twoeven two polyline
        """
    }
}
