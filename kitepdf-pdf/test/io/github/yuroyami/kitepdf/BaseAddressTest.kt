package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.parser.PdfString
import kotlin.test.Test
import kotlin.test.assertEquals

/** The web links of a document with a base address in its catalog (ISO 32000-1, 12.6.4.7, Table 207; #1162). */
class BaseAddressTest {

    private fun link(address: String, base: String?): PdfAnnotation {
        val catalog = if (base == null) "" else "/URI << /Base ($base) >>"
        val annots = "/Annots [<< /Type /Annot /Subtype /Link /Rect [0 0 50 50] /A << /S /URI /URI ($address) >> >>]"
        return KitePDF.open(RawPdf.page(ByteArray(0), catalogExtra = catalog, annots = annots)).pages[0].annotations.single()
    }

    @Test
    fun a_relative_link_joins_the_base() {
        val expected = mapOf(
            "guide.html" to "https://example.org/docs/guide.html",
            "../a.html" to "https://example.org/a.html",
            "../../../a.html" to "https://example.org/a.html",
            "./b/../c/." to "https://example.org/docs/c/",
            "/a.html" to "https://example.org/a.html",
            "#part" to "https://example.org/docs/index.html?v=2#part",
            "?q=1" to "https://example.org/docs/index.html?q=1",
            "//other.org/x" to "https://other.org/x",
            "https://kite.example/x/../y" to "https://kite.example/x/../y",
            "mailto:someone@example.org" to "mailto:someone@example.org",
        )
        for ((address, full) in expected) {
            val link = link(address, "https://example.org/docs/index.html?v=2")
            assertEquals(full, link.uri, address)
            val action = link.action as PdfAction.Uri
            assertEquals(full, action.uri, address)
            assertEquals(address, (action.raw["URI"] as PdfString).bytes.decodeToString(), "the file keeps its text")
        }
        assertEquals("https://example.org/guide.html", link("guide.html", "https://example.org").uri)
    }

    @Test
    fun without_a_usable_base_a_link_stays_as_it_is_stored() {
        for (base in listOf(null, "", "docs/", "mailto:someone@example.org")) assertEquals("guide.html", link("guide.html", base).uri, "$base")
    }
}
