package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.svg.SvgDocument
import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals

/** What Java2D reads in another way than a page means it: the point after a close, and a dash phase below 0. */
class AwtSubpathTest {

    private fun draw(paint: (KiteCanvas) -> Unit): BufferedImage {
        val image = BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = Color.WHITE
        g.fillRect(0, 0, 100, 100)
        paint(AwtCanvas(g))
        g.dispose()
        return image
    }

    private fun draw(page: KitePage): BufferedImage = draw { page.renderTo(it, KiteMatrix.IDENTITY) }

    private fun svg(body: String): BufferedImage =
        draw(SvgDocument.open("""<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100">$body</svg>""".encodeToByteArray()).pages.single())

    private fun assertPixel(rgb: Int, image: BufferedImage, x: Int, y: Int, what: String = "") =
        assertEquals(rgb.toString(16), (image.getRGB(x, y) and 0xFFFFFF).toString(16), "$what ($x, $y)")

    /** A segment after a close starts where the closed subpath started (ISO 32000-1, 8.5.2.1; SVG 2, 9.3.4; #1355). */
    @Test
    fun a_segment_after_a_close_starts_at_the_closed_subpath() {
        val fromSvg = svg("""<rect width="20" height="20" fill="red"/><path d="M60 60zl20 0v20h-20z"/>""")
        val content = "1 0 0 rg 0 0 20 20 re f 0 g 60 60 m h 80 60 l 80 80 l 60 80 l h f"
        val pdf = "%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n" +
            "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 100 100] >>\nendobj\n" +
            "3 0 obj\n<< /Type /Page /Parent 2 0 R /Resources << >> /Contents 4 0 R >>\nendobj\n" +
            "4 0 obj\n<< /Length ${content.length} >>\nstream\n$content\nendstream\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF"
        // Without the turn of the page, so both pictures have the same places.
        val fromPdf = draw(PdfDocument.open(pdf.encodeToByteArray()).pages.single())
        for ((name, image) in listOf("svg" to fromSvg, "pdf" to fromPdf)) {
            assertPixel(0, image, 70, 70, name)
            assertPixel(0xFFFFFF, image, 40, 40, name)
            assertPixel(0xFFFFFF, image, 60, 40, name)
        }
    }

    @Test
    fun a_path_that_starts_without_a_point_leaves_the_page() {
        for (path in listOf("90 10 l 50 90 l 10 10 l f", "h f", "h S", "h W n", "s", "b", "h W* f", "1 2 3 4 v b*")) {
            val content = "0 0 1 rg 60 60 30 30 re f 1 0 0 rg $path"
            val pdf = "%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n" +
                "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 100 100] >>\nendobj\n" +
                "3 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 4 0 R >>\nendobj\n" +
                "4 0 obj\n<< /Length ${content.length} >>\nstream\n$content\nendstream\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF"
            val image = AwtPdfRasterizer.renderToImage(PdfDocument.open(pdf.encodeToByteArray()).pages.single(), 1.0)
            val colours = image.getRGB(0, 0, 100, 100, null, 0, 100).toList().groupingBy { it and 0xFFFFFF }.eachCount()
            assertEquals(mapOf(0xFFFFFF to 9100, 0x0000FF to 900), colours, path)
        }
    }

    @Test
    fun a_clip_after_a_close_starts_at_the_closed_subpath() {
        val square = KitePath.Builder().apply {
            moveTo(60.0, 60.0); close(); lineTo(80.0, 60.0); lineTo(80.0, 80.0); lineTo(60.0, 80.0); close()
        }.build()
        val all = KitePath.Builder().apply { rectangle(0.0, 0.0, 100.0, 100.0) }.build()
        val image = draw {
            it.fillPath(KitePath.Builder().apply { rectangle(0.0, 0.0, 20.0, 20.0) }.build(), KiteMatrix.IDENTITY, RgbColor.WHITE, false)
            it.pushClip(square, KiteMatrix.IDENTITY, false)
            it.fillPath(all, KiteMatrix.IDENTITY, RgbColor.BLACK, false)
            it.popClip()
        }
        assertPixel(0, image, 70, 70)
        assertPixel(0xFFFFFF, image, 40, 40)
        assertPixel(0xFFFFFF, image, 10, 10)
    }

