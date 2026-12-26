package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteLineEnd
import io.github.yuroyami.kitepdf.core.KiteTextLine
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.registerBundledHyphenation
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the layout makes of the characters of a word: its break points, its clusters, its language and its marks. */
class WordShapingTest {

    init {
        registerBundledHyphenation()
    }

    private fun open(body: String, font: ByteArray?, width: Double = 400.0, css: String = "", language: String? = null): EpubDocument {
        val face = if (font == null) "" else "@font-face{font-family:F;src:url(f.ttf)} body{font-family:F}"
        return EpubDocument.open(
            EpubFixtures.epub("<style>$face body,p{font-size:10pt;margin:0} $css</style>$body", listOfNotNull(font?.let { "OEBPS/f.ttf" to it }), language = language),
            EpubSettings(pageWidth = width + 20.0, pageHeight = 2000.0, margin = 10.0),
        )
    }

    private fun lines(doc: EpubDocument): List<KiteTextLine> = doc.pages.flatMap { p -> p.textContent().blocks.flatMap { it.lines } }
    /** The lines of [body] in a column [width] points wide of a fixed-layout page, where no word breaks only because it is too long. */
    private fun fixedLines(body: String, width: Double, css: String = ""): List<KiteTextLine> = lines(
        EpubDocument.open(
            PrePaginatedFixture.epub(
                """<html xmlns="http://www.w3.org/1999/xhtml"><head><meta name="viewport" content="width=600, height=800"/>
                <style>p{font-size:10pt;margin:0;width:${width}pt;overflow-wrap:normal} $css</style></head><body>$body</body></html>""",
            ),
            EpubSettings(),
        ),
    )

    private fun texts(doc: EpubDocument) = lines(doc).map { it.text }
    private fun copied(doc: EpubDocument) = doc.pages[0].textContent().let { it.copyText(0, it.plainText.length) }

    private fun runs(doc: EpubDocument) =
        RecordingCanvas().also { doc.pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>()
    private fun glyphs(doc: EpubDocument): List<TextGlyph> = runs(doc).flatMap { it.glyphs }

    /** The places of the drawn glyphs from the left end of the first, in font units, by glyph id. */
    private fun places(doc: EpubDocument): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Double>>()
        for (run in runs(doc)) {
            var pen = run.textToDevice.e
            for (g in run.glyphs) {
                out += g.gid to pen + g.xOffset * run.fontSize / 1000.0
                pen += g.advanceWidth * run.fontSize / 1000.0
            }
        }
        val left = runs(doc).minOf { it.textToDevice.e }
        return out.map { (gid, x) -> gid to kotlin.math.round((x - left) * 100.0).toInt() }
    }

    // ---- Break points in a word with a ligature (CSS Text 3, 5.4; #1113) ----

    @Test
    fun a_word_breaks_where_it_would_without_its_ligature() {
        val words = listOf(
            "scientific significantly officially classification differentiation beneficiary insufficiently confidential unaffiliated magnificently",
            "scien&#173;tif&#173;i&#173;cally of&#173;ficial off&#173;icial offi&#173;cial con&#173;flict conf&#173;lict sufficient",
        )
        var hyphens = 0
        for (text in words) for (width in 20..120 step 5) {
            val css = "p{hyphens:auto}"
            val joined = open("<p>$text</p>", ShapingFonts.ligatures, width.toDouble(), css, "en-US")
            val apart = open("<p>$text</p>", ShapingFonts.plain, width.toDouble(), css, "en-US")
            assertEquals(texts(apart), texts(joined), "$width")
            assertEquals(lines(apart).map { it.end }, lines(joined).map { it.end }, "$width")
            assertEquals(text.replace("&#173;", ""), copied(joined), "$width")
            hyphens += lines(joined).count { it.end == KiteLineEnd.HYPHEN }
        }
        assertTrue(hyphens > 50, "the words do break: $hyphens")
    }

