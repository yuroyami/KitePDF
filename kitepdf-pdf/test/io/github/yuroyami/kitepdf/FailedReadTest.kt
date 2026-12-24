package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteWarning
import io.github.yuroyami.kitepdf.core.KiteWarningKind
import io.github.yuroyami.kitepdf.core.KiteWarningListener
import io.github.yuroyami.kitepdf.core.KiteWarningScope
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.PdfImage
import io.github.yuroyami.kitepdf.writer.StandardFont
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A read that the source fails once, such as a lost connection, damages one draw at most: nothing
 * that was built from it is kept, so the next draw reads the bytes and is whole (#1053).
 */
class FailedReadTest {

    private class OneFailure(private val bytes: ByteArray) : KiteByteSource {
        var reads = 0
        var failAt = -1
        override val size: Long get() = bytes.size.toLong()

        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (reads++ == failAt) throw IllegalStateException("connection reset")
            if (position >= bytes.size) return -1
            val n = minOf(length.toLong(), bytes.size - position).toInt()
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
            return n
        }
    }

    /** Two pages with a long text and six images each, whose bodies set the objects of the file apart. */
    private fun document(compress: Boolean): ByteArray {
        val noise = Random(53)
        val images = List(6) { PdfImage.rgb(noise.nextBytes(90 * 90 * 3), 90, 90) }
        val builder = PdfBuilder().setInfo(title = "Read again")
        repeat(2) { page ->
            builder.page {
                images.forEachIndexed { i, image -> drawImage(image, 50.0 + 85 * i, 600.0, 80.0, 80.0) }
                repeat(60) { line -> text(if (line % 2 == 0) StandardFont.Helvetica else StandardFont.TimesRoman, 8.0, 50.0, 580.0 - 9 * line, "page $page line $line ${noise.nextLong()}") }
                rectangle(40.0, 590.0, 300.0, 1.0)
                fill()
            }
        }
        return builder.build(compress = compress)
    }

    /** What a draw paints, an image by its pixels, since each decode makes an object of its own. */
    private fun drawn(page: PdfPage): List<Any> = RecordingCanvas().also { page.renderTo(it, KiteMatrix.IDENTITY) }.calls.map { call ->
        if (call !is RecordingCanvas.Call.Image) call
        else listOf(call.ctm, call.image.width, call.image.height, call.image.pixelBytes?.contentHashCode())
    }

    private class Seen(val drawn: List<Any>, val text: String, val lines: String, val order: List<String>, val box: KiteRectangle, val title: String?)

    private fun see(doc: PdfDocument): Seen {
        val page = doc.pages[0]
        return Seen(drawn(page), page.extractText(), page.structuredText.plainText, page.readingOrder().map { it.text }, page.cropBox, doc.metadata.title)
    }

    private fun assertSame(expected: Seen, seen: Seen, what: String) {
        assertEquals(expected.text, seen.text, "$what: the text")
        assertEquals(expected.lines, seen.lines, "$what: the structured text")
        assertEquals(expected.order, seen.order, "$what: the reading order")
        assertEquals(expected.box, seen.box, "$what: the crop box")
        assertEquals(expected.title, seen.title, "$what: the title")
        assertEquals(expected.drawn, seen.drawn, "$what: the draw")
    }

    @Test
    fun one_failed_read_damages_one_draw_at_most() {
        for (compress in listOf(true, false)) {
            val file = document(compress)
            val healthy = see(PdfDocument.open(file))
            assertTrue("page 0 line 59" in healthy.text)
            val counted = OneFailure(file)
            val opened = PdfDocument.open(counted).let { doc -> counted.reads.also { see(doc) } }
            val needed = counted.reads - opened
            assertTrue(needed >= 8, "only $needed reads after the open, so the test fails too few of them")

            var damaged = 0
            var onPage = 0
            for (index in 0 until needed) {
                val source = OneFailure(file)
                val doc = PdfDocument.open(source)
                val warnings = ArrayList<KiteWarning>()
                source.failAt = source.reads + index
                val first = KiteWarningScope.with(KiteWarningListener { warnings += it }, doc, null) { runCatching { see(doc) }.getOrNull() }
                if (first == null || first.text != healthy.text || first.drawn != healthy.drawn) damaged++
                val told = warnings.filter { it.kind == KiteWarningKind.Source }
                assertEquals(1, told.size, "compress $compress, read $index: the caller is told of the failed read")
                if (told.single().pageIndex == 0) onPage++
                assertSame(healthy, see(doc), "compress $compress, read $index")
            }
            assertTrue(onPage > 0, "no warning names the page whose read failed")
            assertTrue(damaged > 0, "no failed read damaged a first draw, so the test shows nothing")
        }
    }
}
