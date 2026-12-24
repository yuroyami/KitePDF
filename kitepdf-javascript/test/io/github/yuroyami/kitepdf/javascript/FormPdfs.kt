package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfAction
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary

/** A PDF whose objects are [bodies], numbered from 1. Object 1 is the catalog. The text is ASCII. */
internal fun pdfOf(vararg bodies: String): ByteArray {
    val sb = StringBuilder("%PDF-1.7\n")
    val offsets = ArrayList<Int>()
    for ((index, body) in bodies.withIndex()) {
        offsets.add(sb.length)
        sb.append("${index + 1} 0 obj\n$body\nendobj\n")
    }
    val xref = sb.length
    sb.append("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
    for (offset in offsets) sb.append("${offset.toString().padStart(10, '0')} 00000 n \n")
    sb.append("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
    return sb.toString().encodeToByteArray()
}

/** [source] as a JavaScript action, with [next] as the action after it. */
internal fun jsAction(source: String, next: String? = null): String {
    val escaped = source.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
    return "<< /S /JavaScript /JS ($escaped)${next?.let { " /Next $it" }.orEmpty()} >>"
}

/**
 * A one-page form. Field number i of [fields] is object 4 + i, a widget and field in one, and gets
 * what its text says next to `/Rect`. [order] names the objects of `/CO`, and [catalog] adds to the catalog.
 */
internal fun formPdf(vararg fields: String, order: String? = null, catalog: String = ""): ByteArray {
    val refs = fields.indices.joinToString(" ") { "${4 + it} 0 R" }
    return pdfOf(
        "<< /Type /Catalog /Pages 2 0 R $catalog /AcroForm << /Fields [$refs] ${order?.let { "/CO [$it]" }.orEmpty()} /DA (/Helv 0 Tf 0 g) >> >>",
        "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 400 400] >>",
        "<< /Type /Page /Parent 2 0 R /Annots [$refs] >>",
        *Array(fields.size) { "<< /Type /Annot /Subtype /Widget /Rect [20 ${20 + it * 30} 120 ${40 + it * 30}] ${fields[it]} >>" },
    )
}

/** A text field named [name] with the scripts of [actions], keyed by trigger, such as `K` or `C`. */
internal fun textField(name: String, value: String = "", vararg actions: Pair<String, String>): String =
    "/FT /Tx /T ($name) /V ($value) /AA << ${actions.joinToString(" ") { (key, source) -> "/$key ${jsAction(source)}" }} >>"

/**
 * A form with the field `choice`, whose [states] are the on states of its widgets, and the text field `log`.
 * [flags] is `/Ff`: 49152 for radio buttons, 0 for check boxes. The widgets are objects 6 and up.
 */
internal fun buttonsPdf(states: List<String>, flags: Int = 49152, value: String = "Off"): ByteArray {
    val kids = states.indices.joinToString(" ") { "${6 + it} 0 R" }
    return pdfOf(
        "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 5 0 R] >> >>",
        "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 400 400] >>",
        "<< /Type /Page /Parent 2 0 R /Annots [5 0 R $kids] >>",
        "<< /FT /Btn /Ff $flags /T (choice) /V /$value /DV /$value /Kids [$kids] >>",
        "<< /Type /Annot /Subtype /Widget /FT /Tx /T (log) /V () /Rect [10 300 90 320] >>",
        *Array(states.size) {
            "<< /Type /Annot /Subtype /Widget /Parent 4 0 R /Rect [${10 + it * 50} 10 ${30 + it * 50} 30] " +
                "/AP << /N << /${states[it]} << /Length 0 >> /Off << /Length 0 >> >> >> >>"
        },
    )
}

/** Runs [source] as an action of the runner's document. */
internal fun PdfScriptRunner.js(source: String): String? = run(PdfAction.JavaScript(source, PdfDictionary(emptyMap())))

/** What [expression] gives in a document with no fields. */
internal fun evalInDocument(expression: String): String? = PdfScriptRunner(PdfDocument.open(formPdf())).use { runner ->
    runner.js(expression).also { check(runner.failures.isEmpty()) { runner.failures.toString() } }
}
