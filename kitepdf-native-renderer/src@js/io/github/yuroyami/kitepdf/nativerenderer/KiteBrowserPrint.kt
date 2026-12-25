package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfFormState
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.PdfViewerPreferences
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import kotlinx.browser.window
import org.w3c.dom.CanvasRenderingContext2D
import org.w3c.dom.HTMLCanvasElement
import org.w3c.dom.HTMLElement
import kotlin.math.ceil

/**
 * Prints a document from a web page (#951): each page drawn onto a canvas of its own through
 * [Canvas2dCanvas], in an element that only the print shows, and then the browser's
 * `window.print()`. A PDF page draws as it prints ([PdfPage.renderForPrint]); a page of another
 * format draws as it shows.
 *
 * The browser's print dialog sets the paper, the copies and the pages. The print asks for a sheet of
 * each page's own size, and on paper that is smaller a page shrinks to fit it, unless the PDF asks for
 * `/PrintScaling /None` (ISO 32000-1, 12.2). A page is drawn at 150 dots
 * per inch by default, so that text prints sharp, which is about 8.4 MB of canvas for a Letter page.
 *
 * ```kotlin
 * KiteBrowserPrint.print(doc)
 * ```
 */
public object KiteBrowserPrint {

    /** The class of the element [print] adds to the page, which a stylesheet can style further. */
    public const val CONTAINER_CLASS: String = "kitepdf-print"

    /**
     * An element with one canvas for each page of [document], drawn at [dpi], each sized in points
     * and followed by a page break. [print] adds it to the page; a host that prints in its own way
     * can do so too. Every page is drawn before this returns, where [print] lets the browser work
     * between two pages.
     */
    public fun printableElement(document: KiteDocument, dpi: Double = 150.0, formState: PdfFormState? = null): HTMLElement {
        val sheets = Sheets(document, dpi, formState)
        while (sheets.drawNext()) Unit
        return sheets.container
    }

    /** The printable element of a document as it fills, one canvas for each [drawNext]. */
    internal class Sheets(private val document: KiteDocument, dpi: Double, private val formState: PdfFormState?) {
        init { require(dpi > 0.0) { "dpi must be positive, not $dpi" } }

        private val scale = dpi / 72.0
        private val fit = fits(document)
        private val names = sheetNames(document)
        private val first = document.pages.firstOrNull()
        private var next = 0

        val container = (kotlinx.browser.document.createElement("div") as HTMLElement).also { it.className = CONTAINER_CLASS }

        /** Draws the next page, or returns false when the document has no more. */
        fun drawNext(): Boolean {
            val page = document.pages.getOrNull(next++) ?: return false
            container.appendChild(canvasOf(page))
            return true
        }

        private fun canvasOf(page: KitePage): HTMLCanvasElement {
            val w = page.displayWidth
            val h = page.displayHeight
            val canvas = kotlinx.browser.document.createElement("canvas") as HTMLCanvasElement
            canvas.width = maxOf(1, ceil(w * scale).toInt())
            canvas.height = maxOf(1, ceil(h * scale).toInt())
            canvas.style.width = "${w}pt"
            canvas.style.height = "${h}pt"
            canvas.style.display = "block"
            canvas.style.setProperty("margin", "0 auto")
            if (fit) {
                // No larger than the sheet. The browser measures vh by the first sheet, so a page of another
                // height takes its share of that. On sheets of the pages' own sizes nothing shrinks.
                val share = first?.displayHeight?.takeIf { it > 0.0 }?.let { h / it } ?: 1.0
                canvas.style.setProperty("max-width", "100%")
                canvas.style.setProperty("max-height", "calc(100vh * $share)")
                canvas.style.setProperty("object-fit", "contain")
            }
            names[w to h]?.let { canvas.style.setProperty("page", it) }
            canvas.style.setProperty("break-after", "page")
            canvas.style.setProperty("page-break-after", "always")
            val ctx = canvas.getContext("2d") as CanvasRenderingContext2D
            ctx.fillStyle = "white"
            ctx.fillRect(0.0, 0.0, canvas.width.toDouble(), canvas.height.toDouble())
            val ctm = KiteMatrix.scaling(scale, scale).concat(page.displayToDeviceBase())
            val target = Canvas2dCanvas(ctx)
            if (page is PdfPage) page.renderForPrint(target, ctm, formState) else page.renderTo(target, ctm)
            return canvas
        }
    }

