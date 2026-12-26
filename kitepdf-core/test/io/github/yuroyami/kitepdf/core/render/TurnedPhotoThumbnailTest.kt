package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A photo that its EXIF orientation turns decodes at the size it draws, as an upright one does (#1451). */
class TurnedPhotoThumbnailTest {

    private fun draw(image: KiteImageData, width: Int, height: Int): KiteRaster {
        val canvas = KiteRasterCanvas(width, height)
        canvas.drawImage(image, KiteMatrix(width.toDouble(), 0.0, 0.0, -height.toDouble(), 0.0, height.toDouble()))
        return canvas.toRaster()
    }

    private fun meanDifference(a: KiteRaster, b: KiteRaster): Double {
        var sum = 0L
        for (i in a.pixels.indices) for (shift in intArrayOf(24, 16, 8, 0)) {
            sum += abs((a.pixels[i] ushr shift and 0xFF) - (b.pixels[i] ushr shift and 0xFF))
        }
        return sum / (a.pixels.size * 4.0)
    }

    @Test
    fun a_thumbnail_of_each_orientation_looks_like_the_full_decode_and_decodes_a_fraction() {
        for ((w, h) in listOf(320 to 240, 325 to 243)) for (orientation in 1..8) {
            val what = "$w by $h, orientation $orientation"
            val file = ImageKodec.encodeJpeg(lopsidedPicture(w, h), 95, turnedBy(orientation))
            val image = assertNotNull(KiteImageData.fromEncodedImage(file))
            val quarter = orientation >= 5
            assertEquals(if (quarter) h to w else w to h, image.width to image.height, what)
            assertEquals(file.size.toLong(), image.retainedBytes(), "$what: the image holds its file and no samples")
            // The draw below asks for an eighth of each side.
            val (small, divisor) = assertNotNull(image.reducedFor(8, 8), what)
            assertEquals(8, divisor)
            assertTrue(small.width * small.height * 50 < w * h, "$what: ${small.width} by ${small.height} pixels decoded")

            val whole = ImageKodec.decode(file, applyOrientation = true).toKiteImageData()
            assertNull(whole.reducedFor(8, 8), "the reference is decoded in full")
            val tw = if (quarter) 30 else 40
            val th = if (quarter) 40 else 30
            val difference = meanDifference(draw(whole, tw, th), draw(image, tw, th))
            // A side that 8 does not divide has a block of fewer pixels at its end, which a turn brings to
            // the start, so the thumbnail moves by less than half a pixel, and this slope by a few levels.
            assertTrue(difference < (if (w % 8 == 0) 2.0 else 4.0), "$what: differs by $difference")
            assertEquals(0.0, meanDifference(draw(whole, image.width, image.height), draw(image, image.width, image.height)), "$what at full size")
        }
    }

    @Test
    fun a_turned_photo_in_another_file_has_its_turned_pixels() {
        val file = ImageKodec.encodeJpeg(lopsidedPicture(64, 40), 95, turnedBy(6))
        val image = KiteImageData.fromEncodedImage(file)!!
        // A PDF ignores the orientation in the file, so the file cannot go in as it is.
        assertNull(image.toImageSource()!!.file)
        assertEquals(40 * 64 * 3, image.toImageSource()!!.readSamples()!!.size)
        val written = image.toImageFile()!!
        assertEquals("image/jpeg", written.mediaType)
        val read = KiteImageData.fromEncodedImage(written.bytes, applyOrientation = false)!!
        assertEquals(40 to 64, read.width to read.height)
        assertTrue(meanDifference(draw(image, 40, 64), draw(read, 40, 64)) < 3.0)
    }
}
