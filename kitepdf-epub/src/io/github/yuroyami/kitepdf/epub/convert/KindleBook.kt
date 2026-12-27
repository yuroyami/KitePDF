@file:OptIn(KiteRawApi::class)

package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.archivekodec.codec.huffcdic.HuffCdic
import io.github.yuroyami.archivekodec.codec.palmdoc.PalmDoc
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.KiteImageInfo
import io.github.yuroyami.kitepdf.core.KiteMediaType
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.toImageFile
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlText
import io.github.yuroyami.kitepdf.epub.EpubLayout
import io.github.yuroyami.kitepdf.epub.EpubOrientation
import io.github.yuroyami.kitepdf.epub.Woff
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import io.github.yuroyami.kitepdf.epub.Woff2
import io.github.yuroyami.kitepdf.epub.script.WhatwgUrl
import io.github.yuroyami.kitepdf.epub.write.BookContents
import io.github.yuroyami.kitepdf.epub.write.ConvertedBook
import io.github.yuroyami.kitepdf.epub.write.CssEdit
import io.github.yuroyami.kitepdf.epub.write.EpubBook
import io.github.yuroyami.kitepdf.epub.write.EpubNavEntry
import io.github.yuroyami.kitepdf.epub.write.EpubPaths
import io.github.yuroyami.kitepdf.epub.write.KindleCompression
import io.github.yuroyami.kitepdf.epub.write.MarkupLinks
import io.github.yuroyami.kitepdf.epub.write.XhtmlCleaner

/**
 * Writes a book as a KF8 file, an `.azw3` (#1442). There is no public specification. This follows the
 * MobileRead wiki and the files that Calibre makes, and [MobiBook] reads the result.
 *
 * The text of the book is one run of UTF-8, cut into flows: flow 0 has the chapters, each as [KindleMarkup] cuts it, and
 * every style sheet and drawing is a flow of its own. The run lies in records of 4096 bytes, each compressed alone.
 * Indexes after it say where the chapters, their chunks and the entries of the contents are. Then come the
 * pictures and fonts, one record each.
 */
internal class KindleBook(private val book: EpubBook, private val contents: BookContents, private val compression: KindleCompression) {

    /* ── pictures, fonts and flows ───────────────────────────────────── */

    private val resources = ArrayList<ByteArray>()
    private val resourceOf = HashMap<String, Resource?>()
    private var hasFonts = false

    private class Resource(val number: Int, val type: String) {
        val isFont: Boolean get() = type.startsWith("font/")
        val url: String get() = "kindle:embed:${base32(number, 4)}" + if (isFont) "" else "?mime=$type"
    }

    /** The picture or font in [read], which [key] names, or null when a Kindle cannot show it. */
    private fun resource(key: String, name: String, read: () -> ByteArray?): Resource? = resourceOf.getOrPut(key) {
        val bytes = read() ?: return@getOrPut null
        val type = KiteMediaType.of(name, bytes)
        val font = when (type) {
            "font/woff" -> Woff.toSfnt(bytes)
            "font/woff2" -> Woff2.toSfnt(bytes)
            "font/ttf", "font/otf" -> bytes
            else -> null
        }?.takeIf { it.size > 12 }
        when {
            font != null -> { hasFonts = true; keep(fontRecord(font), if (font[0] == 'O'.code.toByte()) "font/otf" else "font/ttf") }
            type in IMAGES -> keep(bytes, type)
            type.startsWith("image/") -> runCatching { KiteImageData.fromEncodedImage(bytes)?.toImageFile() }.getOrNull()?.let { keep(it.bytes, it.mediaType) }
            else -> null
        } ?: null.also { kiteWarn { "kindle: a Kindle file does not hold $name, a file of type $type, so it is left out" } }
    }

    private fun resource(path: String): Resource? = resource(path, path) { book.read(path) }

    private fun keep(record: ByteArray, type: String): Resource { resources += record; return Resource(resources.size, type) }

    /** A font as its record holds it: `FONT`, its size, how it is stored, and the compressed file. */
    private fun fontRecord(font: ByteArray): ByteArray {
        val packed = Zlib.encode(font)
        val out = ByteArrayBuilder(packed.size + 24)
        out.appendAscii("FONT")
        for (v in listOf(font.size, 1, 24, 0, 0)) out.appendU32BE(v)
        out.append(packed)
        return out.toByteArray()
    }

    /** The flows after the text of the chapters. Flow 1 is the first one. */
    private val flows = ArrayList<String>()
    private val flowOf = HashMap<String, Int>()

    private fun flowUrl(number: Int, type: String) = "kindle:flow:${base32(number, 4)}?mime=$type"

    private fun flow(key: String, type: String, text: () -> String): String {
        val number = flowOf[key] ?: run {
            // The place is taken first, because a sheet can import one that imports it.
            flows += ""
            val at = flows.size
            flowOf[key] = at
            flows[at - 1] = text()
            at
        }
        return flowUrl(number, type)
    }

    private fun sheet(path: String): String = flow(path, "text/css") {
        // Each sheet is written inside the one that imports it.
        depth++
        try {
            if (depth > MAX_DEPTH) "" else css(path, TextEncoding.decode(book.zip.read(path) ?: ByteArray(0)))
        } finally {
            depth--
        }
    }