    @Test
    fun a_break_inside_a_ligature_shapes_its_two_parts() {
        val font = ShapingFonts.ligatures
        // of-ficial at 6.5 letters of room for "official": f, then the ligature fi.
        val doc = open("<p>of&#173;ficial</p>", font, 32.5)
        assertEquals("of-", texts(doc).first())
        val whole = glyphs(open("<p>official</p>", font))
        assertEquals(6, whole.size, "o ffi c i a l")
        val broken = glyphs(doc)
        assertEquals(listOf("o", "f", "-", "fi", "c", "i", "a", "l"), broken.map { it.text })
        assertEquals(glyphs(open("<p>fi</p>", font)).single().gid, broken[3].gid)
        assertEquals("official", copied(doc))
    }

    // ---- The hyphens and dashes of the author (UAX #14; #1120) ----

    private val chain = "He was a well-known state-of-the-art, twenty-year-old, black-and-white photographer. She paused\u2014only for a moment\u2014then " +
        "said nothing\u2014nothing at all\u2014and left the never-ending conversation."

    @Test
    fun a_line_breaks_after_a_hyphen_and_around_a_dash() {
        val doc = open("<p>$chain</p>", null, 156.0, "p{font-size:12pt;hyphens:none;text-align:left}")
        val all = texts(doc)
        assertTrue(all.first().endsWith("state-of-"), "$all")
        assertEquals(KiteLineEnd.NONE, lines(doc).first().end)
        assertEquals(chain, copied(doc))
        // As narrow as it gets, every opportunity is taken. These are the parts that Chrome 1 pixel wide gives.
        fun parts(text: String) = fixedLines("<p>$text</p>", 1.0).map { it.text }
        assertEquals(listOf("state-", "of-", "the-", "art,"), parts("state-of-the-art,"))
        assertEquals(listOf("paused", "\u2014", "only", "\u2014", "then"), parts("paused\u2014only\u2014then"))
        assertEquals(listOf("a\u2013", "b"), parts("a\u2013b"))
        assertEquals(listOf("well-", "known.\u201D"), parts("well-known.\u201D"))
        assertEquals(listOf("a", "\u2014,"), parts("a\u2014,"))
        assertEquals(listOf("\u201Cshe\u201D\u2014", "he"), parts("\u201Cshe\u201D\u2014he"))
        assertEquals(listOf("well-", "known"), parts("well-<em>known</em>"))
    }

    @Test
    fun a_number_a_joined_hyphen_and_a_kept_line_stay_whole() {
        for (text in listOf("-5", "2010-2015", "a\u2011b", "-abc", "x-\u00A0y")) assertEquals(1, fixedLines("<p>$text</p>", 1.0).size, text)
        assertEquals(1, fixedLines("<p>state-of-the-art</p>", 30.0, "p{white-space:nowrap}").size)
        assertEquals(1, fixedLines("<p>state-of-the-art</p>", 30.0, "p{word-break:keep-all}").size)
    }

    @Test
    fun a_word_of_ten_thousand_hyphens_is_laid_out() {
        val doc = open("<p>" + "a-".repeat(10_000) + "a</p>", null, 180.0)
        assertEquals("a-".repeat(10_000) + "a", doc.pages.joinToString("") { page -> page.textContent().let { it.copyText(0, it.plainText.length) } })
    }

    @Test
    fun a_hyphen_is_drawn_once_where_the_author_wrote_it() {
        val doc = open("<p>well-known</p>", ShapingFonts.plain, 30.0)
        assertEquals(1, glyphs(doc).count { it.text == "-" })
        assertEquals("well-known", copied(doc))
    }

    // ---- Decomposed Korean and Japanese (UAX #29, GB6 to GB9; #1118) ----

    private val composed = listOf("\uD55C\uAD6D\uC5B4", "\u304C\u304E\u3050")
    private val decomposed = listOf("\u1112\u1161\u11AB\u1100\u116E\u11A8\u110B\u1165", "\u304B\u3099\u304D\u3099\u304F\u3099")

