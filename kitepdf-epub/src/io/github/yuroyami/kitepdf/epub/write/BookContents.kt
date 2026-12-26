package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlRaw
import io.github.yuroyami.kitepdf.core.xml.XmlText
import io.github.yuroyami.kitepdf.epub.landmarkTypeOf
import io.github.yuroyami.kitepdf.epub.metadataValue

/**
 * The navigation of a book that is being changed: the `nav` elements of the navigation document,
 * `toc.ncx` and the `guide`, whichever of them it has. A change goes into each, and touches only
 * the entries that it is about.
 */
internal class BookContents(private val book: EpubBook) {

    /** One place where a table of contents stands, as a tree of entries. */
    private abstract inner class Tree(val path: String, val root: XmlElement) {
        abstract fun entries(container: XmlElement): List<XmlElement>
        abstract fun container(entry: XmlElement): XmlElement?
        abstract fun ensureContainer(entry: XmlElement): XmlElement
        abstract fun href(entry: XmlElement): String?
        abstract fun label(entry: XmlElement): String
        abstract fun setLabel(entry: XmlElement, label: String)

        /** Turns the entry into a heading over its children, which have [first] as their first target. */
        abstract fun loseTarget(entry: XmlElement, first: String?)
        abstract fun make(entry: EpubNavEntry): XmlElement

        /** Tidies [entry] once its children are gone. */
        abstract fun withoutChildren(entry: XmlElement)

        /**
         * Every entry in [container], each before those under it, with its level from 1. The list has a
         * stack of its own, since a damaged book can nest its contents deeper than the call stack allows.
         */
        fun walk(container: XmlElement = root): List<Pair<XmlElement, Int>> {
            val out = ArrayList<Pair<XmlElement, Int>>()
            val open = arrayListOf(entries(container).iterator())
            while (open.isNotEmpty()) {
                val it = open.last()
                if (!it.hasNext()) { open.removeAt(open.lastIndex); continue }
                val e = it.next()
                out += e to open.size
                container(e)?.let { inner -> open += entries(inner).iterator() }
            }
            return out
        }

        /** The entries under [entry], as [walk] gives them. */
        fun under(entry: XmlElement): List<XmlElement> = container(entry)?.let(::walk).orEmpty().map { it.first }

        fun target(entry: XmlElement): String? = href(entry)?.let { target(path, it) }

        fun remove(entry: XmlElement) { entry.remove(ownLine = true) }

        fun insert(entry: XmlElement, container: XmlElement, before: XmlElement?) {
            if (before != null) container.insertBefore(entry, before, ownLine = true) else container.append(entry, ownLine = true)
        }
    }

    private inner class NavTree(path: String, val nav: XmlElement, root: XmlElement) : Tree(path, root) {
        override fun entries(container: XmlElement) = container.childrenNamed("li")
        override fun container(entry: XmlElement) = entry.child("ol")
        override fun ensureContainer(entry: XmlElement) = container(entry) ?: XmlElement(named("ol")).also { entry.append(it) }
        private fun named(tag: String) = if (nav.prefix.isEmpty()) tag else "${nav.prefix}:$tag"

        /** The link or heading of [li], which stands before the list of its children. */
        private fun head(li: XmlElement): XmlElement? {
            for (c in li.elements) {
                if (c.localName == "ol") continue
                if (c.localName == "a" || c.localName == "span") return c
                c.descendants().firstOrNull { it.localName == "a" || it.localName == "span" }?.let { return it }
            }
            return null
        }

        fun type(li: XmlElement): String? = head(li)?.let { it.attribute(PackageSkeleton.OPS, "type") ?: it["epub:type"] }

        override fun href(entry: XmlElement) = head(entry)?.takeIf { it.localName == "a" }?.get("href")

        override fun label(entry: XmlElement): String {
            val head = head(entry) ?: return ""
            val out = StringBuilder()
            val open = arrayListOf(head.children.iterator())
            while (open.isNotEmpty()) {
                val it = open.last()
                if (!it.hasNext()) { open.removeAt(open.lastIndex); continue }
                when (val c = it.next()) {
                    is XmlElement -> if (c.localName == "img" || c.localName == "svg") out.append(c["alt"] ?: c["aria-label"] ?: c.child("title")?.text.orEmpty()) else open += c.children.iterator()
                    is XmlText -> out.append(c.text)
                    is XmlRaw -> {}
                }
            }
            return metadataValue(out).ifEmpty { metadataValue(head["title"].orEmpty()) }
        }

        override fun setLabel(entry: XmlElement, label: String) { head(entry)?.text = label }

        override fun loseTarget(entry: XmlElement, first: String?) {
            val a = head(entry) ?: return
            a.name = named("span")
            for (name in a.attributes.keys) if (name in LINK_ONLY) a[name] = null
        }

        override fun make(entry: EpubNavEntry): XmlElement {
            val li = XmlElement(named("li"))
            li.append(XmlElement(named(if (entry.href == null) "span" else "a"), "href" to entry.href?.let { link(path, it) }).also { it.text = labelOf(entry) })
            if (entry.children.isNotEmpty()) {
                val ol = XmlElement(named("ol"))
                li.append(ol)
                for (c in entry.children) ol.append(make(c))
            }
            return li
        }

        override fun withoutChildren(entry: XmlElement) {
            container(entry)?.remove(ownLine = true)
            // A heading over nothing is no entry (EPUB 3.3, 7.3).
            if (href(entry) == null) remove(entry)
        }
    }