    /**
     * Prints [document] with the browser's print dialog. The dialog opens once every page is drawn, one
     * at a time with a return to the browser between two, so this returns before it opens (#1056). While
     * the dialog is open the page shows only the document's pages, which a print stylesheet hides on
     * screen; both go when the print ends, or at once if the browser never says it ended.
     */
    public fun print(document: KiteDocument, dpi: Double = 150.0, formState: PdfFormState? = null) {
        val sheets = Sheets(document, dpi, formState)
        drawInTurns(sheets) { show(document, sheets.container) }
    }

    /** Draws the pages of [sheets], each in a task of its own so that the browser works between two, and then calls [done]. */
    internal fun drawInTurns(sheets: Sheets, done: () -> Unit) {
        if (sheets.drawNext()) window.setTimeout({ drawInTurns(sheets, done) }, 0) else done()
    }

    private fun show(document: KiteDocument, container: HTMLElement) {
        val style = kotlinx.browser.document.createElement("style") as HTMLElement
        style.textContent = printStyle(document)
        val body = kotlinx.browser.document.body ?: return
        body.appendChild(style)
        body.appendChild(container)
        var cleaned = false
        fun cleanUp() {
            if (cleaned) return
            cleaned = true
            container.parentNode?.removeChild(container)
            style.parentNode?.removeChild(style)
        }
        window.addEventListener("afterprint", { cleanUp() })
        try {
            window.print()
        } finally {
            // Browsers whose print() returns once the dialog closes get no afterprint the page can wait for.
            window.setTimeout({ cleanUp() }, 1000)
        }
    }

    /** Whether the pages shrink to the paper: `/PrintScaling /None` prints them at 100% (ISO 32000-1, 12.2). */
    private fun fits(document: KiteDocument): Boolean =
        (document as? PdfDocument)?.viewerPreferences?.printScaling != PdfViewerPreferences.PrintScaling.None

    /** A name for the sheet of each page size of [document], which its canvases ask for by the CSS property `page`. */
    private fun sheetNames(document: KiteDocument): Map<Pair<Double, Double>, String> =
        document.pages.map { it.displayWidth to it.displayHeight }.distinct()
            .filter { (w, h) -> w > 0.0 && h > 0.0 }
            .withIndex().associate { (i, size) -> size to "$CONTAINER_CLASS-${i + 1}" }

    /**
     * The style sheet of a print of [document]: only its pages show, each on a sheet of its own size (CSS
     * Paged Media 3, 7.1). A browser without named pages takes the size of the first page for all, and
     * there every page fits one sheet.
     */
    internal fun printStyle(document: KiteDocument): String {
        val names = sheetNames(document)
        fun size(s: Pair<Double, Double>) = "size: ${s.first}pt ${s.second}pt;"
        val all = names.keys.firstOrNull()?.let { size(it) }.orEmpty()
        val sheets = names.entries.joinToString("\n") { (s, name) -> "@page $name { ${size(s)} margin: 0; }" }
        val fallback = if (fits(document)) "@supports not (page: auto) { .$CONTAINER_CLASS > canvas { max-height: 100vh !important; } }" else ""
        return """
            |@media screen { .$CONTAINER_CLASS { display: none !important; } }
            |@media print {
            |  html, body { margin: 0 !important; padding: 0 !important; }
            |  body > *:not(.$CONTAINER_CLASS) { display: none !important; }
            |  .$CONTAINER_CLASS { display: block !important; }
            |}
            |$fallback
            |@page { $all margin: 0; }
            |$sheets
        """.trimMargin()
    }
}
