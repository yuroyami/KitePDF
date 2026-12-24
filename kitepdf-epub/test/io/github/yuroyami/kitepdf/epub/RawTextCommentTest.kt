package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.KiteXmlToken
import kotlin.test.Test
import kotlin.test.assertEquals

/** `<!--` in the text of an HTML `style` or `script` opens no comment (HTML, 13.2.5.3 and 13.2.5.4; #1179). */
class RawTextCommentTest {

    private val black = RgbColor(0.0, 0.0, 0.0)
    private val red = RgbColor(1.0, 0.0, 0.0)

    private val page = """<html><head><style><!--
        p{color:#f00}
        --></style></head><body><p>word</p></body></html>"""

    private fun colour(doc: EpubDocument): RgbColor {
        val canvas = RecordingCanvas().also { doc.pages[0].renderTo(it, KiteMatrix.IDENTITY) }
        return canvas.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().first { it.text == "word" }.color
    }

    private fun book(type: String): EpubDocument {
        val opf = """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><manifest>
            <item id="c" href="c.html" media-type="$type"/></manifest><spine><itemref idref="c"/></spine></package>"""
        val container = """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles>
            <rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        return EpubDocument.open(
            EpubFixtures.storedZip(
                listOf(
                    "mimetype" to "application/epub+zip".encodeToByteArray(),
                    "META-INF/container.xml" to container.encodeToByteArray(),
                    "content.opf" to opf.encodeToByteArray(),
                    "c.html" to page.encodeToByteArray(),
                ),
            ),
        )
    }

    @Test
    fun a_style_hidden_from_old_browsers_applies() {
        assertEquals(red, colour(EpubDocument.openHtml(page.encodeToByteArray())), "an HTML file")
        assertEquals(red, colour(book("text/html")), "an HTML chapter")
        assertEquals(black, colour(book("application/xhtml+xml")), "in XHTML it is a comment")
    }

    private fun texts(tokens: List<KiteXmlToken>) = tokens.filterIsInstance<KiteXmlToken.Text>().joinToString("") { it.text }

    @Test
    fun a_script_keeps_its_code() {
        val source = "<script><!--\nrun(1 < 2);\n//--></script><!-- gone --><p>a</p>"
        assertEquals("<!--\nrun(1 < 2);\n//-->a", texts(KiteXml.tokenizeHtml(source)))
        assertEquals("a", texts(KiteXml.tokenize(source)))
        assertEquals("<!-- x  a", texts(KiteXml.tokenizeHtml("<style><!-- x </style> a")), "the end tag ends it, not the arrow")
    }
}
