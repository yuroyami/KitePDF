package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.archivekodec.archive.EntrySpec
import io.github.yuroyami.archivekodec.archive.zip.ZipWriter
import io.github.yuroyami.archivekodec.codec.CodecId
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.svg.SvgDocument

/**
 * What stands in for the pages of a book while its one chapter is a standalone SVG (#1377). The
 * scripts see the DOM that a book's scripts see, and a change of theirs goes to [image], whose page
 * is the picture itself, instead of to a layout.
 */
internal class SvgStage(val image: SvgDocument, private val loadScript: ((href: String) -> ByteArray?)?) {

    /** The size of the window, in points of the layout. */
    val viewport: Pair<Double, Double>
        get() = image.pages.single().let { it.displayWidth * PT_PER_PX to it.displayHeight * PT_PER_PX }

    val version: Int get() = image.chapterRevision

    /** The bytes that [href] names, as the SVG writes it: those that the app gives, and nothing without it. */
    fun load(href: String): ByteArray? = loadScript?.invoke(href)

    fun replace(tree: KiteXmlNode.Element) {
        image.replaceTree(tree)
    }

    private companion object {
        const val PT_PER_PX = 0.75
    }
}

/**
 * Makes the book that [EpubScriptSession] runs the scripts of a standalone SVG through (#1377): one
 * scripted chapter, which is the SVG itself. `SvgScriptRunner` of `kitepdf-javascript` is what an
 * app calls.
 */
@KiteRawApi
public object SvgScriptBook {

    /**
     * The book of [image]. A session over it takes a tap on the page of [image], and what a script
     * changes shows there.
     *
     * @param loadScript the text of an external script, by the address that the SVG writes. Without
     *   it, or when it answers null, such a script does not run.
     */
    public fun of(image: SvgDocument, loadScript: ((href: String) -> ByteArray?)? = null): EpubDocument {
        val opf = """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">""" +
            """<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>SVG</dc:title><dc:language>en</dc:language></metadata>""" +
            """<manifest><item id="i" href="$FILE" media-type="image/svg+xml" properties="scripted"/></manifest>""" +
            """<spine><itemref idref="i"/></spine></package>"""
        val container = """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles>""" +
            """<rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        val zip = ZipWriter.write(
            listOf(
                "mimetype" to "application/epub+zip".encodeToByteArray(),
                "META-INF/container.xml" to container.encodeToByteArray(),
                "content.opf" to opf.encodeToByteArray(),
                FILE to image.markup.encodeToByteArray(),
            ).map { (name, bytes) -> EntrySpec.file(name, bytes) { method = CodecId.STORE } },
        )
        return EpubDocument.open(zip).also { it.stage = SvgStage(image, loadScript) }
    }

    private const val FILE = "image.svg"
}