    @Test
    fun a_decomposed_character_is_the_composed_one() {
        for ((c, d) in composed.zip(decomposed)) for (font in listOf(ShapingFonts.wide, null)) for (mode in listOf("horizontal-tb", "vertical-rl")) {
            val css = "html{writing-mode:$mode}"
            for (width in listOf(400.0, 25.0)) {
                val a = open("<p>$c$c</p>", font, width, css)
                val b = open("<p>$d$d</p>", font, width, css)
                assertEquals(glyphs(a).map { it.gid to it.advanceWidth }, glyphs(b).map { it.gid to it.advanceWidth }, "$c $mode")
                assertEquals(runs(a).map { it.textToDevice }, runs(b).map { it.textToDevice }, "$c $mode")
                assertEquals(6, glyphs(b).size)
            }
        }
    }

    @Test
    fun a_mark_that_does_not_compose_stays_on_its_letter() {
        // か with the semi-voiced mark, as Ainu and phonetic texts write it, has no character of its own.
        val doc = open("<p>\u304B\u309A\u304B\u309A\u304B\u309A</p>", null, 25.0)
        assertEquals(listOf("\u304B\u309A\u304B\u309A", "\u304B\u309A"), texts(doc))
        assertEquals(3, glyphs(doc).size)
    }

    @Test
    fun an_ideograph_keeps_its_variation_selector() {
        val selected = "\u845B\uDB40\uDD00"
        val plain = glyphs(open("<p>\u845B</p>", ShapingFonts.wide)).single()
        val doc = open("<p>$selected\u845B</p>", ShapingFonts.wide)
        val drawn = glyphs(doc).filter { it.advanceWidth > 0.0 }
        assertEquals(2, drawn.size)
        assertTrue(drawn[0].gid != plain.gid && drawn[1].gid == plain.gid, "the pair has a form of its own")
        assertEquals("$selected\u845B", copied(doc))
    }

    // ---- The language of the text (OpenType, `locl`; #1127) ----

    @Test
    fun the_language_picks_the_letter_form() {
        val font = ShapingFonts.marks
        fun gid(language: String?) = KiteShaper.load(font).shape("\u0431", language = language).glyphs.single().gid
        val serbian = gid("sr")
        assertTrue(serbian != gid("ru"))
        assertEquals(gid("ru"), gid(null))
        assertEquals(serbian, gid("sr-Cyrl-RS"))
        val doc = open("<p lang='sr'>\u0431</p><p lang='ru'>\u0431</p><p>\u0431</p>", font)
        assertEquals(listOf(serbian, gid("ru"), gid("ru")), glyphs(doc).map { it.gid })
        assertEquals(560.0, glyphs(doc)[0].advanceWidth)
        // Turkish keeps its dotted i out of the ligature.
        assertEquals(1, glyphs(open("<p lang='en'>fi</p>", ShapingFonts.ligatures)).size)
        assertEquals(2, glyphs(open("<p lang='tr'>fi</p>", ShapingFonts.ligatures)).size)
    }

    // ---- Marks with an advance (#1128) ----

    @Test
    fun a_mark_with_an_advance_leaves_no_hole() {
        // The expected places are those of hb-shape. 1 is a, 2 is i, 3 the acute, 4 alef, 5 shin and 6 hiriq.
        assertEquals(listOf(1 to 0, 3 to 150, 2 to 500), places(open("<p>a\u0301i</p>", ShapingFonts.marks)))
        assertEquals(listOf(1 to 0, 3 to 500, 2 to 500), places(open("<p>a\u0301i</p>", ShapingFonts.loose)))
        val hebrew = "\u05E9\u05B4\u05D0"
        assertEquals(listOf(4 to 0, 6 to 800, 5 to 600), places(open("<p dir='rtl'>$hebrew</p>", ShapingFonts.marks)))
        // Nothing in this font attaches the point, which stays at the pen before its letter.
        assertEquals(listOf(4 to 0, 6 to 600, 5 to 600), places(open("<p dir='rtl'>$hebrew</p>", ShapingFonts.loose)))
        for (font in listOf(ShapingFonts.marks, ShapingFonts.loose)) for ((text, rtl) in listOf("a\u0301i" to false, hebrew to true)) {
            val shaped = KiteShaper.load(font).shape(text, rtl).glyphs.map { it.gid to kotlin.math.round(it.x).toInt() }
            assertEquals(places(open("<p dir='${if (rtl) "rtl" else "ltr"}'>$text</p>", font)), shaped)
        }
    }
}
