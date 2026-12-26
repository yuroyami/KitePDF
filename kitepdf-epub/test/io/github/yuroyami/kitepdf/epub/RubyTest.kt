package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `<ruby>` support. Step 1: the reading (`<rt>`) is never spliced inline
 * into the base text and `<rp>` fallback punctuation never renders. Step 2:
 * the reading paints as its own overlay run at half size, centered above the
 * base, the line grows by the reading's ascent, and a reading wider than its
 * base pads the base's envelope symmetrically.
 */
class RubyTest {

    private fun glyphCalls(body: String): List<RecordingCanvas.Call.Glyphs> {
        val doc = EpubDocument.open(EpubFixtures.epub(body))
        return doc.pages.flatMap { page ->
            RecordingCanvas().also { page.renderTo(it, KiteMatrix.IDENTITY) }.calls
                .filterIsInstance<RecordingCanvas.Call.Glyphs>()
        }
    }

    /* ── step 1: no text corruption ──────────────────────────────────────── */

    @Test
    fun ruby_reading_is_not_spliced_into_the_base_text() {
        val runs = glyphCalls("<body><p>その<ruby>漢字<rt>かんじ</rt></ruby>です</p></body>")
        val all = runs.joinToString("") { it.text }
        assertTrue("漢字" in all, "the ruby base must render")
        assertTrue("その" in all && "です" in all, "surrounding text must render")
        assertTrue(
            runs.none { "漢字かんじ" in it.text || "かんじです" in it.text },
            "the reading must never run together with the base text",
        )
    }

    @Test
    fun ruby_fallback_parentheses_are_dropped() {
        val runs = glyphCalls("<body><p><ruby>漢<rp>(</rp><rt>かん</rt><rp>)</rp></ruby>字</p></body>")
        val all = runs.joinToString("") { it.text }
        assertTrue("漢" in all && "字" in all)
        assertFalse("(" in all || ")" in all, "<rp> fallback punctuation must not render")
    }

    /* ── step 2: the reading paints above the base ───────────────────────── */

    @Test
    fun reading_renders_as_separate_overlay_run() {
        val runs = glyphCalls("<body><p>その<ruby>漢字<rt>かんじ</rt></ruby>です</p></body>")
        assertTrue(runs.any { it.text == "かんじ" }, "the reading renders as its own run")
    }

    @Test
    fun reading_sits_above_the_base_at_half_size() {
        // Default settings: fontSize 12pt, margin 36pt, generic (system) metrics.
        val runs = glyphCalls("<body><p><ruby>漢字<rt>かんじ</rt></ruby></p></body>")
        val base = runs.first { "漢" in it.text }
        val ruby = runs.first { it.text == "かんじ" }
        assertEquals(6.0, ruby.fontSize, 1e-9, "reading is 0.5em of the 12pt base")
        // renderTo was driven with an identity device CTM, so f is the y-up page
        // coordinate: the overlay's baseline sits base-ascent (0.8 x 12 = 9.6pt)
        // ABOVE the base baseline.
        assertEquals(9.6, ruby.textToDevice.f - base.textToDevice.f, 1e-6, "reading baseline raise")
        // Centered: the two runs share a horizontal midpoint.
        val baseW = base.glyphs.sumOf { it.advanceWidth } * 12.0 / 1000.0
        val rubyW = ruby.glyphs.sumOf { it.advanceWidth } * 6.0 / 1000.0
        assertEquals(
            base.textToDevice.e + baseW / 2, ruby.textToDevice.e + rubyW / 2, 1e-6,
            "reading centered over its base",
        )
    }

    @Test
    fun line_with_ruby_grows_by_the_reading_ascent() {
        // The reading needs its ascent (0.5 x 12 x 0.8 = 4.8pt) over the base. The line of 16.8pt
        // has 2.4pt of leading there (CSS Ruby 1, 3.4; #1383), so it grows by the other 2.4pt and
        // the SECOND line sits that much lower than in the ruby-free document.
        // (Baseline-to-baseline distance alone can't show it: the ruby line's
        // ascent grows by the same amount, cancelling out in that difference.)
        fun line2Baseline(body: String): Double {
            val runs = glyphCalls(body)
            return runs.first { "い" in it.text }.textToDevice.f // identity CTM: y-up
        }
        val plain = line2Baseline("<body><p>あ<br/>い</p></body>")
        val ruby = line2Baseline("<body><p><ruby>あ<rt>x</rt></ruby><br/>い</p></body>")
        assertEquals(2.4, plain - ruby, 1e-6, "line 2 drops by what the leading has no room for")
    }

    @Test
    fun wide_reading_pads_the_base_envelope_symmetrically() {
        // Base 漢 is one 12pt-wide CJK cell; the 4-kana reading at 6pt is 24pt
        // wide, so the base envelope pads to 24pt and the next char starts there.
        val runs = glyphCalls("<body><p><ruby>漢<rt>かんじゃ</rt></ruby>あ</p></body>")
        // Content origin: 36pt page margin + the UA sheet's body{margin:1em} = 12pt.
        val origin = 36.0 + 12.0
        val ruby = runs.first { it.text == "かんじゃ" }
        val next = runs.first { it.text == "あ" }
        val rubyW = ruby.glyphs.sumOf { it.advanceWidth } * 6.0 / 1000.0
        assertTrue(rubyW > 12.0, "precondition: reading wider than its base")
        assertEquals(origin + rubyW, next.textToDevice.e, 0.01, "next char starts after the padded envelope")
        // Base is centered inside the padded envelope.
        val base = runs.first { it.text == "漢" }
        val baseW = base.glyphs.sumOf { it.advanceWidth } * 12.0 / 1000.0
        assertEquals(origin + rubyW / 2, base.textToDevice.e + baseW / 2, 0.01, "base centered in envelope")
    }