    private inner class NcxTree(path: String, val ncx: XmlElement, map: XmlElement) : Tree(path, map) {
        override fun entries(container: XmlElement) = container.childrenNamed("navPoint")
        override fun container(entry: XmlElement) = entry.takeIf { it.child("navPoint") != null }
        override fun ensureContainer(entry: XmlElement) = entry
        override fun href(entry: XmlElement) = entry.child("content")?.get("src")
        override fun label(entry: XmlElement) = metadataValue(entry.child("navLabel")?.text.orEmpty())
        override fun setLabel(entry: XmlElement, label: String) { entry.child("navLabel")?.child("text")?.text = label }
        // Every navPoint of an NCX has a target, so a heading takes the one of its first child.
        override fun loseTarget(entry: XmlElement, first: String?) { entry.child("content")?.set("src", first) }
        override fun withoutChildren(entry: XmlElement) {}
        private fun named(tag: String) = if (ncx.prefix.isEmpty()) tag else "${ncx.prefix}:$tag"

        fun page(entry: EpubNavEntry): XmlElement {
            val number = entry.label.trim().toIntOrNull()?.takeIf { it > 0 }
            val type = if (number != null) "normal" else if (entry.label.isNotBlank() && entry.label.trim().all { it in "ivxlcdmIVXLCDM" }) "front" else "special"
            return point("pageTarget", "page", entry).also { it["value"] = number?.toString(); it["type"] = type }
        }

        private fun point(tag: String, id: String, entry: EpubNavEntry) = XmlElement(named(tag), "id" to freshId(id)).also { p ->
            p.append(XmlElement(named("navLabel")).also { it.append(XmlElement(named("text")).also { t -> t.text = labelOf(entry) }) })
            p.append(XmlElement(named("content"), "src" to link(path, entry.href ?: firstTarget(entry) ?: "")))
        }

        override fun make(entry: EpubNavEntry): XmlElement =
            point("navPoint", "nav", entry).also { p -> for (c in entry.children) p.append(make(c)) }

        private val ids: HashSet<String> by lazy { ncx.descendants().mapNotNull { it["id"] }.toHashSet() }
        private fun freshId(prefix: String): String { var n = 1; while (!ids.add("$prefix$n")) n++; return "$prefix$n" }

        /** Numbers the entries again in the order they stand in, where the NCX numbers them (OPF 2.0.1, 2.4.1). */
        fun number() {
            val points = ncx.descendants().filter { it.localName in POINTS }.toList()
            val numbered = points.any { it["playOrder"] != null }
            val order = HashMap<String, Int>()
            if (numbered) for (p in points) {
                val src = p.child("content")?.get("src")?.let { target(path, it) }.orEmpty()
                val n = order.getOrPut(src) { order.size + 1 }.toString()
                if (p["playOrder"] != n) p["playOrder"] = n
            }
            fun set(name: String, value: Int) = ncx.child("head")?.elements?.firstOrNull { it["name"] == name }?.let { if (it["content"] != "$value") it["content"] = "$value" }
            set("dtb:depth", walk().maxOfOrNull { it.second } ?: 1)
            val pages = ncx.child("pageList")?.childrenNamed("pageTarget").orEmpty()
            // No two pages may have one type and one value, as in a book that two others make.
            val taken = HashSet<Pair<String?, String>>()
            for (p in pages) p["value"]?.let { if (!taken.add(p["type"] to it)) p["value"] = null }
            set("dtb:totalPageCount", pages.size)
            set("dtb:maxPageNumber", pages.maxOfOrNull { it["value"]?.toIntOrNull() ?: 0 } ?: 0)
        }
    }

