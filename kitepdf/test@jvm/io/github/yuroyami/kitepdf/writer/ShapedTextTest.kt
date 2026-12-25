package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.text.WordBreakers
import io.github.yuroyami.kitepdf.core.text.WordScript
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Shaped text and paragraphs on a [PdfBuilder] page (#945), read back by KitePDF and by Poppler.
 * Skips without the Noto fonts of MuPDF's resources, and each Poppler check without its tool.
 */
class ShapedTextTest {

    private fun font(name: String): ByteArray {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null && !File(d, "mupdf-master/resources/fonts/noto/$name").exists()) d = d.parentFile
        assumeTrue("the Noto font $name of mupdf-master/resources", d != null)
        return File(d, "mupdf-master/resources/fonts/noto/$name").readBytes()
    }

    private fun tool(name: String): String? = listOf("/opt/homebrew/bin/$name", "/usr/local/bin/$name", "/usr/bin/$name").firstOrNull { File(it).canExecute() }

    private fun pdftotext(pdf: ByteArray): String? {
        val exe = tool("pdftotext") ?: return null
        val f = File.createTempFile("shaped", ".pdf").apply { deleteOnExit(); writeBytes(pdf) }
        val p = ProcessBuilder(exe, "-enc", "UTF-8", f.path, "-").redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().decodeToString()
        p.waitFor(60, TimeUnit.SECONDS)
        return out
    }

    /** Every stream of [pdf], inflated where it inflates, as one string: the page content among them. */
    private fun contents(pdf: ByteArray): String {
        val text = String(pdf, Charsets.ISO_8859_1)
        return Regex("stream\r?\n").findAll(text).filter { !text.startsWith("end", it.range.first - 3) }.joinToString("\n") { m ->
            val end = text.indexOf("endstream", m.range.last)
            val raw = pdf.copyOfRange(m.range.last + 1, end)
            val inflated = runCatching { java.util.zip.InflaterInputStream(raw.inputStream()).readBytes() }.getOrDefault(raw)
            String(inflated, Charsets.ISO_8859_1)
        }
    }

    /** PDF/UA-1, 7.21.7: a glyph after the first of its cluster has an entry too, an empty one (#1112). */
    @Test
    fun every_glyph_drawn_is_in_the_to_unicode_map() {
        val font = ShapedFont.load(font("NotoSerifDevanagari-Regular.otf"))
        val text = contents(PdfBuilder().page { shapedText(font, 20.0, 50.0, 100.0, "\u0928\u092E\u0938\u094D\u0924\u0947 \u0915\u093F") }.build())
        val drawn = Regex("\\[([^\\[\\]]*)] TJ").findAll(text).flatMap { Regex("<(\\p{XDigit}{4})>").findAll(it.groupValues[1]) }.map { it.groupValues[1] }.toSet()
        val mapped = Regex("<(\\p{XDigit}{4})> <(\\p{XDigit}*)>").findAll(text.substringAfter("beginbfchar")).associate { it.groupValues[1] to it.groupValues[2] }
        assertTrue(drawn.isNotEmpty() && "" in mapped.values, "$mapped")
        assertEquals(drawn, mapped.keys)
    }

    /** What pdftotext prints, without the embedding marks it wraps a right-to-left line in. */
    private fun clean(s: String) = s.replace(Regex("[\u202A-\u202E\u200E\u200F\u000C]"), "").trim()

    @Test
    fun arabic_is_written_joined_right_to_left_and_reads_back_in_logical_order() {
        val font = ShapedFont.load(font("NotoNaskhArabic-Regular.otf"))
        val pdf = PdfBuilder().page(width = 300.0, height = 200.0) { shapedText(font, 40.0, 50.0, 100.0, "سلام") }.build()
        val doc = PdfDocument.open(pdf)
        assertEquals("سلام", doc.pages[0].extractText().trim())
        // The glyphs drawn are the joined forms, from the left: the final meem first, the initial seen last.
        val line = font.shaper.shape("سلام")
        val isolated = "سلام".map { font.shaper.glyphId(it.code) }.reversed()
        assertTrue(line.glyphs.map { it.gid }.zip(isolated).count { (a, b) -> a != b } >= 3, "joined forms: ${line.glyphs.map { it.gid }} against $isolated")
        val content = contents(pdf)
        for (g in line.glyphs) assertContains(content, g.gid.toString(16).uppercase().padStart(4, '0'))
        assertTrue("/ActualText" !in content, "a line that readers reorder themselves needs no ActualText")
        pdftotext(pdf)?.let { assertEquals("سلام", clean(it), "pdftotext") }
    }

    /** A form with one text field `f`, whose cross-reference table the reader has to make itself. */
    private fun form(): PdfDocument = PdfDocument.open(
        """
        %PDF-1.7
        1 0 obj << /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] /DA (/Helv 12 Tf 0 g) >> >> endobj
        2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj
        3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 300 200] /Annots [4 0 R] >> endobj
        4 0 obj << /Type /Annot /Subtype /Widget /FT /Tx /T (f) /Rect [20 100 280 130] /F 4 >> endobj
        trailer << /Size 5 /Root 1 0 R >>
        """.trimIndent().encodeToByteArray(),
    )

    @Test
    fun a_form_field_and_a_free_text_draw_in_a_font_of_the_app() {
        val values = mapOf(
            "\u041F\u0440\u0438\u0432\u0435\u0442" to ShapedFont.load(font("NotoSans-Regular.otf")),
            "\u0645\u0631\u062D\u0628\u0627" to ShapedFont.load(font("NotoNaskhArabic-Regular.otf")),
            "\u4F60\u597D\u4E16\u754C" to ShapedFont.load(font("../droid/DroidSansFallbackFull.ttf")),
        )
        for ((value, font) in values) {
            val doc = form()
            val box = io.github.yuroyami.kitepdf.core.KiteRectangle(20.0, 20.0, 280.0, 60.0)
            for (flat in listOf(false, true)) {
                val field = doc.edit().apply {
                    setTextFieldValue(doc.formField("f")!!, value, font)
                    if (flat) flatten()
                }.saveRewritten()
                if (flat) assertEquals(value, PdfDocument.open(field).pages[0].extractText().trim())
                pdftotext(field)?.let { assertEquals(value, clean(it), "pdftotext, flattened: $flat") }
            }
            val note = doc.edit().apply {
                addAnnotation(doc.pages[0], PdfNewAnnotation.FreeText(box, value, font = font))
                flatten()
            }.saveRewritten()
            assertEquals(value, PdfDocument.open(note).pages[0].extractText().trim())
        }
    }

    @Test
    fun a_font_without_the_letters_of_a_value_leaves_it_to_the_standard_font() {
        val doc = form()
        val field = doc.edit().apply {
            setTextFieldValue(doc.formField("f")!!, "Hello", ShapedFont.load(font("NotoNaskhArabic-Regular.otf")))
            flatten()
        }.saveRewritten()
        assertEquals("Hello", PdfDocument.open(field).pages[0].extractText().trim())
    }

    @Test
    fun a_long_text_without_spaces_wraps_in_a_free_text_in_no_time() {
        val font = ShapedFont.load(font("../droid/DroidSansFallbackFull.ttf"))
        val value = "\u4F60\u597D\u4E16\u754C".repeat(1_000)
        val doc = form()
        for (app in listOf(font, font.font)) {
            val start = System.nanoTime()
            val note = doc.edit().apply {
                addAnnotation(doc.pages[0], PdfNewAnnotation.FreeText(io.github.yuroyami.kitepdf.core.KiteRectangle(20.0, 20.0, 280.0, 180.0), value, font = app))
            }.saveRewritten()
            assertTrue(System.nanoTime() - start < 10_000_000_000, "it took 26 s for a quarter of the text")
            assertTrue(PdfDocument.open(note).pages[0].annotations.size == 2)
        }
    }

    @Test
    fun a_latin_line_maps_each_glyph_and_needs_no_actual_text() {
        val font = ShapedFont.load(font("NotoSans-Regular.otf"))
        val pdf = PdfBuilder().page(width = 300.0, height = 200.0) { shapedText(font, 20.0, 20.0, 100.0, "office AVATAR") }.build()
        val doc = PdfDocument.open(pdf)
        assertEquals("office AVATAR", doc.pages[0].extractText().trim())
        assertTrue("/ActualText" !in contents(pdf), "a line in reading order carries no ActualText")
        pdftotext(pdf)?.let { assertEquals("office AVATAR", clean(it), "pdftotext") }
    }

    private val words = ("Lorem ipsum dolor sit amet, consectetur adipiscing elit, sed do eiusmod tempor incididunt ut labore et dolore magna " +
        "aliqua. Ut enim ad minim veniam, quis nostrud exercitation ullamco laboris nisi ut aliquip ex ea commodo consequat. ").repeat(6)
        .split(' ').filter { it.isNotEmpty() }.take(200)

    @Test
    fun a_paragraph_of_200_words_breaks_into_lines_that_fit_its_box() {
        val font = ShapedFont.load(font("NotoSans-Regular.otf"))
        val text = words.joinToString(" ")
        var result: PdfParagraph? = null
        val pdf = PdfBuilder().page(width = 612.0, height = 792.0) {
            result = paragraph(font, 11.0, x = 72.0, y = 72.0, width = 300.0, height = 648.0, text = text, align = TextAlign.Justify)
        }.build()
        val r = result!!
        assertEquals("", r.overflow, "the box holds the paragraph")
        assertTrue(r.lines > 20, "${r.lines} lines")
        val page = PdfDocument.open(pdf).pages[0]
        val lines = page.textContent().blocks.flatMap { it.lines }
        assertEquals(r.lines, lines.size, "one text line for each line drawn")
        for (l in lines) {
            assertTrue(l.bounds.left >= 72.0 - 0.5 && l.bounds.right <= 372.0 + 0.5, "the line '${l.text}' spans ${l.bounds.left}..${l.bounds.right}")
        }
        // Justified: every line but the last ends at the right edge of the box.
        assertTrue(lines.dropLast(1).all { it.bounds.right > 372.0 - 2.0 }, "justified lines reach the right edge")
        assertEquals(words, page.extractText().split(Regex("\\s+")).filter { it.isNotEmpty() })
    }

    @Test
    fun what_does_not_fit_comes_back_and_continues_where_the_box_ended() {
        val font = ShapedFont.load(font("NotoSans-Regular.otf"))
        val text = words.joinToString(" ")
        var first: PdfParagraph? = null
        var second: PdfParagraph? = null
        val pdf = PdfBuilder()
            .page(width = 612.0, height = 792.0) { first = paragraph(font, 11.0, 72.0, 600.0, 300.0, 120.0, text) }
            .page(width = 612.0, height = 792.0) { second = paragraph(font, 11.0, 72.0, 72.0, 300.0, 648.0, first!!.overflow) }
            .build()
        val one = first!!
        assertTrue(one.overflow.isNotEmpty() && one.lines in 5..10, "${one.lines} lines, overflow ${one.overflow.length} chars")
        assertTrue(one.height <= 120.0 + 0.01, "the lines drawn stay in the box: ${one.height}")
        assertEquals("", second!!.overflow)
        val doc = PdfDocument.open(pdf)
        val read = (0 until 2).flatMap { doc.pages[it].extractText().split(Regex("\\s+")) }.filter { it.isNotEmpty() }
        assertEquals(words, read, "the second page goes on with the word after the last one of the first")
    }

    @Test
    fun a_word_wider_than_the_box_breaks_at_a_hyphenation_point() {
        val font = ShapedFont.load(font("NotoSans-Regular.otf"))
        var r: PdfParagraph? = null
        val pdf = PdfBuilder().page(width = 300.0, height = 300.0) {
            r = paragraph(font, 12.0, 20.0, 20.0, 80.0, 260.0, "incomprehensibilities", language = "en-US")
        }.build()
        assertTrue(r!!.lines >= 2, "${r!!.lines} lines")
        val text = PdfDocument.open(pdf).pages[0].extractText()
        assertTrue(text.lines().first().trim().endsWith("-"), "the first line ends with a hyphen: $text")
        assertEquals("incomprehensibilities", text.replace("-\n", "").replace(Regex("\\s+"), ""))
    }

    @Test
    fun no_line_ends_with_an_opening_mark_or_starts_with_a_closing_one() {
        val font = ShapedFont.load(font("../droid/DroidSansFallbackFull.ttf"))
        // UAX #14, LB13 and LB14 (#1130), with brackets of both widths and two openers in a row.
        val texts = listOf(
            "他说「你好」然后她又说「今天天气很好」于是我们（两个人）一起去「北京」玩了三天。",
            "我们(两个人)读了《「北京」的故事》,很好!“真的”吗?",
        )
        for (text in texts) for (width in 40..120 step 4) {
            val pdf = PdfBuilder().page(width = 300.0, height = 700.0) { paragraph(font, 12.0, 20.0, 20.0, width.toDouble(), 660.0, text) }.build()
            val lines = PdfDocument.open(pdf).pages[0].structuredText.plainText.lines().filter { it.isNotEmpty() }
            assertEquals(text, lines.joinToString(""), "at $width")
            for (line in lines) {
                assertTrue(line.last() !in "（「『【〈《〔“‘([", "at $width a line ends with an opener: $lines")
                assertTrue(line.first() !in "）」』】〉》〕”’)],。，.!?", "at $width a line starts with a closer: $lines")
            }
        }
    }

    @Test
    fun a_right_to_left_paragraph_starts_at_the_right() {
        val font = ShapedFont.load(font("NotoNaskhArabic-Regular.otf"))
        val pdf = PdfBuilder().page(width = 400.0, height = 300.0) {
            paragraph(font, 14.0, 50.0, 50.0, 300.0, 200.0, "مرحبا بالعالم")
        }.build()
        val page = PdfDocument.open(pdf).pages[0]
        val line = page.textContent().blocks.flatMap { it.lines }.single()
        assertEquals(350.0, line.bounds.right, 1.0, "start alignment of a right-to-left paragraph is the right edge")
        assertEquals("مرحبا بالعالم", page.extractText().trim())
        pdftotext(pdf)?.let { assertEquals("مرحبا بالعالم", clean(it), "pdftotext") }
    }

    /**
     * A vowel sign drawn before its consonant belongs to the consonant's cluster, so the first glyph
     * drawn maps to the whole cluster and the line reads back in logical order.
     */
    @Test
    fun a_reordered_devanagari_line_reads_back_in_logical_order() {
        val font = ShapedFont.load(font("NotoSerifDevanagari-Regular.otf"))
        val line = font.shaper.shape("कि")
        assertEquals(listOf("कि", ""), line.glyphs.map { it.text }, "the vowel sign, drawn first, carries the cluster")
        val pdf = PdfBuilder().page(width = 300.0, height = 200.0) { shapedText(font, 30.0, 20.0, 100.0, "हिन्दी किताब") }.build()
        assertEquals("हिन्दी किताब", PdfDocument.open(pdf).pages[0].extractText().trim())
        pdftotext(pdf)?.let { assertEquals("हिन्दी किताब", clean(it), "pdftotext") }
    }

    /** A ligature is one glyph for several letters, and maps to all of them. */
    @Test
    fun a_ligature_maps_to_every_letter_it_stands_for() {
        val font = ShapedFont.load(font("NotoSans-Regular.otf"))
        val line = font.shaper.shape("office")
        assertTrue(line.glyphs.size < 6 && line.glyphs.any { it.text.length > 1 }, "the font joins the f's and the i: ${line.glyphs.map { it.text }}")
        val pdf = PdfBuilder().page(width = 300.0, height = 200.0) { shapedText(font, 30.0, 20.0, 100.0, "office") }.build()
        assertEquals("office", PdfDocument.open(pdf).pages[0].extractText().trim())
        pdftotext(pdf)?.let { assertEquals("office", clean(it), "pdftotext") }
    }

    /** A paragraph of Thai breaks at the words of a breaker, and between syllables without one (#1137). */
    @Test
    fun a_thai_line_ends_at_a_word() {
        val shaper = ShapedFont.load(font("NotoSerifThai-Regular.otf")).shaper
        val words = listOf("ภาษา", "ไทย", "มี", "ระดับ", "เสียง", "ของ", "คำ").let { w -> List(8) { w }.flatten() }
        val text = words.joinToString("")
        fun ends(): List<Int> = breakLines(text, 8_000.0, null) { shaper.shape(it, false).width }.drop(1).map { it.start }
        val free = WordBreakers.syllableStarts(text)!!
        ends().let { found -> assertTrue(found.size > 3 && found.all { free[it] }, "$found") }
        val starts = words.runningFold(0) { at, word -> at + word.length }
        try {
            WordBreakers.register({ starts }, WordScript.Thai)
            ends().let { found -> assertTrue(found.size > 3 && found.all { it in starts }, "$found") }
        } finally {
            WordBreakers.register(null)
        }
    }

    /** U+200B ends a line and draws nothing, wherever it stands (#1410). */
    @Test
    fun a_line_breaks_at_a_zero_width_space() {
        val khmer = ShapedFont.load(font("NotoSerifKhmer-Regular.otf")).shaper
        val words = listOf("\u1797\u17B6\u179F\u17B6", "\u1781\u17D2\u1798\u17C2\u179A", "\u1787\u17B6", "\u1797\u17B6\u179F\u17B6")
        val text = words.joinToString("\u200B")
        val width = khmer.shape(words.take(3).joinToString(""), false).width + 10.0
        val lines = breakLines(text, width, null) { khmer.shape(it, false).width }
        assertEquals(listOf(words.take(3).joinToString("\u200B") + "\u200B", words[3]), lines.map { it.text })

        val latin = ShapedFont.load(font("NotoSans-Regular.otf"))
        for (string in listOf("abc\u200Bdef", "\u200Babc\u200Bdef\u200B")) {
            val pdf = PdfBuilder().page(width = 300.0, height = 200.0) {
                paragraph(latin, 20.0, 20.0, 20.0, 50.0, 160.0, string)
                text(latin.font, 20.0, 150.0, 40.0, string)
            }.build()
            val page = PdfDocument.open(pdf).pages[0]
            assertEquals(listOf("abc", "abcdef", "def"), page.textContent().blocks.flatMap { it.lines }.map { it.text.replace("\u200B", "").trim() }.sorted())
            assertEquals(2, Regex(Regex.escape(string)).findAll(page.structuredText.plainText.replace(Regex("\\s"), "")).count(), page.structuredText.plainText)
            // Nothing stands for the zero width space: neither the box of glyph 0 nor a glyph of the font.
            val drawn = Regex("<((?:\\p{XDigit}{4})+)>").findAll(contents(pdf).lines().filter { it.endsWith("Tj") || it.endsWith("TJ") }.joinToString()).sumOf { it.groupValues[1].length / 4 }
            assertEquals(12, drawn)
        }
        val box = io.github.yuroyami.kitepdf.core.KiteRectangle(20.0, 20.0, 60.0, 180.0)
        val doc = form()
        val note = doc.edit().apply { addAnnotation(doc.pages[0], PdfNewAnnotation.FreeText(box, "abc\u200Bdef", font = latin)); flatten() }.saveRewritten()
        assertEquals(listOf("abc", "def"), PdfDocument.open(note).pages[0].textContent().blocks.flatMap { it.lines }.map { it.text.replace("\u200B", "").trim() })
    }

    /** A glyph that is drawn first inside a cluster and later as a letter of its own, or the other way round (#1409). */
    @Test
    fun words_of_reordered_letters_read_back_as_they_were_written() {
        val texts = mapOf(
            "NotoSerifMyanmar-Regular.otf" to listOf("\u1019\u103C\u1014\u103A\u1019\u102C", "\u1019\u1014\u103A\u1019\u102C", "\u1019\u103C\u1014\u103A\u1019\u102C"),
            "NotoSerifBengali-Regular.otf" to listOf("\u09AC\u09BE\u0982\u09B2\u09BE", "\u0995\u09CB\u09A8\u09CB", "\u09B9\u09BF\u09A8\u09CD\u09A6\u09BF", "\u0995\u09C7\u0995\u09BE"),
            "NotoSerifDevanagari-Regular.otf" to listOf("\u0939\u093F\u0928\u094D\u0926\u0940", "\u0928\u0926\u0940"),
        )
        for ((name, words) in texts) {
            val font = ShapedFont.load(font(name))
            for (order in listOf(words, words.reversed())) {
                val pdf = PdfBuilder().page(width = 300.0, height = 400.0) { for ((i, word) in order.withIndex()) shapedText(font, 30.0, 20.0, 350.0 - 60 * i, word) }.build()
                assertEquals(order, PdfDocument.open(pdf).pages[0].extractText().lines().map { it.trim() }.filter { it.isNotEmpty() })
                assertEquals(order, PdfDocument.open(pdf).pages[0].structuredText.plainText.lines().map { it.trim() }.filter { it.isNotEmpty() })
                pdftotext(pdf)?.let { text -> assertEquals(order, clean(text).lines().map { it.trim() }.filter { it.isNotEmpty() }, "pdftotext") }
            }
        }
    }

    /** No space breaks a Thai phrase, and each line of it shaped the whole rest again (#1138). */
    @Test
    fun a_long_phrase_takes_a_time_that_grows_with_its_length() {
        val shaper = ShapedFont.load(font("NotoSerifThai-Regular.otf")).shaper
        val phrase = "\u0E20\u0E32\u0E29\u0E32\u0E44\u0E17\u0E22\u0E40\u0E1B\u0E47\u0E19\u0E20\u0E32\u0E29\u0E32\u0E17\u0E35\u0E48\u0E21\u0E35\u0E23\u0E30\u0E14\u0E31\u0E1A"
        fun shapedFor(length: Int): Int {
            val text = phrase.repeat(length / phrase.length + 1).take(length)
            var glyphs = 0
            val lines = breakLines(text, maxWidth = 25_000.0, hyphenator = null) { part -> shaper.shape(part, false).also { glyphs += it.glyphs.size }.width }
            assertEquals(text, lines.joinToString("") { it.text })
            for ((i, line) in lines.withIndex()) {
                assertTrue(shaper.shape(line.text, false).width <= 25_000.0, "line $i is too wide")
                if (i < lines.lastIndex) assertTrue(shaper.shape(text.substring(line.start, line.start + line.text.length + 4), false).width > 25_000.0, "line $i has room")
            }
            return glyphs
        }
        val short = shapedFor(1000)
        val long = shapedFor(4000)
        assertTrue(long < 5 * short, "$short glyphs for 1000 characters and $long for 4000")
    }

    /** The letters of Nastaliq climb by a rise of their own and stay one line (#1134). */
    @Test
    fun a_nastaliq_word_reads_as_one_line() {
        val font = ShapedFont.load(font("NotoNastaliqUrdu-Regular.otf"))
        val words = listOf("\u0645\u062D\u0645\u062F", "\u067E\u0627\u06A9\u0633\u062A\u0627\u0646")
        val pdf = PdfBuilder().page(width = 300.0, height = 400.0) { for ((i, word) in words.withIndex()) shapedText(font, 30.0, 20.0, 300.0 - 100 * i, word) }.build()
        val page = PdfDocument.open(pdf).pages[0]
        assertEquals(words, page.structuredText.blocks.flatMap { it.lines }.map { it.text.trim() })
        assertEquals(words, page.extractText().lines().map { it.trim() }.filter { it.isNotEmpty() })
    }
}
