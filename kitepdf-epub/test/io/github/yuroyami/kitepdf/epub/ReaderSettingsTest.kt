package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Reader settings are a cascade layer above author-important CSS.
 * One test per setting; all-default settings must change nothing.
 */
class ReaderSettingsTest {

    private val body =
        """<body><p style="font-family:monospace; color:#0000ff">Alpha beta gamma delta epsilon zeta eta theta</p></body>"""

    private fun open(settings: EpubSettings, bodyHtml: String = body): EpubDocument =
        EpubDocument.open(EpubFixtures.epub(bodyHtml), settings)

    private fun glyphCalls(doc: EpubDocument): List<RecordingCanvas.Call.Glyphs> {
        val canvas = RecordingCanvas()
        doc.pages[0].renderTo(canvas, KiteMatrix.IDENTITY)
        return canvas.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>()
    }

    @Test
    fun font_family_override_beats_author_css() {
        val default = glyphCalls(open(EpubSettings()))
        assertTrue(default.all { it.fontSpec.family == KiteFontFamily.Monospace }, "author monospace honoured by default")

        val forced = glyphCalls(open(EpubSettings(fontFamily = ReaderFontFamily.SERIF)))
        assertTrue(forced.isNotEmpty() && forced.all { it.fontSpec.family == KiteFontFamily.Serif },
            "reader SERIF must override the author's monospace")
    }

    @Test
    fun text_color_override_beats_author_color() {
        val default = glyphCalls(open(EpubSettings()))
        assertTrue(default.all { it.color.b > 0.9 && it.color.r < 0.1 }, "author blue honoured by default")

        val night = glyphCalls(open(EpubSettings(textColor = RgbColor(1.0, 1.0, 1.0))))
        assertTrue(night.isNotEmpty() && night.all { it.color.r > 0.99 && it.color.g > 0.99 && it.color.b > 0.99 },
            "reader white must override the author's blue")
    }

    @Test
    fun background_color_paints_under_everything() {
        val bg = RgbColor(0.1, 0.1, 0.2)
        val canvas = RecordingCanvas()
        open(EpubSettings(backgroundColor = bg)).pages[0].renderTo(canvas, KiteMatrix.IDENTITY)
        val paintCalls = canvas.calls.filter { it is RecordingCanvas.Call.Fill || it is RecordingCanvas.Call.Glyphs }
        val first = paintCalls.first() as RecordingCanvas.Call.Fill
        assertEquals(bg, first.color, "first paint is the reader background")

        // Default: no page-background fill precedes the text.
        val plain = RecordingCanvas()
        open(EpubSettings()).pages[0].renderTo(plain, KiteMatrix.IDENTITY)
        val fills = plain.calls.filterIsInstance<RecordingCanvas.Call.Fill>()
        assertTrue(fills.none { it.color == bg }, "no reader background by default")
    }

    @Test
    fun line_height_scale_multiplies_leading() {
        val two = "<body><p>one line here</p><p>second paragraph line</p></body>"
        fun firstBlockTop(doc: EpubDocument) = doc.pages[0].textContent().blocks.map { it.lines.first().bounds.top }
        val d1 = open(EpubSettings(), two)
        val d2 = open(EpubSettings(lineHeightScale = 2.0), two)
        val gap1 = firstBlockTop(d1)[1] - firstBlockTop(d1)[0]
        val gap2 = firstBlockTop(d2)[1] - firstBlockTop(d2)[0]
        assertTrue(gap2 > gap1 * 1.5, "doubling line height must visibly grow the block gap: $gap1 -> $gap2")
    }

    @Test
    fun justify_true_fills_lines_and_false_unjustifies() {
        val text = "<body><p>${"word ".repeat(60)}</p></body>"
        val contentWidth = 400.0 - 2 * 36.0 - 2 * 12.0 // page margins + UA body 1em margins

        val forced = open(EpubSettings(justify = true), text)
        val lines = forced.pages[0].textContent().blocks[0].lines
        assertTrue(lines.size > 2, "fixture wraps")
        for (line in lines.dropLast(1)) {
            assertTrue(abs(line.bounds.right - (36.0 + 12.0 + contentWidth)) <= 1.0,
                "justified line must reach the content edge: right=${line.bounds.right}")
        }

        val authored = """<body><p style="text-align:justify">${"word ".repeat(60)}</p></body>"""
        val unjust = open(EpubSettings(justify = false), authored)
        val ragged = unjust.pages[0].textContent().blocks[0].lines
        assertTrue(ragged.dropLast(1).any { abs(it.bounds.right - (36.0 + 12.0 + contentWidth)) > 1.0 },
            "justify=false must defeat the author's text-align:justify")
    }