    private fun labelOf(entry: EpubNavEntry): String = metadataValue(entry.label).also { require(it.isNotEmpty()) { "An entry of the navigation needs a label" } }

    private fun firstTarget(entry: EpubNavEntry): String? = entry.href ?: entry.children.firstNotNullOfOrNull(::firstTarget)

    /** [href], a zip path with an optional fragment, as a URL in the file at [from]. */
    private fun link(from: String, href: String): String {
        val fragment = href.substringAfter('#', "")
        return EpubPaths.relative(from, href.substringBefore('#')) + if (fragment.isEmpty()) "" else "#" + fragment.replace(" ", "%20")
    }

    /** What the URL [href] in the file at [from] names, as a zip path with its fragment. */
    private fun target(from: String, href: String): String? {
        val path = EpubPaths.resolve(from, href) ?: return null
        val fragment = href.substringAfter('#', "")
        return if (fragment.isEmpty()) path else "$path#$fragment"
    }

    /* ── where the navigation is ─────────────────────────────────────── */

    val navPath: String? get() = book.items().firstOrNull { "nav" in it.properties }?.path

    val ncxPath: String? get() = (book.spine["toc"]?.trim()?.let(book::itemWithId) ?: book.items().firstOrNull { it.mediaType == EpubBook.NCX })?.path

    private fun nav(): XmlDocument? = navPath?.let(book::document)

    private fun navElement(type: String): XmlElement? = nav()?.elements()?.firstOrNull {
        it.localName == "nav" && type in (it.attribute(PackageSkeleton.OPS, "type") ?: it["epub:type"]).orEmpty().split(' ', '\t', '\n')
    }

    private fun navTree(type: String): NavTree? {
        val e = navElement(type) ?: return null
        val list = e.child("ol") ?: e.descendants().firstOrNull { it.localName == "ol" } ?: XmlElement(if (e.prefix.isEmpty()) "ol" else "${e.prefix}:ol").also { e.append(it, ownLine = true) }
        return NavTree(navPath!!, e, list)
    }

    private fun ncxTree(): NcxTree? {
        val path = ncxPath ?: return null
        val doc = book.document(path) ?: return null
        val map = doc.root.child("navMap") ?: return null
        return NcxTree(path, doc.root, map)
    }

    private fun trees(): List<Tree> = listOfNotNull(navTree("toc"), ncxTree())

    /** Numbers the NCX again after its links changed. */
    fun renumber() = store()

    private fun store() {
        ncxTree()?.number()
        navPath?.let(book::store)
        ncxPath?.let(book::store)
    }

    /** Writes the unique identifier into the NCX, which repeats it (OPF 2.0.1, 2.4.1). */
    fun setIdentifier(value: String) {
        val head = ncxPath?.let(book::document)?.root?.child("head") ?: return
        head.elements.firstOrNull { it["name"] == "dtb:uid" }?.set("content", value)
        ncxPath?.let(book::store)
    }

    /** Gives a book without contents, which some have, the file for them in its version. */
    private fun ensure() {
        if (trees().isNotEmpty()) return
        if (book.epub3) addNav(book.metadata.read().title ?: "Contents") else addNcx()
    }

    /** Adds a navigation document without entries, under the heading [title]. */
    fun addNav(title: String): BookItem {
        val path = book.freshPath(EpubPaths.dirOf(book.opfPath).let { if (it.isEmpty()) "" else "$it/" } + "nav.xhtml")
        val nav = PackageSkeleton.nav(title, book.metadata.read().language, emptyList(), rightToLeft = book.spine["page-progression-direction"] == "rtl")
        book.zip.put(path, nav.encodeToByteArray())
        return book.addItem(path, "application/xhtml+xml", "nav")
    }

    /** Adds an NCX without entries, which a reading system of EPUB 2 takes the contents from. */
    fun addNcx() {
        val said = book.metadata.read()
        val path = book.freshPath(EpubPaths.dirOf(book.opfPath).let { if (it.isEmpty()) "" else "$it/" } + "toc.ncx")
        book.zip.put(path, PackageSkeleton.ncx(book.metadata.uniqueId.orEmpty(), said.title ?: "Contents").encodeToByteArray())
        book.spine["toc"] = book.addItem(path, EpubBook.NCX).id
    }

