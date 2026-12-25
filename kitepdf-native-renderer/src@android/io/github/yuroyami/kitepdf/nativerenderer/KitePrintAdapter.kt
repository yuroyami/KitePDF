package io.github.yuroyami.kitepdf.nativerenderer

import android.content.Context
import android.graphics.pdf.PdfDocument as AndroidPdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfFormState
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.PdfViewerPreferences
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Prints a document with Android's print framework (#951): a [PrintDocumentAdapter] that draws
 * each page through [AndroidNativeCanvas] onto the canvas of a PDF page the print service
 * receives, so text, paths and most shadings stay vector, and only images and meshes go as pixels, at
 * 300 dots per inch.
 *
 * The pages lay out and draw on a thread of the adapter's own, so a long document does not freeze the
 * app (#1056). The document must stay open until the print framework calls [onFinish].
 *
 * Each page is centred on the paper the reader picked, inside its margins, and scaled to fit,
 * unless [fit] is false, which prints at 100%. A PDF page draws as it prints
 * ([PdfPage.renderForPrint]): annotations by their Print flag, the layers in their print states
 * and the form from [formState]. A page of another format draws as it shows.
 *
 * ```kotlin
 * KitePrintAdapter.print(context, doc, jobName = "Statement")
 * ```
 */
public class KitePrintAdapter(
    private val document: KiteDocument,
    private val formState: PdfFormState? = null,
    /** False prints each page at 100%, as `/PrintScaling /None` asks; the default follows the file (ISO 32000-1, 12.2). */
    private val fit: Boolean = (document as? PdfDocument)?.viewerPreferences?.printScaling != PdfViewerPreferences.PrintScaling.None,
    private val jobName: String = "document",
) : PrintDocumentAdapter() {

    private var attributes: PrintAttributes? = null

    /**
     * Where the pages lay out and draw: the framework calls [onLayout] and [onWrite] on the main thread and
     * takes their answers from any other. One thread, so a write that was cancelled ends before the next.
     */
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "kitepdf-print").apply { isDaemon = true } }

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        attributes = newAttributes
        val answer = Answer(cancellationSignal) { callback.onLayoutCancelled() }
        worker.execute {
            // The page count of a book lays out every chapter.
            val info = try {
                PrintDocumentInfo.Builder(fileName(jobName))
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(document.pageCount)
                    .build()
            } catch (e: Exception) {
                if (answer.claim()) callback.onLayoutFailed(e.message)
                return@execute
            }
            if (answer.claim()) callback.onLayoutFinished(info, newAttributes != oldAttributes)
        }
    }

    override fun onWrite(
        pages: Array<out PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal,
        callback: WriteResultCallback,
    ) {
        val media = attributes?.mediaSize ?: PrintAttributes.MediaSize.ISO_A4
        val margins = attributes?.minMargins ?: PrintAttributes.Margins.NO_MARGINS
        val answer = Answer(cancellationSignal) { callback.onWriteCancelled() }
        worker.execute {
            val wanted = try {
                (0 until document.pageCount).filter { index -> pages.any { it.contains(index) } }.also { wanted ->
                    // The framework closes the file once it has an answer, so a cancelled write leaves it alone.
                    val open = {
                        if (!answer.claim()) throw CancelledPrint()
                        FileOutputStream(destination.fileDescriptor)
                    }
                    writePages(document, wanted, Paper.of(media, margins), fit, formState, open) { answer.given }
                }
            } catch (_: CancelledPrint) {
                return@execute
            } catch (e: Exception) {
                // Before the file opens the answer is still to take, unless the reader cancelled.
                if (answer.claim() || answer.claimed) callback.onWriteFailed(e.message)
                return@execute
            }
            callback.onWriteFinished(ranges(wanted))
        }
    }

    /** Ends the drawing thread. A print that the framework no longer waits for stops at its next page. */
    override fun onFinish() {
        worker.shutdown()
    }

    /**
     * Who answers a call of the framework, which takes one answer: the worker, once it [claim]s it, or
     * [cancelled] at the moment the reader cancels, while a page may still draw (#1056).
     */
    private class Answer(signal: CancellationSignal, cancelled: () -> Unit) {
        private val state = AtomicInteger(OPEN)

        /** Whether the worker has the answer. */
        val claimed: Boolean get() = state.get() == CLAIMED

        /** Whether the reader cancelled, so nothing waits for the pages. */
        val given: Boolean get() = state.get() == CANCELLED

        init {
            // The listener runs at once on a signal that is already cancelled.
            signal.setOnCancelListener { if (state.compareAndSet(OPEN, CANCELLED)) cancelled() }
        }

        /** Takes the answer for the worker, or returns false when it is no longer open. */
        fun claim(): Boolean = state.compareAndSet(OPEN, CLAIMED)

        private companion object {
            const val OPEN = 0
            const val CLAIMED = 1
            const val CANCELLED = 2
        }
    }

    /** A sheet in points: its size and the printable area inside its margins. */
    internal class Paper(val width: Int, val height: Int, val left: Double, val top: Double, val right: Double, val bottom: Double) {
        companion object {
            /** [media] in points, 72 to the inch, as Android's mils are thousandths of an inch. */
            fun of(media: PrintAttributes.MediaSize, margins: PrintAttributes.Margins): Paper = Paper(
                mils(media.widthMils).toInt(), mils(media.heightMils).toInt(),
                mils(margins.leftMils), mils(margins.topMils), mils(margins.rightMils), mils(margins.bottomMils),
            )

            private fun mils(value: Int): Double = value * 72.0 / 1000.0
        }
    }

    private class CancelledPrint : Exception()

    public companion object {
        /**
         * Opens Android's print dialog for [document] through [PrintManager]. The reader picks the
         * printer, the paper and the pages, and can cancel.
         */
        public fun print(context: Context, document: KiteDocument, jobName: String = "document", formState: PdfFormState? = null) {
            val manager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
            manager.print(jobName, KitePrintAdapter(document, formState, jobName = jobName), null)
        }

        /**
         * Draws pages [indices] of [document] onto sheets of [paper], one page a sheet, and writes the
         * PDF that the print service takes to the stream that [open] gives once every page is drawn.
         * [cancelled] is asked before each page.
         */
        internal fun writePages(
            document: KiteDocument,
            indices: List<Int>,
            paper: Paper,
            fit: Boolean,
            formState: PdfFormState?,
            open: () -> OutputStream,
            cancelled: () -> Boolean = { false },
        ) {
            val pdf = AndroidPdfDocument()
            try {
                for ((sheet, index) in indices.withIndex()) {
                    if (cancelled()) throw CancelledPrint()
                    val page = document.pages[index]
                    val printed = pdf.startPage(AndroidPdfDocument.PageInfo.Builder(paper.width, paper.height, sheet + 1).create())
                    drawSheet(printed.canvas, page, paper, fit, formState)
                    pdf.finishPage(printed)
                }
                open().use { pdf.writeTo(it) }
            } finally {
                pdf.close()
            }
        }

        /** The dots in a point at the resolution that images, masks and meshes print at: 300 to the inch. */
        private const val DOTS_PER_POINT = 300.0 / 72.0

        /**
         * Draws [page] on [canvas], a sheet of [paper] in points: centred inside the margins, and
         * scaled to fit them when [fit] is true.
         */
        internal fun drawSheet(canvas: android.graphics.Canvas, page: io.github.yuroyami.kitepdf.core.KitePage, paper: Paper, fit: Boolean, formState: PdfFormState?) {
            val w = page.displayWidth
            val h = page.displayHeight
            if (w <= 0.0 || h <= 0.0) return
            val areaW = paper.width - paper.left - paper.right
            val areaH = paper.height - paper.top - paper.bottom
            val scale = if (fit) minOf(areaW / w, areaH / h) else 1.0
            val dx = paper.left + (areaW - w * scale) / 2
            val dy = paper.top + (areaH - h * scale) / 2
            val fitted = KiteMatrix.translation(dx, dy).concat(KiteMatrix.scaling(scale, scale).concat(page.displayToDeviceBase()))
            // The sheet counts in points. The page draws in dots of the print resolution, so an image, a mask or
            // a mesh keeps the pixels that a printer can show, and a hairline is one dot (#1335, #1336).
            val ctm = KiteMatrix.scaling(DOTS_PER_POINT, DOTS_PER_POINT).concat(fitted)
            canvas.save()
            try {
                canvas.scale((1 / DOTS_PER_POINT).toFloat(), (1 / DOTS_PER_POINT).toFloat())
                val kite = AndroidNativeCanvas(canvas).apply { outputScale = DOTS_PER_POINT }
                if (page is PdfPage) page.renderForPrint(kite, ctm, formState) else page.renderTo(kite, ctm)
            } finally {
                canvas.restore()
            }
        }

        /** [indices], ascending, as the fewest page ranges. */
        internal fun ranges(indices: List<Int>): Array<PageRange> {
            val out = ArrayList<PageRange>()
            var start = -1
            var last = -1
            for (i in indices) {
                if (start >= 0 && i == last + 1) { last = i; continue }
                if (start >= 0) out += PageRange(start, last)
                start = i; last = i
            }
            if (start >= 0) out += PageRange(start, last)
            return out.toTypedArray()
        }

        private fun fileName(job: String): String = job.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "document" } + ".pdf"
    }
}

private fun PageRange.contains(index: Int): Boolean = this == PageRange.ALL_PAGES || index in start..end
