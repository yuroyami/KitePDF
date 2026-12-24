package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.drawUnpaintedText
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.math.abs

/** A drawing that is a form of the file, [width] by [height] points with y down. */
internal class PlacedDrawing(val form: PdfReference, val width: Double, val height: Double, val hasTransparency: Boolean)

/** A drawing that is the content of a page of its own. */
internal class DrawnPage(val content: ByteArray, val resources: PdfDictionary, val hasTransparency: Boolean)

/** Turns the pages of other documents and the drawings of an app into forms and page contents. */
internal class PlacedDrawings(private val pool: DrawingPool) {

    private data class Key(val page: KitePage, val version: Int, val options: PdfDrawingOptions, val scale: Double)

    private val forms = HashMap<Key, PlacedDrawing>()

    /** [page] as a form, once for the document however often it is drawn. */
    fun form(page: KitePage, scale: Double): PlacedDrawing {
        PdfCanvas.requireSize(page.displayWidth, page.displayHeight)
        // The scale matters only to what becomes pixels. In steps of two, so that two sizes nearly the same share a form.
        var step = 1.0
        while (step < scale && step < 16) step *= 2
        while (step / 2 >= scale && step > 1.0 / 16) step /= 2
        page.loadContent()
        val key = Key(page, page.contentVersion, pool.options, step)
        return forms.getOrPut(key) { form(canvasOf(page, step), logicalText = page !is PdfPage) }
    }

    fun form(canvas: PdfCanvas, logicalText: Boolean = true): PlacedDrawing {
        val items = canvas.list.items
        val box = KiteRectangle(0.0, 0.0, canvas.width, canvas.height)
        var transparent = false
        val form = pool.form(box, isolated = !DrawingWriter.blends(items), knockout = false, digitsFor(maxOf(canvas.width, canvas.height)), gray = false, logicalText) {
            it.items(items)
            transparent = it.hasTransparency
        }
        return PlacedDrawing(form, canvas.width, canvas.height, transparent)
    }

    fun canvasOf(page: KitePage, scale: Double): PdfCanvas {
        page.loadContent()
        return PdfCanvas.of(page.displayWidth, page.displayHeight, pool.options, scale).also {
            page.renderTo(it, page.displayToDeviceBase())
            // The text of a scan and the like, which a reader searches and nobody sees.
            if (!pool.options.textAsOutlines) page.drawUnpaintedText(it.list, it.list)
        }
    }

    fun canvas(width: Double, height: Double, draw: (KiteCanvas, KiteMatrix) -> Unit): PdfCanvas =
        PdfCanvas.of(width, height, pool.options).also { draw(it, KiteMatrix.IDENTITY) }

    /** [canvas] as the content of a page, where [fit] puts it. [ofPdf] says that it is a page of a PDF already. */
    fun page(canvas: PdfCanvas, fit: Fit, ofPdf: Boolean): DrawnPage {
        val box = KiteRectangle(0.0, 0.0, canvas.width, canvas.height)
        val digits = digitsFor(maxOf(canvas.width, canvas.height))
        val writer = DrawingWriter(pool, digits, box, gray = false, logicalText = !ofPdf, inForm = false)
        // Other formats draw on white paper, and what blends there blends with the white. A page of a PDF
        // is transparent until it is done (ISO 32000-1, 11.4.7), so there the paper has to be drawn.
        if (!ofPdf && DrawingWriter.blends(canvas.list.items)) writer.paper(RgbColor.WHITE)
        writer.items(canvas.list.items)
        val body = writer.toByteArray()
        val head = StringBuilder()
        // The page was cut to its own box where it came from, so nothing may show beside it here.
        if (fit.hasMargin) head.append("${fit.left.short(4)} ${fit.bottom.short(4)} ${(canvas.width * fit.scale).short(4)} ${(canvas.height * fit.scale).short(4)} re\nW n\n")
        val top = (fit.bottom + canvas.height * fit.scale).short(4)
        head.append("${fit.scale.precise()} 0 0 ${(-fit.scale).precise()} ${fit.left.short(4)} $top cm\n")
        return DrawnPage(head.toString().encodeToByteArray() + body, writer.resources(), writer.hasTransparency)
    }
}

/** Where a drawing of [drawnHeight] points stands on a page of a PDF: enlarged by [scale], its lower left corner at ([left], [bottom]). */
internal class Fit(val scale: Double, val left: Double, val bottom: Double, private val drawnHeight: Double) {

    val hasMargin: Boolean get() = abs(left) > 1e-3 || abs(bottom) > 1e-3

    /** The height on the page of [y], which runs down from the top of the drawing. */
    fun top(y: Double): Double = bottom + (drawnHeight - y) * scale

    fun rectangle(r: KiteRectangle): KiteRectangle =
        KiteRectangle(left + minOf(r.left, r.right) * scale, top(maxOf(r.top, r.bottom)), left + maxOf(r.left, r.right) * scale, top(minOf(r.top, r.bottom)))

    companion object {
        /** A drawing of [w] by [h] as large as it goes on a page of [width] by [height], in the middle. */
        fun into(w: Double, h: Double, width: Double, height: Double): Fit {
            val scale = minOf(width / w, height / h)
            return Fit(scale, maxOf(0.0, (width - w * scale) / 2), maxOf(0.0, (height - h * scale) / 2), h)
        }
    }
}

/** How a [ContentStreamBuilder] gets a drawing into the file: the name of its form in the resources, and the form. */
internal interface DrawingResolver {
    fun page(page: KitePage, scale: Double): Pair<String, PlacedDrawing>
    fun drawn(width: Double, height: Double, draw: (KiteCanvas, KiteMatrix) -> Unit): Pair<String, PlacedDrawing>

    /** For a content stream whose owner takes no drawings. */
    object None : DrawingResolver {
        override fun page(page: KitePage, scale: Double): Nothing = refuse()
        override fun drawn(width: Double, height: Double, draw: (KiteCanvas, KiteMatrix) -> Unit): Nothing = refuse()
        private fun refuse(): Nothing = throw UnsupportedOperationException(
            "drawing() is only available via PdfBuilder.page { } and PdfEditor.stampPage { }; this context doesn't register form resources.",
        )
    }
}

/** A [DrawingResolver] that names each form once with [name]. */
internal class NamedDrawings(private val drawings: PlacedDrawings, private val name: () -> String) : DrawingResolver {
    val names: LinkedHashMap<PdfReference, String> = LinkedHashMap()

    private fun named(drawing: PlacedDrawing) = names.getOrPut(drawing.form, name) to drawing

    override fun page(page: KitePage, scale: Double): Pair<String, PlacedDrawing> = named(drawings.form(page, scale))
    override fun drawn(width: Double, height: Double, draw: (KiteCanvas, KiteMatrix) -> Unit): Pair<String, PlacedDrawing> =
        named(drawings.form(drawings.canvas(width, height, draw)))
}
