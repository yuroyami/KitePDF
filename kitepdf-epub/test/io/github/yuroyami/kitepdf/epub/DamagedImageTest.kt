package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.toRgbaBytes
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A picture of a book that is cut off keeps its box and shows the rows that can be read (#1452). */
class DamagedImageTest {

    private val picture = Random(1452).let { random -> KiteBitmap(40, 60, IntArray(2400) { random.nextInt() or (0xFF shl 24) }) }
    private val file = ImageKodec.encodePng(picture)

    private fun image(bytes: ByteArray): RecordingCanvas.Call.Image {
        val book = EpubDocument.open(EpubFixtures.epub("""<p><img src="p.png" alt="A tree"/></p>""", extraEntries = listOf("OEBPS/p.png" to bytes)))
        return RecordingCanvas().also { book.pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls.filterIsInstance<RecordingCanvas.Call.Image>().single()
    }

    @Test
    fun a_cut_picture_shows_its_first_rows() {
        val whole = image(file)
        val half = image(file.copyOf(file.size / 2))
        assertEquals(whole.ctm, half.ctm, "the box")
        val rows = 20 * 40 * 4
        assertContentEquals(whole.image.toRgbaBytes()!!.copyOf(rows), half.image.toRgbaBytes()!!.copyOf(rows))
    }

    @Test
    fun a_picture_without_a_readable_row_is_a_gray_box_of_its_size() {
        val none = image(file.copyOf(50))
        assertEquals(KiteImageData.Kind.UNKNOWN, none.image.kind)
        assertEquals(30.0 to 45.0, none.ctm.a to abs(none.ctm.d))
    }

    @Test
    fun a_file_that_is_no_picture_shows_its_alt_text() {
        val book = EpubDocument.open(EpubFixtures.epub("""<p><img src="p.png" alt="A tree"/></p>""", extraEntries = listOf("OEBPS/p.png" to file.copyOf(12))))
        assertTrue("A tree" in book.pages[0].extractText(), book.pages[0].extractText())
    }

    /** Only an element has a placeholder: under a background and in a drawing shows what is behind it. */
    @Test
    fun a_background_or_a_part_of_a_drawing_without_a_readable_row_draws_nothing() {
        val drawing = "<svg xmlns='http://www.w3.org/2000/svg' width='40' height='60'><rect width='40' height='60' fill='lime'/><image href='p.png' width='40' height='60'/></svg>"
        for (body in listOf("<p style='background:lime url(p.png)'>A</p>", drawing, "<p><img src='d.svg' alt=''/></p>")) {
            val book = EpubDocument.open(EpubFixtures.epub(body, extraEntries = listOf("OEBPS/p.png" to file.copyOf(50), "OEBPS/d.svg" to drawing.encodeToByteArray())))
            val calls = RecordingCanvas().also { book.pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls
            assertEquals(0, calls.count { it is RecordingCanvas.Call.Image }, body)
        }
    }
}
