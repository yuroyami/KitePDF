package io.github.yuroyami.kitepdf.devicetest

import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.LayoutAnswer
import android.print.PageRange
import android.print.PrintAttributes
import android.print.WriteAnswer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.nativerenderer.KitePrintAdapter
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.PdfImage
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * What the PDF holds that [KitePrintAdapter] writes for Android's print service. Android's own
 * `PdfDocument` writes the file, and Robolectric has no copy of it, so these tests need a device.
 */
@RunWith(AndroidJUnit4::class)
class PrintedPdfDeviceTest {
    @get:Rule
    val timeout: Timeout = Timeout.builder().withTimeout(120, TimeUnit.SECONDS).withLookingForStuckThread(true).build()

    /** The PDF of every page of [document] on Letter paper without margins. */
    private fun printed(document: PdfDocument): ByteArray {
        val adapter = KitePrintAdapter(document, fit = true)
        val answers = LinkedBlockingQueue<String>()
        val letter = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.NA_LETTER)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        adapter.onLayout(null, letter, CancellationSignal(), LayoutAnswer { answers += it }, null)
        assertEquals("finished", answers.poll(60, TimeUnit.SECONDS), "the layout")
        val file = File.createTempFile("printed", ".pdf", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE).use {
                adapter.onWrite(arrayOf(PageRange.ALL_PAGES), it, CancellationSignal(), WriteAnswer { answer -> answers += answer })
                assertEquals("finished", answers.poll(60, TimeUnit.SECONDS), "the write")
            }
            return file.readBytes()
        } finally {
            adapter.onFinish()
            file.delete()
        }
    }

    /** The sheet of a PDF counts in points, and an image kept one pixel a point (#1335). */
    @Test
    fun anImagePrintsWithThePixelsOfAPrintResolution() {
        // A Letter page scanned at 300 dots per inch.
        val image = PdfImage.gray(ByteArray(2550 * 3300) { (it / 7).toByte() }, 2550, 3300)
        val scan = PdfDocument.open(PdfBuilder().page(width = 612.0, height = 792.0) { drawImage(image, 0.0, 0.0, 612.0, 792.0) }.build())
        val text = printed(scan).decodeToString()
        // The largest /Width and /Height that the objects of the file name: those of its image.
        fun largest(key: String) = Regex("/$key (\\d+)").findAll(text).maxOf { it.groupValues[1].toInt() }
        assertEquals(2550 to 3300, largest("Width") to largest("Height"))
    }

    /** ISO 32000-1, 8.4.3.2: a line of width 0 is the thinnest that the printer draws, not a point (#1336). */
    @Test
    fun aHairlinePrintsThinnerThanAPoint() {
        val hairline = PdfDocument.open(PdfBuilder().page(width = 612.0, height = 792.0) { raw("0 w 0 G 20 100 m 180 100 l S\n") }.build())
        val page = PdfDocument.open(printed(hairline)).pages[0]
        val strokes = RecordingCanvas().also { page.renderTo(it, page.displayToDeviceBase()) }.calls.filterIsInstance<RecordingCanvas.Call.Stroke>()
        val widths = strokes.map { it.lineWidth * sqrt(abs(it.ctm.a * it.ctm.d - it.ctm.b * it.ctm.c)) }
        assertTrue(widths.isNotEmpty() && widths.all { it <= 0.25 }, "the widths are $widths")
    }
}
