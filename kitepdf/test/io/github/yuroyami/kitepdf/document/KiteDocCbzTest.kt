package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitepdf.cbz.CbzBuilder
import io.github.yuroyami.kitepdf.cbz.CbzDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class KiteDocCbzTest {

    /** 2x1 24-bit BMP, fully valid, same bytes CbzFixtures builds. */
    private fun bmp(): ByteArray {
        val header = ByteArray(54)
        header[0] = 'B'.code.toByte(); header[1] = 'M'.code.toByte()
        fun le32(o: Int, v: Int) { var s = 0; var i = o; while (s < 32) { header[i++] = ((v ushr s) and 0xFF).toByte(); s += 8 } }
        fun le16(o: Int, v: Int) { header[o] = (v and 0xFF).toByte(); header[o + 1] = ((v ushr 8) and 0xFF).toByte() }
        le32(2, 62); le32(10, 54); le32(14, 40); le32(18, 2); le32(22, 1)
        le16(26, 1); le16(28, 24); le32(34, 8)
        return header + byteArrayOf(0, 0, 0xFF.toByte(), 0xFF.toByte(), 0, 0, 0, 0)
    }

    @Test
    fun a_zip_of_images_is_cbz() {
        val cbz = storedZip(listOf("p1.bmp" to bmp(), "p2.bmp" to bmp()))
        assertEquals(KiteDocFormat.Cbz, KiteDoc.formatOf(cbz))
        assertIs<CbzDocument>(KiteDoc.open(cbz))
    }

    @Test
    fun a_tiff_page_beside_pngs_still_reads_as_cbz() {
        // KiteDoc's set of page extensions follows the decoders, as CbzDocument's does (#755).
        val zip = storedZip(listOf("1.bmp" to bmp(), "2.tiff" to byteArrayOf(1), "3.jxl" to byteArrayOf(1), "4.heic" to byteArrayOf(1), "5.wdp" to byteArrayOf(1)))
        assertEquals(KiteDocFormat.Cbz, KiteDoc.formatOf(zip))
    }

    @Test
    fun junk_beside_images_still_reads_as_cbz() {
        val cbz = storedZip(
            listOf(
                "p1.bmp" to bmp(),
                "Thumbs.db" to ByteArray(4),
                "ComicInfo.xml" to "<ComicInfo/>".encodeToByteArray(),
            )
        )
        assertEquals(KiteDocFormat.Cbz, KiteDoc.formatOf(cbz))
    }

    @Test
    fun a_zip_with_a_non_image_file_is_not_cbz() {
        val zip = storedZip(listOf("p1.bmp" to bmp(), "readme.txt" to "hi".encodeToByteArray()))
        assertNull(KiteDoc.formatOf(zip))
    }

    /** An editor keeps the files that are no pages, and the comic still has to open (#1374). */
    @Test
    fun a_root_comicinfo_makes_a_zip_with_other_files_a_comic() {
        val info = "<ComicInfo><Title>Kite</Title></ComicInfo>".encodeToByteArray()
        val readme = "readme.txt" to "hi".encodeToByteArray()
        for (name in listOf("ComicInfo.xml", "comicinfo.XML", "./ComicInfo.xml")) {
            val comic = storedZip(listOf("p1.bmp" to bmp(), readme, name to info))
            assertEquals(KiteDocFormat.Cbz, KiteDoc.formatOf(comic), name)
            assertEquals("Kite", assertIs<CbzDocument>(KiteDoc.open(comic)).metadata.title, name)
        }
        assertNull(KiteDoc.formatOf(storedZip(listOf(readme, "ComicInfo.xml" to info))), "no page")
        assertNull(KiteDoc.formatOf(storedZip(listOf("p1.bmp" to bmp(), readme, "backup/ComicInfo.xml" to info))), "not at the root")
    }

    @Test
    fun an_epub_with_images_inside_is_still_epub() {
        assertEquals(KiteDocFormat.Epub, KiteDoc.formatOf(sampleEpub()))
    }

    /** What the comic writer makes is a comic for the detection too (#1374). */
    @Test
    fun a_built_and_an_edited_comic_are_cbz() {
        val built = CbzBuilder().metadata { title = "Kite" }.page(bmp(), bookmark = "Start").page(bmp()).build()
        val edited = CbzDocument.open(built).edit().apply { removePage(1); addPage(bmp(), name = "last") }.save()
        for (bytes in listOf(built, edited)) {
            assertEquals(KiteDocFormat.Cbz, KiteDoc.formatOf(bytes))
            assertEquals("Kite", assertIs<CbzDocument>(KiteDoc.open(bytes)).metadata.title)
        }
    }

    /** A damaged CBR or CB7 names its archive kind from both calls, not "no format at all" (#952). */
    @Test
    fun a_damaged_rar_or_7z_comic_names_its_archive_kind() {
        val rar5 = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00) + ByteArray(200)
        val rar4 = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00) + ByteArray(200)
        val sevenZip = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C) + ByteArray(200)
        for ((bytes, kind) in listOf(rar5 to "RAR", rar4 to "RAR", sevenZip to "7z")) {
            for (open in listOf({ io.github.yuroyami.kitepdf.cbz.CbzDocument.open(bytes) }, { KiteDoc.open(bytes) })) {
                val e = kotlin.test.assertFailsWith<io.github.yuroyami.kitepdf.core.KiteFormatException> { open() }
                kotlin.test.assertTrue(e.message!!.startsWith("not a readable $kind archive"), "${e.message}")
            }
        }
    }
}
