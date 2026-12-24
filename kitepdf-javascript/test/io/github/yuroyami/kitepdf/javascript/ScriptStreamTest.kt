package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfAction
import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** A `/JS` stream has the encodings of a text string (ISO 32000-1, 7.9.3 and 12.6.4.16; #1155). */
class ScriptStreamTest {

    private val script = "this.getField('t').value = 'caf\u00E9';"

    private fun utf16(text: String): ByteArray =
        byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.flatMap { listOf((it.code shr 8).toByte(), it.code.toByte()) }.toByteArray()

    /** A form whose open action, document script and mouse up script of `t` are one stream of [bytes]. */
    private fun form(bytes: ByteArray): PdfDocument {
        val hex = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') } + ">"
        val action = "<< /S /JavaScript /JS 5 0 R >>"
        return PdfDocument.open(
            pdfOf(
                "<< /Type /Catalog /Pages 2 0 R /OpenAction $action /Names << /JavaScript << /Names [(lib) $action] >> >> /AcroForm << /Fields [4 0 R] >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 400 400] >>",
                "<< /Type /Page /Parent 2 0 R /Annots [4 0 R] >>",
                "<< /Type /Annot /Subtype /Widget /FT /Tx /T (t) /V () /Rect [0 0 90 20] /AA << /U $action >> >>",
                "<< /Length ${hex.length} /Filter /ASCIIHexDecode >>\nstream\n$hex\nendstream",
            ),
        )
    }

    @Test
    fun a_script_stream_reads_in_each_encoding_of_a_text_string(): TestResult = scriptTest {
        for ((name, bytes) in listOf(
            "UTF-16BE" to utf16(script),
            "PDFDocEncoding" to ByteArray(script.length) { script[it].code.toByte() },
            "UTF-8 with a mark" to "\uFEFF$script".encodeToByteArray(),
            "UTF-8 without a mark" to script.encodeToByteArray(),
        )) {
            val document = form(bytes)
            assertEquals(script, (document.openAction as PdfAction.JavaScript).script, "$name, open action")
            assertEquals(mapOf("lib" to script), document.documentJavaScripts, "$name, document script")
            val field = document.formField("t")!!
            assertEquals(script, (field.additionalActions?.mouseUp as PdfAction.JavaScript).script, "$name, field action")
            PdfScriptRunner(document).use { runner ->
                assertEquals(emptyList(), runner.runDocumentOpen(), name)
                assertEquals("caf\u00E9", runner.formState.value("t"), name)
            }
        }
    }
}
