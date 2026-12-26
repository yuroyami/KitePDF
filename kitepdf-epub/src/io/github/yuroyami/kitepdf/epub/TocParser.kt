package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

import io.github.yuroyami.kitepdf.core.zip.ZipReader

/** One table-of-contents node. [spineIndex] is -1 when the target isn't in the spine. */
public class TocEntry internal constructor(
    public val label: String,
    /** Zip-absolute path of the target document, or null (a pure grouping label). */
    public val href: String?,
    public val spineIndex: Int,
    public val fragment: String?,
    public val children: List<TocEntry>,
)

/** A publication's navigation tree, from EPUB 3 `nav.xhtml` or EPUB 2 `toc.ncx`. */
public class TableOfContents internal constructor(public val entries: List<TocEntry>) {
    public val isEmpty: Boolean get() = entries.isEmpty()

    /** Depth-first flatten, useful for a flat outline list. */
    public fun flatten(): List<TocEntry> {
        val out = ArrayList<TocEntry>()
        fun rec(e: TocEntry) { out.add(e); e.children.forEach(::rec) }
        entries.forEach(::rec)
        return out
    }
}

/** Everything that the navigation of a book gives: the contents, the pages of the print edition and the landmarks (#1219). */
internal class BookNavigation(val contents: TableOfContents, val pages: List<TocEntry>, val landmarks: List<EpubLandmark>)

/**
 * Builds the [BookNavigation] from EPUB 3 `nav.xhtml` (the manifest item with the `nav` property
 * and its `toc`, `page-list` and `landmarks` lists) or, for what that lacks, from EPUB 2:
 * `navMap` and `pageList` of `toc.ncx`, and the `guide` of the package. The files are parsed with
 * the same [HtmlParser] tree. Each entry's href is resolved to a spine index + fragment.
 */
internal object TocParser {

    fun parse(zip: ZipReader, opf: OpfPackage, spinePaths: List<String>, resolve: (String, String) -> String): BookNavigation {
        val index = HashMap<String, Int>()
        spinePaths.forEachIndexed { i, p -> if (p !in index) index[p] = i }

        val nav = opf.items.firstOrNull { it.hasProperty("nav") }?.let { resolve(opf.baseDir, it.href) }
        val navTree = nav?.let(zip::readText)?.let { HtmlParser.parse(it, maxDepth = MAX_DEPTH) }
        val navDir = nav?.substringBeforeLast('/', "").orEmpty()
        val ncx by lazy {
            (opf.tocNcxId?.let { opf.itemsById[it] } ?: opf.items.firstOrNull { it.mediaType == "application/x-dtbncx+xml" })
                ?.let { resolve(opf.baseDir, it.href) }?.let { path -> zip.readText(path)?.let { HtmlParser.parse(it, maxDepth = MAX_DEPTH) to path.substringBeforeLast('/', "") } }
        }
        val contents = navTree?.let { parseNav(it, navDir, index, resolve) }
            ?: ncx?.let { (tree, dir) -> parseNcx(tree, dir, index, resolve) }
            ?: TableOfContents(emptyList())
        val pages = navTree?.let { findNav(it, "page-list") }?.let { firstDescendantTag(it, "ol") }?.let { parseOl(it, navDir, index, resolve) }
            ?: ncx?.let { (tree, dir) -> parseNcxPages(tree, dir, index, resolve) }.orEmpty()
        val landmarks = navTree?.let { findNav(it, "landmarks") }?.let { parseLandmarks(it, navDir, index, resolve) }?.takeIf { it.isNotEmpty() }
            ?: opf.guide.map { reference ->
                val (spine, fragment, path) = target(reference.href, opf.baseDir, index, resolve)
                EpubLandmark(landmarkTypeOf(reference.type), metadataValue(reference.title.orEmpty()), path, spine, fragment)
            }
        return BookNavigation(contents, pages, landmarks)
    }

    /** Two elements for each level of a table of contents. Nothing lays them out, so they may nest deeper than a chapter. */
    private const val MAX_DEPTH = 100

    // ---- EPUB 3 nav.xhtml ----------------------------------------------------

