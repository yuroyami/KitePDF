package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.difftest.EpubCheck
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.FontRegistry
import io.github.yuroyami.kitepdf.epub.HarfBuzzOracle
import io.github.yuroyami.kitepdf.epub.Woff2
import io.github.yuroyami.kitepdf.epub.Woff2Encoder
import io.github.yuroyami.kitepdf.epub.orOracle
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Real fonts keep their glyphs and metrics as WOFF2, and EPUBCheck takes the book (#1444). */
class PackFontsOracleTest {

    private fun resource(name: String) = checkNotNull(PackFontsOracleTest::class.java.getResourceAsStream("/fonts/$name")).readBytes()

    private fun same(name: String, font: ByteArray) {
        val packed = Woff2Encoder.encode(font) ?: error("$name was not packed")
        println("$name: ${font.size} bytes, ${Zlib.encode(font).size} in the ZIP, ${packed.size} as WOFF2")
        System.getenv("KITEPDF_KEEP_BOOKS")?.let { File(it).mkdirs(); File(it, "$name.woff2").writeBytes(packed); File(it, name).writeBytes(font) }
        val back = Woff2.toSfnt(packed) ?: error("$name did not come back")
        val a = FontRegistry.face("f", bold = false, italic = false, font)!!
        val b = FontRegistry.face("f", bold = false, italic = false, back)!!
        assertEquals(a.unitsPerEm, b.unitsPerEm, name)
        var drawn = 0
        for (code in 0x20..0xFFFF) {
            val gid = a.gidFor(code)
            assertEquals(gid, b.gidFor(code), "$name: U+${code.toString(16)}")
            if (gid == 0) continue
            assertEquals(a.advanceRaw(gid), b.advanceRaw(gid), "$name: glyph $gid")
            val outline = a.outline(gid)
            assertEquals(outline?.segments, b.outline(gid)?.segments, "$name: glyph $gid")
            if (outline != null) drawn++
        }
        assertTrue(drawn > 0, "$name has glyphs")
    }

    @Test
    fun the_fonts_of_the_tests_keep_their_glyphs() {
        for (name in listOf("arabic-nogsub.ttf", "thai-nogsub.ttf")) same(name, resource(name))
    }

    @Test
    fun the_noto_fonts_keep_their_glyphs() {
        val dir = HarfBuzzOracle.fontsDir().orOracle("The Noto fonts of mupdf-master/resources")
        for (name in listOf("NotoSans-Regular.otf", "NotoNastaliqUrdu-Regular.otf", "NotoEmoji-Regular.ttf")) {
            same(name, File(dir, name).takeIf { it.exists() }.orOracle(name).readBytes())
        }
    }

    @Test
    fun epubcheck_accepts_a_book_with_packed_fonts() {
        val book = WriteFixtures.builder()
            .stylesheet("css/book.css", "@font-face { font-family: Kite; src: url(../thai.ttf) format(\"truetype\") }\np { font-family: Kite }")
            .font("thai.ttf", resource("thai-nogsub.ttf")).chapter("One", "<p>\u0E01\u0E34</p>").build()
        val editor = EpubDocument.open(book).edit()
        assertEquals(listOf("EPUB/thai.woff2"), editor.packFonts())
        assertEquals(emptyList(), EpubCheck.findings(editor.save()))
    }
}
