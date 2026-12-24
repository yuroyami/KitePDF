package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.toRgbaBytes
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.ImageWriteParam
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A JPEG file of a camera keeps its orientation and its colours in a new PDF (#1097). */
class PhotoImageTest {

    /** The picture as it is meant to be seen: 32 by 16, red, green, blue and white from the top left on. */
    private val corners = listOf(0xFF0000, 0x00FF00, 0x0000FF, 0xFFFFFF)
    private fun seen(x: Int, y: Int) = corners[(if (x < 16) 0 else 1) + (if (y < 8) 0 else 2)]

    /** The samples that a file of [orientation] stores for that picture (Exif 2.32, 4.6.4: where the first row and the first column stand). */
    private fun stored(orientation: Int): BufferedImage {
        val turned = orientation >= 5
        val image = BufferedImage(if (turned) 16 else 32, if (turned) 32 else 16, BufferedImage.TYPE_INT_RGB)
        for (row in 0 until image.height) for (column in 0 until image.width) {
            val (x, y) = when (orientation) {
                1 -> column to row
                2 -> 31 - column to row
                3 -> 31 - column to 15 - row
                4 -> column to 15 - row
                5 -> row to column
                6 -> 31 - row to column
                7 -> 31 - row to 15 - column
                else -> row to 15 - column
            }
            image.setRGB(column, row, seen(x, y))
        }
        return image
    }

    private fun jpeg(image: BufferedImage): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val param = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = 1f }
        val out = ByteArrayOutputStream()
        writer.output = ImageIO.createImageOutputStream(out)
        writer.write(null, IIOImage(image, null, writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), param)), param)
        writer.dispose()
        return out.toByteArray()
    }

    /** [jpeg] with one more segment after its start. */
    private fun with(jpeg: ByteArray, marker: Int, body: ByteArray): ByteArray =
        jpeg.copyOf(2) + byteArrayOf(-1, marker.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body + jpeg.copyOfRange(2, jpeg.size)

    private fun exif(orientation: Int, little: Boolean): ByteArray {
        val o = orientation.toByte()
        return "Exif\u0000\u0000".toByteArray() + if (little) {
            byteArrayOf(0x49, 0x49, 42, 0, 8, 0, 0, 0, 1, 0, 0x12, 1, 3, 0, 1, 0, 0, 0, o, 0, 0, 0, 0, 0, 0, 0)
        } else {
            byteArrayOf(0x4D, 0x4D, 0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, o, 0, 0, 0, 0, 0, 0)
        }
    }

    private fun drawn(vararg images: PdfImage): List<RecordingCanvas.Call.Image> {
        val builder = PdfBuilder()
        for (image in images) builder.page(width = 100.0, height = 100.0) { drawImage(image, 10.0, 20.0, 64.0, 32.0) }
        val document = PdfDocument.open(builder.build())
        return document.pages.map { page ->
            RecordingCanvas().also { page.renderTo(it, KiteMatrix.IDENTITY) }.calls.filterIsInstance<RecordingCanvas.Call.Image>().single()
        }
    }

    /** The colour of [drawn] at ([x], [y]) of the page. */
    private fun colorAt(drawn: RecordingCanvas.Call.Image, x: Double, y: Double): Int {
        val m = drawn.ctm
        val det = m.a * m.d - m.b * m.c
        val u = ((x - m.e) * m.d - (y - m.f) * m.c) / det
        val v = ((y - m.f) * m.a - (x - m.e) * m.b) / det
        val image = drawn.image
        val at = 4 * ((((1 - v) * image.height).toInt()) * image.width + (u * image.width).toInt())
        val rgba = image.toRgbaBytes()!!
        return (0..2).fold(0) { c, i -> (c shl 8) or (rgba[at + i].toInt() and 0xFF) }
    }

    private fun assertNear(expected: Int, actual: Int, within: Int, what: String) {
        for (shift in listOf(16, 8, 0)) {
            assertTrue(abs(((expected shr shift) and 0xFF) - ((actual shr shift) and 0xFF)) <= within, "$what: ${expected.toString(16)} and ${actual.toString(16)}")
        }
    }

    @Test
    fun the_eight_orientations_show_one_picture() {
        val images = (1..8).map { PdfImage.jpeg(with(jpeg(stored(it)), 0xE1, exif(it, little = it % 2 == 0))) }
        assertEquals((1..8).toList(), images.map { it.orientation })
        assertEquals(setOf(32 to 16), images.map { it.width to it.height }.toSet())
        for ((i, page) in drawn(*images.toTypedArray()).withIndex()) {
            // The middle of each quarter of the rectangle from (10, 20) to (74, 52).
            for ((corner, at) in listOf(26.0 to 44.0, 58.0 to 44.0, 26.0 to 28.0, 58.0 to 28.0).withIndex()) {
                assertNear(corners[corner], colorAt(page, at.first, at.second), 40, "orientation ${i + 1}, corner $corner")
            }
        }
    }

    @Test
    fun a_file_without_exif_draws_as_before() {
        val plain = PdfImage.jpeg(jpeg(stored(1)))
        assertEquals(1, plain.orientation)
        assertNull(plain.space)
        assertEquals(1, PdfImage.jpeg(with(jpeg(stored(1)), 0xE1, exif(9, little = true))).orientation, "a wrong value counts for nothing")
        assertEquals(1, PdfImage.jpeg(with(jpeg(stored(1)), 0xE1, exif(6, little = true).copyOf(12))).orientation, "neither does a cut one")
        val ctm = drawn(plain).single().ctm
        assertEquals(listOf(64.0, 0.0, 0.0, 32.0, 10.0, 20.0), listOf(ctm.a, ctm.b, ctm.c, ctm.d, ctm.e, ctm.f))
    }

    /** A matrix profile with the Display P3 primaries, adapted to D50, and a gamma of 2.2. */
    private fun displayP3(): ByteArray {
        fun u32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        fun xyz(x: Double, y: Double, z: Double) = "XYZ ".toByteArray() + u32(0) + listOf(x, y, z).fold(ByteArray(0)) { b, v -> b + u32((v * 65536).toInt()) }
        val curve = "curv".toByteArray() + u32(0) + u32(1) + byteArrayOf(2, 0x33, 0, 0)
        val tags = listOf(
            "wtpt" to xyz(0.9642, 1.0, 0.8249), "rXYZ" to xyz(0.51512, 0.24120, -0.00105), "gXYZ" to xyz(0.29198, 0.69225, 0.04189),
            "bXYZ" to xyz(0.15710, 0.06657, 0.78407), "rTRC" to curve, "gTRC" to curve, "bTRC" to curve,
        )
        var at = 128 + 4 + 12 * tags.size
        var table = u32(tags.size)
        var data = ByteArray(0)
        for ((name, body) in tags) {
            table += name.toByteArray() + u32(at) + u32(body.size)
            data += body
            at += body.size
        }
        val header = ByteArray(128)
        u32(at).copyInto(header, 0)
        byteArrayOf(2, 0x40, 0, 0).copyInto(header, 8)
        "mntrRGB XYZ ".toByteArray().copyInto(header, 12)
        "acsp".toByteArray().copyInto(header, 36)
        return header + table + data
    }

    @Test
    fun a_display_p3_photo_keeps_its_colours() {
        val photo = BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB).also { for (y in 0 until 16) for (x in 0 until 16) it.setRGB(x, y, 0xC86432) }
        val profile = displayP3()
        val half = profile.size / 2
        // In two segments, the later one first in the file.
        fun part(n: Int, from: Int, to: Int) = "ICC_PROFILE\u0000".toByteArray() + byteArrayOf(n.toByte(), 2) + profile.copyOfRange(from, to)
        val file = with(with(jpeg(photo), 0xE2, part(1, 0, half)), 0xE2, part(2, half, profile.size))
        val image = PdfImage.jpeg(file)
        assertContentEquals(profile, (image.space as PdfImageColorSpace.IccBased).profile)

        val viewer = KiteImageData.fromEncodedImage(file)!!.toRgbaBytes()!!
        val expected = (0..2).fold(0) { c, i -> (c shl 8) or (viewer[4 * (8 * 16 + 8) + i].toInt() and 0xFF) }
        val shown = colorAt(drawn(image).single(), 42.0, 36.0)
        assertNear(expected, shown, 2, "the photo viewer and the page")
        assertTrue(((shown shr 16) and 0xFF) > 0xC8 + 5, "P3 red is stronger than sRGB's: ${shown.toString(16)}")

        val album = PdfBuilder()
        repeat(3) { album.page { drawImage(PdfImage.jpeg(file), 0.0, 0.0, 10.0, 10.0) } }
        val text = album.build().toString(Charsets.ISO_8859_1)
        assertEquals(1, Regex("/Alternate").findAll(text).count(), "one profile serves the three images")
        assertEquals(3, Regex("/ICCBased").findAll(text).count())
    }

    @Test
    fun a_profile_for_other_components_or_with_a_missing_part_is_left_out() {
        val gray = jpeg(BufferedImage(8, 8, BufferedImage.TYPE_BYTE_GRAY))
        val segment = "ICC_PROFILE\u0000".toByteArray() + byteArrayOf(1, 1) + displayP3()
        assertNull(PdfImage.jpeg(with(gray, 0xE2, segment)).space)
        segment[13] = 2 // of two parts
        assertNull(PdfImage.jpeg(with(jpeg(stored(1)), 0xE2, segment)).space)
    }

    /** A CMYK file that names the Adobe marker holds inverted samples, with or without a profile (#745). */
    @Test
    fun a_cmyk_photo_with_a_profile_keeps_its_decode() {
        val profile = displayP3().also { "CMYK".toByteArray().copyInto(it, 16) }
        val adobe = "Adobe".toByteArray() + byteArrayOf(0, 100, 0, 0, 0, 0, 2)
        val frame = byteArrayOf(-1, 0xD8.toByte(), -1, 0xC0.toByte(), 0, 20, 8, 0, 8, 0, 8, 4) + ByteArray(12) { if (it % 3 == 1) 0x11 else (it / 3 + 1).toByte() }
        val image = PdfImage.jpeg(with(with(frame, 0xEE, adobe), 0xE2, "ICC_PROFILE\u0000".toByteArray() + byteArrayOf(1, 1) + profile))
        assertEquals(List(4) { listOf(1.0, 0.0) }.flatten(), image.decode)
        assertEquals(4, image.space!!.components)
    }
}
