package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The examples of `docs/svg.md`, as they stand there. */
class SvgGuideTest {

    private val logo = SvgBuilder(20.0, 20.0).draw { circle(10.0, 10.0, 9.0).id = "logo" }.build()

    @Test
    fun the_accessible_image_of_the_guide_says_what_it_shows() {
        val svg = SvgBuilder(width = 200.0, height = 100.0)
            .title("Sales by month")
            .description("Sales rise from 10 kites in January to 50 in May.")
            .attribute("xml:lang", "en")
            .draw {
                text("Sales", x = 10.0, y = 16.0, fontSize = 14.0).also { it["role"] = "heading"; it["aria-level"] = "1" }
                group { rect(10.0, 80.0, 20.0, 10.0) }.title = "January: 10 kites"
                group { rect(40.0, 40.0, 20.0, 50.0) }.title = "May: 50 kites"
                rect(0.0, 0.0, 200.0, 100.0, fill = SvgPaint.None, stroke = SvgStroke(RgbColor.BLACK))
            }
            .build()
        val items = SvgDocument.open(svg).pages.single().readingOrder()
        assertEquals(
            listOf("IMAGE Sales by month", "HEADING Sales", "IMAGE January: 10 kites", "IMAGE May: 50 kites"),
            items.map { "${it.role} ${it.text}" },
        )
        assertEquals("Sales rise from 10 kites in January to 50 in May.", items[0].description)
    }

    @Test
    fun the_examples_of_the_guide_run() {
        val svg: ByteArray = SvgBuilder(width = 200.0, height = 100.0)
            .title("A kite")
            .description("A red kite over a hill")
            .draw {
                val sky = linearGradient(0.0, 0.0, 0.0, 100.0) {
                    stop(0.0, RgbColor.WHITE)
                    stop(1.0, RgbColor(0.3, 0.5, 1.0), opacity = 0.5)
                }
                rect(0.0, 0.0, 200.0, 100.0, fill = sky)
                group(transform = KiteMatrix.translation(20.0, 10.0), opacity = 0.8) {
                    path("M0 0L40 20L0 40Z", fill = SvgPaint.of(RgbColor(0.8, 0.0, 0.0)), stroke = SvgStroke(RgbColor.BLACK, width = 2.0)).classes = listOf("mark")
                }.id = "logo"
                link("https://example.org") {
                    text("Fly", x = 10.0, y = 90.0, fontSize = 14.0) { span(" high", bold = true) }
                }
                rect(0.0, 0.0, 50.0, 50.0).apply {
                    id = "card"
                    classes = listOf("warm")
                    blendMode = KiteBlendMode.Multiply
                    this["data-price"] = "12"
                }
            }
            .build()

        val editor = SvgDocument.open(svg).edit()
        editor.selectFirst("#logo > path.mark")?.setFill(SvgPaint.of(RgbColor(0.0, 0.5, 0.5)))
        editor.byTag("text").forEach { it.setStyle("font-family", "Georgia, serif") }
        editor.byId("card")?.let(editor::remove)
        editor.append { text("Final", x = 10.0, y = 20.0, fontSize = 12.0) }
        editor.merge(SvgDocument.open(logo), x = 150.0, y = 5.0, width = 40.0)
        editor.byTag("circle").single().setStyle("fill", "teal", inStyle = true)
        editor.metadata { creator = "Ann" }

        val changed = SvgDocument.open(editor.save(compress = true)).edit()
        assertEquals("#008080", changed.selectFirst("path.mark")!!["fill"])
        assertEquals(listOf("Fly high", "Final"), changed.byTag("text").map { it.text })
        assertEquals("Ann", changed.metadata().creator)
        assertTrue(changed.byId("card") == null && changed.byId("logo-1") != null)

        val forTheWeb = SvgDocument.open(changed.save()).pages[0].toSvg(SvgOptions(text = SvgTextMode.OutlinesWithText, unit = SvgUnit.Pixels, links = true))
        assertTrue("example.org" in forTheWeb.decodeToString())
    }
}
