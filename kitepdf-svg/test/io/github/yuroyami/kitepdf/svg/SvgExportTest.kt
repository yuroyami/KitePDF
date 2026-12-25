package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.compression.KiteGzip
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A page saved as SVG (#1376). */
class SvgExportTest {

    private val page = SvgDocument.open(
        ("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"40\" height=\"20\"><rect width=\"40\" height=\"20\" fill=\"#ff0\"/>" +
            "<a href=\"https://example.org/?a=1&amp;b=2\"><text x=\"2\" y=\"12\" font-size=\"10\">Go on</text></a>" +
            "<a href=\"javascript:alert(1)\"><rect x=\"30\" width=\"5\" height=\"5\"/></a></svg>").encodeToByteArray(),
    ).pages.single()

    private fun saved(options: SvgOptions = SvgOptions()) = page.toSvg(options).decodeToString().also { assertEquals(emptyList(), KiteXml.wellFormednessErrors(it), it) }

    @Test
    fun the_options_say_what_is_written() {
        val plain = saved()
        assertTrue("width=\"30pt\" height=\"15pt\" viewBox=\"0 0 40 20\"" in plain, plain)
        assertTrue("<text" !in plain && "<a " !in plain, plain)
        assertTrue("width=\"40\" height=\"20\"" in saved(SvgOptions(unit = SvgUnit.Pixels)))
        val text = saved(SvgOptions(text = SvgTextMode.OutlinesWithText))
        assertTrue(">Go on</text>" in text && "<path id=" in text, text)
        val fonts = saved(SvgOptions(text = SvgTextMode.Text))
        assertTrue("@font-face" in fonts && ">Go on</text>" in fonts, fonts)
        assertContentEquals(page.toSvg(), KiteGzip.decode(page.toSvg(SvgOptions(compressed = true)), 1 shl 20))
        assertContentEquals(page.toSvg(), page.toSvg(), "the same page gives the same bytes")
    }

    /** The outline of a stroke is straight pieces, which a reader of the file can enlarge (#1412). */
    @Test
    fun a_curved_stroke_with_a_gradient_stays_round() {
        val source = "<svg xmlns='http://www.w3.org/2000/svg' width='100' height='100'><linearGradient id='g'><stop stop-color='red'/><stop offset='1' stop-color='blue'/></linearGradient>" +
            "<circle cx='50' cy='50' r='40' fill='none' stroke='url(#g)' stroke-width='4'/></svg>"
        val saved = SvgDocument.open(source.encodeToByteArray()).pages.single().toSvg().decodeToString()
        val path = Regex(" d=\"([^\"]+)\"").findAll(saved).maxBy { it.value.length }.groupValues[1]
        val points = Regex("-?[0-9]*\\.?[0-9]+").findAll(path).count() / 2
        assertTrue(points > 120, "$points points for both sides of the circle")
    }

    @Test
    fun a_link_to_a_file_beside_the_image_is_written_as_an_address() {
        fun link(to: String) = SvgDocument.open("<svg xmlns='http://www.w3.org/2000/svg' width='9' height='9'><a href='$to'><rect width='5' height='5'/></a></svg>".encodeToByteArray())
            .pages.single().toSvg(SvgOptions(links = true)).decodeToString().let { Regex("<a href=\"([^\"]*)\"").find(it)?.groupValues?.get(1) }
        assertEquals("My%20File%201.pdf", link(" My File 1.pdf "))
        assertEquals("a/b:c.html#d", link("a/b:c.html#d"))
        assertEquals(null, link("java&#9;script:alert(1)"))
    }

    @Test
    fun a_link_goes_along_when_it_is_safe() {
        val linked = saved(SvgOptions(links = true))
        assertTrue("href=\"https://example.org/?a=1&amp;b=2\"" in linked, linked)
        assertTrue("javascript" !in linked, linked)
        assertEquals(listOf<String?>("https://example.org/?a=1&b=2"), SvgDocument.open(linked.encodeToByteArray()).pages.single().hyperlinks.map { it.uri })
    }

    @Test
    fun options_that_make_no_sense_are_refused() {
        assertFailsWith<IllegalArgumentException> { SvgOptions(pixelsPerPoint = 0.0) }
        assertFailsWith<IllegalArgumentException> { SvgOptions(jpegQuality = 101) }
        assertFailsWith<IllegalArgumentException> { SvgCanvas(0.0, 5.0) }
    }

    @Test
    fun a_glyph_that_a_font_cannot_hold_is_a_path_beside_the_text() {
        fun square(size: Double) = KitePath.Builder().apply { rectangle(0.0, 0.0, size, size) }.build()
        val glyphs = listOf("a" to square(500.0), "b" to square(50_000.0)).map { (text, outline) -> TextGlyph(0, 1, 1, text, 600.0, outline, isWordSpace = false) }
        val spec = FontSpec(KiteFontFamily.Serif, bold = false, italic = false, name = "Huge")
        val svg = SvgCanvas(200.0, 100.0, SvgOptions(text = SvgTextMode.Text)).apply {
            drawGlyphs(glyphs, 1.0, 1000, true, spec, KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 90.0), RgbColor.BLACK, 1.0, KiteBlendMode.Normal)
        }.toByteArray().decodeToString()
        assertTrue(">ab</text>" in svg, svg)
        assertEquals(1, Regex("<path id=").findAll(svg).count(), "the letter that the font holds is only text: $svg")
        assertEquals(1, Regex("<use ").findAll(svg).count(), svg)
    }

    private fun blob(cx: Double, cy: Double, r: Double, turn: Double): KitePath = KitePath.Builder().apply {
        for (i in 0 until 7) (turn + i * 0.8976).let { a -> if (i == 0) moveTo(cx + r * cos(a), cy + r * sin(a)) else lineTo(cx + r * cos(a), cy + r * sin(a)) }
        close()
    }.build()

    private fun differ(draw: KiteCanvas.() -> Unit) {
        // Clips past the twenty-eighth are their boxes in the list of what was drawn, so that is what the file has to show.
        val list = KiteDisplayList(KiteRectangle(0.0, 0.0, 200.0, 200.0), 3.0).apply(draw)
        val direct = KiteRasterCanvas(200, 200).also { list.drawOn(it) }.toRaster().pixels
        val svg = SvgCanvas(200.0, 200.0, SvgOptions(unit = SvgUnit.Pixels)).apply(draw).toByteArray()
        val canvas = KiteRasterCanvas(200, 200)
        SvgDocument.open(svg).pages.single().let { it.renderTo(canvas, it.displayToDeviceBase()) }
        val again = canvas.toRaster().pixels
        assertTrue(direct.count { it ushr 24 != 0 } > 1000, "the drawing is empty")
        val far = direct.indices.count { i -> listOf(0, 8, 16, 24).any { abs((direct[i] ushr it and 0xFF) - (again[i] ushr it and 0xFF)) > 24 } }
        assertTrue(far < 200, "$far pixels differ")
    }

    /** A reader stops at some depth, KitePDF 32 elements below the root, and a drawing past it would be lost without a word. */
    @Test
    fun a_page_of_hundreds_of_nested_clips_comes_back() = differ {
        for (i in 0 until 300) {
            // Every third clip is the one before it again.
            pushClip(blob(100.0 + (i - i % 3) * 0.02, 100.0, 95.0 - (i - i % 3) * 0.15, (i - i % 3) * 0.31), KiteMatrix.IDENTITY, evenOdd = i % 2 == 0)
            if (i % 50 == 0) fillPath(blob(100.0, 100.0, 99.0, 0.0), KiteMatrix.IDENTITY, RgbColor(i / 300.0, 0.4, 1 - i / 300.0), evenOdd = false, alpha = 0.7)
        }
        fillPath(KitePath.Builder().apply { rectangle(0.0, 0.0, 100.0, 200.0) }.build(), KiteMatrix.IDENTITY, RgbColor(0.0, 0.6, 0.0), evenOdd = false)
        repeat(300) { popClip() }
        fillPath(KitePath.Builder().apply { rectangle(0.0, 0.0, 12.0, 12.0) }.build(), KiteMatrix.IDENTITY, RgbColor(0.6, 0.0, 0.0), evenOdd = false)
    }

    @Test
    fun a_mask_and_a_group_inside_nested_clips_come_back() = differ {
        val all = KiteRectangle(0.0, 0.0, 200.0, 200.0)
        for (i in 0 until 20) pushClip(blob(100.0, 100.0, 98.0 - i * 0.5, i * 0.4), KiteMatrix.IDENTITY, evenOdd = false)
        applySoftMask(SoftMask.Kind.Alpha, all, KiteMatrix.IDENTITY, render = {
            beginTransparencyGroup(all, KiteMatrix.IDENTITY, isolated = true, knockout = false, alpha = 0.6)
            fillPath(blob(80.0, 100.0, 60.0, 0.0), KiteMatrix.IDENTITY, RgbColor(1.0, 0.0, 0.0), evenOdd = false)
            fillPath(blob(120.0, 100.0, 60.0, 1.0), KiteMatrix.IDENTITY, RgbColor(0.0, 0.0, 1.0), evenOdd = false)
            endTransparencyGroup()
        }) { it.fillPath(blob(100.0, 90.0, 50.0, 0.5), KiteMatrix.IDENTITY, RgbColor.BLACK, evenOdd = false, alpha = 0.8) }
        repeat(20) { popClip() }
    }
}