    /* ── reading ─────────────────────────────────────────────────────── */

    /** The entries of [tree]. One deeper than [MAX_LEVELS] comes as the next one of that level, so that a caller can go through them by recursion. */
    private fun read(tree: Tree): List<EpubNavEntry> {
        val top = ArrayList<EpubNavEntry>()
        // The list that takes the entries of each open level.
        val lists = arrayListOf<MutableList<EpubNavEntry>>(top)
        for ((e, level) in tree.walk()) {
            while (lists.size > minOf(level, MAX_LEVELS)) lists.removeAt(lists.lastIndex)
            val children = ArrayList<EpubNavEntry>()
            lists.last() += EpubNavEntry(tree.label(e), tree.target(e), children)
            lists += children
        }
        return top
    }

    fun contents(): List<EpubNavEntry> = trees().firstOrNull()?.let(::read).orEmpty()

    fun pages(): List<EpubNavEntry> = navTree("page-list")?.let(::read)
        ?: ncxTree()?.let { tree -> tree.ncx.child("pageList")?.childrenNamed("pageTarget")?.map { EpubNavEntry(tree.label(it), tree.target(it)) } }.orEmpty()

    /** The landmarks as type, label and target. */
    fun landmarks(): List<Triple<String, String, String?>> =
        navTree("landmarks")?.let { tree -> tree.entries(tree.root).map { Triple(tree.type(it).orEmpty(), tree.label(it), tree.target(it)) } }
            ?: guide()?.childrenNamed("reference")?.map { Triple(landmarkTypeOf(it["type"].orEmpty()), metadataValue(it["title"].orEmpty()), it["href"]?.let { h -> target(book.opfPath, h) }) }.orEmpty()

    private fun guide(): XmlElement? = book.opf.root.child("guide")

    /* ── writing ─────────────────────────────────────────────────────── */

    fun setContents(entries: List<EpubNavEntry>) {
        require(entries.isNotEmpty()) { "A table of contents needs an entry" }
        ensure()
        for (tree in trees()) {
            for (e in tree.entries(tree.root)) tree.remove(e)
            for (e in entries) tree.insert(tree.make(e), tree.root, null)
        }
        store()
    }

    fun setLabel(position: Int, label: String) {
        val value = metadataValue(label)
        require(value.isNotEmpty()) { "An entry of the navigation needs a label" }
        for (tree in trees()) {
            val all = flatten(tree)
            require(position in all.indices) { "The table of contents has ${all.size} entries, so there is none at $position" }
            tree.setLabel(all[position], value)
        }
        store()
    }

    fun setPages(entries: List<EpubNavEntry>) {
        ncxTree()?.let { tree ->
            tree.ncx.child("pageList")?.remove(ownLine = true)
            if (entries.isNotEmpty()) {
                val list = XmlElement(if (tree.ncx.prefix.isEmpty()) "pageList" else "${tree.ncx.prefix}:pageList")
                tree.ncx.insertAfter(list, tree.root, ownLine = true)
                for (e in entries) list.append(tree.page(e), ownLine = true)
            }
        }
        setSpecial("page-list", entries.map { it to null })
        store()
    }

    fun setLandmarks(entries: List<Triple<String, String, String>>) {
        if (navPath != null) setSpecial("landmarks", entries.map { EpubNavEntry(it.second, it.third) to it.first })
        val guide = guide()
        if (guide != null || !book.epub3) {
            guide?.remove(ownLine = true)
            // `tours` and `collection` elements may follow the guide only in a book that has them; EPUB 2 puts it last.
            if (entries.isNotEmpty()) {
                val made = XmlElement(if (book.opf.root.prefix.isEmpty()) "guide" else "${book.opf.root.prefix}:guide")
                book.opf.root.insertAfter(made, book.spine, ownLine = true)
                for ((type, label, href) in entries) made.append(XmlElement(if (made.prefix.isEmpty()) "reference" else "${made.prefix}:reference", "type" to guideTypeOf(type), "title" to label, "href" to link(book.opfPath, href)), ownLine = true)
            }
        }
        store()
    }

