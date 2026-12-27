package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.GifEncodeOptions
import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteWarningScope
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A picture that is cut off draws the rows that can be read (#1452). */
class DamagedPictureTest {

    private val width = 96
    private val height = 128

    /** A picture with some noise, so that its rows take about the same share of each file. */
    private val picture: KiteBitmap = Random(1452).let { random ->
        val base = lopsidedPicture(width, height)
        KiteBitmap(width, height, IntArray(width * height) { base.argb[it] xor (random.nextInt() and 0x0F0F0F) })
    }

    private val files = linkedMapOf(
        "PNG" to ImageKodec.encodePng(picture),
        "GIF" to ImageKodec.encodeGif(picture, GifEncodeOptions { dither = false }),
        "BMP" to ImageKodec.encodeBmp(picture),
        "lossless WebP" to ImageKodec.encodeWebpLossless(picture),
        "lossy WebP" to ImageKodec.encodeWebp(picture, 80),
        "JPEG" to ImageKodec.encodeJpeg(picture, 90),
    )

    private fun read(bytes: ByteArray, name: String, warnings: MutableList<String> = ArrayList()): KiteImageData? =
        KiteWarningScope.with({ warnings += it.message }, null, null) {
            KiteImageData.fromEncodedImage(bytes, applyOrientation = true, convertColor = true, name = name)
        }

    @Test
    fun half_of_a_file_gives_the_rows_of_the_whole_picture() {
        for ((format, file) in files) {
            val whole = assertNotNull(read(file, "whole")).toRgbaBytes()!!
            val warnings = ArrayList<String>()
            val half = assertNotNull(read(file.copyOf(file.size / 2), "images/p7", warnings), format)
            assertEquals(width to height, half.width to half.height, "$format keeps its full size")
            val rgba = assertNotNull(half.toRgbaBytes(), format)
            // A BMP starts with its last row.
            val rows = if (format == "BMP") (height - 1 downTo 0).toList() else (0 until height).toList()
            fun row(of: ByteArray, y: Int) = of.copyOfRange(y * width * 4, (y + 1) * width * 4)
            val readable = rows.takeWhile { row(whole, it).contentEquals(row(rgba, it)) }.size
            assertTrue(readable in height / 6 until height * 3 / 4, "$format: $readable of $height rows")
            // The end is gray in a JPEG, and else transparent. A few rows may lie between.
            for (y in rows.drop(readable + 24)) {
                val end = row(rgba, y)
                if (format == "JPEG") assertTrue(end.toList().chunked(4).all { p -> p.take(3).all { (it.toInt() and 0xFF) in 120..136 } }, "$format: row $y")
                else assertTrue(end.indices.all { it % 4 != 3 || end[it].toInt() == 0 }, "$format: row $y")
            }
            val warning = warnings.single()
            assertTrue("images/p7" in warning && format.substringAfterLast(' ').uppercase() in warning.uppercase(), "$format: $warning")
        }
    }

    @Test
    fun a_picture_without_a_readable_row_is_a_gray_box() {
        // The header of each file, and none of its rows.
        for ((format, head) in listOf("PNG" to 50, "GIF" to 13 + 768 + 8 + 10 + 1, "BMP" to 54, "lossless WebP" to 30, "lossy WebP" to 40)) {
            val warnings = ArrayList<String>()
            val image = assertNotNull(read(files.getValue(format).copyOf(head), "p.x", warnings), format)
            assertEquals(width to height, image.width to image.height, format)
            assertNull(image.animation)
            assertTrue("p.x" in warnings.single(), "$format: $warnings")
            val canvas = KiteRasterCanvas(20, 20)
            canvas.drawImage(image, KiteMatrix(20.0, 0.0, 0.0, -20.0, 0.0, 20.0))
            assertEquals(0xFFE0E0E0.toInt(), canvas.toRaster()[10, 10], format)
        }
    }

    @Test
    fun a_damaged_picture_is_turned_and_a_whole_one_warns_of_nothing() {
        val turned = ImageKodec.encodePng(picture, turnedBy(6))
        val half = assertNotNull(read(turned.copyOf(turned.size / 2), "p"))
        assertEquals(height to width, half.width to half.height)
        // The top row of the file is the right column of the upright picture.
        val whole = read(turned, "p")!!.toRgbaBytes()!!
        val rgba = half.toRgbaBytes()!!
        for (y in 0 until width) for (c in 0..3) assertEquals(whole[(y * height + height - 1) * 4 + c], rgba[(y * height + height - 1) * 4 + c])
        assertEquals(0, rgba[3].toInt(), "the left column is missing")
        val header = assertNotNull(read(turned.copyOf(80), "p"))
        assertEquals(height to width, header.width to header.height, "the gray box is upright")

        val warnings = ArrayList<String>()
        for ((format, file) in files) read(file, format, warnings)!!.toRgbaBytes()
        assertEquals(emptyList<String>(), warnings)
    }

    /** A TIFF is in strips, so only the damaged one is lost. */
    @Test
    fun a_damaged_tiff_loses_only_the_strips_with_the_damage() {
        val tall = KiteBitmap(256, 1024, IntArray(256 * 1024) { 0xFF000000.toInt() or it * 40503 })
        val file = ImageKodec.encodeTiff(tall)
        val whole = assertNotNull(read(file, "whole")).toRgbaBytes()!!
        val broken = file.copyOf().also { for (i in file.size / 2 until file.size / 2 + 40) it[i] = 0x55 }
        val warnings = ArrayList<String>()
        val image = assertNotNull(read(broken, "images/scan", warnings))
        assertEquals(256 to 1024, image.width to image.height)
        val rgba = image.toRgbaBytes()!!
        val same = (0 until 1024).filter { y -> (y * 1024 until (y + 1) * 1024).all { whole[it] == rgba[it] } }
        assertTrue(same.size in 512 until 1024 && 0 in same && 1023 in same, "${same.size} rows are left")
        assertTrue("images/scan" in warnings.single() && "TIFF" in warnings.single().uppercase(), "$warnings")
    }
}
