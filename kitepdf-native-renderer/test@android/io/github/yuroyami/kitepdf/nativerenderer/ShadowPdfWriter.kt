package io.github.yuroyami.kitepdf.nativerenderer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.OutputStream
import java.util.Collections

/**
 * Stands in for the native half of Android's `PdfDocument`, which Robolectric does not have: every page
 * draws on a small bitmap, and the file stays empty. The tests in `device-test/` read a written file.
 */
@Implements(PdfDocument::class)
class ShadowPdfWriter {
    @Implementation
    protected fun nativeCreateDocument(): Long = DOCUMENT

    @Implementation
    protected fun nativeClose(document: Long) = Unit

    @Implementation
    protected fun nativeFinishPage(document: Long) = Unit

    @Implementation
    protected fun nativeWriteTo(document: Long, out: OutputStream, chunk: ByteArray) = Unit

    companion object {
        private const val DOCUMENT = 1L

        /** Every canvas so far. A page frees the native canvas it draws on, so the one here must never be collected and free it again. */
        private val canvases = Collections.synchronizedList(ArrayList<Canvas>())

        @JvmStatic
        @Implementation
        protected fun nativeStartPage(document: Long, width: Int, height: Int, left: Int, top: Int, right: Int, bottom: Int): Long {
            val canvas = Canvas(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
            canvases += canvas
            return Canvas::class.java.getMethod("getNativeCanvasWrapper").invoke(canvas) as Long
        }
    }
}
