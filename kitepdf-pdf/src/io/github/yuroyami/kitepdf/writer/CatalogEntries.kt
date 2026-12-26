package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PdfViewerPreferences
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfNull
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfString

/** The `/ViewerPreferences` of [p] (ISO 32000-1, 12.2, Table 150): only what differs from the default. */
internal fun viewerPreferencesOf(p: PdfViewerPreferences): PdfDictionary {
    require(p.nonFullScreenPageMode.name in setOf("UseNone", "UseOutlines", "UseThumbs", "UseOC")) {
        "nonFullScreenPageMode must be UseNone, UseOutlines, UseThumbs or UseOC, got ${p.nonFullScreenPageMode}"
    }
    require(p.numCopies >= 1) { "numCopies must be at least 1, got ${p.numCopies}" }
    require(p.printPageRange.all { it.first >= 1 && it.last >= it.first }) { "printPageRange counts pages from 1, got ${p.printPageRange}" }
    val d = PdfViewerPreferences.DEFAULT
    val out = LinkedHashMap<String, PdfObject>()
    fun flag(key: String, on: Boolean) { if (on) out[key] = pdfTrue }
    fun name(key: String, value: Enum<*>, usual: Enum<*>, written: String = value.name) { if (value != usual) out[key] = PdfName(written) }
    flag("HideToolbar", p.hideToolbar)
    flag("HideMenubar", p.hideMenubar)
    flag("HideWindowUI", p.hideWindowUI)
    flag("FitWindow", p.fitWindow)
    flag("CenterWindow", p.centerWindow)
    flag("DisplayDocTitle", p.displayDocTitle)
    name("NonFullScreenPageMode", p.nonFullScreenPageMode, d.nonFullScreenPageMode)
    name("Direction", p.direction, d.direction, "R2L")
    name("ViewArea", p.viewArea, d.viewArea)
    name("ViewClip", p.viewClip, d.viewClip)
    name("PrintArea", p.printArea, d.printArea)
    name("PrintClip", p.printClip, d.printClip)
    name("PrintScaling", p.printScaling, d.printScaling)
    name("Duplex", p.duplex, d.duplex)
    flag("PickTrayByPDFSize", p.pickTrayByPdfSize)
    if (p.numCopies != 1) out["NumCopies"] = PdfInt(p.numCopies.toLong())
    if (p.printPageRange.isNotEmpty()) out["PrintPageRange"] = PdfArray(p.printPageRange.flatMap { listOf(PdfInt(it.first.toLong()), PdfInt(it.last.toLong())) })
    return PdfDictionary(out)
}

/** A link annotation (12.5.6.5) over [rect] with [entries], which say where it leads. It draws no border. */
internal fun linkAnnotation(rect: KiteRectangle, entries: Map<String, PdfObject>): PdfDictionary {
    val r = rect.normalized()
    val dict = LinkedHashMap<String, PdfObject>()
    dict["Type"] = PdfName("Annot")
    dict["Subtype"] = PdfName("Link")
    dict["Rect"] = pdfNumbers(r.left.rounded(3), r.bottom.rounded(3), r.right.rounded(3), r.top.rounded(3))
    // Print, so that a page keeps the same annotations on paper, which PDF/A asks of each.
    dict["F"] = PdfInt(4)
    dict["Border"] = pdfNumbers(0.0, 0.0, 0.0)
    dict.putAll(entries)
    return PdfDictionary(dict)
}

/** The entries of a link that leads to the address [uri] (12.6.4.7). */
internal fun uriAction(uri: String): Map<String, PdfObject> =
    mapOf("A" to PdfDictionary(linkedMapOf("S" to PdfName("URI"), "URI" to PdfString(asciiUri(uri).encodeToByteArray()))))

/** The entries of a link that leads to [page], with the height [top] at the top of the window (12.3.2.2). */
internal fun destination(page: PdfReference, top: Double?): Map<String, PdfObject> =
    mapOf("Dest" to PdfArray(if (top == null) listOf(page, PdfName("Fit")) else listOf(page, PdfName("XYZ"), PdfNull, pdfNumber(top.rounded(3)), PdfNull)))

/** [uri] in the 7-bit characters that a PDF asks for (Table 206), the others percent-encoded as UTF-8 (RFC 3987, 3.1). */
private fun asciiUri(uri: String): String {
    if (uri.all { it.code in 0x21..0x7E }) return uri
    val out = StringBuilder()
    for (b in uri.encodeToByteArray()) {
        val v = b.toInt() and 0xFF
        if (v in 0x21..0x7E) out.append(v.toChar()) else out.append('%').append(HEX[v ushr 4]).append(HEX[v and 15])
    }
    return out.toString()
}

private const val HEX = "0123456789ABCDEF"
