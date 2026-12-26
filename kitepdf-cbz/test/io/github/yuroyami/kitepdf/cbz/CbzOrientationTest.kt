package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.archivekodec.archive.EntrySpec
import io.github.yuroyami.archivekodec.archive.sevenzip.SevenZipWriter
import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.ImageMetadata
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitepdf.core.toRaster
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A comic page shot as a turned photo takes its upright size, as it draws upright (#826). */
class CbzOrientationTest {

    /** A 40 x 20 JPEG whose EXIF orientation 6 turns it a quarter, upright 20 x 40. */
    private val turned = Base64.decode("/9j/4AAQSkZJRgABAQAAAQABAAD/4QAiRXhpZgAATU0AKgAAAAgAAQESAAMAAAABAAYAAAAAAAD/2wBDAAEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQH/2wBDAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQH/wAARCAAUACgDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwD8X6K/OX/hfPxX/wChq/8AKH4b/wDlPR/wvn4r/wDQ1f8AlD8N/wDynr+pv+Lcb6b3/R0/oq/+Jv4uf/SOP+jz/ivh9D7/AKNv9JT/AMQ/wv8A/pxn9IX/AATz/wCavf8Acgf+7rX6UV8Xf8G0nhrRP2j/APhtT/hc9l/wmX/CG/8ADOX/AAjf+k3fh3+zf+Ei/wCF8f2x/wAipPof2z7Z/Yelf8f/ANq+z/Zf9F8jz7nzv6mf+GPP2c/+id/+Xd46/wDmnr/kn/ab8P4z6DP04PG36LPi1VwvEPiD4Xf8Q2/1gzjw6nVzbg7Gf67eEXAPiLlX9j5hxLR4RzvEfV8k4uy3C5h9d4ey/wBlmtDHUMN9bwlOhjsT/wAeH7U/6HPib+0o+nj47fTV8C894E4U8LPGj/iGH+q2QeLOZ8QZF4gYD/iHPg34eeE2d/2/lXB/DHHfDmF+tcR8CZvjcq/s7ivNfb5LictxOL+o46tistwf4b0V+5H/AAx5+zn/ANE7/wDLu8df/NPRX8G/8TJ8C/8AQq4s/wDCHJ//AJ+n+fX/ABRS+lP/ANF99H//AMSrxF/+lUf5N9FFFf8AuOH+mB/Yp/waa/8AN/f/AHav/wC/HV/YpRRX/kC/6Ud/yvX+nN/3rN/7B59H0/vzwT/5Njwz/wB1n/1oM2Ciiiv8AT9UP//Z")

    @Test
    fun a_page_takes_the_upright_size_of_its_photo() {
        val doc = CbzDocument.open(CbzFixtures.storedZip(listOf("p1.jpg" to turned)))
        val page = doc.pages[0]
        assertEquals(20.0 to 40.0, page.displayWidth to page.displayHeight)
    }

    /** Four quarters, red, green, blue and yellow from the top left. With [noise], the low bits do not compress. */
    private fun quarters(width: Int, height: Int, noise: Boolean): KiteBitmap {
        val random = Random(1456)
        return KiteBitmap(width, height, IntArray(width * height) { i ->
            val base = COLOURS[(if (i % width < width / 2) 0 else 1) + (if (i / width < height / 2) 0 else 2)]
            // The low six bits of each channel stay away from the high ones, so a quarter keeps its colour.
            if (noise) base xor (random.nextInt() and 0x3F3F3F) else base
        })
    }

    /** #1456: the quarters come from the table of TIFF 6.0, tag 274, as Pillow turns them. */
    @Test
    fun a_png_and_a_webp_page_have_the_shape_and_the_picture_of_their_orientation() {
        val expected = listOf(listOf(0, 1, 2, 3), listOf(1, 0, 3, 2), listOf(3, 2, 1, 0), listOf(2, 3, 0, 1), listOf(0, 2, 1, 3), listOf(2, 0, 3, 1), listOf(3, 1, 2, 0), listOf(1, 3, 0, 2))
        for (large in listOf(false, true)) {
            val (w, h) = if (large) 300 to 240 else 40 to 20
            val picture = quarters(w, h, noise = large)
            for (orientation in 1..8) {
                val turned = ImageMetadata { exif = byteArrayOf(0x4D, 0x4D, 0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, 0, 0, 0, 0) }
                for ((name, file) in listOf("p.png" to ImageKodec.encodePng(picture, turned), "p.webp" to ImageKodec.encodeWebpLossless(picture, turned))) {
                    val what = "$name of ${file.size} bytes, orientation $orientation"
                    assertEquals(large, file.size > HEADER_BYTES, what)
                    val page = CbzDocument.open(CbzFixtures.storedZip(listOf(name to file))).pages[0]
                    val (pw, ph) = if (orientation >= 5) h to w else w to h
                    assertEquals(pw.toDouble() to ph.toDouble(), page.displayWidth to page.displayHeight, "$what: before it draws")
                    val drawn = page.toRaster()
                    val seen = listOf(pw / 4 to ph / 4, 3 * pw / 4 to ph / 4, pw / 4 to 3 * ph / 4, 3 * pw / 4 to 3 * ph / 4).map { (x, y) ->
                        COLOURS.indexOf(drawn[x, y] and 0x808080 or (0xFF shl 24) or (drawn[x, y] and 0x808080 ushr 7) * 0x7F)
                    }
                    assertEquals(expected[orientation - 1], seen, what)
                }
            }
        }
    }

    /** #1456: a solid comic reads the start of its pages in one run, and the start of a large WebP leaves out its orientation. */
    @Test
    fun a_turned_webp_of_a_solid_comic_has_its_upright_shape() {
        val turned = ImageMetadata { exif = byteArrayOf(0x4D, 0x4D, 0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0, 0, 0, 0, 0) }
        val file = ImageKodec.encodeWebpLossless(quarters(300, 240, noise = true), turned)
        assertTrue(file.size > HEADER_BYTES)
        val pages = List(3) { "p$it.webp" to file }
        for ((what, bytes) in listOf(
            "7z" to SevenZipWriter.write(pages.map { (name, data) -> EntrySpec.file(name, data) }),
            "RAR" to ArchiveFixtures.solidRar5(*pages.toTypedArray()),
        )) {
            val comic = CbzDocument.open(ArchiveFixtures.ArraySource(bytes))
            assertTrue(comic.hasSharedPages, what)
            assertEquals(List(3) { 240.0 to 300.0 }, comic.pages.map { it.displayWidth to it.displayHeight }, what)
        }
    }

    private companion object {
        val COLOURS = listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFFFFFF00.toInt())
    }
}
