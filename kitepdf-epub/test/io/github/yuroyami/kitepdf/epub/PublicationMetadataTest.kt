package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What a package says besides the title and the authors: description, publisher, date, subjects, series and more (#1233). */
class PublicationMetadataTest {

    private fun metadata(version: String, inner: String, root: String = ""): EpubMetadata {
        val opf = """<?xml version="1.0"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="$version" unique-identifier="uid"$root>
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">$inner</metadata>
              <manifest><item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest>
              <spine><itemref idref="c1"/></spine>
            </package>"""
        val container = """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        return EpubDocument.open(
            EpubFixtures.storedZip(
                listOf(
                    "META-INF/container.xml" to container.encodeToByteArray(),
                    "content.opf" to opf.encodeToByteArray(),
                    "ch1.xhtml" to "<html><body><p>Text</p></body></html>".encodeToByteArray(),
                ),
            ),
        ).epubMetadata
    }

    @Test
    fun an_epub_3_package_gives_its_refined_metadata() {
        val m = metadata(
            "3.0",
            """
            <dc:identifier id="uid">urn:uuid:1</dc:identifier>
            <dc:identifier id="isbn">9780000000002</dc:identifier>
            <meta refines="#isbn" property="identifier-type" scheme="onix:codelist5">15</meta>
            <dc:title id="t1">The Kite</dc:title>
            <meta refines="#t1" property="title-type">main</meta>
            <dc:title id="t2">A Tale of Wind</dc:title>
            <meta refines="#t2" property="title-type">subtitle</meta>
            <dc:creator id="a" xml:lang="ja" dir="ltr">村上</dc:creator>
            <meta refines="#a" property="role" scheme="marc:relators">aut</meta>
            <meta refines="#a" property="role" scheme="marc:relators">ill</meta>
            <meta refines="#a" property="file-as">Murakami</meta>
            <meta refines="#a" property="alternate-script" xml:lang="en">Murakami H.</meta>
            <dc:contributor id="b">Bo Translator</dc:contributor>
            <meta refines="#b" property="role" scheme="marc:relators">trl</meta>
            <dc:language>ja</dc:language><dc:language>en</dc:language>
            <dc:publisher> Kite   Press </dc:publisher>
            <dc:date>2020-05-01</dc:date>
            <dc:subject>Fiction</dc:subject><dc:subject>Kites</dc:subject>
            <dc:description>&lt;p&gt;One &lt;i&gt;fine&lt;/i&gt; day.&lt;/p&gt;&lt;p&gt;And another &amp;amp; more.&lt;/p&gt;</dc:description>
            <dc:rights>All of them</dc:rights>
            <dc:source>urn:isbn:9780000000019</dc:source>
            <meta property="belongs-to-collection" id="set">A Set</meta>
            <meta refines="#set" property="collection-type">set</meta>
            <meta property="belongs-to-collection" id="s">Winds</meta>
            <meta refines="#s" property="collection-type">series</meta>
            <meta refines="#s" property="group-position">2.5</meta>
            <meta property="schema:accessibilityFeature">tableOfContents</meta>
            <meta property="schema:accessibilityFeature">alternativeText</meta>
            <meta property="schema:accessibilitySummary">Fine.</meta>
            <meta property="dcterms:modified">2020-05-01T10:20:30Z</meta>
            <meta property="schema:genre">Fantasy</meta>
            """,
        )
        assertEquals("The Kite", m.title)
        assertEquals("A Tale of Wind", m.subtitle)
        assertEquals(
            EpubContributor("村上", listOf("aut", "ill"), "Murakami", "ja", rightToLeft = false, alternateNames = mapOf("en" to "Murakami H.")),
            m.creatorDetails.single(),
        )
        assertEquals(listOf(EpubContributor("Bo Translator", "trl")), m.contributors)
        assertEquals(listOf("ja", "en"), m.languages)
        assertEquals(listOf(EpubIdentifier("9780000000002", "ISBN")), m.identifiers)
        assertEquals("Kite Press", m.publisher)
        assertEquals("2020-05-01", m.published)
        assertEquals(listOf("Fiction", "Kites"), m.subjects)
        assertEquals("One fine day.\nAnd another & more.", m.description)
        assertEquals("All of them", m.rights)
        assertEquals("urn:isbn:9780000000019", m.source)
        assertEquals(EpubSeries("Winds", 2.5), m.series)
        assertEquals(listOf("tableOfContents", "alternativeText"), m.accessibility.features)
        assertEquals("Fine.", m.accessibility.summary)
        assertEquals(1_588_328_430L, m.modified)
        assertEquals("Fantasy", m.meta("schema:genre"))
        assertNull(m.meta("schema:other"))
    }

    @Test
    fun an_epub_2_package_gives_the_same_from_its_attributes_and_names() {
        val m = metadata(
            "2.0",
            """
            <dc:identifier id="uid">urn:uuid:1</dc:identifier>
            <dc:identifier opf:scheme="ISBN">9780000000002</dc:identifier>
            <dc:title>The Kite</dc:title>
            <dc:creator opf:role="aut" opf:file-as="Writer, Ada">Ada Writer</dc:creator>
            <dc:contributor opf:role="trl">Bo Translator</dc:contributor>
            <dc:language>en</dc:language>
            <dc:date opf:event="modification">2021-01-01</dc:date>
            <dc:date opf:event="publication">2020</dc:date>
            <dc:description>Plain text, 1 &lt; 2.</dc:description>
            <meta name="calibre:series" content="Winds"/>
            <meta name="calibre:series_index" content="2.0"/>
            """,
        )
        assertEquals(EpubContributor("Ada Writer", "aut", "Writer, Ada"), m.creatorDetails.single())
        assertEquals("trl", m.contributors.single().role)
        assertEquals(EpubIdentifier("9780000000002", "ISBN"), m.identifiers.single())
        assertEquals("2020", m.published)
        assertEquals("Plain text, 1 < 2.", m.description)
        assertEquals(EpubSeries("Winds", 2.0), m.series)
        assertNull(m.publisher)
        assertEquals(emptyList(), m.subjects)
    }

    @Test
    fun an_fb2_book_gives_its_publisher_date_series_and_translator() {
        val fb2 = """<?xml version="1.0" encoding="UTF-8"?>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
            <description><title-info><genre>sf</genre><genre>prose</genre>
            <author><first-name>Lev</first-name><middle-name>N.</middle-name><last-name>Tolstoy</last-name></author>
            <book-title>Stories</book-title><annotation><p>Two stories.</p><p>Both short.</p></annotation>
            <keywords>snow, winter</keywords><date value="1899-01-01">1899</date><lang>ru</lang>
            <translator><nickname>Bo</nickname></translator><sequence name="Tales" number="3"/></title-info>
            <publish-info><publisher>Kite Press</publisher><year>2020</year><isbn>9780000000002</isbn></publish-info></description>
            <body><section><p>Text.</p></section></body></FictionBook>"""
        val m = EpubDocument.openFb2(fb2.encodeToByteArray()).epubMetadata
        assertEquals(listOf(EpubContributor("Lev N. Tolstoy", "aut", "Tolstoy, Lev N.")), m.creatorDetails)
        assertEquals(listOf(EpubContributor("Bo", "trl")), m.contributors)
        assertEquals("Two stories. Both short.", m.description)
        assertEquals(listOf("sf", "prose", "snow", "winter"), m.subjects)
        assertEquals("Kite Press", m.publisher)
        assertEquals("2020", m.published)
        assertEquals(EpubIdentifier("9780000000002", "ISBN"), m.identifiers.single())
        assertEquals(EpubSeries("Tales", 3.0), m.series)
    }

    @Test
    fun a_package_without_these_fields_gives_none() {
        val m = metadata("3.0", "<dc:title>T</dc:title>")
        assertNull(m.description)
        assertNull(m.series)
        assertNull(m.modified)
        assertEquals(emptyList(), m.contributors)
        assertEquals(EpubAccessibility(), m.accessibility)
    }
}
