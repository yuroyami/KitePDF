package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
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
            EpubFixtures.epub("<style>$face p{font-size:10pt;margin:0} $css</style>$body", listOfNotNull(font?.let { "OEBPS/f.ttf" to it }), language = language),
            EpubSettings(pageWidth = width + 20.0, pageHeight = 2000.0, margin = 10.0),
        )
    }

    private fun lines(doc: EpubDocument): List<KiteTextLine> = doc.pages.flatMap { p -> p.textContent().blocks.flatMap { it.lines } }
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