    @Test
    fun ruby_base_never_splits_across_lines() {
        // A ruby base of several CJK chars must stay one token even at a width
        // where plain CJK would break per character: the whole base wraps to
        // line 2 instead of splitting.
        val runs = glyphCalls(
            "<body><p>あああ<ruby>漢字熟語<rt>かんじじゅくご</rt></ruby></p></body>",
        )
        val baseRun = runs.first { "漢" in it.text }
        assertTrue("漢字熟語" in baseRun.text, "the ruby base stays one unbroken run")
    }

    /* ── readings that a style switches off (#1388) ──────────────────────── */

    @Test
    fun a_reading_without_a_box_is_gone() {
        fun texts(body: String) = glyphCalls("<body><p>$body</p></body>").map { it.text }
        val plain = glyphCalls("<body><p>漢字</p><p>次</p></body>")
        val off = glyphCalls("<head><style>rt{display:none}</style></head><body><p><ruby>漢字<rt>かんじかんじ</rt></ruby></p><p>次</p></body>")
        assertEquals(plain.map { it.text }, off.map { it.text })
        assertEquals(plain.map { it.textToDevice.f }, off.map { it.textToDevice.f }, "the line keeps the height of one without ruby")
        assertEquals(listOf("漢", "字", "じ"), texts("<ruby>漢<rt style='display:none'>かん</rt>字<rt>じ</rt></ruby>").flatMap { it.map(Char::toString) }.sortedBy { "漢字じ".indexOf(it) })
        assertTrue("かじ" in texts("<ruby>漢字<rt>か<span style='display:none'>ん</span>じ</rt></ruby>"))
    }

    @Test
    fun a_hidden_part_of_a_reading_keeps_its_room() {
        val all = glyphCalls("<body><p><ruby>漢字<rt>かんじ</rt></ruby></p></body>").first { "か" in it.text }
        val part = glyphCalls("<body><p><ruby>漢字<rt>か<span style='visibility:hidden'>ん</span>じ</rt></ruby></p></body>")
        assertEquals(listOf("か", "じ"), part.map { it.text }.filter { it in "かんじ" })
        assertEquals(all.textToDevice.e, part.first { it.text == "か" }.textToDevice.e, 1e-6)
        assertEquals(all.textToDevice.e + 2 * 6.0, part.first { it.text == "じ" }.textToDevice.e, 1e-6)
        val two = glyphCalls("<body><p><ruby>漢<rt style='visibility:hidden'>か</rt>字<rt>じ</rt></ruby></p></body>").map { it.text }
        assertTrue("じ" in two && "か" !in two)
    }

    /* ── the leading (#1383) ─────────────────────────────────────────────── */

    /** The advance of each line of a paragraph of three lines, the second with ruby or with marks on it. */
    private fun pitches(mode: String, lineHeight: String, middle: String): List<Double> {
        val doc = EpubDocument.open(EpubFixtures.epub("<style>html{writing-mode:$mode}p{line-height:$lineHeight}</style><p>あ<br/>$middle<br/>う</p>"))
        val at = doc.pages[0].textContent().blocks.flatMap { it.lines }.map { it.bounds }
            .map { if (mode == "horizontal-tb") it.bottom else if (mode == "vertical-rl") 1000 - it.right else it.left }
        return at.zipWithNext { a, b -> b - a } + if (mode == "vertical-lr") listOf(0.0) else emptyList()
    }

    @Test
    fun a_reading_takes_the_leading_first() {
        for (mode in listOf("horizontal-tb", "vertical-rl", "vertical-lr")) for ((lineHeight, middle) in listOf(
            "1.8" to "<ruby>漢字<rt>かんじ</rt></ruby>", "2" to "<span style='text-emphasis:dot'>漢字</span>",
        )) {
            val plain = pitches(mode, lineHeight, "漢字")
            val annotated = pitches(mode, lineHeight, middle)
            for ((a, b) in plain.zip(annotated)) assertEquals(a, b, 1e-6, "$mode $middle")
            // With no leading the line still grows, by the whole height of the reading.
            val tight = pitches(mode, "1", middle).sum() - pitches(mode, "1", "漢字").sum()
            assertTrue(tight in 4.8 - 1e-6..6.5, "$mode $middle: grows by $tight")
        }
    }

    @Test
    fun a_reading_never_covers_the_line_before_it() {
        for (lineHeight in listOf("0.8", "1", "1.2", "1.8")) {
            val runs = glyphCalls("<body><p style='line-height:$lineHeight'>あ<br/><ruby>漢<rt>か</rt></ruby></p></body>")
            val before = runs.first { it.text == "あ" }.textToDevice.f
            val reading = runs.first { it.text == "か" }.textToDevice.f
            // The descent of the line before, 0.2 em, and the ascent of the reading, 0.8 of its 6 points.
            val gap = before - 12.0 * 0.2 - (reading + 4.8)
            assertTrue(gap >= -1e-6 || lineHeight == "0.8" && gap >= -1.2 - 1e-6, "$lineHeight: $gap")
        }
    }
}
