package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.Woff2
import io.github.yuroyami.kitepdf.epub.Woff2Encoder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The fonts of a saved book as WOFF2 (#1444). */
class PackFontsTest {

    /** Bytes that a packer can shorten, with long runs that repeat further back than the window of Deflate. */
    private fun table(size: Int, seed: Int) = ByteArray(size) { i -> ((i % 40_000) * 31 + (i % 40_000) / 7 * seed).toByte() }

    private fun sfnt(tables: List<Pair<String, ByteArray>>, version: Int = 0x00010000): ByteArray {
        val out = ByteArrayBuilder(1024)
        out.appendU32BE(version)
        out.appendU16BE(tables.size)
        repeat(3) { out.appendU16BE(0) }
        var at = 12 + 16 * tables.size
        for ((tag, data) in tables) {
            out.appendAscii(tag)
            out.appendU32BE(0)
            out.appendU32BE(at)
            out.appendU32BE(data.size)
            at += (data.size + 3) and 3.inv()
        }
        for ((_, data) in tables) {
            out.append(data)
            out.appendFill(0, -data.size and 3)
        }
        return out.toByteArray()
    }

    private val tables = listOf(
        "DSIG" to table(20, 3), "KITE" to table(9, 5), "cmap" to table(300, 7), "glyf" to table(130_001, 11), "head" to ByteArray(54) { it.toByte() },
        "loca" to table(400, 13), "maxp" to table(32, 17),
    )
    private val font = sfnt(tables)

    /** The tables of [font] by name. */
    private fun read(font: ByteArray): Map<String, ByteArray> {
        fun u32(at: Int) = (0..3).fold(0) { n, i -> (n shl 8) or (font[at + i].toInt() and 0xFF) }
        return (0 until (u32(4) ushr 16)).associate { i ->
            val at = 12 + 16 * i
            font.decodeToString(at, at + 4) to font.copyOfRange(u32(at + 8), u32(at + 8) + u32(at + 12))
        }
    }

    private fun entry(book: ByteArray, name: String) = ZipReader(book).read(name)

    @Test
    fun every_table_but_the_signature_comes_back() {
        val packed = Woff2Encoder.encode(font)!!
        assertTrue(packed.size < Zlib.encode(font).size)
        val back = read(Woff2.toSfnt(packed)!!)
        assertEquals(tables.map { it.first } - "DSIG", back.keys.toList())
        for ((tag, data) in tables) {
            if (tag == "DSIG") continue
            if (tag != "head") { assertContentEquals(data, back[tag], tag); continue }
            val head = back.getValue(tag)
            assertEquals(data[16].toInt() or 8, head[16].toInt(), "bit 11 of the flags")
            // Bytes 8 to 11 are the checksum of the whole font.
            for (i in data.indices) if (i !in 8..11 && i != 16) assertEquals(data[i], head[i], "byte $i of head")
        }
    }

    @Test
    fun a_font_that_is_not_whole_is_not_packed() {
        assertNull(Woff2Encoder.encode(font.copyOf(font.size - 2000)), "cut off")
        assertNull(Woff2Encoder.encode(sfnt(tables.filter { it.first != "head" })), "no head")
        assertNull(Woff2Encoder.encode(sfnt(tables.filter { it.first != "loca" })), "glyf without loca")
        assertNull(Woff2Encoder.encode(sfnt(tables + tables.last())), "a table twice")
        assertNull(Woff2Encoder.encode(sfnt(tables, 0x74746366)), "a collection")
        assertNull(Woff2Encoder.encode(Woff2Encoder.encode(font)!!), "WOFF2 already")
        for (n in 0..60) assertNull(Woff2Encoder.encode(font.copyOf(n)))
    }

    @Test
    fun the_styles_and_the_manifest_name_the_packed_font() {
        val css = "/* Kite.ttf */ @font-face { font-family: Kite; src: local(Kite), url(\"../fonts/Kite.ttf\") format('truetype') , url(../fonts/Kite.ttf#a)format(\"truetype-variations\"); }"
        val book = WriteFixtures.builder().stylesheet("css/book.css", css).font("fonts/Kite.ttf", font)
            .chapter("One", "<!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>x</title><style>@font-face { font-family: K; src: url(fonts/Kite.ttf) format(truetype) }</style></head><body><p>a</p></body></html>").build()
        val editor = EpubDocument.open(book).edit()
        assertEquals(listOf("EPUB/fonts/Kite.woff2"), editor.packFonts())
        val saved = editor.save()
        assertTrue(saved.size < book.size)
        assertNull(entry(saved, "EPUB/fonts/Kite.ttf"))
        assertTrue(Woff2.isWoff2(entry(saved, "EPUB/fonts/Kite.woff2")!!))
        assertEquals(
            "/* Kite.ttf */ @font-face { font-family: Kite; src: local(Kite), url(\"../fonts/Kite.woff2\") format(\"woff2\") , url(../fonts/Kite.woff2#a) format(\"woff2-variations\"); }",
            entry(saved, "EPUB/css/book.css")!!.decodeToString(),
        )
        assertTrue("url(fonts/Kite.woff2) format(\"woff2\")" in EpubDocument.open(saved).edit().chapterMarkup(0).replace("&quot;", "\""))
        val opf = entry(saved, "EPUB/package.opf")!!.decodeToString()
        assertTrue(Regex("<item [^>]*href=\"fonts/Kite.woff2\"[^>]*media-type=\"font/woff2\"").containsMatchIn(opf), opf)
        assertFalse("fonts/Kite.ttf" in opf)
        assertEquals(emptyList(), editor.packFonts(), "nothing is left to pack")
    }

    @Test
    fun the_builder_packs_its_fonts() {
        val builder = WriteFixtures.builder().stylesheet("a.css", "@font-face { font-family: A; src: url(A.ttf) }").font("A.ttf", font)
            .font("B.ttf", font, obfuscate = true).chapter("One", "<p>a</p>")
        assertContentEquals(font, entry(builder.build(), "EPUB/A.ttf"), "not without being asked")
        val book = builder.packFonts().build()
        assertNotNull(entry(book, "EPUB/A.woff2"))
        assertTrue("url(A.woff2)" in entry(book, "EPUB/a.css")!!.decodeToString())
        assertNotNull(entry(book, "EPUB/B.ttf"), "an obfuscated font")
        assertEquals(emptyList(), EpubDocument.open(book).edit().packFonts())
    }

    @Test
    fun a_font_that_does_not_get_smaller_and_other_formats_stay() {
        val small = sfnt(listOf("head" to ByteArray(54)), 0x4F54544F)
        assertNotNull(Woff2Encoder.encode(small), "it is whole")
        val packed = Woff2Encoder.encode(font)!!
        val woff = "wOFF".encodeToByteArray() + ByteArray(3000)
        val book = WriteFixtures.builder().font("a.otf", small).font("cut.ttf", font.copyOf(50_000)).font("b.woff2", packed).font("c.woff", woff).chapter("One", "<p>a</p>").build()
        val editor = EpubDocument.open(book).edit()
        assertEquals(emptyList(), editor.packFonts())
        assertContentEquals(book, editor.save())
    }

    @Test
    fun a_name_that_is_taken_and_a_book_of_epub_2() {
        val editor = EpubDocument.open(WriteFixtures.builder().font("a.ttf", font).font("a.woff2", Woff2Encoder.encode(font)!!).chapter("One", "<p>a</p>").build()).edit()
        assertEquals(listOf("EPUB/a-2.woff2"), editor.packFonts())
        assertFailsWith<IllegalArgumentException> { EpubDocument.open(WriteFixtures.epub2()).edit().packFonts() }
    }
}