    private var depth = 0

    private fun drawing(path: String): String = flow(path, KiteMediaType.SVG) {
        val doc = book.zip.read(path)?.let { runCatching { XmlDocument.parse(it) }.getOrNull() }
        doc?.let { svg(path, it); it.toByteArray().decodeToString() } ?: "<svg xmlns=\"${XhtmlCleaner.SVG}\"/>"
    }

    /** The style sheet at [url] in the file at [home], whatever type the book gives it, or null for one that is not there. */
    private fun sheetAt(home: String, url: String): String? {
        if (KiteDataUrl.isDataUrl(url)) return KiteDataUrl.decode(url)?.let { data -> flow(url, "text/css") { css(home, TextEncoding.decode(data.bytes)) } }
        return book.resolve(home, url)?.takeIf { it in book.zip && !book.isLocked(it) }?.let(::sheet)
    }

    /** What a style or a picture at [url] in the file at [home] is in a Kindle file, or null for one that it does not have. */
    private fun shown(home: String, url: String): String? {
        if (KiteDataUrl.isDataUrl(url)) {
            val data = KiteDataUrl.decode(url)?.bytes ?: return null
            if (KiteMediaType.ofBytes(data) == KiteMediaType.SVG) return flow(url, KiteMediaType.SVG) { TextEncoding.decode(data) }
            return resource(url, "data") { data }?.url
        }
        val path = book.resolve(home, url)?.takeIf { it in book.zip && !book.isLocked(it) } ?: return null
        val type = book.itemAt(path)?.mediaType
        return when {
            type == "text/css" -> sheet(path)
            type == KiteMediaType.SVG || path.endsWith(".svg", ignoreCase = true) -> drawing(path)
            else -> resource(path)?.url
        }
    }

    /** The CSS of the file at [home] with the URLs of a Kindle file. What it does not have stays as an empty URL. */
    private fun css(home: String, css: String): String {
        val now = CssEdit.rewrite(css.trimStart('\uFEFF').replace(CHARSET, "")) { (if (it.isImport) sheetAt(home, it.url) else shown(home, it.url)) ?: "" }
        // A font is no WOFF any more, and its format says so.
        return FORMAT.replace(now) { it.groupValues[1] }
    }

    private fun svg(home: String, doc: XmlDocument) {
        for (e in doc.root.descendants().filter { it.localName == "script" }.toList()) e.remove()
        MarkupLinks.rewrite(doc) { use ->
            when {
                use.url.startsWith("#") || use.element?.localName == "a" -> null
                else -> shown(home, use.url) ?: ""
            }
        }
    }

    /* ── chapters ────────────────────────────────────────────────────── */

    private val chapters = book.chapters().filter { !book.isLocked(it.shown.path) }.distinctBy { it.shown.path }
    private val numberOf = chapters.withIndex().associate { (i, c) -> c.shown.path to i }
    /** A Kindle file has one layout. The text of a page that flows would not fit on a fixed one, so one such page makes all of them flow. */
    private val isFixed = chapters.isNotEmpty() && chapters.all { book.renditionOf(it).layout == EpubLayout.PRE_PAGINATED }
    private val styles = KindleStyles(book)

    /** The places that links go to. A link is written with its number, and gets its place when all chapters lie. */
    private val targets = ArrayList<Pair<Int, String>>()
    private val linkOf = HashMap<Pair<Int, String>, Int>()

    /** The link to the chapter that [url] in the file at [home] names, or null for one that no chapter shows. */
    private fun link(home: String, url: String): String? {
        val chapter = book.resolve(home, url)?.let(numberOf::get) ?: return null
        val target = chapter to fragmentOf(url)
        val number = linkOf.getOrPut(target) { targets += target; targets.size - 1 }
        return "kindle:pos:fid:$PENDING:off:${base32(number, 10)}"
    }

    private fun markup(number: Int): KindleMarkup {
        val item = chapters[number].shown
        val home = item.path
        val title = book.metadata.read().title.orEmpty()
        val doc = when (item.mediaType) {
            KiteMediaType.SVG, "image/png", "image/jpeg", "image/gif" -> pictured(shown(home, EpubPaths.relative(home, home)).orEmpty())
            else -> {
                val text = TextEncoding.decode(book.zip.read(home) ?: ByteArray(0))
                runCatching { XmlDocument.parse(text) }.getOrNull()?.takeIf { it.root.localName == "html" && it.root.child("body") != null }
                    ?: XhtmlCleaner(converted = true).clean(text, html = item.mediaType != KiteMediaType.XHTML, title = title, language = null)
            }
        }
        val boxes = styles.settle(home, doc)
        val page = if (isFixed) pageSize(doc) else null
        for (e in doc.root.descendants().toList()) if (e.parent != null) { if (e.localName == "svg" && KindleStyles.isDrawing(e)) drawn(home, e, boxes[e], page) else element(home, e) }
        for (e in doc.elements().toList()) attributes(home, e)
        // A page needs something that a place in the book can name.
        doc.root.child("body")?.let { if (it.children.none { n -> n is XmlElement || n is XmlText && n.text.isNotEmpty() }) it.append(XmlElement("div")) }
        return KindleMarkup(doc.root, number)
    }

