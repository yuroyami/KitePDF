package io.github.yuroyami.kitepdf.epub

/** A book whose first chapter is pre-paginated, with [flowing] as a second, reflowable chapter when it is given. */
internal object PrePaginatedFixture {
    fun epub(page: String, extra: List<Pair<String, ByteArray>> = emptyList(), flowing: String? = null): ByteArray = EpubFixtures.storedZip(
        listOf(
            "mimetype" to "application/epub+zip".encodeToByteArray(),
            "META-INF/container.xml" to """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".encodeToByteArray(),
            "OEBPS/content.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">x</dc:identifier></metadata>
                <manifest><item id="p" href="p.xhtml" media-type="application/xhtml+xml"/>
                ${if (flowing != null) """<item id="f" href="f.xhtml" media-type="application/xhtml+xml"/>""" else ""}${EpubFixtures.manifestItems(extra)}</manifest>
                <spine><itemref idref="p" properties="rendition:layout-pre-paginated"/>${if (flowing != null) """<itemref idref="f"/>""" else ""}</spine>
                </package>""".encodeToByteArray(),
            "OEBPS/p.xhtml" to page.encodeToByteArray(),
        ) + (if (flowing != null) listOf("OEBPS/f.xhtml" to flowing.encodeToByteArray()) else emptyList()) + extra,
    )
}
