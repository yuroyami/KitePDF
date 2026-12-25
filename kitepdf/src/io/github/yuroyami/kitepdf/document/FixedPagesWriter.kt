package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.CivilTime
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteDocumentPlan
import io.github.yuroyami.kitepdf.core.KiteLineEnd
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KitePaperSize
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteTextLine
import io.github.yuroyami.kitepdf.core.Sha1
import io.github.yuroyami.kitepdf.core.contentUuid
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.toRaster
import io.github.yuroyami.kitepdf.core.render.encodeJpeg
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import io.github.yuroyami.kitepdf.core.xml.XmlWriter
import io.github.yuroyami.kitepdf.core.zip.ZipStreamWriter
import io.github.yuroyami.kitepdf.epub.EpubSpread
import io.github.yuroyami.kitepdf.svg.SvgCanvas
import io.github.yuroyami.kitepdf.svg.SvgOptions
import io.github.yuroyami.kitepdf.svg.SvgUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** What the package document of a book of pages says about the book. */
internal class BookFacts(val title: String, val authors: List<String>, val language: String, val rightToLeft: Boolean, val spread: EpubSpread, val modified: Long)

/**
 * Writes an EPUB 3 of a fixed layout (EPUB 3.3, 8.2), one XHTML file for each page, straight into a sink:
 * a page is out of memory once it is written. A page is a drawing in SVG or an image, with the text over
 * it that nobody sees, for the search, the selection and the voice of a reading system, and with its links.
 */