    private fun parseNav(root: KiteXmlNode.Element, dir: String, index: Map<String, Int>, resolve: (String, String) -> String): TableOfContents? {
        val nav = findNavToc(root) ?: return null
        val ol = firstDescendantTag(nav, "ol") ?: return TableOfContents(emptyList())
        return TableOfContents(parseOl(ol, dir, index, resolve))
    }

    /** The `nav` whose `epub:type` holds [type]. */
    private fun findNav(root: KiteXmlNode.Element, type: String): KiteXmlNode.Element? {
        if (root.tag == "nav" && type in root.attrs["type"].orEmpty().split(' ', '\t', '\n')) return root
        for (c in root.children) if (c is KiteXmlNode.Element) findNav(c, type)?.let { return it }
        return null
    }

    private fun parseLandmarks(nav: KiteXmlNode.Element, dir: String, index: Map<String, Int>, resolve: (String, String) -> String): List<EpubLandmark> {
        val out = ArrayList<EpubLandmark>()
        fun walk(e: KiteXmlNode.Element) {
            if (e.tag == "a") {
                val (spine, fragment, path) = target(e.attrs["href"], dir, index, resolve)
                e.attrs["type"]?.let { type -> out.add(EpubLandmark(metadataValue(type), navLabel(e), path, spine, fragment)) }
                return
            }
            for (c in e.children) if (c is KiteXmlNode.Element) walk(c)
        }
        walk(nav)
        return out
    }

    private fun parseOl(ol: KiteXmlNode.Element, dir: String, index: Map<String, Int>, resolve: (String, String) -> String): List<TocEntry> =
        ol.children.filterIsInstance<KiteXmlNode.Element>().filter { it.tag == "li" }.map { li ->
            val anchor = labelOf(li)
            val label = navLabel(anchor ?: li)
            val (spine, frag, path) = target(anchor?.attrs?.get("href"), dir, index, resolve)
            val childOl = li.children.filterIsInstance<KiteXmlNode.Element>().firstOrNull { it.tag == "ol" }
            TocEntry(label, path, spine, frag, childOl?.let { parseOl(it, dir, index, resolve) } ?: emptyList())
        }

    /**
     * The link or heading of an entry: its first `a` or `span`, looked for outside the list of its
     * children, so that a heading over a list does not take the label and link of its first child.
     */
    private fun labelOf(li: KiteXmlNode.Element): KiteXmlNode.Element? {
        for (c in li.children) if (c is KiteXmlNode.Element && c.tag != "ol") {
            if (c.tag == "a" || c.tag == "span") return c
            labelOf(c)?.let { return it }
        }
        return null
    }

    private fun findNavToc(root: KiteXmlNode.Element): KiteXmlNode.Element? {
        var firstNav: KiteXmlNode.Element? = null
        fun rec(e: KiteXmlNode.Element): KiteXmlNode.Element? {
            if (e.tag == "nav") {
                if (firstNav == null) firstNav = e
                if (e.attrs["type"] == "toc") return e
            }
            for (c in e.children) if (c is KiteXmlNode.Element) rec(c)?.let { return it }
            return null
        }
        return rec(root) ?: firstNav
    }

    // ---- EPUB 2 toc.ncx ------------------------------------------------------

    private fun parseNcx(root: KiteXmlNode.Element, dir: String, index: Map<String, Int>, resolve: (String, String) -> String): TableOfContents {
        val navMap = firstDescendantTag(root, "navmap") ?: return TableOfContents(emptyList())
        return TableOfContents(navMap.children.filterIsInstance<KiteXmlNode.Element>().filter { it.tag == "navpoint" }.map { parseNavPoint(it, dir, index, resolve) })
    }

    private fun parseNavPoint(np: KiteXmlNode.Element, dir: String, index: Map<String, Int>, resolve: (String, String) -> String): TocEntry {
        val label = firstDescendantTag(np, "navlabel")?.let { navLabel(it) } ?: ""
        val src = np.children.filterIsInstance<KiteXmlNode.Element>().firstOrNull { it.tag == "content" }?.attrs?.get("src")
        val (spine, frag, path) = target(src, dir, index, resolve)
        val children = np.children.filterIsInstance<KiteXmlNode.Element>().filter { it.tag == "navpoint" }.map { parseNavPoint(it, dir, index, resolve) }
        return TocEntry(label, path, spine, frag, children)
    }

