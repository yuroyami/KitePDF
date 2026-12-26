package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.encodePng
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertTrue

/** A page of every format draws upright, one pixel to the point, when the caller gives no matrix (#1339). */
class DefaultMatrixTest {

    private fun xps(): ByteArray {
        val ns = "http://schemas.microsoft.com/xps/2005/06"
        return storedZip(
            listOf(
                "_rels/.rels" to """<Relationships><Relationship Type="$ns/fixedrepresentation" Target="seq.bin"/></Relationships>""",
                "seq.bin" to """<FixedDocumentSequence xmlns="$ns"><DocumentReference Source="doc.bin"/></FixedDocumentSequence>""",
                "doc.bin" to """<FixedDocument><PageContent Source="page.bin"/></FixedDocument>""",
                "page.bin" to """<FixedPage Width="192" Height="192" xmlns="$ns"><Path Data="M 0,0 L 192,0 192,48 0,48 Z" Fill="#FF0000"/></FixedPage>""",
            ).map { it.first to it.second.encodeToByteArray() },
        )
    }

    private fun epub(): ByteArray {
        val container = """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        val opf = """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">urn:uuid:band</dc:identifier><dc:title>Band</dc:title></metadata><manifest><item id="c" href="c.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c"/></spine></package>"""
        val chapter = """<html xmlns="http://www.w3.org/1999/xhtml"><body><div style="background-color:#ff0000;height:60px"></div></body></html>"""
        return storedZip(
            listOf("mimetype" to "application/epub+zip", "META-INF/container.xml" to container, "content.opf" to opf, "c.xhtml" to chapter)
                .map { it.first to it.second.encodeToByteArray() },
        )
    }

    /** A picture of 40 by 40 pixels, red in its first ten rows. */
    private fun cbz(): ByteArray {
        val pixels = IntArray(40 * 40) { if (it < 400) 0xFFFF0000.toInt() else -1 }
        return storedZip(listOf("1.png" to KiteRaster(40, 40, pixels).encodePng()))
    }

    private val documents = listOf(
        "PDF" to PdfBuilder().page(width = 200.0, height = 200.0) { setFillRgb(1.0, 0.0, 0.0); rectangle(0.0, 150.0, 200.0, 50.0); fill() }.build(),
        "EPUB" to epub(),
        "SVG" to """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="200"><rect width="200" height="50" fill="#ff0000"/></svg>""".encodeToByteArray(),
        "CBZ" to cbz(),
        "XPS" to xps(),
    )

    @Test
    fun a_band_at_the_top_of_the_page_draws_at_the_top() {
        for ((format, bytes) in documents) {
            val page = KiteDoc.open(bytes).pages[0]
            val canvas = KiteRasterCanvas(ceil(page.displayWidth).toInt(), ceil(page.displayHeight).toInt())
            canvas.clear(RgbColor.WHITE)
            page.renderTo(canvas)
            val r = canvas.toRaster()
            val rows = (0 until r.height).filter { y -> r[r.width / 2, y] and 0xFFFFFF == 0xFF0000 }
            assertTrue(rows.isNotEmpty(), "$format: the band draws")
            assertTrue(rows.last() < r.height / 2, "$format: the band is at rows ${rows.first()} to ${rows.last()} of ${r.height}")
        }
    }
}
