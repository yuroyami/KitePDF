package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.render.RgbColor
import java.io.File
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals

/** Documents that went from one format or flavour into another, and documents after many edits. */
class XpsConvertTest {
    private val folder = File("build/xps-export").apply { mkdirs() }

    /** Two pages. The first leads to an address, to a height on the second page and to that page. */
    private fun pdf(): PdfDocument {
        val out = StringBuilder("%PDF-1.7\n")
        val offsets = ArrayList<Int>()
        fun add(body: String) { offsets += out.length; out.append("${offsets.size} 0 obj\n$body\nendobj\n") }
        val links = listOf(
            "/Rect [100 700 300 720] /A << /S /URI /URI (https://example.org/a) >>",
            "/Rect [10 20 30 60] /Dest [4 0 R /XYZ 0 500 null]",
            "/Rect [40 20 60 60] /Dest [4 0 R /Fit]",
        )
        add("<< /Type /Catalog /Pages 2 0 R /Outlines 5 0 R >>")
        add("<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 600 800] >>")
        add("<< /Type /Page /Parent 2 0 R /Annots [${links.joinToString(" ") { "<< /Type /Annot /Subtype /Link $it >>" }}] >>")
        add("<< /Type /Page /Parent 2 0 R >>")
        add("<< /First 6 0 R /Last 6 0 R /Count 1 >>")
        add("<< /Title (Second) /Parent 5 0 R /Dest [4 0 R /XYZ 0 500 null] >>")
        val xref = out.length
        out.append("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        for (o in offsets) out.append(o.toString().padStart(10, '0')).append(" 00000 n \n")
        out.append("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF")
        return PdfDocument.open(out.toString().encodeToByteArray())
    }

    private fun assertLinks(document: XpsDocument, first: Int) {
        val links = document.pages[first].hyperlinks
        assertEquals(listOf("https://example.org/a", null, null), links.map { it.uri })
        assertEquals(listOf(null, KiteBookmark.Page(first + 1), KiteBookmark.Page(first + 1)), links.map { it.target })
        assertEquals(300.0, links[1].targetY!!, 0.01)
        assertEquals(listOf(100.0, 80.0, 300.0, 100.0), links[0].rect.let { listOf(it.left, it.bottom, it.right, it.top) }.map { Math.round(it * 100) / 100.0 })
    }

    @Test
    fun a_pdf_brings_its_links_and_its_outline() {
        val bytes = XpsBuilder().addDocument(pdf()).build()
        val built = XpsDocument.open(bytes)
        assertLinks(built, 0)
        assertEquals(listOf("Second" to 1), built.outline.map { it.title to it.pageIndex })
        assertLinks(XpsDocument.open(XpsDocument.open(bytes).edit().apply { appendPages(pdf()) }.save()), 2)
        // One page alone keeps the links that need no other page.
        assertEquals(listOf<String?>("https://example.org/a"), XpsDocument.open(XpsBuilder().addPage(pdf().pages[0]).build()).pages[0].hyperlinks.map { it.uri })
    }

    @Test
    fun documents_stay_valid_after_edits() {
        assumeTrue("KITEPDF_XPS_SCHEMAS does not name the folder with the schemas of ECMA-388", XpsSchemas.isThere)
        for (flavor in XpsFlavor.entries) {
            val sample = XpsSample.build(flavor)
            val edits = mapOf<String, XpsEditor.() -> Unit>(
                "flavour" to { this.flavor = flavor.other },
                "pages" to { insertPages(1, XpsDocument.open(XpsSample.build(flavor.other))); removePage(0); movePage(0, 3); metadata { title = "Edited"; keywords += "a" } },
                "other" to { appendPages(pdf()); addPage(200.0, 100.0) { path("M0 0h9v9z", fill = XpsBrush.Solid(RgbColor.BLACK)) }; keepPages(listOf(5, 3, 0)) },
                "stamps" to {
                    for (i in 0 until pageCount) {
                        stampBelow(i) { path("M0 0h90v90z", fill = XpsBrush.Solid(RgbColor(1.0, 0.9, 0.8))) }
                        stampAbove(i) { group(opacity = 0.5) { text("DRAFT", 100.0, 300.0, font(XpsFixtures.squareTtf()), 60.0) } }
                    }
                    resizePage(1, 300.0, 300.0, KiteMatrix.scaling(0.5, 0.5))
                    outline(listOf(XpsOutlineItem("Only", XpsLink.Page(2))))
                },
            )
            for ((name, change) in edits) {
                val editor = XpsDocument.open(sample).edit().apply(change)
                val saved = editor.save()
                File(folder, "edited-$name.${editor.flavor.extension}").writeBytes(saved)
                assertEquals(emptyList(), XpsSchemas.findings(saved), "$name of $flavor")
            }
        }
    }
}
