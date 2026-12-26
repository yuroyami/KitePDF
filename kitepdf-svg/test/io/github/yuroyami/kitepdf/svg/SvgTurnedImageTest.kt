package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.ImageMetadata
import io.github.yuroyami.imagekodec.KiteBitmap
import kotlin.test.Test

/** A PNG or a WebP in an SVG draws upright by its EXIF orientation (#1456). */
class SvgTurnedImageTest {

    private val colours = listOf(0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00)

    /** Four quarters, red, green, blue and yellow from the top left. */
    private val picture = KiteBitmap(40, 20, IntArray(800) { i -> colours[(i % 40) / 20 + (i / 40) / 10 * 2] or (0xFF shl 24) })

    @Test
    fun a_quarter_turn_and_a_half_turn_draw_upright() {
        // The quarters of the upright picture, for a turn by 90 degrees and one by 180.
        for ((orientation, quarters) in listOf(6 to listOf(2, 0, 3, 1), 3 to listOf(3, 2, 1, 0))) {
            val turned = ImageMetadata { exif = byteArrayOf(0x4D, 0x4D, 0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, 0, 0, 0, 0) }
            for ((name, file) in listOf("PNG" to ImageKodec.encodePng(picture, turned), "WebP" to ImageKodec.encodeWebpLossless(picture, turned))) {
                // The picture gives the image its size here.
                val r = drawSvg("<image href='p'/>", load = { file })
                val (w, h) = if (orientation == 6) 20 to 40 else 40 to 20
                for ((i, quarter) in quarters.withIndex()) {
                    r.assertPixel(colours[quarter], if (i % 2 == 0) w / 4 else 3 * w / 4, if (i < 2) h / 4 else 3 * h / 4, "$name, orientation $orientation, quarter $i")
                }
                r.assertPixel(0xFFFFFF, w + 2, h / 2, "$name: beside the picture")
                r.assertPixel(0xFFFFFF, w / 2, h + 2, "$name: below the picture")
            }
        }
    }
}
