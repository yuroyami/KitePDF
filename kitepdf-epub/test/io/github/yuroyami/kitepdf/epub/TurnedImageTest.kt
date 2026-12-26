package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.ImageMetadata
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.toRgbaBytes
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals

/** A PNG or a WebP in a book draws upright by its EXIF orientation, in a box of its upright shape (#1456). */
class TurnedImageTest {

    private val colours = listOf(0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00)

    /** Four quarters, red, green, blue and yellow from the top left. */
    private val picture = KiteBitmap(40, 20, IntArray(800) { i -> colours[(i % 40) / 20 + (i / 40) / 10 * 2] or (0xFF shl 24) })

    @Test
    fun a_quarter_turn_draws_upright_in_an_upright_box() {
        val turned = ImageMetadata { exif = byteArrayOf(0x4D, 0x4D, 0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0, 0, 0, 0, 0) }
        for ((name, file) in listOf("p.png" to ImageKodec.encodePng(picture, turned), "p.webp" to ImageKodec.encodeWebpLossless(picture, turned))) {
            val book = EpubDocument.open(EpubFixtures.epub("""<p><img src="$name" alt=""/></p>""", extraEntries = listOf("OEBPS/$name" to file)))
            val drawn = RecordingCanvas().also { book.pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls.filterIsInstance<RecordingCanvas.Call.Image>().single()
            // A CSS pixel is 0.75 pt.
            assertEquals(15.0, drawn.ctm.a, 1e-9, name)
            assertEquals(30.0, abs(drawn.ctm.d), 1e-9, name)
            val rgba = drawn.image.toRgbaBytes()!!
            val seen = listOf(5 to 10, 15 to 10, 5 to 30, 15 to 30).map { (x, y) ->
                (0..2).fold(0) { n, c -> (n shl 8) or (rgba[(y * 20 + x) * 4 + c].toInt() and 0xFF) }
            }
            assertEquals(listOf(2, 0, 3, 1).map { colours[it] }, seen, name)
        }
    }
}
