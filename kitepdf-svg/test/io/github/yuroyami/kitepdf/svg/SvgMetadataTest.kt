package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteMetadata
import kotlin.test.Test
import kotlin.test.assertEquals

/** What an SVG says about itself, for a viewer that shows a title (#1376). */
class SvgMetadataTest {

    private fun metadata(body: String, root: String = "") =
        SvgDocument.open("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"9\" height=\"9\" $root>$body</svg>".encodeToByteArray()).metadata

    private val inkscape = """
        <metadata id="m"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#" xmlns:cc="http://creativecommons.org/ns#" xmlns:dc="http://purl.org/dc/elements/1.1/">
          <cc:Work rdf:about="">
            <dc:format>image/svg+xml</dc:format>
            <dc:title>A drawing</dc:title>
            <dc:creator><cc:Agent><dc:title> Ann &amp; Bo </dc:title></cc:Agent></dc:creator>
            <dc:creator>Cy</dc:creator>
            <dc:language>de</dc:language>
          </cc:Work>
        </rdf:RDF></metadata>"""

    @Test
    fun the_metadata_of_inkscape_is_the_metadata_of_the_document() {
        assertEquals(KiteMetadata("A drawing", listOf("Ann & Bo", "Cy"), "de"), metadata(inkscape))
        assertEquals(KiteMetadata("Mine", listOf("Ann & Bo", "Cy"), "en-GB"), metadata("<title>Mine</title>$inkscape", "xml:lang=\"en-GB\""))
    }

    @Test
    fun a_title_alone_is_enough() {
        assertEquals(KiteMetadata("Only this"), metadata("<title>\n Only this </title><g><title>Not this</title></g>"))
        assertEquals(KiteMetadata(language = "fr"), metadata("<g><title>Not this</title></g>", "lang=\"fr\""))
    }

    @Test
    fun an_image_that_says_nothing_or_is_damaged_has_none() {
        assertEquals(KiteMetadata(), metadata("<title> </title><metadata/>"))
        for (damaged in listOf("<svg width=9><title", "<svg><metadata><rdf:RDF><cc:Work><dc:title>x", "<svg a=\"1\" a=\"2\"></g><title/></svg>")) {
            assertEquals(KiteMetadata(), SvgDocument.openOrNull(damaged.encodeToByteArray())?.metadata ?: KiteMetadata(), damaged)
        }
    }
}