    /** The page of a chapter that is one picture. */
    private fun pictured(url: String): XmlDocument =
        XmlDocument.parse("""<html xmlns="${KindleMarkup.XHTML}"><head><title/></head><body><div><img src="$url" alt="" style="max-width:100%;max-height:100%"/></div></body></html>""")

    /** Changes what a Kindle does not know: scripts go, styles and drawings become flows, and a player gives way to its text. */
    private fun element(home: String, e: XmlElement) {
        when (e.localName) {
            "script", "base", "iframe", "embed", "source", "track", "param" -> e.remove()
            "style" -> {
                val css = e.text
                if (css.isBlank()) e.remove()
                else e.replaceWith(XmlElement("link", "rel" to "stylesheet", "type" to "text/css", "media" to e["media"], "href" to flow("$home\n$css", "text/css") { css(home, css) }))
            }
            "link" -> {
                val url = if (KindleStyles.isSheet(e)) e["href"]?.takeIf { !it.startsWith("kindle:") } else null
                if (url != null) sheetAt(home, url)?.let { e["href"] = it } ?: e.remove()
                else if (!e["href"].orEmpty().startsWith("kindle:")) e.remove()
            }
            "audio", "video", "object" -> {
                val url = e["data"]
                val image = if (e.localName == "object" && url != null) shown(home, url) else null
                val stand = if (image != null) XmlElement("img", "src" to image, "alt" to e.text.trim()) else {
                    kiteWarn { "kindle: a Kindle file plays no ${e.localName}, so its text stands in $home" }
                    XmlElement("span")
                }
                stand["id"] = e["id"]
                stand["class"] = e["class"]
                val inside = if (image == null) e.children.toList() else emptyList()
                e.replaceWith(stand)
                for (n in inside) { n.remove(); stand.append(n) }
            }
        }
    }