    @Test
    fun justify_and_a_font_family_leave_centred_headings_and_code_alone() {
        // Readium CSS: the reader's body text settings reach body text only (#855).
        val chapter = "<body><h1 style=\"text-align:center\">T</h1><pre>a    b</pre><p>Body text</p></body>"
        fun titleStart(settings: EpubSettings) = glyphCalls(open(settings, chapter)).first { it.text == "T" }.textToDevice.e
        val centred = titleStart(EpubSettings())
        assertTrue(centred > 100.0, "the fixture centres the title: $centred")
        assertEquals(centred, titleStart(EpubSettings(justify = true)), 1e-6, "justify keeps the centred heading")
        assertEquals(centred, titleStart(EpubSettings(justify = false)), 1e-6)
        val serif = glyphCalls(open(EpubSettings(fontFamily = ReaderFontFamily.SERIF), chapter))
        assertTrue(serif.filter { "a" in it.text && "b" in it.text }.all { it.fontSpec.family == KiteFontFamily.Monospace }, "pre stays monospace")
        assertTrue(serif.first { "Body" in it.text }.fontSpec.family == KiteFontFamily.Serif, "body text takes the reader's family")
    }

    @Test
    fun what_is_inside_code_follows_the_code() {
        // Highlighted code wraps its words in spans, which the reader's family must not reach (#1232).
        for (tag in listOf("pre", "code", "kbd", "samp", "tt")) {
            val calls = glyphCalls(open(EpubSettings(fontFamily = ReaderFontFamily.SERIF), "<body><p>x</p><$tag>a<b>bold</b></$tag></body>"))
            assertEquals(KiteFontFamily.Monospace, calls.first { it.text == "bold" }.fontSpec.family, tag)
        }
    }

    @Test
    fun use_publisher_css_false_drops_author_rules_and_inline_styles() {
        val styled = """<body><p style="color:#ff0000; font-family:monospace">Styled text here</p></body>"""
        val default = glyphCalls(open(EpubSettings(), styled))
        assertTrue(default.all { it.color.r > 0.9 }, "inline red honoured by default")

        val stripped = glyphCalls(open(EpubSettings(usePublisherCss = false), styled))
        assertTrue(stripped.isNotEmpty() && stripped.all { it.color.r < 0.1 && it.color.g < 0.1 && it.color.b < 0.1 },
            "usePublisherCss=false leaves UA black text")
        assertTrue(stripped.all { it.fontSpec.family != KiteFontFamily.Monospace },
            "inline monospace dropped with publisher CSS")
    }

    @Test
    fun all_default_settings_change_nothing() {
        // The reader layer must be inert by default: identical draw stream for
        // an explicitly-constructed default settings object.
        val a = RecordingCanvas()
        open(EpubSettings()).pages[0].renderTo(a, KiteMatrix.IDENTITY)
        val b = RecordingCanvas()
        open(
            EpubSettings(
                fontFamily = null, lineHeightScale = 1.0, textColor = null,
                backgroundColor = null, justify = null, usePublisherCss = true,
            ),
        ).pages[0].renderTo(b, KiteMatrix.IDENTITY)
        assertEquals(a.calls.size, b.calls.size)
        assertEquals(
            a.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>(),
            b.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>(),
        )
    }

    @Test
    fun font_size_scales_the_fixed_sizes_of_the_book() {
        // A book that sets its text in pt or px must still grow with the reader's size (#1036).
        val fixed = """<body><h1 style="font-size:18pt">Head</h1><p style="font-size:12pt">Body text</p></body>"""
        fun sizeOf(settings: EpubSettings, text: String) = glyphCalls(open(settings, fixed)).first { it.text.startsWith(text) }.fontSize
        assertEquals(12.0, sizeOf(EpubSettings(), "Body"), 1e-9)
        assertEquals(24.0, sizeOf(EpubSettings(fontSize = 24.0), "Body"), 1e-9)
        assertEquals(36.0, sizeOf(EpubSettings(fontSize = 24.0), "Head"), 1e-9, "the heading keeps its ratio to the body")
    }

    @Test
    fun font_size_scales_a_fixed_line_height_with_the_text() {
        val words = (1..60).joinToString(" ") { "word$it" }
        val fixed = """<body><p style="font-size:12pt; line-height:14pt">$words</p></body>"""
        fun gap(settings: EpubSettings): Double {
            val lines = open(settings, fixed).pages[0].textContent().blocks.flatMap { it.lines }
            return lines[1].bounds.top - lines[0].bounds.top
        }
        assertEquals(14.0, gap(EpubSettings()), 0.5)
        assertEquals(28.0, gap(EpubSettings(fontSize = 24.0)), 0.5)
    }
}
