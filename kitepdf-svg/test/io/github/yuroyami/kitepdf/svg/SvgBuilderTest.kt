package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.compression.KiteGzip
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** An image that is made from nothing (#1376). */
class SvgBuilderTest {

    private val red = RgbColor(1.0, 0.0, 0.0)
    private val blue = RgbColor(0.0, 0.0, 1.0)
    private val green = RgbColor(0.0, 1.0, 0.0)

    private fun svg(width: Double = 40.0, height: Double = 40.0, draw: SvgScope.() -> Unit): String =
        SvgBuilder(width, height).draw(draw).build().decodeToString().also { assertEquals(emptyList(), KiteXml.wellFormednessErrors(it)) }

    private fun pixels(svg: String): IntArray {
        val page = SvgDocument.open(svg.encodeToByteArray()).pages.single()
        val canvas = KiteRasterCanvas(page.displayWidth.toInt(), page.displayHeight.toInt())
        page.renderTo(canvas, page.displayToDeviceBase())
        return canvas.toRaster().pixels
    }

    private fun IntArray.at(x: Int, y: Int, width: Int = 40) = this[y * width + x]

    private fun assertColor(expected: Long, actual: Int, what: String = "") {
        for (shift in listOf(24, 16, 8, 0)) {
            val e = (expected shr shift and 0xFF).toInt()
            val a = actual ushr shift and 0xFF
            assertTrue(abs(e - a) <= 3, "$what: 0x${actual.toUInt().toString(16)} is not 0x${expected.toString(16)}")
        }
    }

    @Test
    fun an_image_is_written_as_the_guide_shows_it() {
        val made = SvgBuilder(200.0, 100.0)
            .title("A kite").description("A red kite & a hill")
            .draw {
                val sky = linearGradient(0.0, 0.0, 0.0, 100.0) { stop(0.0, RgbColor.WHITE); stop(1.0, blue, opacity = 0.5) }
                rect(0.0, 0.0, 200.0, 100.0, fill = sky)
                group(transform = KiteMatrix.translation(20.0, 10.0), opacity = 0.8) {
                    path("M0 0L40 20L0 40Z", fill = SvgPaint.of(red), stroke = SvgStroke(RgbColor.BLACK, width = 2.0))
                }
                link("https://example.org") { text("Fly", x = 10.0, y = 90.0, fontSize = 14.0) { span(" high", bold = true) } }
            }
            .build().decodeToString()
        assertEquals(
            """
            <svg xmlns="http://www.w3.org/2000/svg" width="200" height="100" viewBox="0 0 200 100">
            <title>A kite</title>
            <desc>A red kite &amp; a hill</desc>
            <defs>
            <linearGradient id="kite-gradient1" gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="0" y2="100"><stop offset="0" stop-color="#fff"/><stop offset="1" stop-color="#00f" stop-opacity="0.5"/></linearGradient>
            </defs>
            <rect width="200" height="100" fill="url(#kite-gradient1)"/>
            <g transform="translate(20 10)" opacity="0.8"><path d="M0 0L40 20L0 40Z" fill="#f00" stroke="#000" stroke-width="2"/></g>
            <a href="https://example.org"><text x="10" y="90" font-size="14">Fly<tspan font-weight="bold"> high</tspan></text></a>
            </svg>

            """.trimIndent(),
            made,
        )
    }

    @Test
    fun each_shape_draws_where_it_is_put() {
        val p = pixels(svg {
            rect(0.0, 0.0, 10.0, 10.0, fill = SvgPaint.of(red))
            circle(15.0, 5.0, 5.0, fill = SvgPaint.of(green))
            ellipse(30.0, 5.0, 10.0, 4.0, fill = SvgPaint.of(blue))
            polygon(0.0, 10.0, 10.0, 10.0, 10.0, 20.0, 0.0, 20.0, fill = SvgPaint.of(blue))
            path(KitePath.Builder().apply { rectangle(10.0, 10.0, 10.0, 10.0) }.build(), fill = SvgPaint.of(red))
            line(20.0, 15.0, 40.0, 15.0, SvgStroke(green, width = 6.0))
            polyline(0.0, 25.0, 40.0, 25.0, stroke = SvgStroke(red, width = 4.0, dashes = listOf(10.0, 10.0)))
        })
        for ((x, y, color) in listOf(
            Triple(5, 5, 0xFFFF0000), Triple(15, 5, 0xFF00FF00), Triple(30, 5, 0xFF0000FF), Triple(5, 15, 0xFF0000FF), Triple(15, 15, 0xFFFF0000),
            Triple(30, 15, 0xFF00FF00), Triple(5, 25, 0xFFFF0000), Triple(15, 25, 0L), Triple(25, 25, 0xFFFF0000),
        )) assertColor(color, p.at(x, y), "$x, $y")
    }

    @Test
    fun clips_masks_patterns_and_symbols_work_where_they_are_named() {
        val p = pixels(svg {
            val half = clipPath { rect(0.0, 0.0, 5.0, 20.0) }
            rect(0.0, 0.0, 10.0, 10.0, fill = SvgPaint.of(red)).setClip(half)
            val soft = mask { rect(10.0, 0.0, 10.0, 10.0, fill = SvgPaint.of(RgbColor.WHITE)).opacity = 0.5 }
            group(mask = soft) { rect(10.0, 0.0, 10.0, 10.0, fill = SvgPaint.of(red)) }
            val clear = mask(alpha = true, region = KiteRectangle(20.0, 0.0, 30.0, 10.0)) { rect(20.0, 0.0, 5.0, 10.0) }
            rect(20.0, 0.0, 10.0, 10.0, fill = SvgPaint.of(red)).setMask(clear)
            val stripes = pattern(0.0, 0.0, 10.0, 10.0) { rect(0.0, 0.0, 5.0, 10.0, fill = SvgPaint.of(blue)) }
            rect(0.0, 20.0, 40.0, 10.0, fill = stripes)
            val dot = symbol { rect(0.0, 0.0, 4.0, 4.0, fill = SvgPaint.of(green)) }
            use(dot, 0.0, 34.0)
            use(dot, 20.0, 34.0)
        })
        for ((x, y, color) in listOf(
            Triple(2, 5, 0xFFFF0000), Triple(7, 5, 0L), Triple(15, 5, 0x80FF0000), Triple(22, 5, 0xFFFF0000), Triple(27, 5, 0L),
            Triple(2, 25, 0xFF0000FF), Triple(7, 25, 0L), Triple(32, 25, 0xFF0000FF), Triple(2, 36, 0xFF00FF00), Triple(12, 36, 0L), Triple(22, 36, 0xFF00FF00),
        )) assertColor(color, p.at(x, y), "$x, $y")
    }

    @Test
    fun a_definition_that_is_made_twice_stands_in_the_file_once() {
        val made = svg {
            repeat(3) { i ->
                val sky = linearGradient(0.0, 0.0, 40.0, 0.0) { stop(0.0, red); stop(1.0, blue) }
                rect(0.0, i * 10.0, 40.0, 10.0, fill = sky)
            }
            rect(0.0, 30.0, 40.0, 10.0, fill = linearGradient(0.0, 0.0, 40.0, 0.0) { stop(0.0, blue); stop(1.0, blue) })
        }
        assertEquals(2, Regex("<linearGradient").findAll(made).count(), made)
        assertEquals(3, Regex("""url\(#kite-gradient1\)""").findAll(made).count(), made)
    }

    @Test
    fun text_goes_along_a_path_and_every_common_attribute_is_there() {
        val made = svg {
            text("", 0.0, 0.0, 8.0, fontFamily = "Georgia, serif", anchor = SvgTextAnchor.Middle) { onPath("round", "M0 20Q20 0 40 20", startOffset = 5.0) }
            val arrow = marker(5.0, 5.0, viewBox = KiteRectangle(0.0, 0.0, 10.0, 10.0)) { path("M0 0L10 5L0 10Z") }
            line(0.0, 0.0, 9.0, 9.0, SvgStroke(red, cap = SvgLineCap.Round, join = SvgLineJoin.Bevel)).apply {
                id = "way"; classes = listOf("a", "b"); blendMode = KiteBlendMode.Multiply; opacity = 0.25
                setMarkers(end = arrow); this["data-note"] = "1 < 2"; title = "A way"
            }
        }
        for (part in listOf(
            """<path id="kite-path1" d="M0 20Q20 0 40 20"/>""", """<textPath href="#kite-path1" startOffset="5">round</textPath>""", """font-family="Georgia, serif"""", """text-anchor="middle"""",
            """orient="auto"""", """marker-end="url(#kite-marker1)"""", """id="way"""", """class="a b"""", "mix-blend-mode", """opacity="0.25"""", """data-note="1 &lt; 2"""", "<title>A way</title>",
            """stroke-linecap="round"""", """stroke-linejoin="bevel"""",
        )) assertTrue(part in made, "$part is not in\n$made")
    }

    @Test
    fun a_canvas_inside_the_image_draws_as_a_group() {
        val made = SvgBuilder(40.0, 40.0).draw {
            rect(0.0, 0.0, 40.0, 40.0, fill = linearGradient(0.0, 0.0, 1.0, 0.0) { stop(0.0, blue) })
            canvas(40.0, 40.0) { ctm ->
                pushClip(KitePath.Builder().apply { moveTo(0.0, 0.0); lineTo(40.0, 0.0); lineTo(0.0, 40.0); close() }.build(), ctm, evenOdd = false)
                fillPath(KitePath.Builder().apply { rectangle(0.0, 0.0, 40.0, 40.0) }.build(), ctm, red, evenOdd = false)
                popClip()
            }.transform = KiteMatrix.scaling(0.5, 0.5)
        }.build().decodeToString()
        val p = pixels(made)
        assertColor(0xFFFF0000, p.at(3, 3), made)
        assertColor(0xFF0000FF, p.at(17, 17), made)
    }

    @Test
    fun a_style_sheet_and_the_size_are_written() {
        val made = SvgBuilder(100.0, 50.0, SvgUnit.Points).viewBox(KiteRectangle(-10.0, -5.0, 10.0, 5.0)).fit(SvgFit.Cover).attribute("role", "img")
            .style(".warm > path { fill: #f80 }").draw { rect(-10.0, -5.0, 20.0, 10.0).classes = listOf("warm") }.build().decodeToString()
        for (part in listOf("""width="100pt" height="50pt"""", """viewBox="-10 -5 20 10"""", """preserveAspectRatio="xMidYMid slice"""", """role="img"""", "<style>.warm &gt; path { fill: #f80 }</style>")) {
            assertTrue(part in made, "$part is not in\n$made")
        }
    }

    @Test
    fun metadata_is_written_as_dublin_core() {
        val made = SvgBuilder(9.0, 9.0).metadata { title = "T"; creator = "Ann"; date = "2026-01-02"; keywords = listOf("kite", "sky") }.build()
        val text = made.decodeToString()
        for (part in listOf("<title>T</title>", "<cc:Agent><dc:title>Ann</dc:title></cc:Agent>", "<dc:date>2026-01-02</dc:date>", "<rdf:li>kite</rdf:li><rdf:li>sky</rdf:li>")) assertTrue(part in text, "$part is not in\n$text")
        val read = SvgDocument.open(made).edit().metadata()
        assertEquals(listOf("T", "Ann", "2026-01-02"), listOf(read.title, read.creator, read.date))
        assertEquals(listOf("kite", "sky"), read.keywords)
    }

    @Test
    fun markup_goes_in_when_it_is_well_formed_and_its_ids_are_new() {
        val made = svg { raw("""<g id="x"><rect width="4" height="4"/><use xlink:href="#x" x="5"/></g>text""") }
        assertTrue("""xmlns:xlink="http://www.w3.org/1999/xlink"""" in made, made)
        for (bad in listOf("<g>", "<g></h>", "a & b", "<g x=1/>", "</svg>", "<e:g/>")) {
            assertFailsWith<IllegalArgumentException>(bad) { svg { raw(bad) } }
        }
        assertTrue("\"x\"" in assertFailsWith<IllegalArgumentException> { svg { raw("""<g id="x"/>"""); raw("""<g id="x"/>""") } }.message!!)
    }

    @Test
    fun path_data_of_every_form_goes_in_as_it_is() {
        for (d in listOf("", "M0,0", "m.5.5-1-1", "M0 0 10 10L1e2-3e-1Z", " M 1 , 2 l 3 4 5 6 z m 1 1 h1 2 v-1", "M0 0A5 5 0 01 9 9a1,1,0,1,0,2,2", "M0 0C1 1 2 2 3 3S4 4 5 5Q6 6 7 7T8 8")) {
            assertTrue("d=\"${d.trim()}\"" in svg { path(d) }, d)
        }
    }

    @Test
    fun what_no_reader_can_draw_is_refused() {
        val calls = listOf<Pair<String, SvgScope.() -> Unit>>(
            "a number that is none" to { rect(Double.NaN, 0.0, 1.0, 1.0) },
            "a negative width" to { rect(0.0, 0.0, -1.0, 1.0) },
            "an infinite radius" to { circle(0.0, 0.0, Double.POSITIVE_INFINITY) },
            "half a point" to { polygon(0.0, 0.0, 1.0) },
            "path data that ends early" to { path("M0 0L5") },
            "path data with a letter that is no command" to { path("M0 0X5 5") },
            "an arc with a wrong flag" to { path("M0 0A5 5 0 2 0 9 9") },
            "path data without a start" to { path("L5 5") },
            "a gradient without a stop" to { linearGradient(0.0, 0.0, 1.0, 1.0) {} },
            "a stop past the end" to { linearGradient(0.0, 0.0, 1.0, 1.0) { stop(1.5, red) } },
            "bytes that are no image" to { image(byteArrayOf(1, 2, 3), 0.0, 0.0, 1.0, 1.0) },
            "a link to nowhere" to { link(" ") {} },
            "an id with a space" to { rect(0.0, 0.0, 1.0, 1.0).id = "a b" },
        )
        for ((what, call) in calls) assertFailsWith<IllegalArgumentException>(what) { SvgBuilder(9.0, 9.0).draw(call) }
        assertFailsWith<IllegalArgumentException> { SvgBuilder(0.0, 9.0) }
        assertFailsWith<IllegalArgumentException> { SvgBuilder(9.0, 9.0).draw { repeat(2) { rect(0.0, 0.0, 1.0, 1.0).id = "twice" } }.build() }
    }

    @Test
    fun the_same_calls_give_the_same_bytes_and_a_compressed_one_opens() {
        fun make() = SvgBuilder(9.0, 9.0).draw { circle(4.0, 4.0, 3.0, fill = SvgPaint.of(red)) }
        assertContentEquals(make().build(), make().build())
        val one = make()
        assertContentEquals(one.build(), one.build(), "building does not use the builder up")
        assertContentEquals(make().build(), KiteGzip.decode(make().buildCompressed(), 1 shl 20))
        assertTrue(SvgImage.isSvg(make().buildCompressed()))
        assertEquals(9.0, SvgDocument.open(make().buildCompressed()).pages.single().displayWidth)
    }
}