    /** The `pageTarget`s of the NCX (DAISY 3, 8.4.5; #1219). A label without text falls back on the `value`. */
    private fun parseNcxPages(root: KiteXmlNode.Element, dir: String, index: Map<String, Int>, resolve: (String, String) -> String): List<TocEntry> {
        val list = firstDescendantTag(root, "pagelist") ?: return emptyList()
        return list.children.filterIsInstance<KiteXmlNode.Element>().filter { it.tag == "pagetarget" }.map { page ->
            val label = firstDescendantTag(page, "navlabel")?.let { navLabel(it) }?.takeIf { it.isNotEmpty() } ?: metadataValue(page.attrs["value"].orEmpty())
            val (spine, fragment, path) = target(firstDescendantTag(page, "content")?.attrs?.get("src"), dir, index, resolve)
            TocEntry(label, path, spine, fragment, emptyList())
        }
    }

    // ---- shared --------------------------------------------------------------

    /**
     * The text label of a link or heading of the navigation: its text, with each element of non-text
     * content in it replaced by its text alternative, the `alt` before the `title` (EPUB Reading
     * Systems 3.3, 7), and its white space collapsed. A label with no text falls back on the `title`
     * of the link itself (#526).
     */
    internal fun navLabel(el: KiteXmlNode.Element): String {
        val out = StringBuilder()
        fun walk(e: KiteXmlNode.Element) {
            for (c in e.children) when (c) {
                is KiteXmlNode.Text -> out.append(c.text)
                is KiteXmlNode.Comment -> {}
                is KiteXmlNode.Element -> when (c.tag) {
                    in NON_TEXT -> out.append(alternativeOf(c))
                    "ol" -> Unit // the entries under it have labels of their own
                    else -> walk(c)
                }
            }
        }
        walk(el)
        return metadataValue(out).ifEmpty { metadataValue(el.attrs["title"].orEmpty()) }
    }

    /** The text alternative of an element of non-text content, or an empty one. */
    private fun alternativeOf(el: KiteXmlNode.Element): String {
        fun given(name: String) = el.attrs[name]?.takeIf { metadataValue(it).isNotEmpty() }
        return given("alt") ?: given("alttext")
            ?: el.children.firstOrNull { it is KiteXmlNode.Element && it.tag == "title" }?.let { (it as KiteXmlNode.Element).textContent() }
            ?: given("aria-label") ?: given("title") ?: ""
    }

    /** Embedded content: images, an SVG or MathML island, media and frames. */
    private val NON_TEXT = setOf("img", "svg", "math", "picture", "video", "audio", "canvas", "object", "embed", "iframe")

    private data class Target(val spineIndex: Int, val fragment: String?, val path: String?)

    private fun target(href: String?, dir: String, index: Map<String, Int>, resolve: (String, String) -> String): Target {
        if (href.isNullOrBlank()) return Target(-1, null, null)
        val fragment = href.substringAfter('#', "").ifEmpty { null }
        val path = resolve(dir, href)
        return Target(index[path] ?: -1, fragment, path)
    }

    private fun firstDescendantTag(root: KiteXmlNode.Element, tag: String): KiteXmlNode.Element? {
        for (c in root.children) if (c is KiteXmlNode.Element) {
            if (c.tag == tag) return c
            firstDescendantTag(c, tag)?.let { return it }
        }
        return null
    }
}

/** The `epub:type` for a type of the `guide` (OPF 2.0.1, 2.6), which calls some places by other names. */
internal fun landmarkTypeOf(guideType: String): String = when (val type = guideType.lowercase()) {
    "text", "start" -> "bodymatter"
    "title-page" -> "titlepage"
    "acknowledgements" -> "acknowledgments"
    "notes" -> "endnotes"
    else -> type
}