    private fun setSpecial(type: String, entries: List<Pair<EpubNavEntry, String?>>) {
        val doc = nav() ?: return
        val existing = navElement(type)
        if (entries.isEmpty()) { existing?.remove(ownLine = true); return }
        if (existing == null) {
            val home = navElement("toc") ?: return
            val made = home.prefix.let { XmlElement(if (it.isEmpty()) "nav" else "$it:nav") }
            if (doc.root.namespaceOf("epub") != PackageSkeleton.OPS) doc.root["xmlns:epub"] = PackageSkeleton.OPS
            made["epub:type"] = type
            made["hidden"] = "hidden"
            home.parent!!.insertAfter(made, home, ownLine = true)
        }
        val tree = navTree(type)!!
        for (e in tree.entries(tree.root)) tree.remove(e)
        for ((entry, landmark) in entries) {
            val li = tree.make(entry)
            if (landmark != null) li.child("a")!!["epub:type"] = landmark
            tree.insert(li, tree.root, null)
        }
    }

    /* ── keeping up with the chapters ────────────────────────────────── */

    private fun flatten(tree: Tree): List<XmlElement> = tree.walk().map { it.first }

    /**
     * Takes out every entry whose target [gone] accepts, from the contents, the pages, the landmarks
     * and the guide. An entry that has children left stays as a heading over them. The contents
     * never go empty, which no version of EPUB allows: they keep one entry for the first chapter.
     */
    fun prune(gone: (String) -> Boolean) {
        for (tree in trees()) prune(tree, gone)
        for (type in listOf("page-list", "landmarks")) navTree(type)?.let { tree ->
            prune(tree, gone)
            if (tree.entries(tree.root).isEmpty()) tree.nav.remove(ownLine = true)
        }
        ncxTree()?.let { tree ->
            for (list in tree.ncx.elements) if (list.localName == "pageList" || list.localName == "navList") {
                for (e in list.elements) if ((e.localName == "pageTarget" || e.localName == "navTarget") && tree.target(e)?.let(gone) == true) e.remove(ownLine = true)
                if (list.childrenNamed("pageTarget").isEmpty() && list.childrenNamed("navTarget").isEmpty()) list.remove(ownLine = true)
            }
        }
        guide()?.let { guide ->
            for (r in guide.childrenNamed("reference")) if (r["href"]?.let { target(book.opfPath, it) }?.let(gone) == true) r.remove(ownLine = true)
            if (guide.childrenNamed("reference").isEmpty()) guide.remove(ownLine = true)
        }
        keepOne()
        store()
    }

    private fun prune(tree: Tree, gone: (String) -> Boolean) {
        // From the end, so that what is under an entry is done before the entry.
        for (e in flatten(tree).asReversed()) {
            val inner = tree.container(e)
            if (inner != null && tree.entries(inner).isEmpty()) { tree.withoutChildren(e); if (e.parent == null) continue }
            if (tree.target(e)?.let(gone) != true) continue
            val first = tree.container(e)?.let { tree.entries(it).firstOrNull() }
            if (first == null) tree.remove(e) else tree.loseTarget(e, firstHref(tree, e))
        }
    }

    private fun firstHref(tree: Tree, entry: XmlElement): String? = tree.under(entry).firstNotNullOfOrNull(tree::href)

    private fun keepOne() {
        for (tree in trees()) if (tree.entries(tree.root).isEmpty()) {
            val first = book.chapters().firstOrNull() ?: continue
            tree.insert(tree.make(EpubNavEntry(book.metadata.read().title ?: "Start", first.shown.path)), tree.root, null)
        }
    }

    /** The number of the chapter that each entry of [tree] goes to. A heading has that of what is under it. */
    private fun positions(tree: Tree, entries: List<XmlElement>): IntArray {
        val spine = HashMap<String, Int>()
        book.chapters().forEachIndexed { i, c -> spine.getOrPut(c.shown.path) { i } }
        fun own(e: XmlElement): Int? = tree.target(e)?.let { spine[it.substringBefore('#')] }
        var last = -1
        return IntArray(entries.size) { i -> (own(entries[i]) ?: tree.under(entries[i]).firstNotNullOfOrNull(::own) ?: last).also { last = it } }
    }

    private fun inOrder(p: IntArray): Boolean = (1 until p.size).all { p[it] >= p[it - 1] }