internal class FixedPagesWriter(
    sink: KiteByteSink,
    private val plan: KiteDocumentPlan,
    private val facts: BookFacts,
    private val sizeOf: ((KitePage) -> KitePaperSize)?,
    private val images: PageImages,
    private val asImages: Boolean,
    private val withText: Boolean,
    private val svg: SvgOptions,
    private val hostOutlines: (text: String, spec: FontSpec) -> KitePath?,
    private val labelOf: (position: Int) -> String?,
) {
    private val zip = ZipStreamWriter(sink)
    private val manifest = ArrayList<Item>()
    private val spine = ArrayList<Pair<String, String?>>()
    private val pictures = HashMap<String, String>()
    private val hashes = Sha1()
    private var cover: String? = null

    private class Item(val id: String, val href: String, val type: String, val properties: String? = null)

    /** Where a page stands on its sheet: [scale] times as large, and moved. */
    private class Spot(val scale: Double, val left: Double, val top: Double) {
        fun of(r: KiteRectangle) = r.normalized().let { KiteRectangle(left + it.left * scale, top + it.bottom * scale, left + it.right * scale, top + it.top * scale) }
    }

    fun write() {
        require(plan.size > 0) { "A book needs a page" }
        zip.put("mimetype", "application/epub+zip".encodeToByteArray(), compress = false)
        val container = XmlWriter(indent = "  ").declaration()
            .element("container", "version" to "1.0", "xmlns" to "urn:oasis:names:tc:opendocument:xmlns:container") {
                element("rootfiles") { empty("rootfile", "full-path" to "$FOLDER/package.opf", "media-type" to "application/oebps-package+xml") }
            }
        zip.put("META-INF/container.xml", container.toString().encodeToByteArray())
        put("css", "pages.css", "text/css", CSS.encodeToByteArray())
        for (at in 0 until plan.size) page(at)
        put("nav", "nav.xhtml", XHTML, navigation().encodeToByteArray(), "nav")
        zip.put("$FOLDER/package.opf", packageDocument().encodeToByteArray())
        zip.finish()
    }

    private fun put(id: String, name: String, type: String, bytes: ByteArray, properties: String? = null) {
        zip.put("$FOLDER/$name", bytes)
        manifest += Item(id, name, type, properties)
        hashes.update(Sha1.hash(bytes))
    }

    private fun page(at: Int) {
        // A pixel of CSS is three quarters of a point, and the size of a page is told in whole ones.
        val size = plan.sizeAt(at, sizeOf).let { KitePaperSize(it.width / POINTS, it.height / POINTS) }
        val width = size.width.roundToInt().coerceAtLeast(1)
        val height = size.height.roundToInt().coerceAtLeast(1)
        val body = plan.take(at) { page -> Drawn(at, page, size, width, height).body() } ?: ""
        val label = labelOf(at) ?: "${at + 1}"
        val html = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE html>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" lang=\"").append(XmlEscape.attribute(facts.language))
                .append("\" xml:lang=\"").append(XmlEscape.attribute(facts.language)).append("\">\n<head><title>").append(XmlEscape.text(label))
                .append("</title><meta name=\"viewport\" content=\"width=$width, height=$height\"/><link rel=\"stylesheet\" type=\"text/css\" href=\"../pages.css\"/></head>\n")
                .append("<body><div class=\"page\" style=\"width:${width}px;height:${height}px\">\n").append(body).append("</div></body>\n</html>\n")
        }
        put("p${at + 1}", pageName(at), XHTML, html.encodeToByteArray(), if ("<svg" in body) "svg" else null)
        if (at == 0 && cover == null) cover()
        spine += "p${at + 1}" to side(at, width, height)
    }

    /** The picture that a library shows: the first page, unless the page is a picture already. */
    private fun cover() {
        val drawn = try {
            val page = plan.page(0)
            val scale = COVER_HEIGHT / (page.displayHeight * page.pointsPerUnit).coerceAtLeast(page.displayWidth * page.pointsPerUnit)
            page.toRaster(scale, hostOutlines = hostOutlines).encodeJpeg(85)
        } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            kiteWarn { "the book has no cover, because its first page cannot be drawn: ${failure.message}" }
            return
        }
        cover = "cover"
        put("cover", "images/cover.jpg", "image/jpeg", drawn, "cover-image")
    }

    /** The side of a spread. The first page stands alone, as the cover of a book does, and so does a page as wide as two. */
    private fun side(at: Int, width: Int, height: Int): String? = when {
        facts.spread == EpubSpread.NONE -> null
        width > height -> "rendition:page-spread-center"
        at == 0 -> if (facts.rightToLeft) "page-spread-left" else "page-spread-right"
        else -> null
    }

    private inner class Drawn(private val at: Int, private val page: KitePage, size: KitePaperSize, private val width: Int, private val height: Int) {
        private val spot = minOf(size.width / page.displayWidth, size.height / page.displayHeight).let { scale ->
            Spot(scale, maxOf(0.0, (size.width - page.displayWidth * scale) / 2), maxOf(0.0, (size.height - page.displayHeight * scale) / 2))
        }

        fun body(): String {
            // The links first: a book drops the layout of a chapter that is not in use.
            val links = plan.links(at)
            val out = StringBuilder()
            val picture = if (asImages) images.of(page) else onlyImageOf(page)
            if (picture == null) drawing(out) else picture(out, picture)
            if (withText) text(out)
            for (link in links) link(out, link)
            return out.toString()
        }

        private fun drawing(out: StringBuilder) {
            val canvas = SvgCanvas(width.toDouble(), height.toDouble(), svg)
            val place = KiteMatrix(spot.scale, 0.0, 0.0, spot.scale, spot.left, spot.top)
            page.renderTo(canvas, place.concat(page.displayToDeviceBase()))
            out.append(canvas.toByteArray().decodeToString())
        }

        private fun picture(out: StringBuilder, picture: PageImage) {
            val hash = contentUuid(picture.bytes)
            val name = pictures.getOrPut(hash) {
                val number = "${pictures.size + 1}".padStart(4, '0')
                "images/$number.${picture.extension}".also {
                    // It is the cover too, and EPUB knows the cover by the image.
                    val first = at == 0 && cover == null
                    if (first) cover = "i$number"
                    put("i$number", it, picture.mediaType, picture.bytes, if (first) "cover-image" else null)
                }
            }
            val box = spot.of(KiteRectangle(0.0, 0.0, page.displayWidth, page.displayHeight))
            out.append("<img src=\"../").append(name).append("\" alt=\"\" style=\"").append(area(box)).append("\"/>\n")
        }

        private fun text(out: StringBuilder) {
            val blocks = try {
                page.textContent()?.blocks.orEmpty()
            } catch (failure: Exception) {
                kiteWarn { "the text of a page cannot be read, so the page has only its picture: ${failure.message}" }
                return
            }
            for (block in blocks) {
                val start = out.length
                out.append("<p>")
                val inside = out.length
                for (line in block.lines) words(out, line)
                if (out.length == inside) out.setLength(start) else out.append("</p>\n")
            }
        }

        /**
         * A line at its place, so that what a reader marks lies over the letters of the drawing. Its letters
         * are spaced as if the font were Helvetica, which the fonts without serifs of most systems are close to.
         * A wide gap ends the piece, because no space is as wide.
         */
        private fun words(out: StringBuilder, line: KiteTextLine) {
            val r = spot.of(line.bounds)
            val size = (if (line.vertical) r.width else r.height) * LETTERS
            if (!(size > 0.0) || !size.isFinite()) return
            var start = 0
            while (start < line.text.length) {
                if (line.text[start].isWhitespace()) { start++; continue }
                var end = start
                var next = start
                while (next < line.text.length) {
                    while (next < line.text.length && !line.text[next].isWhitespace()) next++
                    end = next
                    while (next < line.text.length && line.text[next].isWhitespace()) next++
                    if (next < line.text.length && abs(line.charEdges[next] - line.charEdges[end]) * spot.scale > size * WIDE) break
                }
                piece(out, line, start, end, r, size, goesOn = next < line.text.length || line.end != KiteLineEnd.NONE && line.end != KiteLineEnd.HYPHEN)
                start = next
            }
        }

        private fun piece(out: StringBuilder, line: KiteTextLine, start: Int, end: Int, r: KiteRectangle, size: Double, goesOn: Boolean) {
            var low = Double.POSITIVE_INFINITY
            var high = Double.NEGATIVE_INFINITY
            for (i in start..end) { low = minOf(low, line.charEdges[i]); high = maxOf(high, line.charEdges[i]) }
            val from = (if (line.vertical) spot.top else spot.left) + low * spot.scale
            val length = (high - low) * spot.scale
            if (!from.isFinite() || !length.isFinite() || from < 0.0 || from >= (if (line.vertical) height else width)) return
            if (r.bottom + r.height / 2 !in 0.0..height.toDouble() || r.left >= width || r.right <= 0.0) return
            val text = line.text.substring(start, end)
            val natural = if (line.vertical) text.length * size else text.sumOf { widthInHelvetica(it) } * size / 1000
            val spacing = ((length - natural) / text.length).coerceIn(-size / 4, size)
            val backwards = !line.vertical && line.charEdges[end] < line.charEdges[start]
            out.append(if (line.vertical) "<span class=\"v\"" else "<span").append(if (backwards) " dir=\"rtl\"" else "")
                .append(" style=\"left:").append(number(if (line.vertical) r.left else from)).append("px;top:").append(number(if (line.vertical) from else r.bottom))
                .append("px;font-size:").append(number(size)).append("px;letter-spacing:").append(number(spacing)).append("px\">").append(XmlEscape.text(text))
            if (goesOn) out.append(' ')
            out.append("</span>")
        }

        private fun link(out: StringBuilder, link: KiteDocumentPlan.Link) {
            val r = spot.of(link.rect)
            if (!(r.width > 0.0 && r.height > 0.0) || !(r.left + r.right + r.bottom + r.top).isFinite()) return
            val to = link.place?.let { pageName(it.position).substringAfter('/') } ?: link.uri?.let(KiteDocumentPlan::addressOf)?.takeIf(::isAddress)
                ?: return plan.lose(at, "The link to ${link.uri} is left out, because a book takes only addresses of the web, of mail and of phones")
            val name = link.place?.let { labelOf(it.position) ?: "${it.position + 1}" } ?: to
            out.append("<a href=\"").append(XmlEscape.attribute(to)).append("\" title=\"").append(XmlEscape.attribute(name)).append("\" style=\"").append(area(r)).append("\"></a>\n")
        }
    }

    private fun area(r: KiteRectangle) = "left:${number(r.left)}px;top:${number(r.bottom)}px;width:${number(r.width)}px;height:${number(r.height)}px"

    private fun navigation(): String {
        val xml = XmlWriter(indent = "  ").declaration()
        xml.raw("\n<!DOCTYPE html>")
        fun list(entries: List<KiteDocumentPlan.Entry>) {
            xml.element("ol") {
                for (e in entries) element("li") {
                    val label = e.title.trim().ifEmpty { e.place?.let { labelOf(it.position) ?: "${it.position + 1}" } ?: "..." }
                    val to = e.place?.position
                    if (to != null) element("a", label, "href" to pageName(to)) else element("span", label)
                    if (e.children.isNotEmpty()) list(e.children)
                }
            }
        }
        xml.element("html", "xmlns" to "http://www.w3.org/1999/xhtml", "xmlns:epub" to "http://www.idpf.org/2007/ops", "lang" to facts.language, "xml:lang" to facts.language) {
            element("head") { element("title", facts.title) }
            element("body") {
                element("nav", "epub:type" to "toc", "id" to "toc") {
                    element("h1", facts.title)
                    if (plan.outline.isEmpty()) element("ol") { element("li") { element("a", facts.title, "href" to pageName(0)) } } else list(plan.outline)
                }
                element("nav", "epub:type" to "page-list", "id" to "page-list", "hidden" to "hidden") {
                    element("ol") { for (at in 0 until plan.size) element("li") { element("a", (labelOf(at) ?: "").trim().ifEmpty { "${at + 1}" }, "href" to pageName(at)) } }
                }
            }
        }
        return xml.toString() + "\n"
    }

    private fun packageDocument(): String {
        val xml = XmlWriter(indent = "  ").declaration()
        xml.element("package", "xmlns" to "http://www.idpf.org/2007/opf", "version" to "3.0", "unique-identifier" to "pub-id") {
            element("metadata", "xmlns:dc" to "http://purl.org/dc/elements/1.1/") {
                element("dc:identifier", "urn:uuid:" + contentUuid(hashes.digest(), facts.title.encodeToByteArray()), "id" to "pub-id")
                element("dc:title", facts.title)
                element("dc:language", facts.language)
                for (author in facts.authors) if (author.isNotBlank()) element("dc:creator", author.trim())
                element("meta", CivilTime.of(facts.modified).toString(), "property" to "dcterms:modified")
                element("meta", "pre-paginated", "property" to "rendition:layout")
                if (facts.spread != EpubSpread.AUTO) element("meta", facts.spread.name.lowercase(), "property" to "rendition:spread")
                cover?.let { empty("meta", "name" to "cover", "content" to it) }
            }
            element("manifest") { for (item in manifest) empty("item", "id" to item.id, "href" to item.href, "media-type" to item.type, "properties" to item.properties) }
            element("spine", "page-progression-direction" to if (facts.rightToLeft) "rtl" else null) {
                for ((id, properties) in spine) empty("itemref", "idref" to id, "properties" to properties)
            }
        }
        return xml.toString() + "\n"
    }

    private fun pageName(at: Int) = "pages/${"${at + 1}".padStart(maxOf(4, "${plan.size}".length), '0')}.xhtml"

    private companion object {
        const val FOLDER = "EPUB"
        const val XHTML = "application/xhtml+xml"
        const val POINTS = 0.75
        const val COVER_HEIGHT = 1200.0

        /** The size of the letters in a line of a height that has room above and below them. */
        const val LETTERS = 0.85

        /** How many times the size of the letters a gap is that a space cannot be. */
        const val WIDE = 1.5

        const val CSS = "html, body { margin: 0; padding: 0; }\n" +
            ".page { position: relative; overflow: hidden; background: #fff; }\n" +
            ".page > svg { position: absolute; left: 0; top: 0; }\n" +
            ".page > img, .page > a { position: absolute; display: block; }\n" +
            ".page > p { margin: 0; }\n" +
            ".page > p > span { position: absolute; white-space: pre; line-height: 1.15; color: transparent; font-family: sans-serif; }\n" +
            ".page > p > span.v { writing-mode: vertical-rl; -epub-writing-mode: vertical-rl; }\n"

        fun number(v: Double): String {
            val hundredths = (v * 100).roundToLong()
            val whole = abs(hundredths) / 100
            val rest = abs(hundredths) % 100
            val sign = if (hundredths < 0) "-" else ""
            return if (rest == 0L) "$sign$whole" else "$sign$whole.${"$rest".padStart(2, '0').trimEnd('0')}"
        }

        /** Whether a book can link to [address]: anywhere on the web, but to nothing that runs or holds a document. */
        fun isAddress(address: String): Boolean {
            val scheme = address.substringBefore(':', "").lowercase()
            return scheme in setOf("http", "https", "mailto", "tel", "ftp")
        }
    }
}

/** SVG that lies in a page of a book. */
internal fun svgInPages(pixelsPerPoint: Double, jpegQuality: Int?, hostOutlines: (String, FontSpec) -> KitePath?): SvgOptions =
    SvgOptions(unit = SvgUnit.Pixels, pixelsPerPoint = pixelsPerPoint, jpegQuality = jpegQuality, hostOutlines = hostOutlines)