    /**
     * A drawing in the text becomes a flow with an `img` in its place, which has the size of the drawing. One that only
     * shows a picture over its whole area, as on a cover, becomes that picture. [page] is the size of a fixed page.
     */
    private fun drawn(home: String, e: XmlElement, box: KindleStyles.Box?, page: Pair<Double, Double>?) {
        val declared = box?.declared.orEmpty()
        val view = e["viewBox"]?.trim()?.split(Regex("[\\s,]+"))?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 }
        val (width, height) = listOf("width", "height").map { (declared[it] ?: e[it])?.trim()?.lowercase()?.takeIf { v -> v.isNotEmpty() && v != "auto" } }
        val picture = pictureOf(home, e, view, width, height)
        val url = picture ?: run {
            val doc = XmlDocument.parse(e.copy().markup)
            svg(home, doc)
            val text = doc.toString()
            flow(text, KiteMediaType.SVG) { text }
        }
        val style = ArrayList<String>()
        val attributes = arrayOfNulls<String>(2)
        if (picture != null && isFixed && view != null) style += onPage(view, width, height, page, e["preserveAspectRatio"].orEmpty())
        else if (picture != null && isWhole(width) && isWhole(height)) style += "max-width:100%;max-height:100%"
        else for ((i, name) in listOf("width", "height").withIndex()) {
            // An attribute of an `img` counts pixels and percent only. A rule of the page wins over it, as over the one of the svg.
            val size = e[name]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (SIZE.matches(size)) attributes[i] = size.removeSuffix("px")
            else if (name !in declared) style += "$name:$size"
        }
        // The rules that name an svg say nothing about an img, so the box takes what they declare.
        val own = if (box?.namesTag == true) declared.filter { (name, value) -> name !in SVG_ONLY && !name.startsWith("--") && !value.contains("url(", ignoreCase = true) }
            .map { (name, value) -> "$name:$value" }.joinToString(";") else (if (box != null) box.style else e["style"])?.trim()?.trimEnd(';')
        val label = e["aria-label"] ?: e.child("title")?.text
        e.replaceWith(XmlElement(
            "img", "src" to url, "alt" to label?.trim().orEmpty(), "id" to e["id"], "class" to e["class"],
            "style" to (listOfNotNull(own) + style).filter { it.isNotEmpty() }.joinToString(";").ifEmpty { null },
            "width" to attributes[0], "height" to attributes[1],
        ))
    }

    /** The picture that [e] shows over its whole area and nothing else, or null for any other drawing. */
    private fun pictureOf(home: String, e: XmlElement, view: List<Double>?, width: String?, height: String?): String? {
        if (LOOKS.any { e[it] != null }) return null
        var image: XmlElement? = null
        for (part in e.descendants()) when (part.localName) {
            "title", "desc", "metadata" -> {}
            "defs" -> if (part.elements.isNotEmpty()) return null
            "g" -> if (part.attributes.keys.any { it != "id" }) return null
            "image" -> if (image != null || CHANGES.any { part[it] != null }) return null else image = part
            else -> return null
        }
        val shown = image ?: return null
        val href = shown.attribute(XLINK, "href") ?: shown["xlink:href"] ?: shown["href"] ?: return null
        val bytes = if (KiteDataUrl.isDataUrl(href)) KiteDataUrl.decode(href)?.bytes else book.resolve(home, href)?.takeIf { it in book.zip && !book.isLocked(it) }?.let(book::read)
        val info = bytes?.let { runCatching { KiteImageInfo.of(it) }.getOrNull() } ?: return null
        val area = if (view != null) view else listOf(0.0, 0.0, pixels(width) ?: return null, pixels(height) ?: return null)
        fun near(a: Double, b: Double) = kotlin.math.abs(a - b) <= 0.02 * b
        fun side(name: String, whole: Double, natural: Int) = shown[name]?.trim().let { if (it == null || it == "auto") natural.toDouble() else if (it == "100%") whole else pixels(it) ?: -1.0 }
        fun start(name: String) = (shown[name] ?: "0").trim().let { if (it == "0%") 0.0 else pixels(it) ?: Double.NaN }
        if (start("x") != area[0] || start("y") != area[1]) return null
        if (!near(side("width", area[2], info.width), area[2]) || !near(side("height", area[3], info.height), area[3])) return null
        // A drawing of another shape than its viewBox centres what it shows, and an `img` would stretch it.
        if (!isFixed && view != null && width != null && height != null && !(isWhole(width) && isWhole(height))) {
            val ratio = (pixels(width) ?: return null) / (pixels(height) ?: return null)
            if (!near(ratio, view[2] / view[3])) return null
        }
        // A picture of another shape leaves a margin inside the drawing, which matters where the drawing has a size of its own.
        if ((isFixed || !isWhole(width) || !isWhole(height)) && !near(info.width / info.height.toDouble(), area[2] / area[3])) return null
        return shown(home, href)
    }

    /** The place on a fixed [page] of a picture that fills the area [view] of a drawing. */
    private fun onPage(view: List<Double>, width: String?, height: String?, page: Pair<Double, Double>?, fit: String): String {
        fun side(size: String?, whole: Double?, own: Double) =
            pixels(size) ?: whole?.let { (size?.removeSuffix("%")?.toDoubleOrNull() ?: 100.0) / 100 * it } ?: own
        val w = side(width, page?.first, view[2])
        val h = side(height, page?.second, view[3])
        val stretched = fit.trim() == "none"
        val scale = minOf(w / view[2], h / view[3])
        val iw = if (stretched) w else view[2] * scale
        val ih = if (stretched) h else view[3] * scale
        val left = when { "xMin" in fit -> 0.0; "xMax" in fit -> w - iw; else -> (w - iw) / 2 }
        val top = when { "YMin" in fit -> 0.0; "YMax" in fit -> h - ih; else -> (h - ih) / 2 }
        val margin = if (left < 0.5 && top < 0.5) "" else ";margin:${plain(top)}px 0 0 ${plain(left)}px"
        return "width:${plain(iw)}px;height:${plain(ih)}px$margin"
    }

    /** The pixels that [size] gives without a look at the page, or null. */
    private fun pixels(size: String?): Double? = size?.trim()?.removeSuffix("px")?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun isWhole(size: String?) = size == null || size == "100%"

    /** The size that the viewport of a fixed page gives, in CSS pixels. */
    private fun pageSize(doc: XmlDocument): Pair<Double, Double>? {
        val content = doc.elements().firstOrNull { it.localName == "meta" && it["name"].equals("viewport", ignoreCase = true) }?.get("content") ?: return null
        fun side(name: String) = Regex("(?:^|[\\s,;])$name\\s*=\\s*([0-9.]+)", RegexOption.IGNORE_CASE).find(content)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it > 0 }
        return (side("width") ?: return null) to (side("height") ?: return null)
    }

    private fun plain(v: Double) = if (v == v.toInt().toDouble()) v.toInt().toString() else ((v * 1000).toLong() / 1000.0).toString()

    private fun attributes(home: String, e: XmlElement) {
        for ((name, value) in e.attributes) {
            val local = name.substringAfter(':')
            when {
                name == "srcset" || name == "sizes" || name.startsWith("on") -> e[name] = null
                value.startsWith("kindle:") -> {}
                local == "href" -> if (!EpubPaths.isOutside(value)) e[name] = if (e.localName == "a" || e.localName == "area") link(home, value) else null
                local == "src" || local == "poster" || local == "background" || local == "altimg" -> e[name] = shown(home, value.trim())
                local == "cite" || local == "longdesc" -> if (!EpubPaths.isOutside(value)) e[name] = null
                name == "style" && value.contains("url(", ignoreCase = true) -> e[name] = css(home, value)
            }
        }
    }

    /* ── the file ────────────────────────────────────────────────────── */

    private val parts = ArrayList<KindleMarkup>()
    private val starts = ArrayList<Int>()

    /** The number of the first chunk of each chapter. */
    private val firstChunk = ArrayList<Int>()

    /** The place of an id in a chapter: its chunk, how far into it, and how far into the text of all chapters. */
    private class Place(val chunk: Int, val within: Int, val at: Int)

    private fun place(chapter: Int, id: String): Place {
        val part = parts[chapter]
        val at = (if (id.isEmpty()) null else part.places[id]) ?: part.chunks.first().start
        // A place in the skeleton is the start of the chunk after it.
        val i = part.chunks.indexOfFirst { at < it.end }.let { if (it < 0) part.chunks.lastIndex else it }
        val within = (at - part.chunks[i].start).coerceAtLeast(0)
        return Place(firstChunk[chapter] + i, within, starts[chapter] + at)
    }

    fun write(): ByteArray {
        require(chapters.isNotEmpty()) { "The book has no chapter that can be read" }
        var at = 0L
        for (i in chapters.indices) {
            val part = markup(i)
            firstChunk += firstChunk.lastOrNull()?.plus(parts.last().chunks.size) ?: 0
            parts += part
            starts += at.toInt()
            at += part.bytes.size
            require(at <= MOST_TEXT) { "The text of the book is over ${MOST_TEXT shr 20} MB, which a Kindle file does not hold" }
        }
        val cover = book.items().firstOrNull { "cover-image" in it.properties }?.path ?: book.metadata.bookMeta("cover")?.let(book::itemWithId)?.path
        val coverImage = cover?.let(::resource)?.takeIf { !it.isFont }
        for (part in parts) point(part.bytes)

        val text = ByteArrayBuilder(at.toInt() + 4096)
        for (part in parts) part.writeTo(text)
        val chaptersEnd = text.size()
        val bounds = arrayListOf(0, chaptersEnd)
        for (f in flows) { text.append(f.encodeToByteArray()); bounds += text.size() }

        val compressed = compress(text.toByteArray())
        val records = ArrayList<ByteArray>()
        records += ByteArray(0)
        records += compressed.text
        // What follows the text starts at a multiple of 4.
        val slack = (compressed.text.sumOf { it.size.toLong() } % 4).toInt()
        if (slack != 0) records += ByteArray(4 - slack)
        val head = Head(textSize = text.size(), textRecords = compressed.text.size, firstOther = records.size)
        if (compressed.huff.isNotEmpty()) { head.huff = records.size; head.huffCount = compressed.huff.size; records += compressed.huff }
        head.chunks = records.size
        records += chunkIndex().records()
        head.skeletons = records.size
        records += skeletonIndex().records()
        guide()?.let { head.guide = records.size; records += it.records() }
        toc(chaptersEnd)?.let { head.contents = records.size; records += it.records() }
        if (resources.isNotEmpty()) { head.resources = records.size; records += resources }
        head.flows = records.size
        head.flowCount = bounds.size - 1
        records += ByteArrayBuilder().apply {
            appendAscii("FDST")
            appendU32BE(12)
            appendU32BE(bounds.size - 1)
            for (i in 1 until bounds.size) { appendU32BE(bounds[i - 1]); appendU32BE(bounds[i]) }
        }.toByteArray()
        head.flis = records.size
        records += numbers("FLIS", 8, 0x410000, 0, -1, 0x10003, 3, 1, -1)
        head.fcis = records.size
        records += numbers("FCIS", 20, 16, 2, 0, text.size(), 0, 40, 0, 40, 8, 0x10001, 0)
        records += byteArrayOf(0xE9.toByte(), 0x8E.toByte(), 0x0D, 0x0A)
        records[0] = first(head, coverImage?.number)

        val said = book.metadata.read()
        val name = said.title.orEmpty().replace(NOT_IN_NAME, "_").trim('_').ifEmpty { "book" }.take(31)
        return PalmFile.build(name, said.modified ?: 0L, records)
    }

    private fun numbers(name: String, vararg values: Int): ByteArray =
        ByteArrayBuilder().apply { appendAscii(name); for (v in values) appendU32BE(v) }.toByteArray()

    /** Writes the place of its target into each link of [markup]. */
    private fun point(markup: ByteArray) {
        val sign = "kindle:pos:fid:$PENDING:off:".encodeToByteArray()
        var i = 0
        while (i <= markup.size - sign.size - 10) {
            if (markup[i] != sign[0] || !sign.indices.all { markup[i + it] == sign[it] }) { i++; continue }
            val digits = i + sign.size
            val number = markup.decodeToString(digits, digits + 10).toIntOrNull(32)
            targets.getOrNull(number ?: -1)?.let { (chapter, id) ->
                val place = place(chapter, id)
                base32(place.chunk, 4).encodeToByteArray().copyInto(markup, digits - 9)
                base32(place.within, 10).encodeToByteArray().copyInto(markup, digits)
            }
            i = digits
        }
    }

    private class Compressed(val text: List<ByteArray>, val huff: List<ByteArray>)

    /**
     * The text records of [text]. A character that a record cuts stands whole at the end of it, uncompressed, with a byte
     * that says how much was added.
     */
    private fun compress(text: ByteArray): Compressed {
        val pieces = (0 until text.size step RECORD).map { text.copyOfRange(it, minOf(it + RECORD, text.size)) }
        require(pieces.size <= 0xFFFF) { "The text of the book is too long for a Kindle file" }
        val huff = if (compression == KindleCompression.HUFF_CDIC) HuffCdic.encode(pieces) else null
        val records = pieces.mapIndexed { i, piece ->
            val end = i * RECORD + piece.size
            var rest = end
            while (rest < text.size && text[rest].toInt() and 0xC0 == 0x80) rest++
            val packed = huff?.records?.get(i) ?: PalmDoc.encode(piece)
            packed + text.copyOfRange(end, rest) + (rest - end).toByte()
        }
        return Compressed(records, huff?.let { listOf(it.huff) + it.cdics }.orEmpty())
    }

    /* ── indexes ─────────────────────────────────────────────────────── */

    private fun chunkIndex() = KindleIndex(listOf(KindleIndex.Tag(2, 1, 1), KindleIndex.Tag(3, 1, 2), KindleIndex.Tag(4, 1, 4), KindleIndex.Tag(6, 2, 8))).apply {
        for ((i, part) in parts.withIndex()) {
            var at = 0
            for ((k, c) in part.chunks.withIndex()) {
                add(
                    (starts[i] + c.start).toString().padStart(10, '0'), 2 to listOf(string(c.selector)), 3 to listOf(i),
                    4 to listOf(firstChunk[i] + k), 6 to listOf(at, c.end - c.start),
                )
                at += c.end - c.start
            }
        }
    }

    private fun skeletonIndex() = KindleIndex(listOf(KindleIndex.Tag(1, 1, 3), KindleIndex.Tag(6, 2, 12))).apply {
        // Each value stands twice.
        for ((i, part) in parts.withIndex()) add(
            "SKEL" + i.toString().padStart(10, '0'),
            1 to listOf(part.chunks.size, part.chunks.size), 6 to listOf(starts[i], part.skeletonSize, starts[i], part.skeletonSize),
        )
    }

    /** The place that [href], a zip path with an optional id, names. */
    private fun placeOf(href: String?): Place? = numberOf[href?.substringBefore('#') ?: return null]?.let { place(it, fragmentOf(href)) }

    /** The places that a reader has buttons for: the cover, the contents and the start of the text. */
    private fun guide(): KindleIndex? {
        val found = contents.landmarks().mapNotNull { (type, label, href) ->
            val kind = when (type) { "bodymatter" -> "text"; "cover", "toc" -> type; else -> return@mapNotNull null }
            placeOf(href)?.let { Triple(kind, label.ifBlank { kind }, it) }
        }.distinctBy { it.first }.sortedBy { it.first }
        if (found.isEmpty()) return null
        return KindleIndex(listOf(KindleIndex.Tag(1, 1, 1), KindleIndex.Tag(6, 2, 2))).apply {
            for ((kind, label, place) in found) add(kind, 1 to listOf(string(label)), 6 to listOf(place.chunk, place.within))
        }
    }

    /**
     * The table of contents. A Kindle wants the entries level by level, so that the children of one entry are a run of
     * numbers. In a level they keep the order that the book gives them.
     */
    private fun toc(end: Int): KindleIndex? {
        class Node(val label: String, val place: Place, val depth: Int, val parent: Node?) { var number = 0; val children = ArrayList<Node>() }
        fun first(e: EpubNavEntry): Place? = placeOf(e.href) ?: e.children.firstNotNullOfOrNull(::first)
        val levels = ArrayList<List<Node>>()
        var level: List<Pair<Node?, EpubNavEntry>> = contents.contents().map { null to it }
        while (level.isNotEmpty()) {
            val next = ArrayList<Pair<Node?, EpubNavEntry>>()
            val nodes = level.mapNotNull { (parent, e) ->
                val place = first(e) ?: return@mapNotNull null
                val node = Node(e.label.trim().ifEmpty { "Untitled" }, place, levels.size, parent)
                parent?.children?.add(node)
                e.children.mapTo(next) { node to it }
                node
            }
            levels += nodes
            level = next
        }
        val all = levels.flatten()
        if (all.isEmpty()) return null
        all.forEachIndexed { i, n -> n.number = i }
        val digits = maxOf(2, all.lastIndex.toString(16).length)
        // An entry reaches to the next one of its level or of a level above.
        val ends = IntArray(all.size)
        for (depth in levels.indices) {
            val from = all.filter { it.depth <= depth }.map { it.place.at }.distinct().sorted()
            for (n in levels[depth]) {
                val after = from.binarySearch(n.place.at) + 1
                ends[n.number] = from.getOrElse(after) { end }
            }
        }
        return KindleIndex(listOf(1 to 1, 2 to 2, 3 to 4, 4 to 8, 21 to 16, 22 to 32, 23 to 64).map { KindleIndex.Tag(it.first, 1, it.second) } + KindleIndex.Tag(6, 2, 128)).apply {
            for (n in all) add(
                n.number.toString(16).uppercase().padStart(digits, '0'),
                1 to listOf(n.place.at), 2 to listOf(ends[n.number] - n.place.at), 3 to listOf(string(n.label)), 4 to listOf(n.depth),
                21 to n.parent?.let { listOf(it.number) }, 22 to n.children.firstOrNull()?.let { listOf(it.number) },
                23 to n.children.lastOrNull()?.let { listOf(it.number) }, 6 to listOf(n.place.chunk, n.place.within),
            )
        }
    }

    /* ── record 0 ────────────────────────────────────────────────────── */

    /** Where the parts of the file are, each the number of its first record, or -1 for one that is not there. */
    private class Head(val textSize: Int, val textRecords: Int, val firstOther: Int) {
        var huff = 0
        var huffCount = 0
        var chunks = 0
        var skeletons = 0
        var guide = -1
        var contents = -1
        var resources = -1
        var flows = 0
        var flowCount = 0
        var flis = 0
        var fcis = 0
    }

    private fun first(head: Head, cover: Int?): ByteArray {
        val said = book.metadata.read()
        val title = (said.title?.trim()?.ifEmpty { null } ?: "Untitled").encodeToByteArray()
        val about = facts(cover)
        val out = ByteArrayBuilder(10_000)
        // The PalmDOC header, then the MOBI header of 264 bytes. The comments count from the start of the record.
        out.appendU16BE(if (compression == KindleCompression.HUFF_CDIC) HUFF else 2)
        out.appendU16BE(0)
        out.appendU32BE(head.textSize)
        out.appendU16BE(head.textRecords)
        out.appendU16BE(RECORD)
        out.appendU32BE(0)
        out.appendAscii("MOBI") // 16
        fun put(vararg values: Int) { for (v in values) out.appendU32BE(v) }
        put(264, 2, 65001, ConvertedBook.contentId(book).hashCode(), 8) // 20: the length, a book, UTF-8, its number, KF8
        repeat(10) { put(-1) } // 40: the indexes of a dictionary
        put(head.firstOther, 16 + 264 + about.size, title.size) // 80
        put(KindleLanguage.codeOf(said.languages.firstOrNull()), 0, 0, 8) // 92
        put(head.resources, head.huff, head.huffCount, 0, 0) // 108
        put(if (hasFonts) 0x1050 else 0x50) // 128: there is an EXTH part
        repeat(8) { put(0) }
        put(-1, -1, 0, 0, 0, 0, 0) // 164: no DRM
        put(head.flows, head.flowCount, head.fcis, 1, head.flis, 1, 0, 0) // 192
        put(-1, 0, -1, -1, 1) // 224: the last one says that a cut character follows each text record
        put(head.contents, head.chunks, head.skeletons, -1, head.guide) // 244
        put(-1, 0, -1, 0) // 264
        out.append(about)
        out.append(title)
        // Room for what a store or a tool adds.
        out.appendFill(0, 8192)
        return with(PalmFile) { out.align() }.toByteArray()
    }

    /** The EXTH part, which says what the book is. */
    private fun facts(cover: Int?): ByteArray {
        val said = book.metadata.read()
        val out = ByteArrayBuilder()
        var count = 0
        fun bytes(type: Int, value: ByteArray) { out.appendU32BE(type); out.appendU32BE(value.size + 8); out.append(value); count++ }
        fun text(type: Int, value: String?) { value?.trim()?.takeIf { it.isNotEmpty() }?.let { bytes(type, it.encodeToByteArray()) } }
        fun number(type: Int, value: Int) = bytes(type, ByteArrayBuilder().apply { appendU32BE(value) }.toByteArray())
        for (c in said.creators) text(100, c.name)
        text(101, said.publisher)
        text(103, said.description)
        // The ISBN can be the unique identifier of the book.
        val identifiers = book.metadata.typedIdentifiers()
        for (i in identifiers) if (i.scheme.equals("isbn", ignoreCase = true)) text(104, i.value.substringAfterLast(':'))
        for (s in said.subjects) text(105, s)
        text(106, said.published)
        for (c in said.contributors) text(108, c.name)
        text(109, said.rights)
        text(112, said.source)
        // A Kindle knows a book by this number, and keeps the place of the reader with it.
        val own = (listOfNotNull(said.identifier) + identifiers.map { it.value }).firstNotNullOfOrNull { UUID.find(it)?.value }
        text(113, identifiers.firstOrNull { it.scheme.equals("asin", ignoreCase = true) }?.value ?: own ?: UUID.find(ConvertedBook.contentId(book))!!.value)
        if (isFixed) {
            text(122, "true")
            text(124, when (book.rendition().orientation) { EpubOrientation.LANDSCAPE -> "landscape"; EpubOrientation.PORTRAIT -> "portrait"; else -> "none" })
            sizeOfPages()?.let { text(307, it) }
        }
        number(125, resources.size)
        number(131, 0)
        if (cover != null) {
            text(129, "kindle:embed:${base32(cover, 4)}")
            number(201, cover - 1)
            number(202, cover - 1)
            number(203, 0)
        }
        placeOf(contents.landmarks().firstOrNull { it.first == "bodymatter" }?.third)?.let { number(116, it.at) }
        // The program that made the file, as a number and a version. A Kindle reads KF8 of version 2 and later.
        for ((type, value) in listOf(204 to 201, 205 to 2, 206 to 9, 207 to 0)) number(type, value)
        text(501, "EBOK")
        text(503, said.title?.ifBlank { null } ?: "Untitled")
        text(524, said.languages.firstOrNull()?.takeIf { it != "und" })
        val rightToLeft = book.spine["page-progression-direction"]?.trim() == "rtl"
        text(525, book.metadata.bookMeta("primary-writing-mode") ?: if (rightToLeft) "horizontal-rl" else null)
        if (rightToLeft) text(527, "rtl")
        val size = 12 + out.size()
        val head = ByteArrayBuilder(size + 4)
        head.appendAscii("EXTH")
        head.appendU32BE(size)
        head.appendU32BE(count)
        head.append(out.toByteArray())
        return with(PalmFile) { head.align() }.toByteArray()
    }

    /** The size that the first chapter gives its page, as `1072x1448`. */
    private fun sizeOfPages(): String? {
        val content = book.document(chapters.first().shown.path)?.elements()?.firstOrNull { it.localName == "meta" && it["name"] == "viewport" }?.get("content") ?: return null
        fun side(name: String) = Regex("\\b$name\\s*=\\s*([1-9]\\d*)").find(content)?.groupValues?.get(1)
        return "${side("width") ?: return null}x${side("height") ?: return null}"
    }

    companion object {
        private const val RECORD = 4096
        private const val HUFF = 17480
        private const val MOST_TEXT = 200L shl 20

        /** Stands in a link for the number of its chunk. No book has that many chunks. */
        private const val PENDING = "VVVV"
        private const val XLINK = "http://www.w3.org/1999/xlink"

        /** The size of an `svg` that an attribute of an `img` can say. */
        private val SIZE = Regex("[0-9]*\\.?[0-9]+(px|%)?")

        /** What changes the place or the look of an `image` in a drawing. */
        private val CHANGES = setOf("transform", "style", "class", "clip-path", "mask", "filter", "opacity", "display", "visibility", "preserveAspectRatio")

        /** The most style sheets that import each other in a row. */
        private const val MAX_DEPTH = 64

        /** What an `svg` itself changes in the look of all that it shows. */
        private val LOOKS = setOf("transform", "clip-path", "mask", "filter", "opacity", "visibility")

        /** The properties that say nothing about the box of a drawing. Its size may count from its font. */
        private val SVG_ONLY = KindleStyles.INSIDE - "font-size"

        /** The pictures that go into the file as they are. */
        private val IMAGES = setOf("image/jpeg", "image/png", "image/gif")
        private val CHARSET = Regex("^\\s*@charset\\s+(\"[^\"]*\"|'[^']*')\\s*;")
        private val FORMAT = Regex("(url\\([\"']?kindle:embed:[0-9A-V]{4}[\"']?\\))\\s*format\\([^)]*\\)")
        private val NOT_IN_NAME = Regex("[^-A-Za-z0-9]+")
        private val UUID = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

        /** [value] in the base 32 of `kindle:` references, with at least [digits] digits. */
        private fun base32(value: Int, digits: Int): String = value.toString(32).uppercase().padStart(digits, '0')

        /** The id that [url] names, or "". */
        private fun fragmentOf(url: String): String = WhatwgUrl.percentDecode(url.substringAfter('#', "")).decodeToString()
    }
}

