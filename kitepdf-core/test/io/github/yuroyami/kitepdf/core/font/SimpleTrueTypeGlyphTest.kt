package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which glyph a code of a simple TrueType font draws (ISO 32000-1, 9.6.6.4). */
class SimpleTrueTypeGlyphTest {

    private fun u16(vararg values: Int) = ByteArray(values.size * 2) { i -> (values[i / 2] shr (if (i % 2 == 0) 8 else 0)).toByte() }

    /** A subtable of format 6 that maps the codes from [first] to [gids]. */
    private fun subtable(first: Int, vararg gids: Int) = u16(6, 10 + 2 * gids.size, 0, first, gids.size) + u16(*gids)

    private fun cmap(vararg tables: Triple<Int, Int, ByteArray>): ByteArray {
        var records = u16(0, tables.size)
        var bodies = ByteArray(0)
        for ((platform, encoding, body) in tables) {
            records += u16(platform, encoding, 0, 4 + 8 * tables.size + bodies.size)
            bodies += body
        }
        return records + bodies
    }

    /** A font of five empty glyphs with [cmap] and [post]. */
    private fun program(cmap: ByteArray, post: ByteArray? = null): ByteArray {
        val tables = linkedMapOf(
            "cmap" to cmap,
            "head" to ByteArray(54).also { it[18] = (1000 shr 8).toByte(); it[19] = 1000.toByte() },
            "hhea" to ByteArray(36).also { it[35] = 1 },
            "hmtx" to u16(500, 0, 0, 0, 0, 0),
            "maxp" to u16(1, 0, 5) + ByteArray(26),
        )
        if (post != null) tables["post"] = post
        return SfntWriter.assemble(tables)
    }

    private fun font(program: ByteArray, flags: Int, encoding: PdfObject? = null): PdfFont {
        val descriptor = PdfDictionary(
            linkedMapOf("Flags" to PdfInt(flags.toLong()), "FontFile2" to PdfStream(PdfDictionary(linkedMapOf()), program)),
        )
        val entries = linkedMapOf(
            "Type" to PdfName("Font"), "Subtype" to PdfName("TrueType"), "BaseFont" to PdfName("Test"), "FontDescriptor" to descriptor,
        )
        if (encoding != null) entries["Encoding"] = encoding
        return PdfFont.from(PdfDictionary(entries), IndirectResolver { null })
    }

    private fun PdfFont.gids(text: String) = text.map { glyphIdForByte(it.code) }

    @Test
    fun a_symbolic_font_takes_its_symbol_subtable_before_a_unicode_one() {
        // #1136: the two subtables disagree about A and B.
        val unicode = Triple(3, 1, subtable(0x41, 1, 2))
        for (symbols in listOf(Triple(3, 0, subtable(0xF041, 2, 1)), Triple(1, 0, subtable(0x41, 2, 1)))) {
            val program = program(cmap(symbols, unicode))
            assertEquals(listOf(2, 1), font(program, flags = 4).gids("AB"), "symbolic, ${symbols.first}")
            assertEquals(listOf(1, 2), font(program, flags = 32).gids("AB"), "nonsymbolic, ${symbols.first}")
        }
        // With both, the (3,0) one.
        val both = program(cmap(Triple(1, 0, subtable(0x41, 3, 4)), Triple(3, 0, subtable(0xF041, 2, 1)), unicode))
        assertEquals(listOf(2, 1), font(both, flags = 4).gids("AB"))
    }

    private val differences = PdfDictionary(
        linkedMapOf(
            "BaseEncoding" to PdfName("WinAnsiEncoding"),
            "Differences" to PdfArray(listOf(PdfInt(65), PdfName("Euro"), PdfInt(66), PdfName("eight"), PdfInt(67), PdfName("B"))),
        ),
    )

    private val letters = cmap(Triple(1, 0, subtable(0x41, 1, 2)), Triple(3, 1, subtable(0x41, 1, 2)))

    private fun post(version: Int, body: ByteArray) = u16(version, 0) + ByteArray(28) + body

    @Test
    fun a_name_that_the_cmap_lacks_comes_from_the_post_table() {
        // #1140: the glyphs .notdef, A, B, eight and Euro, by the Macintosh order and one own name.
        val own = byteArrayOf(4) + "Euro".encodeToByteArray()
        val post = post(2, u16(5, 0, 36, 37, 27, 258) + own)
        assertEquals(listOf(4, 3, 2), font(program(letters, post), flags = 32, encoding = differences).gids("ABC"))
        // Cut off inside the last name, the table still names the eight.
        val cut = post.copyOf(post.size - 2)
        assertEquals(listOf(1, 3, 2), font(program(letters, cut), flags = 32, encoding = differences).gids("ABC"))
        // Cut off inside the indices, or before them, it names what is left.
        assertEquals(listOf(1, 2, 2), font(program(letters, post.copyOf(38)), flags = 32, encoding = differences).gids("ABC"))
        assertEquals(listOf(1, 2, 2), font(program(letters, post.copyOf(20)), flags = 32, encoding = differences).gids("ABC"))
    }

    @Test
    fun a_post_table_of_format_1_names_glyphs_in_the_macintosh_order() {
        // Glyph 3 of that order is the space, and glyph 4 the exclamation mark.
        val names = PdfDictionary(linkedMapOf("Differences" to PdfArray(listOf(PdfInt(65), PdfName("exclam"), PdfName("space")))))
        assertEquals(listOf(4, 3), font(program(letters, post(1, ByteArray(0))), flags = 32, encoding = names).gids("AB"))
    }

    @Test
    fun a_name_without_a_unicode_value_comes_from_the_post_table() {
        val names = PdfDictionary(linkedMapOf("Differences" to PdfArray(listOf(PdfInt(65), PdfName("bullet7x")))))
        val post = post(2, u16(5, 0, 36, 37, 27, 258) + byteArrayOf(8) + "bullet7x".encodeToByteArray())
        assertEquals(listOf(4), font(program(letters, post), flags = 32, encoding = names).gids("A"))
        // Without a name in the table, the raw code stays the last resort.
        assertEquals(listOf(1), font(program(letters), flags = 32, encoding = names).gids("A"))
    }
}
