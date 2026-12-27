package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.font.OpenTypeGsub
import io.github.yuroyami.kitepdf.core.font.OpenTypePositioning
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.epub.HarfBuzzOracle.fontsDir
import io.github.yuroyami.kitepdf.epub.HarfBuzzOracle.hbShape
import io.github.yuroyami.kitepdf.epub.HarfBuzzOracle.loadFace
import io.github.yuroyami.kitepdf.epub.HarfBuzzOracle.positioned
import java.io.File
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Glyph positions against `hb-shape`: pairs under `dist` (#1123), pairs past marks (#1125), pairs
 * that a contextual rule calls (#1117), right-to-left pairs (#1131) and marks with an advance
 * (#1128). An oracle of glyph ids sees none of them.
 */
class PositionOracleTest {

    private fun font(name: String): File = File(fontsDir().orOracle("The Noto fonts of mupdf-master/resources"), name).takeIf { it.exists() }.orOracle(name)

    /** Where each glyph of a word stands from its left end, in font units: x, y and the width of the word last. */
    private fun harfbuzz(run: List<HarfBuzzOracle.Positioned>): List<Pair<Int, Int>> {
        var pen = 0
        return run.map { g -> (pen + g.dx to g.dy).also { pen += g.advance } } + (pen to 0)
    }

    /** The words of the issues, laid out in a paragraph each. */
    @Test
    fun the_layout_puts_the_glyphs_where_harfbuzz_does() {
        val tool = hbShape().orOracle("hb-shape")
        val cases = listOf(
            "NotoSerifMalayalam-Regular.otf" to listOf("\u0D15\u0D4D\u0D30", "\u0D2A\u0D4D\u0D2F\u0D42"),
            "NotoSerifSinhala-Regular.otf" to listOf("\u0DBD\u0D82\u0D9A\u0DCF\u0DC0"),
            "NotoSerifTelugu-Regular.otf" to listOf("\u0C27\u0C30\u0C4D\u0C2E\u0C02"),
            "NotoSansTaiTham-Regular.otf" to listOf("\u1A3E\u1A71"),
            "NotoSerifHebrew-Regular.otf" to listOf("\u05D0\u05D5\u05EA", "\u05D0\u05D5\u05B9\u05EA", "\u05E7\u05D5\u05DC", "\u05D9\u05E8\u05D5\u05BC\u05E9\u05C1\u05B8\u05DC\u05B7\u05B4\u05DD"),
            "NotoSerifArmenian-Regular.otf" to listOf("\u0566\u057B"),
            "NotoSansSundanese-Regular.otf" to listOf("\u1B83\u1BA4\u1B98", "\u1B9E\u1BA5\u1B94\u1BAA"),
            // The last mark splits into two parts, and the first stands under the mark before it (#1474).
            "NotoSerifTibetan-Regular.otf" to listOf("\u0F43\u0F92\u0F77", "\u0F40\u0F92\u0F77", "\u0F43\u0F77"),
            "NotoSerif-Regular.otf" to listOf("AVATAR", "Te\u0301", "e\u0302\u0301Y."),
        )
        for ((name, words) in cases) {
            val file = font(name)
            val upem = loadFace(file).unitsPerEm
            val rtl = HarfBuzzOracle.isRightToLeft(words[0])
            val theirs = positioned(tool, file, words)
            for ((i, word) in words.withIndex()) {
                val doc = EpubDocument.open(
                    EpubFixtures.epub(
                        "<style>@font-face{font-family:F;src:url(f.otf)} p{font-family:F;font-size:20pt}</style><p dir='${if (rtl) "rtl" else "ltr"}'>$word</p>",
                        listOf("OEBPS/f.otf" to file.readBytes()),
                    ),
                )
                val run = RecordingCanvas().also { doc.pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().single()
                assertEquals(theirs[i].map { it.gid }, run.glyphs.map { it.gid }, "$name $word")
                var pen = 0.0
                val ours = run.glyphs.map { g -> (pen + g.xOffset to g.yOffset).also { pen += g.advanceWidth * upem / 1000.0 } } + (pen to 0.0)
                for ((a, b) in ours.zip(harfbuzz(theirs[i]))) {
                    // An advance is drawn in whole thousandths of an em.
                    assertTrue(abs(a.first - b.first) < 1.0 + run.glyphs.size * upem / 1000.0 && abs(a.second - b.second) < 1.0, "$name $word: $ours, HarfBuzz ${harfbuzz(theirs[i])}")
                }
            }
        }
    }

    /** The places KitePDF gives the glyphs of [word], from the left, with the glyph ids. */
    private fun places(face: EmbeddedFace, word: String): Pair<List<Int>, List<Pair<Int, Int>>> {
        val gsub = face.gsub ?: OpenTypeGsub.EMPTY
        val cps = word.codePoints().toArray()
        val script = TextShaper.script(cps, gsub)
        val rtl = TextShaper.isRightToLeft(script)
        val forms = if (ArabicJoining.hasArabic(cps)) ArabicJoining.forms(cps) else null
        val glyphs = TextShaper.shape(face, gsub, script, cps, IntArray(cps.size) { face.gidFor(cps[it]) }, forms, optionalLigatures = true)
        val run = glyphs.map { g ->
            val hidden = g.shaperData and TextShaper.INVISIBLE != 0
            OpenTypePositioning.Glyph(g.gid, if (hidden) 0 else face.advanceRaw(g.gid), g.isMark && g.components == 1, g.components, g.component, hidden)
        }
        val p = face.positioning.position(run, rtl, face.positioning.plan(script, null), TextShaper.markAdvance(script, gsub))
        val order = if (rtl) run.indices.reversed() else run.indices
        var pen = 0
        return order.map { run[it].gid } to order.map { (pen + p.xOffset[it] to p.yOffset[it]).also { _ -> pen += p.xAdvance[it] } } + (pen to 0)
    }

    /** Random words of the letters and marks of a script, in every Noto font with pairs, contextual rules or marks for it. */
    @Test
    fun random_words_take_the_places_harfbuzz_gives() {
        val tool = hbShape().orOracle("hb-shape")
        val sets = listOf(
            "NotoSerif" to (0x41..0x5A) + (0x61..0x7A) + (0x300..0x304) + 0x323, "NotoSans" to (0x391..0x3C9) + (0x300..0x301) + 0x308,
            "NotoSerif" to (0x410..0x44F) + (0x300..0x301), "NotoSerifArmenian" to (0x531..0x556) + (0x561..0x586), "NotoSerifGeorgian" to (0x10D0..0x10FA).toList(),
            "NotoSerifHebrew" to (0x5D0..0x5EA) + (0x5B0..0x5BC) + 0x5C1, "NotoNaskhArabic" to (0x620..0x64A) + (0x64B..0x652),
            "NotoSansSyriac" to (0x710..0x72C) + (0x730..0x740), "NotoSansThaana" to (0x780..0x7B1).toList(), "NotoSerifThai" to (0xE01..0xE2E) + (0xE34..0xE3A) + (0xE47..0xE4E),
            "NotoSerifLao" to (0xE81..0xEAE) + (0xEB4..0xEBC) + (0xEC8..0xECD), "NotoSerifDevanagari" to (0x915..0x939) + (0x93E..0x94D),
            "NotoSerifBengali" to (0x995..0x9B9) + (0x9BE..0x9CD), "NotoSerifGujarati" to (0xA95..0xAB9) + (0xABE..0xACD), "NotoSerifTamil" to (0xB95..0xBB9) + (0xBBE..0xBCD),
            "NotoSerifTelugu" to (0xC15..0xC39) + (0xC3E..0xC4D), "NotoSerifKannada" to (0xC95..0xCB9) + (0xCBE..0xCCD), "NotoSerifMalayalam" to (0xD15..0xD39) + (0xD3E..0xD4D),
            "NotoSerifSinhala" to (0xD9A..0xDC6) + (0xDCA..0xDDF), "NotoSerifKhmer" to (0x1780..0x17A2) + (0x17B6..0x17D2), "NotoSerifMyanmar" to (0x1000..0x1020) + (0x102B..0x103E),
            "NotoSansTaiTham" to (0x1A20..0x1A4C) + (0x1A55..0x1A75), "NotoSansSundanese" to (0x1B80..0x1BAD).toList(), "NotoSansKharoshthi" to (0x10A10..0x10A35) + (0x10A01..0x10A0F),
            "NotoSansElymaic" to (0x10FE0..0x10FF6).toList(), "NotoSansOldSogdian" to (0x10F00..0x10F27).toList(), "NotoSerifAhom" to (0x11700..0x1171A) + (0x1171D..0x1172B),
            "NotoSansSaurashtra" to (0xA882..0xA8B3) + (0xA8B4..0xA8C4), "NotoSansJavanese" to (0xA98F..0xA9B2) + (0xA9B3..0xA9C0), "NotoSansBalinese" to (0x1B13..0x1B33) + (0x1B34..0x1B44),
            "NotoSerifTibetan" to (0xF40..0xF6C) + (0xF71..0xF84) + (0xF90..0xFBC),
        )
        val failures = ArrayList<String>()
        var total = 0
        var compared = 0
        for ((index, set) in sets.withIndex()) {
            val (name, range) = set
            val file = listOf("$name-Regular.otf", "$name-Regular.ttf").map { File(fontsDir(), it) }.firstOrNull { it.exists() } ?: continue
            val face = loadFace(file)
            val chars = range.filter { face.gidFor(it) != 0 && Character.isDefined(it) }
            val letters = chars.filter { Character.isLetter(it) }
            val marks = chars - letters.toSet()
            val random = Random(index)
            val words = List(300) {
                buildString {
                    repeat(1 + random.nextInt(5)) {
                        appendCodePoint(letters.random(random))
                        if (marks.isNotEmpty()) repeat(random.nextInt(3)) { appendCodePoint(marks.random(random)) }
                    }
                }
            }.distinct()
            val theirs = positioned(tool, file, words)
            var wrong = 0
            for ((i, word) in words.withIndex()) {
                total++
                val (gids, ours) = places(face, word)
                // The glyphs themselves are GsubOracleTest's.
                if (gids != theirs[i].map { it.gid }) continue
                compared++
                val hb = harfbuzz(theirs[i])
                if (ours.zip(hb).any { (a, b) -> abs(a.first - b.first) > 1 || abs(a.second - b.second) > 1 }) {
                    wrong++
                    if (wrong <= 4) failures += "$name ${word.codePoints().toArray().joinToString(" ") { "%04X".format(it) }}: $gids KitePDF $ours, HarfBuzz $hb"
                }
            }
            println("positions $name: $wrong of ${words.size} words differ")
        }
        println("random positions: $compared of $total words have the glyphs of HarfBuzz")
        assertTrue(compared > total * 9 / 10, "only $compared of $total words compare")
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
