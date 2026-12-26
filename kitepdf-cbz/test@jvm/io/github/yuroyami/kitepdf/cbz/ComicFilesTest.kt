package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.cbz.ArchiveFixtures.bmp
import io.github.yuroyami.kitepdf.difftest.orOracle
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream
import javax.xml.XMLConstants
import javax.xml.transform.stream.StreamSource
import javax.xml.validation.SchemaFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.xml.sax.SAXException

/**
 * Comics that the builder and the editor wrote, read by programs that are not KitePDF (#1374).
 *
 * The schema check needs `ComicInfo-v2.0.xsd` and `ComicInfo-v2.1.xsd` of
 * https://github.com/anansi-project/comicinfo (MIT license) in `~/.cache/kitepdf/comicinfo`, or in the
 * folder that `KITEPDF_COMICINFO_SCHEMAS` or `-Dkitepdf.comicinfo.schemas` names. With `-Dkitepdf.comicinfo.out`, the comics are written to
 * that folder, to look at them with other tools.
 */
class ComicFilesTest {

    private fun CbzMetadataBuilder.twoZero() {
        title = "The Storm & <after>"; series = "凧"; number = "1a"; count = 12; volume = 2; alternateSeries = "Alt"; alternateNumber = "0.5"; alternateCount = 2
        summary = "Two\nlines"; notes = "n"; year = 2026; month = 12; day = 24; writers = listOf("A", "B"); pencillers = listOf("P"); inkers = listOf("I")
        colorists = listOf("C"); letterers = listOf("L"); coverArtists = listOf("CA"); editors = listOf("E"); publisher = "Pub"; imprint = "Imp"
        genres = listOf("G1", "G2"); web = listOf("https://a.example/?a=1&b=2", "https://b.example"); language = "he"; format = "Web"; blackAndWhite = false
        manga = CbzManga.YesAndRightToLeft; characters = listOf("X"); teams = listOf("Y"); locations = listOf("Z"); scanInformation = "scan"
        storyArcs = listOf("Arc"); seriesGroups = listOf("Group"); ageRating = CbzAgeRating.AdultsOnly18Plus; communityRating = 3.777
        mainCharacterOrTeam = "X"; review = "r"
    }

    private fun CbzMetadataBuilder.draft() {
        translators = listOf("T"); tags = listOf("t1", "t2"); storyArcNumbers = listOf("4"); gtin = "9781234567897"
    }

    private val full by lazy {
        CbzBuilder().metadata { twoZero() }.apply { for ((i, t) in CbzPageType.entries.withIndex()) page(bmp(i + 1), type = t, key = "k$i", bookmark = "b & $i", doublePage = i % 2 == 0) }.build()
    }

    /** Each comic by name. Those that end in `-draft` have fields of the 2.1 draft. */
    private fun comics(): Map<String, ByteArray> {
        val bare = CbzBuilder().page(bmp(1), name = "é & 日本").build()
        val old = CbzFixtures.storedZip(listOf(
            "01.bmp" to bmp(1), "02.bmp" to bmp(2),
            "ComicInfo.xml" to "<?xml version='1.0'?><ComicInfo xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'><Number>1</Number><Manga>No</Manga><Review>r</Review></ComicInfo>".encodeToByteArray(),
        ))
        val damaged = CbzFixtures.storedZip(listOf("01.bmp" to bmp(1), "ComicInfo.xml" to "<ComicInfo><Title>x & y</Title></b><Year>2020</Year>".encodeToByteArray()))
        fun edit(bytes: ByteArray, block: CbzEditor.() -> Unit) = CbzDocument.open(bytes).edit().apply(block).save()
        val rating = CbzAgeRating.entries.associate { r -> "age-${r.name}" to CbzBuilder().metadata { ageRating = r }.page(bmp(1)).build() }
        return rating + mapOf(
            "bare" to bare,
            "full" to full,
            "full-draft" to CbzBuilder().metadata { twoZero(); draft() }.page(bmp(3)).build(),
            "pages-edited" to edit(full) { removePage(0); movePage(4, 1); insertPage(2, bmp(40), bookmark = "new"); replacePage(0, CbzFixtures.webpLossy6x4()); setCover(3) },
            "appended" to edit(full) { appendPages(CbzDocument.open(full)); keepPages(5..15) },
            "all-fields-added" to edit(old) { metadata { twoZero() }; setCover(1) },
            "all-fields-added-draft" to edit(old) { metadata { twoZero(); draft() } },
            "all-fields-removed" to edit(full) {
                metadata {
                    title = null; series = ""; number = null; count = null; writers = emptyList(); web = emptyList(); manga = null; blackAndWhite = null
                    ageRating = null; communityRating = null; review = null; summary = " "
                }
            },
            "damaged-repaired" to edit(damaged) { metadata { number = "2" }; addPage(bmp(2)) },
            "info-created" to edit(CbzFixtures.storedZip(listOf("a/1.bmp" to bmp(1)))) { metadata { title = "t" } },
            "from-rar" to edit(ArchiveFixtures.rar5("1.bmp" to bmp(1), "ComicInfo.xml" to "<ComicInfo/>".encodeToByteArray())) { metadata { title = "t" } },
            "from-7z" to edit(ArchiveFixtures.sevenZip("1.bmp" to bmp(1), "2.bmp" to bmp(2))) { setCover(1) },
        )
    }

    private fun entries(comic: ByteArray): Map<String, ByteArray> = ZipInputStream(ByteArrayInputStream(comic)).use { zip ->
        generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() }
    }

    @Test
    fun a_reader_that_streams_the_archive_gets_every_entry() {
        val out = System.getProperty("kitepdf.comicinfo.out")?.let(::File)?.also { it.mkdirs() }
        for ((name, comic) in comics()) {
            out?.let { File(it, "$name.cbz").writeBytes(comic) }
            // ZipInputStream checks each CRC-32, and reads the local headers alone.
            assertEquals(CbzDocument.open(comic).archive.names.toSet(), entries(comic).keys, name)
        }
    }

    @Test
    fun comicinfo_validates_against_the_published_schemas() {
        val dir = File(System.getProperty("kitepdf.comicinfo.schemas") ?: System.getenv("KITEPDF_COMICINFO_SCHEMAS") ?: "${System.getProperty("user.home")}/.cache/kitepdf/comicinfo")
        dir.takeIf { File(it, "ComicInfo-v2.1.xsd").isFile && File(it, "ComicInfo-v2.0.xsd").isFile }.orOracle("The folder of the ComicInfo schemas ($dir)")
        val factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
        for (version in listOf("2.0", "2.1")) {
            val schema = factory.newSchema(File(dir, "ComicInfo-v$version.xsd"))
            for ((name, comic) in comics()) {
                if (version == "2.0" && name.endsWith("-draft")) continue
                val xml = entries(comic).getValue("ComicInfo.xml")
                val error = runCatching { schema.newValidator().validate(StreamSource(ByteArrayInputStream(xml))) }.exceptionOrNull()
                assertEquals(null, error?.message, "$name against $version:\n${xml.decodeToString()}")
            }
            // A schema that takes everything would say nothing about the comics.
            val wrong = "<ComicInfo><Year>soon</Year></ComicInfo>"
            assertFailsWith<SAXException>(version) { schema.newValidator().validate(StreamSource(wrong.reader())) }
        }
    }
}
