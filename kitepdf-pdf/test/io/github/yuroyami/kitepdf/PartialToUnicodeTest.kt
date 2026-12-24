package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertEquals

/** A Type 0 font whose ToUnicode map covers only some of its codes (ISO 32000-1, 9.10.2; #1115). */
class PartialToUnicodeTest {

    private fun textOf(encoding: String, ordering: String): Pair<String, String> {
        val cmap = "/CIDInit /ProcSet findresource begin 12 dict begin begincmap 1 begincodespacerange <0000> <FFFF> endcodespacerange " +
            "1 beginbfchar <4E00> <4E00> endbfchar endcmap end end"
        val pdf = RawPdf.page(
            "BT /H 12 Tf 72 700 Td <4E004E8C4E09> Tj ET".encodeToByteArray(),
            resources = "<< /Font << /H 6 0 R >> >>",
            extra = listOf(
                RawPdf.obj(6, "<< /Type /Font /Subtype /Type0 /BaseFont /STSong-Light /Encoding /$encoding /DescendantFonts [7 0 R] /ToUnicode 8 0 R >>"),
                RawPdf.obj(7, "<< /Type /Font /Subtype /CIDFontType0 /BaseFont /STSong-Light /CIDSystemInfo << /Registry (Adobe) /Ordering ($ordering) /Supplement 0 >> >>"),
                RawPdf.obj(8, "<< >>", cmap.encodeToByteArray()),
            ),
        )
        val page = KitePDF.open(pdf).pages[0]
        return page.extractText().trim() to page.textContent().plainText.trim()
    }

    @Test
    fun a_code_the_map_leaves_out_takes_its_text_from_the_encoding() {
        assertEquals("\u4E00\u4E8C\u4E09" to "\u4E00\u4E8C\u4E09", textOf("UniGB-UCS2-H", "GB1"))
    }

    @Test
    fun a_code_without_any_text_gives_one_mark() {
        assertEquals("\u4E00\uFFFD\uFFFD" to "\u4E00\uFFFD\uFFFD", textOf("Identity-H", "Identity"))
    }
}