/** The numbers that the header of a Kindle file has for languages, which are those of Windows (MS-LCID). */
internal object KindleLanguage {

    /** The number of [tag], such as `pt-BR`, or 0 for a language without one. */
    fun codeOf(tag: String?): Int {
        val parts = tag.orEmpty().lowercase().split('-', '_')
        val language = LANGUAGES[parts[0]] ?: return 0
        val region = parts.drop(1).firstNotNullOfOrNull { REGIONS["${parts[0]}-$it"] } ?: 0
        return region * 1024 + language
    }

    private val LANGUAGES: Map<String, Int> = (
        "ar 1 bg 2 ca 3 zh 4 cs 5 da 6 de 7 el 8 en 9 es 10 fi 11 fr 12 he 13 hu 14 is 15 it 16 ja 17 ko 18 nl 19 no 20 nb 20 nn 20 pl 21 pt 22 rm 23 " +
            "ro 24 ru 25 hr 26 sr 26 bs 26 sk 27 sq 28 sv 29 th 30 tr 31 ur 32 id 33 uk 34 be 35 sl 36 et 37 lv 38 lt 39 fa 41 vi 42 hy 43 az 44 eu 45 mk 47 " +
            "af 54 ka 55 fo 56 hi 57 mt 58 ga 60 ms 62 kk 63 sw 65 uz 67 tt 68 bn 69 pa 70 gu 71 or 72 ta 73 te 74 kn 75 ml 76 as 77 mr 78 sa 79 cy 82 gl 86 ne 97"
        ).split(' ').chunked(2).associate { (name, number) -> name to number.toInt() }

    private val REGIONS: Map<String, Int> = (
        "en-us 1 en-gb 2 en-au 3 en-ca 4 en-nz 5 en-ie 6 en-za 7 es-mx 2 es-es 3 pt-br 1 pt-pt 2 fr-fr 1 fr-be 2 fr-ca 3 fr-ch 4 de-de 1 de-ch 2 de-at 3 " +
            "it-it 1 it-ch 2 nl-nl 1 nl-be 2 zh-tw 1 zh-hant 1 zh-cn 2 zh-hans 2 zh-hk 3 zh-sg 4"
        ).split(' ').chunked(2).associate { (name, number) -> name to number.toInt() }
}