    /** A negative phase is the same place whole periods later (SVG 2, 13.5.6; #1333). */
    @Test
    fun a_negative_dash_phase_is_the_same_as_periods_later() {
        val line = KitePath.Builder().apply { moveTo(5.0, 40.0); lineTo(95.0, 40.0) }.build()
        fun row(dashes: List<Double>, phase: Double): List<Int> {
            val image = draw { it.strokePath(line, KiteMatrix.IDENTITY, RgbColor.BLACK, 6.0, dashArray = dashes, dashPhase = phase) }
            return (0 until 100).map { image.getRGB(it, 40) and 0xFFFFFF }
        }
        val two = listOf(10.0, 5.0)
        assertEquals(row(two, 5.0), row(two, -10.0))
        assertEquals(row(two, 5.0), row(two, 20.0))
        assertEquals(0xFFFFFF, row(two, -5.0)[7], "a gap first")
        assertEquals(0, row(two, -5.0)[12])
        // Three entries repeat after twice their sum.
        val three = listOf(10.0, 5.0, 3.0)
        assertEquals(row(three, 26.0), row(three, -10.0))
        assertEquals(row(three, 26.0), row(three, 62.0))
    }

    @Test
    fun the_slices_of_a_dashed_donut_follow_each_other() {
        val image = svg(
            """<g fill="none" stroke-width="20"><circle cx="50" cy="50" r="31.831" stroke="#e00" stroke-dasharray="80 120"/>""" +
                """<circle cx="50" cy="50" r="31.831" stroke="#0a0" stroke-dasharray="60 140" stroke-dashoffset="-80"/>""" +
                """<circle cx="50" cy="50" r="31.831" stroke="#00e" stroke-dasharray="60 140" stroke-dashoffset="-140"/></g>""",
        )
        assertPixel(0xEE0000, image, 80, 54)
        assertPixel(0x00AA00, image, 18, 50)
        assertPixel(0x0000EE, image, 50, 18)
    }

    /** A curve that leads far off the surface costs no more than one on it. */
    @Test
    fun a_curve_to_a_far_point_is_drawn_in_time() {
        fun path(x: Double, y: Double) = KitePath.Builder().apply { moveTo(10.0, 10.0); curveTo(38.0, 37.0, x, y, 40.0, 70.0) }.build()
        val black = RgbColor(0.0, 0.0, 0.0)
        val ways = mapOf<String, (KiteCanvas, KitePath) -> Unit>(
            "fill" to { c, p -> c.fillPath(p, KiteMatrix.IDENTITY, black, false) },
            "stroke" to { c, p -> c.strokePath(p, KiteMatrix.IDENTITY, black, 2.0) },
            "dashes" to { c, p -> c.strokePath(p, KiteMatrix.IDENTITY, black, 2.0, dashArray = listOf(5.0, 3.0)) },
            "clip" to { c, p ->
                c.pushClip(p, KiteMatrix.IDENTITY, false)
                c.fillPath(KitePath.Builder().apply { moveTo(0.0, 0.0); lineTo(100.0, 0.0); lineTo(100.0, 100.0); lineTo(0.0, 100.0); close() }.build(), KiteMatrix.IDENTITY, black, false)
                c.popClip()
            },
        )
        for ((way, paint) in ways) {
            draw { paint(it, path(1e6, 40.0)) }
            for (power in 6..19) for (sign in listOf(1.0, -1.0)) for (diagonal in listOf(false, true)) {
                val x = sign * Math.pow(10.0, power.toDouble())
                val start = System.nanoTime()
                val image = draw { paint(it, path(x, if (diagonal) x else 40.0)) }
                val took = (System.nanoTime() - start) / 1_000_000
                kotlin.test.assertTrue(took < 1_000, "$way with $x took $took ms")
                // The part on the surface looks the same however far the curve goes: it leaves at the right near y = 25.
                if (sign > 0 && !diagonal && way != "dashes") {
                    val ink = (0 until 100).count { image.getRGB(90, it) and 0xFFFFFF != 0xFFFFFF }
                    kotlin.test.assertTrue(ink in 1..98, "$way with $x has $ink rows of ink at x = 90")
                }
            }
        }
    }
}
