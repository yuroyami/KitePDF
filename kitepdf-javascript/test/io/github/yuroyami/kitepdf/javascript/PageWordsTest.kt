package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfFormState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** Page words split at ASCII white space on every target (#883), and a page is extracted once (#1265). */
class PageWordsTest {

    @Test
    fun aNoBreakSpaceStaysInsideAWord() {
        val nbsp = Char(0xA0)
        assertEquals(listOf("10${nbsp}000${nbsp}€", "net"), pageWordsOf(" 10${nbsp}000${nbsp}€\t net\n"))
        assertEquals(listOf("a${Char(0x3000)}b"), pageWordsOf("a${Char(0x3000)}b"))
    }

    @Test
    fun aLoopOverTheWordsExtractsThePageOnce(): TestResult = scriptTest {
        val content = "BT /F1 12 Tf 20 100 Td (one two one) Tj ET"
        val doc = PdfDocument.open(
            pdfOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 200 200] >>",
                "<< /Type /Page /Parent 2 0 R /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
                "<< /Length ${content.length} >>\nstream\n$content\nendstream",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            ),
        )
        var extractions = 0
        val hooks = PdfScriptHost.Hooks({ 1 }, {}, {}, { null })
        val host = PdfScriptHost(doc, PdfFormState(doc), hooks, pageText = { page -> extractions++; page.extractText() })
        KiteJsScriptEngine().use { engine ->
            host.bind(engine)
            engine.evaluate(AcrobatApi.SOURCE, "acrobat-api")
            val loop = "var w = []; for (var i = 0; i < this.getPageNumWords(0); i++) w.push(this.getPageNthWord(0, i) + this.getPageNthWordQuads(0, i).length); w.join()"
            assertEquals("one1,two1,one1", engine.evaluate(loop, "loop"))
            assertEquals(1, extractions, "one extraction for the whole loop")
            val outside = "[getPageNumWords(9), getPageNthWord(9, 0), getPageNthWord(0, 3), getPageNthWord(0, -1), getPageNthWordQuads(0, 3).length, getPageNthWordQuads(9, 0).length]"
            assertEquals("[0,\"\",\"\",\"\",0,0]", engine.evaluate("JSON.stringify($outside)", "outside"))
            val lefts = "getPageNthWordQuads(0, 0)[0][0] < getPageNthWordQuads(0, 2)[0][0]"
            assertEquals("true", engine.evaluate("String($lefts)", "lefts"), "each occurrence has a place of its own")
        }
    }
}
