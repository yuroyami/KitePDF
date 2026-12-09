package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteFileSource
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.render.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.parser.XrefEntry
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSTemporaryDirectory
import platform.posix.FILE
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fwrite
import platform.posix.getpid
import platform.posix.remove
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * On Apple targets, a PDF of more than 2 GiB opens from a file on disk through [KiteFileSource],
 * and its first page renders (#1029). The file is written in chunks of 1 MiB and read by offset,
 * so the test never holds it in memory. The page's content stream and the table lie past
 * Int.MAX_VALUE.
 */
@OptIn(KiteRawApi::class, ExperimentalForeignApi::class)
class PdfLargeFileAppleTest {

    private fun CPointer<FILE>.write(bytes: ByteArray, length: Int = bytes.size) {
        val n = bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), length.convert(), this) }
        assertEquals(length.toLong(), n.convert<Long>(), "short write; the disk may be full")
    }

    @Test
    fun a_pdf_past_2_gib_opens_from_a_file_and_its_first_page_renders() {
        val pdf = LargePdf(LargePdf.PAST_2_GIB)
        val path = NSTemporaryDirectory() + "kite-large-${getpid()}.pdf"
        try {
            val file = fopen(path, "wb") ?: error("cannot create $path")
            try {
                file.write(pdf.head)
                val chunk = ByteArray(1 shl 20)
                var left = pdf.zeros
                while (left > 0) {
                    val n = minOf(left, chunk.size.toLong()).toInt()
                    file.write(chunk, n)
                    left -= n
                }
                file.write(pdf.tail)
            } finally {
                fclose(file)
            }
            KiteFileSource(path).use { source ->
                assertEquals(pdf.size, source.size)
                assertTrue(source.size > 1L shl 31)
                val doc = PdfDocument.open(source)
                assertEquals(1, doc.pageCount)
                assertEquals(pdf.contentOffset, assertIs<XrefEntry.InUse>(doc.xref[6L]).offset)
                assertTrue(LargePdf.FIRST_TEXT in doc.pages[0].extractText())
                val canvas = RecordingCanvas()
                doc.pages[0].renderTo(canvas, KiteMatrix.IDENTITY)
                assertTrue(canvas.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().any { LargePdf.FIRST_TEXT in it.text })
            }
        } finally {
            remove(path)
        }
    }
}
