package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.cbz.ArchiveFixtures.bmp
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A comic that [CbzBuilder] made opens again as what was asked for (#1374). */
class CbzBuilderTest {

    private fun info(comic: ByteArray) = XmlDocument.parse(assertNotNull(ZipReader(comic).read("ComicInfo.xml")))

    @Test
    fun a_built_comic_opens_with_its_pages_sizes_and_metadata() {
        val comic = CbzBuilder()
            .metadata { title = "Sturm & Drang <1>"; series = "凧"; number = "0.5"; writers += "A. Writer"; writers += "עברית"; manga = CbzManga.YesAndRightToLeft }
            .page(bmp(7, 3), type = CbzPageType.FrontCover)
            .page(CbzFixtures.webpLossless6x4(), bookmark = "Chapter \"1\"", key = "k")
            .page(bmp(9, 2), doublePage = true)
            .build()
        val doc = CbzDocument.open(comic)
        assertEquals(listOf("001.bmp", "002.webp", "003.bmp"), doc.entryNames)
        assertEquals(listOf(7.0 to 3.0, 6.0 to 4.0, 9.0 to 2.0), doc.pages.map { it.displayWidth to it.displayHeight })
        val m = assertNotNull(doc.comicMetadata)
        assertEquals("Sturm & Drang <1>", m.title)
        assertEquals("凧", m.series)
        assertEquals("0.5", m.number)
        assertEquals(listOf("A. Writer", "עברית"), m.writers)
        assertTrue(doc.metadata.rightToLeft)
        assertEquals(3, m.pageCount)
        assertEquals(listOf(CbzPageType.FrontCover), m.pages[0].types)
        assertEquals("Chapter \"1\"", doc.outline.single().title)
        assertEquals("k", m.pages[1].key)
        assertTrue(m.pages[2].doublePage)
        assertEquals(listOf(7 to 3, 6 to 4, 9 to 2), m.pages.map { it.imageWidth to it.imageHeight })
        assertEquals(bmp(9, 2).size.toLong(), m.pages[2].imageSize)
        assertEquals(0, doc.coverIndex)
    }

    @Test
    fun every_field_comes_back_and_stands_in_the_order_of_the_schema() {
        val comic = CbzBuilder().page(bmp(1)).metadata {
            // Set from the last to the first, so that the order can only come from the writer.
            gtin = "9781234567897"; review = "Good"; mainCharacterOrTeam = "Kite"; communityRating = 4.25
            ageRating = CbzAgeRating.Everyone10Plus; seriesGroups = listOf("G"); storyArcNumbers = listOf("2", "7"); storyArcs = listOf("Arc", "List")
            scanInformation = "scan"; locations = listOf("Rome"); teams = listOf("T"); characters = listOf("C1", "C2"); manga = CbzManga.No
            blackAndWhite = true; format = "Web"; language = "pt-BR"; web = listOf("https://a.example/x%20y", "https://b.example")
            tags = listOf("tag"); genres = listOf("Drama"); imprint = "I"; publisher = "P"; translators = listOf("Tr"); editors = listOf("Ed")
            coverArtists = listOf("Ca"); letterers = listOf("Le"); colorists = listOf("Co"); inkers = listOf("In"); pencillers = listOf("Pe")
            writers = listOf("Wr"); day = 31; month = 12; year = 2026; notes = "line\nline"; summary = "sum"; alternateCount = 3
            alternateNumber = "1a"; alternateSeries = "Alt"; volume = 2024; count = 12; number = "3"; series = "S"; title = "T"
        }.build()
        val names = info(comic).root.elements.map { it.name }
        assertEquals(ComicFields.ORDER, names)
        val m = assertNotNull(CbzDocument.open(comic).comicMetadata)
        assertEquals(
            listOf<Any?>("T", "S", "3", 12, 2024, "Alt", "1a", 3, "sum", "line\nline", 2026, 12, 31),
            listOf(m.title, m.series, m.number, m.count, m.volume, m.alternateSeries, m.alternateNumber, m.alternateCount, m.summary, m.notes, m.year, m.month, m.day),
        )
        assertEquals(
            listOf("Wr", "Pe", "In", "Co", "Le", "Ca", "Ed", "Tr"),
            (m.writers + m.pencillers + m.inkers + m.colorists + m.letterers + m.coverArtists + m.editors + m.translators),
        )
        assertEquals(listOf("P", "I", "pt-BR", "Web", "scan", "Kite", "Good", "9781234567897"), listOf(m.publisher, m.imprint, m.language, m.format, m.scanInformation, m.mainCharacterOrTeam, m.review, m.gtin))
        assertEquals(listOf("Drama", "tag", "C1", "C2", "T", "Rome", "Arc", "List", "2", "7", "G"), m.genres + m.tags + m.characters + m.teams + m.locations + m.storyArcs + m.storyArcNumbers + m.seriesGroups)
        assertEquals(listOf("https://a.example/x%20y", "https://b.example"), m.web)
        assertEquals(true, m.blackAndWhite)
        assertEquals(CbzManga.No, m.manga)
        assertEquals(CbzAgeRating.Everyone10Plus, m.ageRating)
        assertEquals(4.3, m.communityRating)
        assertEquals(listOf("Image", "ImageSize", "ImageWidth", "ImageHeight"), info(comic).root.child("Pages")!!.elements.single().attributes.keys.toList())
    }

    @Test
    fun a_comic_without_metadata_says_nothing_but_its_pages() {
        val comic = CbzBuilder().page(bmp(1)).build()
        assertEquals(listOf("PageCount", "Pages"), info(comic).root.elements.map { it.name })
        assertNull(CbzDocument.open(comic).metadata.title)
    }

    @Test
    fun a_thousand_pages_keep_their_order_in_both_ways_to_sort() {
        val builder = CbzBuilder()
        for (i in 1..1000) builder.page(bmp(i))
        val doc = CbzDocument.open(builder.build())
        assertEquals((1..1000).map { it.toDouble() }, doc.pages.map { it.displayWidth })
        assertEquals("0001.bmp", doc.entryNames.first())
        assertEquals(doc.entryNames, doc.entryNames.sorted())
    }

    @Test
    fun names_count_when_they_sort_as_the_pages_do_and_follow_a_number_otherwise() {
        fun names(vararg n: String?) = CbzDocument.open(CbzBuilder().apply { for ((i, x) in n.withIndex()) page(bmp(i + 1), name = x) }.build())
            .also { doc -> assertEquals(n.indices.map { it + 1.0 }, doc.pages.map { it.displayWidth }) }.entryNames
        assertEquals(listOf("ch 1/ü & 1.bmp", "ch 1/ü & 2.bmp", "ch 10/a.bmp"), names("ch 1/ü & 1.jpg", "ch 1/ü & 2", "ch 10/a.BMP".lowercase()))
        assertEquals(listOf("001-cover.bmp", "002.bmp", "003-back.bmp"), names("art/cover", null, "art/back"))
        assertEquals(listOf("001-b.bmp", "002-a.bmp", "003-a.bmp"), names("b", "a", "a"))
        for (bad in listOf("../a", "/a", "a\\b", "", ".hidden", "c:/a")) assertFailsWith<IllegalArgumentException>(bad) { CbzBuilder().page(bmp(1), name = bad) }
    }

    @Test
    fun an_image_that_a_reader_would_not_show_is_refused() {
        val svg = "<svg xmlns='http://www.w3.org/2000/svg' width='1' height='1'/>".encodeToByteArray()
        for (bad in listOf(ByteArray(0), "text".encodeToByteArray(), svg, bmp(3).copyOf(12))) {
            val e = assertFailsWith<IllegalArgumentException> { CbzBuilder().page(bad) }
            assertTrue("JPEG" in e.message!!, e.message)
            assertFailsWith<IllegalArgumentException> { CbzBuilder().page { bad } }
            assertFailsWith<IllegalArgumentException> { CbzBuilder().page(ArchiveFixtures.ArraySource(bad)) }
        }
        assertFailsWith<IllegalArgumentException> { CbzBuilder().build() }
    }

    @Test
    fun values_that_comicinfo_cannot_hold_are_refused() {
        val bad = listOf<CbzMetadataBuilder.() -> Unit>(
            { writers += "Doe, Jane" }, { genres = listOf(" ") }, { month = 13 }, { day = 0 }, { year = 0 }, { count = -1 },
            { communityRating = 5.1 }, { communityRating = Double.NaN }, { web = listOf("https://a.example/x y") },
        )
        for (block in bad) assertFailsWith<IllegalArgumentException> { CbzBuilder().metadata(block) }
        val e = assertFailsWith<IllegalArgumentException> { CbzBuilder().metadata { writers += "Doe, Jane" } }
        assertTrue("Doe, Jane" in e.message!! && "comma" in e.message!!)
    }

    @Test
    fun bytes_a_source_and_a_loader_give_the_same_comic() {
        val image = CbzFixtures.webpLossy6x4()
        var loads = 0
        val a = CbzBuilder().page(image).build()
        val b = CbzBuilder().page(ArchiveFixtures.ArraySource(image)).build()
        val loading = CbzBuilder().page { loads++; image }
        val out = ByteArrayBuilder(16)
        loading.buildTo { bytes, offset, length -> out.append(bytes, offset, length) }
        assertContentEquals(a, b)
        assertContentEquals(a, out.toByteArray())
        assertEquals(2, loads)
        assertContentEquals(a, loading.build(), "a second build gives the same bytes")
        assertEquals(0, ZipReader(a).entry("001.webp")!!.method)
        assertContentEquals(image, ZipReader(a).read("001.webp"))
    }
}
