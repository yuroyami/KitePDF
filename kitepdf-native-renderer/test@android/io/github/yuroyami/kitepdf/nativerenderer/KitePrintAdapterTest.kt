package io.github.yuroyami.kitepdf.nativerenderer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.RecordingLayout
import android.print.RecordingWrite
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.writer.PdfImage
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.StandardFont
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.BlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [KitePrintAdapter] writes the PDF that Android's print service takes (#951): one sheet of the
 * picked paper a page, each page fitted and centred inside the margins, in the order asked.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 35])
class KitePrintAdapterTest {

    private fun document(): PdfDocument = PdfDocument.open(
        PdfBuilder()
            .page(width = 612.0, height = 792.0) {
                setFillRgb(1.0, 0.0, 0.0)
                rectangle(72.0, 72.0, 200.0, 100.0)
                fill()
                text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "first page")
            }
            .page(width = 400.0, height = 200.0) { text(StandardFont.Helvetica, 18.0, 40.0, 100.0, "second page") }
            .page(width = 300.0, height = 300.0) { text(StandardFont.Helvetica, 18.0, 40.0, 100.0, "third page") }
            .build(),
    )

    /** Page [index] drawn on a white US Letter sheet with half-inch margins, as ARGB pixels. */
    private fun sheet(index: Int, fit: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(612, 792, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap).apply { drawColor(Color.WHITE) }
        KitePrintAdapter.drawSheet(canvas, document().pages[index], KitePrintAdapter.Paper(612, 792, 36.0, 36.0, 36.0, 36.0), fit, null)
        return bitmap
    }

    @Test
    fun a_page_is_fitted_and_centred_inside_the_margins() {
        // The 612 x 792 page fits 540 x 720 at 540/612, so it is 540 wide and 698.8 high at x 36,
        // y 46.6. Its red box, x 72..272 and y 620..720 from the top, lands at x 99.5..276, y 593.6..681.8.
        val fitted = sheet(0, fit = true)
        assertEquals(Color.RED, fitted.getPixel(180, 640), "the box, fitted")
        assertEquals(Color.WHITE, fitted.getPixel(100, 700), "below the fitted box")
        assertEquals(Color.WHITE, fitted.getPixel(20, 400), "the left margin")
        // At 100% the page is centred and overflows the margins: its box is at x 72..272, y 620..720.
        val actual = sheet(0, fit = false)
        assertEquals(Color.RED, actual.getPixel(100, 700), "the box at 100%")
        assertEquals(Color.WHITE, actual.getPixel(180, 600), "above the box at 100%")
    }

    /** One sheet of [w] by [h] points that [draw] paints. */
    private class DrawnPage(w: Double, h: Double, private val draw: (KiteCanvas, KiteMatrix) -> Unit) : KitePage {
        override val displayWidth = w
        override val displayHeight = h
        override fun displayToDeviceBase(): KiteMatrix = KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, displayHeight)
        override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) = draw(canvas, deviceCtm)
    }

    private fun documentOf(vararg sheets: KitePage): KiteDocument = object : KiteDocument {
        override val pageCount get() = sheets.size
        override val pages = sheets.toList()
    }

    /** A Letter page scanned at 300 dots per inch. */
    private fun scan(): PdfDocument {
        val image = PdfImage.gray(ByteArray(2550 * 3300) { (it / 7).toByte() }, 2550, 3300)
        return PdfDocument.open(PdfBuilder().page(width = 612.0, height = 792.0) { drawImage(image, 0.0, 0.0, 612.0, 792.0) }.build())
    }

    /** The largest /Width and /Height that the objects of a PDF name: those of its image. */
    private fun imageSize(pdf: ByteArray): Pair<Int, Int> {
        val text = pdf.decodeToString()
        fun largest(key: String) = Regex("/$key (\\d+)").findAll(text).maxOf { it.groupValues[1].toInt() }
        return largest("Width") to largest("Height")
    }

    /** The widths in points of the lines that the first page of [pdf] strokes. */
    private fun lineWidths(pdf: ByteArray): List<Double> {
        val page = PdfDocument.open(pdf).pages[0]
        val calls = RecordingCanvas().also { page.renderTo(it, page.displayToDeviceBase()) }.calls
        return calls.filterIsInstance<RecordingCanvas.Call.Stroke>().map { it.lineWidth * sqrt(abs(it.ctm.a * it.ctm.d - it.ctm.b * it.ctm.c)) }
    }

    private fun written(document: KiteDocument): ByteArray {
        val out = ByteArrayOutputStream()
        KitePrintAdapter.writePages(document, document.pages.indices.toList(), KitePrintAdapter.Paper(612, 792, 0.0, 0.0, 0.0, 0.0), true, null, { out })
        return out.toByteArray()
    }

    /** The sheet of a PDF counts in points, and an image kept one pixel a point (#1335). */
    @Test
    fun an_image_prints_with_the_pixels_of_a_print_resolution() {
        assertEquals(2550 to 3300, imageSize(written(scan())))
    }

    /** ISO 32000-1, 8.4.3.2: a line of width 0 is the thinnest that the printer draws, not a point (#1336). */
    @Test
    fun a_hairline_prints_thinner_than_a_point() {
        val page = PdfDocument.open(PdfBuilder().page(width = 612.0, height = 792.0) { raw("0 w 0 G 20 100 m 180 100 l S\n") }.build())
        val widths = lineWidths(written(page))
        assertTrue(widths.isNotEmpty() && widths.all { it <= 0.25 }, "the widths are $widths")
    }

    /** The answers of [adapter] to a write of every page, as they come. */
    private fun write(adapter: KitePrintAdapter, signal: CancellationSignal): BlockingQueue<String> {
        val answers = LinkedBlockingQueue<String>()
        val file = File.createTempFile("kitepdf", ".pdf").apply { deleteOnExit() }
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
        adapter.onWrite(arrayOf(PageRange.ALL_PAGES), descriptor, signal, RecordingWrite { answers += it })
        return answers
    }

    /** The framework calls on the main thread, which must stay free while the pages draw (#1056). */
    @Test
    fun the_pages_draw_off_the_calling_thread() {
        val threads = LinkedBlockingQueue<Thread>()
        val document = documentOf(DrawnPage(100.0, 100.0) { _, _ -> threads += Thread.currentThread() })
        val adapter = KitePrintAdapter(document, fit = true)
        val answer = write(adapter, CancellationSignal()).poll(20, TimeUnit.SECONDS)
        assertTrue(answer.orEmpty().startsWith("finished"), "the answer is $answer")
        assertNotEquals(Thread.currentThread(), threads.single())
        adapter.onFinish()
    }

    @Test
    fun one_adapter_prints_twice() {
        val adapter = KitePrintAdapter(documentOf(DrawnPage(100.0, 100.0) { _, _ -> }), fit = true)
        repeat(2) { time ->
            val answer = write(adapter, CancellationSignal()).poll(20, TimeUnit.SECONDS)
            assertTrue(answer.orEmpty().startsWith("finished"), "print $time answers $answer")
            adapter.onFinish()
        }
    }

    /** Android keeps the images of every page in memory until the file is written. */
    @Test
    fun a_long_job_prints_its_images_with_fewer_pixels() {
        val letter = KitePrintAdapter.Paper(612, 792, 0.0, 0.0, 0.0, 0.0)
        val full = KitePrintAdapter.dotsPerPoint(1, letter)
        assertEquals(300.0 / 72.0, full)
        assertEquals(full, KitePrintAdapter.dotsPerPoint(15, letter), "a short document keeps 300 dots per inch")
        val forty = KitePrintAdapter.dotsPerPoint(40, letter)
        assertTrue(forty < full && forty * 72 > 150, "40 pages print at ${forty * 72} dots per inch")
        assertTrue(40 * 612 * 792 * forty * forty <= 128_000_001.0, "40 pages fit the budget")
        assertEquals(1.0, KitePrintAdapter.dotsPerPoint(10_000, letter), "never coarser than the sheet")
    }

    @Test
    fun a_layout_counts_the_pages_off_the_calling_thread() {
        val threads = LinkedBlockingQueue<Thread>()
        val document = object : KiteDocument {
            override val pageCount: Int get() = 7.also { threads += Thread.currentThread() }
            override val pages: List<KitePage> get() = emptyList()
        }
        val answers = LinkedBlockingQueue<String>()
        val adapter = KitePrintAdapter(document, fit = true)
        adapter.onLayout(null, PrintAttributes.Builder().build(), CancellationSignal(), RecordingLayout { answers += it }, null)
        assertEquals("finished 7", answers.poll(20, TimeUnit.SECONDS))
        assertNotEquals(Thread.currentThread(), threads.first())
        adapter.onFinish()
    }

    @Test
    fun a_cancel_is_answered_while_a_page_still_draws() {
        val drawing = CountDownLatch(1)
        val go = CountDownLatch(1)
        val drawn = CountDownLatch(1)
        val document = documentOf(DrawnPage(100.0, 100.0) { _, _ -> drawing.countDown(); go.await(20, TimeUnit.SECONDS); drawn.countDown() })
        val adapter = KitePrintAdapter(document, fit = true)
        val signal = CancellationSignal()
        val answers = write(adapter, signal)
        assertTrue(drawing.await(20, TimeUnit.SECONDS), "the page draws")
        signal.cancel()
        assertEquals("cancelled", answers.poll(20, TimeUnit.SECONDS))
        assertEquals(1, drawn.count, "the page still draws")
        go.countDown()
        assertTrue(drawn.await(20, TimeUnit.SECONDS))
        adapter.onFinish()
        assertNull(answers.poll(500, TimeUnit.MILLISECONDS), "a second answer")
    }

    @Test
    fun a_wide_page_is_centred_vertically() {
        // 400 x 200 fits 540 x 720 at 1.35: 540 x 270, at y 36 + (720 - 270) / 2 = 261, so its text
        // inks rows between 261 and 531 and nothing above or below.
        val bitmap = sheet(1, fit = true)
        fun ink(rows: IntRange) = rows.sumOf { y -> (0 until 612).count { x -> bitmap.getPixel(x, y) != Color.WHITE } }
        assertTrue(ink(261..531) > 100, "the text of the wide page")
        assertEquals(0, ink(0..260) + ink(532..791), "ink outside the fitted page")
    }

    @Test
    fun page_ranges_are_the_fewest_that_cover_the_pages_written() {
        assertContentEquals(arrayOf(PageRange(0, 2), PageRange(5, 5), PageRange(7, 8)), KitePrintAdapter.ranges(listOf(0, 1, 2, 5, 7, 8)))
        assertContentEquals(emptyArray(), KitePrintAdapter.ranges(emptyList()))
    }
}