    /**
     * Puts the contents and the pages in the order of the chapters, which EPUB 3.3 asks of both
     * (7.4.2 and 7.4.3). Nothing changes where the order is right. An entry goes with its children
     * where that is enough. Else one whose chapter is no longer among those around it comes out.
     */
    fun reorder() {
        val all = trees() + listOfNotNull(navTree("page-list"))
        for (tree in all) {
            if (inOrder(positions(tree, flatten(tree)))) continue
            sortLevels(tree)
            if (!inOrder(positions(tree, flatten(tree)))) rebuild(tree)
        }
        ncxTree()?.let { tree ->
            val list = tree.ncx.child("pageList") ?: return@let
            sort(list, list.childrenNamed("pageTarget"), positions(tree, list.childrenNamed("pageTarget")))
        }
        store()
    }

    private fun sort(home: XmlElement, entries: List<XmlElement>, at: IntArray) {
        if (inOrder(at)) return
        val sorted = entries.indices.sortedBy { at[it] }.map { entries[it] }
        // Each entry goes where the one it replaces stood, so what stands between them stays.
        val marks = entries.map { e -> XmlElement("mark").also { home.insertBefore(it, e); e.remove() } }
        for (i in marks.indices) { home.insertBefore(sorted[i], marks[i]); marks[i].remove() }
    }

    private fun sortLevels(tree: Tree) {
        // The deepest level first, since a heading has the place of the first entry under it.
        for (container in flatten(tree).asReversed().mapNotNull(tree::container) + tree.root) {
            val entries = tree.entries(container)
            sort(container, entries, positions(tree, entries))
        }
    }

    private fun rebuild(tree: Tree) {
        val entries = flatten(tree)
        val at = positions(tree, entries)
        // The entry that each one stands under, before any of them moves.
        val known = entries.toHashSet()
        val above = HashMap<XmlElement, XmlElement>()
        for (e in entries) generateSequence(e.parent) { it.parent }.firstOrNull { it in known }?.let { above[e] = it }
        val order = entries.indices.sortedBy { at[it] }.map { entries[it] }
        for (e in entries.asReversed()) tree.remove(e)
        for (e in entries) if (tree is NavTree) e.child("ol")?.remove(ownLine = true)
        val open = ArrayList<XmlElement>()
        for (e in order) {
            while (open.isNotEmpty() && generateSequence(above[e]) { above[it] }.none { it === open.last() }) open.removeAt(open.lastIndex)
            val home = open.lastOrNull()?.let(tree::ensureContainer) ?: tree.root
            tree.insert(e, home, null)
            open += e
        }
        for (e in entries) if (tree.href(e) == null && tree.container(e)?.let(tree::entries).orEmpty().isEmpty()) tree.remove(e)
    }

    /** Adds an entry for [path], chapter number [chapter], in front of the first entry for a later one. */
    fun insert(chapter: Int, label: String, path: String) {
        ensure()
        for (tree in trees()) {
            val entries = flatten(tree)
            val at = positions(tree, entries)
            val next = entries.indices.firstOrNull { at[it] > chapter }?.let { entries[it] }
            tree.insert(tree.make(EpubNavEntry(label, path)), next?.parent ?: tree.root, next)
        }
        reorder()
    }

    /** Adds [entries] at the end of the contents, and [pages] at the end of the page list. */
    fun append(entries: List<EpubNavEntry>, pages: List<EpubNavEntry>) {
        ensure()
        for (tree in trees()) for (e in entries) tree.insert(tree.make(e), tree.root, null)
        if (pages.isNotEmpty()) setPages(pages() + pages)
        store()
    }

    companion object {
        /** Deeper than any table of contents that a person reads, and shallow enough for the stack of a phone. */
        private const val MAX_LEVELS = 64

        private val POINTS = setOf("navPoint", "pageTarget", "navTarget")

        /** The attributes that only a link has (HTML, 4.5.1). */
        val LINK_ONLY = setOf("href", "target", "download", "ping", "rel", "hreflang", "type", "referrerpolicy")

        /** The type of the guide for an `epub:type` (OPF 2.0.1, 2.6), or one of its own, which starts with `other.`. */
        fun guideTypeOf(type: String): String = when (val t = type.trim().split(' ').first()) {
            "bodymatter" -> "text"
            "titlepage" -> "title-page"
            "acknowledgments" -> "acknowledgements"
            "endnotes", "footnotes", "rearnotes" -> "notes"
            "cover", "toc", "index", "glossary", "bibliography", "colophon", "copyright-page", "dedication", "epigraph", "foreword", "loi", "lot", "preface" -> t
            else -> "other.$t"
        }
    }
}
