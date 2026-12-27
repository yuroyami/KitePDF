package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteByteTarget
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteDocumentPlan
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KitePaperSize
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import io.github.yuroyami.kitepdf.core.zip.ZipReader

/**
 * Changes an XPS document that is open. [XpsDocument.edit] gives one.
 *
 * ```kotlin
 * val editor = document.edit()
 * editor.metadata { title = "Final report" }
 * editor.removePage(3)
 * editor.stampAbove(0) { text("Approved", 72.0, 40.0, font(ttfBytes), 18.0) }
 * val saved = editor.save()
 * ```
 *
 * The document that it came from stays as it is. [save] can be called again after more changes.
 * Every part of the package that no change touches keeps its bytes, and so does what KitePDF does
 * not know in a part that changes. An index always means the document as it is at that call.
 *
 * A digital signature covers the bytes of the parts, so [save] leaves the signatures out. Look at
 * [XpsDocument.isSigned] first when that matters.
 */
public class XpsEditor internal constructor(
    private val base: ZipReader,
    private val sequencePart: String,
    options: XpsDrawingOptions,
) {
    /** A page that is in a package already: this one or another. */
    internal class Origin(val files: XpsFiles, val document: Document, val part: String, val number: Int, val names: List<String>)

    /** A fixed document of a package, with its restricted fonts, which forbid a change of it (ECMA-388, M2.43). */
    internal class Document(val files: XpsFiles, val part: String) {
        val restricted: Set<String> = files.relations(part).filter { it.type.endsWith("/" + XpsNames.RESTRICTED_FONT) }.mapNotNullTo(HashSet()) { it.target?.asciiLowercase() }
        val structure: String? = files.relations(part).firstOrNull { it.type.endsWith("/" + XpsNames.STRUCTURE) }?.target
    }

    /** A page of the document as it is now. */
    internal class Page(val entry: XpsPageEntry, val origin: Origin?, val draft: XpsPageDraft?, var document: Document) {
        /** What to do to its markup, in order. */
        val changes = ArrayList<Change>()

        /** Pages that came in one call lead to each other. */
        var batch: Map<String, Page>? = null
        val isForeign: Boolean get() = origin == null || origin.files !== document.files || batch != null
    }

    internal sealed class Change {
        class Stamp(val draft: XpsPageDraft, val above: Boolean) : Change()
        class Size(val width: Double, val height: Double, val transform: KiteMatrix?) : Change()
    }

    private val files = XpsFiles(base)
    private val pool = XpsPool(options)
    private val own: XpsFlavor
    private val documents: List<Document>
    private val pages = ArrayList<Page>()

    /** The names that led to a page that went away. */
    private val gone = HashSet<String>()
    private var restructured = false
    private val before: XpsMetadata
    private val now: XpsMetadata
    private var newOutline: List<XpsOutlineItem>? = null
    private val requests = ArrayList<Pair<XpsSignatureRequest, Page?>>()

    init {
        val root = requireNotNull(files.xml(sequencePart)) { "The document sequence cannot be read" }.root
        own = flavorOf(root.namespace)
        val list = ArrayList<Document>()
        for (origins in pagesOf(files, sequencePart)) {
            list += origins.first
            for (o in origins.second) pages += Page(XpsPageEntry(), o, null, origins.first)
        }
        documents = list
        for (p in pages) pool.taken += p.origin!!.names
        val core = corePart(files)?.let { files.xml(it) }
        before = core?.let { XpsMetadata.read(it) } ?: XpsMetadata()
        now = core?.let { XpsMetadata.read(it) } ?: XpsMetadata()
    }

    /** Which of the two forms [save] writes. Setting it changes the names that differ in every part. */
    public var flavor: XpsFlavor = own
        set(value) {
            if (value != field) for (d in documents) requireOpen(d)
            field = value
        }

    /** How many pages the document has now. */
    public val pageCount: Int get() = pages.size

    /** Whether a signature is in the package, which [save] leaves out. */
    public val isSigned: Boolean = isSigned(files)

    /** Changes the core properties. The block starts with what the document says, and what it leaves alone stays as it is written. */
    public fun metadata(block: XpsMetadata.() -> Unit) { now.block() }

    /**
     * The outline as it is now. Give another to [outline] to replace it. A page is meant by its
     * index at this moment.
     */
    public val outline: List<XpsOutlineItem>
        get() = (newOutline ?: documents.flatMap(::readOutline)).mapNotNull(::current)

    /** Replaces the outline. An empty list takes it out. */
    public fun outline(items: List<XpsOutlineItem>) {
        for (d in documents) requireOpen(d)
        fun bound(item: XpsOutlineItem): XpsOutlineItem = XpsOutlineItem(item.title, item.target?.let(::bind), item.children.map(::bound))
        newOutline = items.map(::bound)
    }

    /**
     * Asks for a signature, on the page that has the index of [request] at this moment. The requests that
     * are there stay. Whoever signs answers it with an [XpsSigner] on the saved document.
     */
    public fun signatureRequest(request: XpsSignatureRequest) {
        request.check()
        val page = request.pageIndex?.let(::requirePage)
        requireOpen((page ?: pages[0]).document)
        val there = XpsDocument.requestParts(files, documents.map { it.part }).flatMap { part -> files.xml(part)?.root?.childrenNamed("SignatureDefinition").orEmpty().map { it["SpotID"] } }
        require(request.id !in there && requests.none { it.first.id == request.id }) { "The document has a signature request ${request.id} already" }
        requests += request to page
    }

    /* Pages. */

    /** Adds a page of [width] by [height] points at the end, which [draw] draws. */
    public fun addPage(width: Double = 612.0, height: Double = 792.0, draw: XpsPageScope.() -> Unit): Unit = insertPage(pages.size, width, height, draw)

    /** Adds [page], a page of a document of any format, at the end. See [XpsBuilder.addPage]. */
    public fun addPage(page: KitePage, links: List<XpsPageLink> = XpsBuilder.addressesOf(page), names: Map<String, KiteRectangle> = emptyMap()): Unit =
        insertPage(pages.size, page, links, names)

    /** Puts a new page in front of page [index], or at the end when [index] is [pageCount]. */
    public fun insertPage(index: Int, width: Double = 612.0, height: Double = 792.0, draw: XpsPageScope.() -> Unit) {
        insert(index, XpsPageEntry(), width, height, draw)
    }

    /** Puts [page], a page of a document of any format, in front of page [index]. */
    public fun insertPage(index: Int, page: KitePage, links: List<XpsPageLink> = XpsBuilder.addressesOf(page), names: Map<String, KiteRectangle> = emptyMap()) {
        insert(index, XpsPageEntry(), sizeOf(page)) { whole(page, links, names) }
    }

    private fun insert(index: Int, entry: XpsPageEntry, size: KitePaperSize, draw: XpsPageScope.() -> Unit): Unit = insert(index, entry, size.width, size.height, draw)

    private fun insert(index: Int, entry: XpsPageEntry, width: Double, height: Double, draw: XpsPageScope.() -> Unit) {
        require(index in 0..pages.size) { "A page goes in at 0 to ${pages.size}, not at $index" }
        XpsBuilder.requirePageSize(width, height)
        val document = documentAt(index)
        requireOpen(document)
        val draft = XpsPageDraft(pool, width, height, entry, ::address, ::bind)
        XpsPageScope(draft, draft.body).draw()
        for (name in entry.names) require(pages.none { knows(it, name) }) { "The document has something called $name already" }
        pages.add(index, Page(entry, null, draft, document))
        restructured = true
    }

    /**
     * Adds the pages of [from] at the end, or those at the indices [pages].
     *
     * Pages of an XPS document come over as they are, with their fonts, pictures, print tickets and
     * reading order, and go over to the flavour of this document. The links between them go on
     * working. Pages of another format are drawn, as [addPage] does. The outline of [from] stays behind.
     */
    public fun appendPages(from: KiteDocument, pages: List<Int>? = null): Unit = insertPages(this.pages.size, from, pages)

    /** [appendPages] in front of page [index]. */
    public fun insertPages(index: Int, from: KiteDocument, pages: List<Int>? = null) {
        require(index in 0..this.pages.size) { "A page goes in at 0 to ${this.pages.size}, not at $index" }
        val taken = pages ?: from.pages.indices.toList()
        for (i in taken) require(i in from.pages.indices) { "The document has ${from.pageCount} pages, so there is no page $i" }
        if (taken.isEmpty()) return
        val document = documentAt(index)
        requireOpen(document)
        if (from !is XpsDocument) {
            val entries = taken.map { XpsPageEntry() }
            val plan = KiteDocumentPlan(from, taken)
            val places = XpsPlaces(pool) { XpsLink.Entry(entries[it], null) }
            for (at in entries.indices) plan.page(at).let { p -> insert(index + at, entries[at], sizeOf(p)) { whole(p, places.links(plan, at), emptyMap()) } }
            for (at in entries.indices) this.pages[index + at].draft?.let { places.name(XpsPageScope(it, it.body), plan, at) }
            return
        }
        val other = XpsFiles(from.zip)
        val origins = pagesOf(other, from.sequencePart).flatMap { it.second }
        val batch = HashMap<String, Page>()
        val new = taken.map { i ->
            val origin = origins[i]
            requireOpen(origin.document)
            Page(XpsPageEntry(), origin, null, document).also { if (origin.part.asciiLowercase() !in batch) batch[origin.part.asciiLowercase()] = it; it.batch = batch }
        }
        for (p in new) pool.taken += p.origin!!.names
        this.pages.addAll(index, new)
        restructured = true
    }

    /**
     * Takes page [index] out, with the parts that only it uses. A link to it stays as plain content,
     * and an entry of the outline that leads to it goes, or leads to the first entry under it.
     */
    public fun removePage(index: Int) {
        requirePage(index)
        require(pages.size > 1) { "An XPS document keeps one page at least" }
        drop(pages[index])
        pages.removeAt(index)
    }

    /** Keeps the pages at [indices], in that order, and takes the others out: the way to a document of a few pages of this one. */
    public fun keepPages(indices: List<Int>) {
        require(indices.isNotEmpty()) { "An XPS document keeps one page at least" }
        indices.forEach(::requirePage)
        require(indices.toSet().size == indices.size) { "A page is kept once. Add a second copy with insertPages" }
        val kept = indices.map { pages[it] }
        for (p in pages) if (p !in kept) drop(p)
        arrange(kept)
    }

    private fun drop(page: Page) {
        requireOpen(page.document)
        page.origin?.names?.let { gone += it }
        gone += page.entry.names
        restructured = true
    }

    /** Moves page [from] so that it is page [to]. */
    public fun movePage(from: Int, to: Int) {
        requirePage(from); requirePage(to)
        val order = pages.toMutableList()
        order.add(to, order.removeAt(from))
        arrange(order)
    }

    /** Puts the pages in the order of [order], which names each one once: the first is the page that comes first. */
    public fun setPageOrder(order: List<Int>) {
        require(order.sorted() == pages.indices.toList()) { "The order names each of the ${pages.size} pages once" }
        arrange(order.map { pages[it] })
    }

    /** Puts [order] in place. Where a page leaves the ones of its fixed document, it goes over to that of its neighbour. */
    private fun arrange(order: List<Page>) {
        if (order == pages) return
        val home = order.map { it.document }
        // A document stays where the first of its pages is, and holds what comes until the next one starts.
        val seen = HashSet<Document>()
        var at = home[0]
        seen += at
        val to = home.map { d -> if (seen.add(d)) at = d; at }
        for (d in (home + to).toSet()) if (pages.filter { it.document === d } != order.indices.filter { to[it] === d }.map { order[it] }) requireOpen(d)
        order.forEachIndexed { i, p -> p.document = to[i] }
        pages.clear()
        pages += order
        restructured = true
    }

    /**
     * Gives page [index] another size, in points.
     *
     * The content stays where it is, from the top left, or goes through [transform], such as
     * `KiteMatrix.scaling(0.5, 0.5)`. What then lies outside the page does not show.
     */
    public fun resizePage(index: Int, width: Double, height: Double, transform: KiteMatrix? = null) {
        val page = requirePage(index)
        XpsBuilder.requirePageSize(width, height)
        require(transform == null || transform.invert() != null) { "The matrix $transform flattens what it maps" }
        requireOpen(page.document)
        page.changes += Change.Size(width, height, transform)
    }

    /** Draws over the content of page [index]. A name, a language or a box that [draw] sets goes to the page. */
    public fun stampAbove(index: Int, draw: XpsPageScope.() -> Unit): Unit = stamp(index, true, draw)

    /** Draws under the content of page [index], such as a watermark. */
    public fun stampBelow(index: Int, draw: XpsPageScope.() -> Unit): Unit = stamp(index, false, draw)

    private fun stamp(index: Int, above: Boolean, draw: XpsPageScope.() -> Unit) {
        val page = requirePage(index)
        requireOpen(page.document)
        // The names that the page has, so that no two things on it are called the same.
        if (page.origin != null && page.entry.names.isEmpty()) page.entry.names += namesOn(page)
        pool.taken += page.entry.names
        val (width, height) = sizeOf(page)
        val draft = XpsPageDraft(pool, width, height, page.entry, ::address, ::bind, isStamp = true)
        XpsPageScope(draft, draft.body).draw()
        page.changes += Change.Stamp(draft, above)
    }

    private fun sizeOf(page: Page): Pair<Double, Double> {
        (page.changes.lastOrNull { it is Change.Size } as Change.Size?)?.let { return it.width to it.height }
        page.draft?.let { return it.width to it.height }
        val root = page.origin!!.files.xml(page.origin.part)?.root
        fun side(name: String, or: Double) = (root?.get(name)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: or) / UNITS_PER_POINT
        return side("Width", 816.0) to side("Height", 1056.0)
    }

    /* What names and targets mean. */

    private fun requirePage(index: Int): Page {
        require(index in pages.indices) { "The document has ${pages.size} pages, so there is no page $index" }
        return pages[index]
    }

    /** A restricted font lets a reader show and print a document, and nobody change it (ECMA-388, M2.43). */
    private fun requireOpen(document: Document) {
        check(document.restricted.isEmpty()) { "The font licence forbids a change of ${document.part}: it has a font for preview and print only (ECMA-388, 9.1.7)" }
    }

    /** A new page belongs to the fixed document of the page before it, or of the first one. */
    private fun documentAt(index: Int): Document = pages[if (index > 0) index - 1 else 0].document

    private fun namesOn(page: Page): Set<String> =
        page.draft?.entry?.names ?: page.origin!!.files.xml(page.origin.part)?.elements()?.mapNotNullTo(LinkedHashSet()) { it["Name"] }.orEmpty()

    private fun knows(page: Page, name: String): Boolean = name in page.entry.names || page.origin?.names?.contains(name) == true

    private fun bind(link: XpsLink): XpsLink = if (link is XpsLink.Page) XpsLink.Entry(requirePage(link.index).entry, null) else link

    /** The reference to [link] in the document that is saved, or null when what it leads to is gone. */
    private fun address(link: XpsLink): String? = when (link) {
        is XpsLink.Address -> escapeUri(link.uri, keep = XpsBuilder.RESERVED)
        is XpsLink.Page -> address(bind(link))
        is XpsLink.Entry -> if (pages.none { it.entry === link.page }) null else XpsBuilder.nameReference(link.page, link.name, pool)
        is XpsLink.Name -> {
            val page = pages.firstOrNull { knows(it, link.name) } ?: pages.firstOrNull { it.origin != null && link.name in namesOn(it) }
            require(page != null || link.name in gone) { "A link leads to ${link.name}, and nothing has that name" }
            page?.let { XpsBuilder.nameReference(it.entry, renamed(it, link.name), pool) }
        }
    }

    private var renames: Map<Page, Map<String, String>> = emptyMap()
    private fun renamed(page: Page, name: String): String = renames[page]?.get(name) ?: name

    /** Where a reference on a part of a package leads: the page and the name on it, or null for a place that is gone or that nobody knows. */
    private class Place(val page: Page?, val name: String?)

    /** What [uri] of the part [from] of [files] leads to. Null when it leaves the document or never led anywhere. */
    private fun place(files: XpsFiles, from: String, uri: String, batch: Map<String, Page>?): Place? {
        val raw = uri.trim()
        if (raw.isEmpty() || SCHEME.containsMatchIn(raw)) return null
        val name = raw.substringAfter('#', "").takeIf { it.isNotEmpty() }
        val path = raw.substringBefore('#')
        val origins = originsOf(files)
        val part = if (path.isEmpty()) null else resolvePart(from, path) ?: return null
        val direct = part?.let { p -> origins.firstOrNull { it.part.sameAs(p) } }
        val origin = direct ?: run {
            val home = part ?: origins.firstOrNull { it.part.sameAs(from) }?.document?.part
            val inside = origins.filter { home == null || it.document.part.sameAs(home) }
            if (name != null) inside.firstOrNull { name in it.names } ?: origins.firstOrNull { name in it.names } ?: return null else inside.firstOrNull() ?: return null
        }
        val page = if (batch != null) batch[origin.part.asciiLowercase()] else pages.firstOrNull { it.batch == null && it.origin === origin }
        return Place(page, name)
    }

    private val originLists = HashMap<XpsFiles, List<Origin>>().apply { put(files, pages.map { it.origin!! }) }
    private fun originsOf(of: XpsFiles): List<Origin> = originLists.getOrPut(of) { pages.mapNotNull { it.origin }.filter { it.files === of }.firstOrNull()?.let { o -> allOf(o) } ?: emptyList() }
    private fun allOf(origin: Origin): List<Origin> = pagesOf(origin.files, startOf(origin.files).orEmpty()).flatMap { it.second }

    /* The outline. */

    private fun readOutline(document: Document): List<XpsOutlineItem> {
        val part = document.structure ?: return emptyList()
        val outline = files.xml(part)?.root?.elements?.firstOrNull { it.localName == "DocumentStructure.Outline" }?.child("DocumentOutline") ?: return emptyList()
        return outlineTree(outline.childrenNamed("OutlineEntry").map { Triple(it["OutlineLevel"], it["Description"].orEmpty(), it["OutlineTarget"].orEmpty()) }) { title, uri, children ->
            val place = place(files, part, uri, null)
            val target = when {
                place != null -> place.page?.let { XpsLink.Entry(it.entry, place.name) } ?: XpsLink.Entry(XpsPageEntry(), null)
                else -> XpsBuilder.addressOrNull(uri)
            }
            XpsOutlineItem(title, target, children)
        }
    }

    /** [item] with the indices that pages have now, or null when it leads to a page that is gone. */
    private fun current(item: XpsOutlineItem): XpsOutlineItem? {
        val children = item.children.mapNotNull(::current)
        val link = item.target
        if (link !is XpsLink.Entry) return XpsOutlineItem(item.title, link, children)
        val index = pages.indexOfFirst { it.entry === link.page }
        return when {
            index >= 0 -> XpsOutlineItem(item.title, if (link.name != null) XpsLink.Name(link.name) else XpsLink.Page(index), children)
            children.isNotEmpty() -> XpsOutlineItem(item.title, null, children)
            else -> null
        }
    }

    /* Saving. */

    /** The document with every change so far. */
    public fun save(): ByteArray = Saving().run().toByteArray(now.modified)

    /** Writes the document with every change so far to [sink]. */
    public fun saveTo(sink: KiteByteSink): Unit = Saving().run().write(sink, now.modified)

    /**
     * Saves the changes into the file that the document was opened from, without writing the rest of it again (#1441):
     * [target] gets the changed files and a new list of files behind its end. A new title of a large file takes a
     * few kilobytes.
     *
     * No byte that is there now changes. A write that fails is taken back, and this document reads on. What was
     * replaced or removed stays in the file until the next whole save: no reader shows it, but a tool can find it.
     * So use [saveTo] for a file from which something private was taken out. Open the file again
     * before you change it in place a second time.
     *
     * @throws IllegalStateException when [target] is not that file, or when the file cannot be changed in place:
     *   it is cut off or damaged. Nothing is written then.
     */
    public fun saveInPlace(target: KiteByteTarget): Unit = Saving().run().writeInPlace(target, now.modified)

    /** One pass over a fresh copy of the package, so that the next one starts from the original again. */
    private inner class Saving {
        val out = XpsFiles(base)
        val copied = HashMap<Pair<XpsFiles, String>, String>()
        val removed = LinkedHashSet<String>()

        fun run(): ZipPackage {
            val reachable = if (restructured) out.closure(listOf("")) else emptySet()
            dropSignature()
            saveMetadata()
            nameEverything()
            // The links of the new pages say which names the documents list, so every page comes before them.
            val drafts = pages.flatMap { p -> listOfNotNull(p.draft) + p.changes.filterIsInstance<Change.Stamp>().map { it.draft } }
            val fonts = HashMap<String, ByteArray>()
            pool.finish { part, bytes -> fonts[part] = bytes }
            for (p in pages) savePage(p)
            saveOutline()
            for (d in documents) saveDocument(d)
            if (restructured) dropDiscardControl()
            saveRequests()
            saveSequence()
            for (font in drafts.flatMapTo(LinkedHashSet()) { it.fonts }) put(font.part, XpsNames.TYPE_FONT) { fonts.getValue(font.part) }
            for (image in drafts.flatMapTo(LinkedHashSet()) { it.images }) put(image.part, image.mediaType) { image.bytes }
            for (p in pages) for (d in listOfNotNull(p.draft) + p.changes.filterIsInstance<Change.Stamp>().map { it.draft }) for (font in d.fonts) {
                if (font.previewOnly) out.relate(p.document.part, own.relationship(XpsNames.RESTRICTED_FONT), font.part)
            }
            if (restructured) {
                // What nothing leads to any more, and only that: a part that nothing led to before stays.
                val left = out.closure(listOf(""))
                for (part in reachable) if (part.isNotEmpty() && part !in left && part in out) { drop(part) }
            }
            out.pruneTypes(removed) { it.startsWith(XpsNames.TYPE_SIGNATURE, ignoreCase = true) }
            if (flavor != own) convertAll()
            out.flush()
            return out.zip
        }

        private fun drop(part: String) {
            out.remove(part)
            out.remove(XpsRelationships.partOf(part))
            removed += part.asciiLowercase()
        }

        private inline fun put(part: String, type: String, bytes: () -> ByteArray) {
            if (part !in out) out.put(part, bytes())
            out.type(part, type)
        }

        fun dropSignature() {
            val origins = out.relations("").filter { it.type.startsWith(XpsNames.REL_SIGNATURES) }.mapNotNull { it.target }
            if (origins.isEmpty()) return
            val signature = out.closure(origins)
            out.unrelate("") { it.type.startsWith(XpsNames.REL_SIGNATURES) }
            // A signature part refers to nothing but certificates, so nothing else is in reach of it.
            for (part in signature) if (out.typeOf(part)?.startsWith(XpsNames.TYPE_SIGNATURE, ignoreCase = true) == true || origins.any { it.sameAs(part) }) drop(part)
        }

        fun saveMetadata() {
            if (before.texts() == now.texts()) return
            val part = corePart(out)
            val document = part?.let { out.xml(it) }
            if (document != null) { now.writeInto(document, before); out.touch(part); return }
            val new = now.toXml() ?: return
            val name = part ?: free("docProps/core.xml")
            out.put(name, new.encodeToByteArray())
            out.type(name, XpsNames.TYPE_CORE)
            out.relate("", XpsNames.REL_CORE_PROPERTIES, name)
        }

        private fun saveRequests() {
            for ((document, list) in requests.groupBy { (_, page) -> (page?.takeIf { it in pages } ?: pages[0]).document }) {
                val type = own.relationship(XpsSignaturePolicy.SIGNATURE_DEFINITIONS)
                val part = XpsDocument.requestParts(out, listOf(document.part)).firstOrNull()
                val root = part?.let { out.xml(it) }?.root
                val declared = root != null && root.namespace == type && root.prefix.isEmpty()
                val lines = list.map { (request, page) -> request.markup(page?.takeIf { it in pages }?.entry?.part, if (root == null || declared) "" else " xmlns=\"$type\"") }
                if (root != null) { lines.forEach { root.appendMarkup(it) }; out.touch(part); continue }
                val name = part ?: free(document.part.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } + "SignatureDefinitions.xml")
                out.put(name, XpsSignatureRequest.part(own, lines).encodeToByteArray())
                out.type(name, XpsSignatureRequest.PART_TYPE)
                out.relate(document.part, type, name)
            }
        }

        private fun free(part: String): String {
            var name = part
            var n = 1
            while (name in out) name = part.substringBeforeLast('.') + "-${++n}." + part.substringAfterLast('.')
            return name
        }

        fun nameEverything() {
            val names = HashSet<String>()
            for (p in pages) if (!p.isForeign) names += p.origin!!.part.asciiLowercase()
            for (p in pages) {
                p.entry.documentPart = p.document.part
                if (!p.isForeign) { p.entry.part = p.origin!!.part; continue }
                val folder = p.document.part.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                var n = 1
                while (true) {
                    val name = "${folder}Pages/Kite${n++}.fpage"
                    if (name !in out && names.add(name.asciiLowercase())) { p.entry.part = name; break }
                }
            }
            // The names on the pages of one document are apart, because a link gives the document and the name.
            val all = HashMap<Page, Map<String, String>>()
            for (document in documents) {
                val used = HashSet<String>()
                for (p in pages) if (p.document === document) used += p.entry.names
                for (p in pages) if (p.document === document && p.origin?.document === document && p.batch == null) used += p.origin.names
                for (p in pages) {
                    if (p.document !== document || p.origin == null || (p.origin.document === document && p.batch == null)) continue
                    all[p] = p.origin.names.filterNot(used::add).associateWith { name -> var n = 2; while (!used.add("${name}_$n")) n++; "${name}_$n" }
                }
            }
            renames = all
        }

        /* A page. */

        fun savePage(page: Page) {
            val origin = page.origin
            val part = page.entry.part
            var changed = page.changes.isNotEmpty()
            val document: XmlDocument
            if (page.draft != null) {
                val draft = page.draft
                document = XmlDocument.parse(draft.write(own, now.language))
                changed = true
                relate(part, draft)
                draft.story(own)?.let { story ->
                    val name = free(part.substringBeforeLast('.') + ".frag")
                    out.put(name, story.encodeToByteArray())
                    out.type(name, XpsNames.typeOf(XpsNames.FRAGMENTS))
                    out.relate(part, own.relationship(XpsNames.FRAGMENTS), name)
                }
            } else {
                origin!!
                if (!changed && !page.isForeign && !restructured) return
                if (page.isForeign) {
                    document = XmlDocument.parse(origin.files.read(origin.part) ?: "<FixedPage xmlns=\"${own.namespace}\" Width=\"816\" Height=\"1056\"/>".encodeToByteArray())
                    localize(document, origin.files, origin.part, renames[page].orEmpty())
                    copyRelations(origin.files, origin.part, part, renames[page].orEmpty())
                    changed = true
                } else {
                    // Without a link there is nothing to look for, so a page that is large is not read as a tree.
                    if (!changed && renames[page].isNullOrEmpty() && !mayLink(part)) return
                    document = out.xml(part) ?: return
                    renames[page]?.takeIf { it.isNotEmpty() }?.let { rename(document, it); changed = true }
                }
                if (restructured) changed = retarget(document, origin, page) || changed
            }
            for (change in page.changes) when (change) {
                is Change.Size -> resize(document, change)
                is Change.Stamp -> stamp(document, change, part)
            }
            if (!changed) return
            out.put(part, document)
            out.type(part, XpsNames.typeOf("fixedpage"))
        }

        private fun mayLink(part: String): Boolean = out.read(part)?.let { TextEncoding.decode(it).contains("NavigateUri") } == true

        /** Leads the links of a page to where their targets are now. A link to a page that is gone goes. True when one changed. */
        private fun retarget(document: XmlDocument, origin: Origin, page: Page): Boolean {
            var changed = false
            for (e in document.elements()) {
                val name = e.attributes.keys.firstOrNull { it.substringAfter(':') == "FixedPage.NavigateUri" } ?: continue
                val uri = e[name].orEmpty()
                val place = place(origin.files, origin.part, uri, page.batch)
                if (place == null) {
                    // It led nowhere, and what it would mean from here is another thing.
                    if (page.isForeign && !SCHEME.containsMatchIn(uri.trim())) { e[name] = null; changed = true }
                    continue
                }
                val to = place.page
                if (to == null) { e[name] = null; changed = true; continue }
                val same = !page.isForeign && !to.isForeign && to.document === to.origin?.document && page.document === origin.document
                if (same) continue
                e[name] = XpsBuilder.nameReference(to.entry, place.name?.let { renamed(to, it) }, pool)
                changed = true
            }
            return changed
        }

        private fun rename(document: XmlDocument, names: Map<String, String>) {
            if (names.isEmpty()) return
            for (e in document.elements()) for (attribute in listOf("Name", "NameReference")) e[attribute]?.let { names[it] }?.let { e[attribute] = it }
        }

        private fun resize(document: XmlDocument, change: Change.Size) {
            val root = document.root
            val w = change.width * UNITS_PER_POINT
            val h = change.height * UNITS_PER_POINT
            root["Width"] = num(w); root["Height"] = num(h)
            val transform = change.transform?.inUnits()
            fun box(name: String): KiteRectangle? = root[name]?.split(',', ' ')?.filter { it.isNotEmpty() }?.map { it.toDoubleOrNull() ?: return null }
                ?.takeIf { it.size == 4 }?.let { (x, y, bw, bh) -> KiteRectangle(x, y, x + bw, y + bh) }
                ?.let { r -> transform?.let { m -> boxUnder(r, m) } ?: r }
            // The content box lies in the page and the bleed box holds it, or neither may be there (ECMA-388, 10.3.1 and 10.3.2).
            if (root["ContentBox"] != null) root["ContentBox"] = box("ContentBox")
                ?.let { KiteRectangle(it.left.coerceAtLeast(0.0), it.bottom.coerceAtLeast(0.0), it.right.coerceAtMost(w), it.top.coerceAtMost(h)) }
                ?.takeIf { it.right > it.left && it.top > it.bottom }?.markup()
            if (root["BleedBox"] != null) root["BleedBox"] = box("BleedBox")?.takeIf { it.left <= 0 && it.bottom <= 0 && it.right >= w && it.top >= h }?.markup()
            if (transform == null) return
            val canvas = root.appendMarkup("<Canvas xmlns=\"${root.namespace ?: own.namespace}\" RenderTransform=\"${transform.markup()}\"></Canvas>").first() as XmlElement
            for (node in root.children.toList()) {
                if (node === canvas || node is XmlElement && node.localName == "FixedPage.Resources") continue
                node.remove()
                canvas.append(node)
            }
        }

        private fun boxUnder(r: KiteRectangle, m: KiteMatrix): KiteRectangle {
            val xs = listOf(m.transformX(r.left, r.bottom), m.transformX(r.right, r.bottom), m.transformX(r.left, r.top), m.transformX(r.right, r.top))
            val ys = listOf(m.transformY(r.left, r.bottom), m.transformY(r.right, r.bottom), m.transformY(r.left, r.top), m.transformY(r.right, r.top))
            return KiteRectangle(xs.min(), ys.min(), xs.max(), ys.max())
        }

        private fun stamp(document: XmlDocument, change: Change.Stamp, part: String) {
            val root = document.root
            val draft = change.draft
            draft.contentBox?.let { root["ContentBox"] = it.inUnits().markup() }
            draft.bleedBox?.let { root["BleedBox"] = it.inUnits().markup() }
            draft.language?.let { root["xml:lang"] = languageTag(it) }
            draft.name?.let { root["Name"] = it }
            draft.printTicket?.let { ticket ->
                out.unrelate(part) { it.type.endsWith("/" + XpsNames.PRINT_TICKET) }
                val name = free(part.substringBeforeLast('.') + "_PT.xml")
                out.put(name, ticket)
                out.type(name, XpsNames.TYPE_TICKET)
                out.relate(part, own.relationship(XpsNames.PRINT_TICKET), name)
            }
            if (draft.body.isEmpty) return
            val markup = StringBuilder("<Canvas xmlns=\"${own.namespace}\" xmlns:x=\"${own.keyNamespace}\">")
            if (!draft.dictionary.isEmpty) {
                markup.append("<Canvas.Resources><ResourceDictionary>")
                draft.dictionary.writeTo(markup)
                markup.append("</ResourceDictionary></Canvas.Resources>")
            }
            draft.body.writeTo(markup)
            val nodes = root.appendMarkup(markup.append("</Canvas>").toString())
            if (!change.above) {
                val after = root.elements.firstOrNull { it.localName == "FixedPage.Resources" }
                val first = root.children.firstOrNull { it !in nodes }
                for (n in nodes) {
                    if (after == null && first == null) continue
                    n.remove()
                    if (after != null) root.insertAfter(n, after) else root.insertBefore(n, first!!)
                }
            }
            relate(part, draft)
        }

        private fun relate(part: String, draft: XpsPageDraft) {
            for (font in draft.fonts) out.relate(part, own.relationship(XpsNames.RESOURCE), font.part)
            for (image in draft.images) out.relate(part, own.relationship(XpsNames.RESOURCE), image.part)
        }

        /* Parts of another package. */

        /** Makes the references in [document], which was the part [from] of [source], lead to copies of what they mean. */
        private fun localize(document: XmlDocument, source: XpsFiles, from: String, names: Map<String, String>) {
            convert(document, own)
            rename(document, names)
            for (e in document.elements()) for ((name, value) in e.attributes) {
                val new = mapUris(name, value) { uri -> resolvePart(from, uri)?.takeIf { it in source }?.let { partUri(copy(source, it, names)) } }
                if (new != value) e[name] = new
            }
        }

        private fun copyRelations(source: XpsFiles, from: String, to: String, names: Map<String, String>) {
            for (r in source.relations(from)) {
                val target = r.target?.takeIf { it in source } ?: continue
                out.relate(to, renamespace(r.type, own), copy(source, target, names))
            }
        }

        /** The part of this package that holds [part] of [source]. A name that is taken by other bytes gets a folder of its own. */
        private fun copy(source: XpsFiles, part: String, names: Map<String, String>): String = copied[source to part.asciiLowercase()] ?: run {
            val type = source.typeOf(part).orEmpty()
            val story = type == XpsNames.typeOf(XpsNames.FRAGMENTS)
            // The part names of an obfuscated font hold its key, so only the folder changes (ECMA-388, 9.1.7.3).
            fun place(bytes: ByteArray): String {
                var name = part
                var n = 1
                while (name in out && (story || !out.read(name).contentEquals(bytes))) name = "Resources/Kite${n++}/" + part.substringAfterLast('/')
                return name
            }
            var bytes = source.read(part) ?: ByteArray(0)
            if (type.startsWith(XpsNames.TYPE_XPS)) runCatching { XmlDocument.parse(bytes) }.getOrNull()?.let { document ->
                localize(document, source, part, names)
                bytes = document.toByteArray()
            }
            val name = place(bytes)
            // The names on two pages can have changed in other ways, so each has a reading order of its own.
            if (!story) copied[source to part.asciiLowercase()] = name
            if (name !in out) out.put(name, bytes)
            if (type.isNotEmpty()) out.type(name, type)
            copyRelations(source, part, name, names)
            name
        }

        /* Documents. */

        fun saveDocument(document: Document) {
            val mine = pages.filter { it.document === document }
            if (mine.isEmpty()) return
            val xml = out.xml(document.part) ?: return
            val root = xml.root
            val old = originsOf(files).filter { it.document === document }
            val elements = root.childrenNamed("PageContent")
            var changed = false
            fun keeps(p: Page) = !p.isForeign && p.origin?.document === document
            val order = mine.map { if (keeps(it)) it.origin!! else null }
            if (order != old) {
                val nodes = mine.map { p -> if (keeps(p)) elements[p.origin!!.number] else null }
                for (e in elements) e.remove(ownLine = true)
                mine.forEachIndexed { i, p ->
                    val node = nodes[i]
                    if (node != null) { root.append(node, ownLine = true); return@forEachIndexed }
                    val (w, h) = sizeOf(p)
                    val targets = p.origin?.names.orEmpty().map { renamed(p, it) }
                    val made = root.appendMarkup(content(p.entry.part, w, h, targets))
                    for (m in made) { m.remove(); root.append(m, ownLine = true) }
                }
                changed = true
            }
            val current = if (changed) root.childrenNamed("PageContent") else old.map { elements[it.number] }
            mine.forEachIndexed { i, p ->
                val e = current.getOrNull(i) ?: return@forEachIndexed
                if (p.changes.any { it is Change.Size }) {
                    val (w, h) = sizeOf(p)
                    e["Width"] = units(w); e["Height"] = units(h)
                    changed = true
                }
                val listed = e.child("PageContent.LinkTargets")?.childrenNamed("LinkTarget")?.mapNotNullTo(HashSet()) { it["Name"] }.orEmpty()
                val missing = p.entry.linkTargets.filter { it !in listed }
                if (missing.isEmpty()) return@forEachIndexed
                val namespace = " xmlns=\"${own.namespace}\""
                val holder = e.child("PageContent.LinkTargets")
                val lines = missing.joinToString("") { "<LinkTarget$namespace Name=\"${XmlEscape.attribute(it)}\"/>" }
                if (holder != null) holder.appendMarkup(lines)
                else e.appendMarkup("<PageContent.LinkTargets$namespace>" + lines.replace(namespace, "") + "</PageContent.LinkTargets>")
                changed = true
            }
            if (changed) { out.touch(document.part) }
            saveStories(document, mine, old)
        }

        private fun content(part: String, w: Double, h: Double, targets: List<String>): String = buildString {
            append("<PageContent xmlns=\"").append(own.namespace).append("\" Source=\"").append(partUri(part)).append("\" Width=\"").append(units(w)).append("\" Height=\"").append(units(h)).append('"')
            if (targets.isEmpty()) { append("/>"); return@buildString }
            append("><PageContent.LinkTargets>")
            for (t in targets) append("<LinkTarget Name=\"").append(XmlEscape.attribute(t)).append("\"/>")
            append("</PageContent.LinkTargets></PageContent>")
        }

        /** The stories count the pages of their document from 1 (ECMA-388, 9.1.11), so they follow a page that moves. */
        private fun saveStories(document: Document, mine: List<Page>, old: List<Origin>) {
            val numbers = HashMap<Int, Int>()
            val added = ArrayList<Triple<String, String?, Int>>()
            mine.forEachIndexed { i, p ->
                if (!p.isForeign && p.origin?.document === document) numbers[p.origin.number + 1] = i + 1
                else if (p.draft != null) p.draft.fragments.filter { it.isFull }.mapTo(added) { Triple(it.block?.name ?: "Content", null, i + 1) }
                else p.origin?.let { o -> o.document.structure?.let { o.files.xml(it) }?.root?.childrenNamed("Story").orEmpty().forEach { story ->
                    for (r in story.childrenNamed("StoryFragmentReference")) if (r["Page"]?.trim()?.toIntOrNull() == o.number + 1) added += Triple(story["StoryName"].orEmpty(), r["FragmentName"], i + 1)
                } }
            }
            if (added.isEmpty() && old.indices.all { numbers[it + 1] == it + 1 }) return
            val xml = structureOf(document, create = added.isNotEmpty()) ?: return
            for (story in xml.root.childrenNamed("Story")) for (r in story.childrenNamed("StoryFragmentReference")) {
                val was = r["Page"]?.trim()?.toIntOrNull() ?: continue
                val to = numbers[was]
                if (to == null) r.remove(ownLine = true) else if (to != was) r["Page"] = "$to"
            }
            val namespace = " xmlns=\"${own.structureNamespace}\""
            for ((name, fragment, page) in added) {
                val story = xml.root.childrenNamed("Story").firstOrNull { it["StoryName"] == name } ?: xml.root.appendMarkup("<Story$namespace></Story>").first()
                    .let { it as XmlElement }.also { it["StoryName"] = name }
                val reference = story.appendMarkup("<StoryFragmentReference$namespace Page=\"$page\"/>").first() as XmlElement
                fragment?.let { reference["FragmentName"] = it }
                val next = story.childrenNamed("StoryFragmentReference").firstOrNull { it !== reference && (it["Page"]?.toIntOrNull() ?: 0) > page } ?: continue
                reference.remove()
                story.insertBefore(reference, next)
            }
            for (story in xml.root.childrenNamed("Story")) if (story.childrenNamed("StoryFragmentReference").isEmpty()) story.remove(ownLine = true)
            touchStructure(document)
        }

        private fun structureOf(document: Document, create: Boolean): XmlDocument? {
            val part = document.structure ?: structures[document]
            part?.let { p -> out.xml(p)?.let { return it } }
            if (!create) return null
            val name = part ?: free(document.part.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } + "Structure/DocumentStructure.struct")
            structures[document] = name
            out.put(name, "$XML_HEAD<DocumentStructure xmlns=\"${own.structureNamespace}\"></DocumentStructure>".encodeToByteArray())
            out.type(name, XpsNames.typeOf(XpsNames.STRUCTURE))
            out.relate(document.part, own.relationship(XpsNames.STRUCTURE), name)
            return out.xml(name)
        }

        private val structures = HashMap<Document, String>()
        private fun touchStructure(document: Document) = out.touch(document.structure ?: structures.getValue(document))

        fun saveOutline() {
            val new = newOutline
            val live = live()
            if (new != null) {
                val first = live.first()
                for (d in live) {
                    val xml = structureOf(d, create = d === first && new.isNotEmpty()) ?: continue
                    val holder = xml.root.elements.firstOrNull { it.localName == "DocumentStructure.Outline" }
                    val language = holder?.child("DocumentOutline")?.get("xml:lang")
                    holder?.remove(ownLine = true)
                    if (d === first && new.isNotEmpty()) {
                        val text = XpsBuilder.outlineMarkup("", new, language ?: now.language, pages[0].entry, ::address)
                        if ("<OutlineEntry" in text) {
                            val node = xml.root.appendMarkup("<DocumentStructure.Outline xmlns=\"${own.structureNamespace}\">$text</DocumentStructure.Outline>").first()
                            // The outline comes before the stories.
                            xml.root.elements.firstOrNull { it !== node }?.let { story -> node.remove(); xml.root.insertBefore(node, story) }
                        }
                    }
                    touchStructure(d)
                }
                return
            }
            if (!restructured) return
            for (d in live) {
                val part = d.structure ?: continue
                val outline = out.xml(part)?.root?.elements?.firstOrNull { it.localName == "DocumentStructure.Outline" }?.child("DocumentOutline") ?: continue
                val entries = outline.childrenNamed("OutlineEntry")
                val levels = entries.map { it["OutlineLevel"]?.trim()?.toIntOrNull() ?: 1 }
                val targets = entries.map { e ->
                    val place = place(files, part, e["OutlineTarget"].orEmpty(), null)
                    when {
                        place == null -> e["OutlineTarget"]
                        place.page == null -> null
                        place.page.document === place.page.origin?.document -> e["OutlineTarget"]
                        else -> XpsBuilder.nameReference(place.page.entry, place.name?.let { renamed(place.page, it) }, pool)
                    }
                }
                var changed = false
                entries.forEachIndexed { i, e ->
                    var to = targets[i]
                    var k = i + 1
                    while (to == null && k < entries.size && levels[k] > levels[i]) to = targets[k++]
                    if (to == null) { e.remove(ownLine = true); changed = true } else if (to != e["OutlineTarget"]) { e["OutlineTarget"] = to; changed = true }
                }
                if (outline.childrenNamed("OutlineEntry").isEmpty()) outline.parent?.remove(ownLine = true)
                if (changed) touchStructure(d)
            }
        }

        /** The fixed documents that have pages, in the order of the first page of each. */
        private fun live(): List<Document> = pages.map { it.document }.distinct()

        /** Takes the fixed documents out that have no page any more, and puts the others in the order of their pages. */
        fun saveSequence() {
            val xml = out.xml(sequencePart) ?: return
            val order = live()
            if (order == documents) return
            val references = xml.root.childrenNamed("DocumentReference")
            val moved = order.mapNotNull { d -> references.firstOrNull { resolvePart(sequencePart, it["Source"].orEmpty()).sameAs(d.part) } }
            for (r in references) r.remove(ownLine = true)
            for (r in moved) xml.root.append(r, ownLine = true)
            out.touch(sequencePart)
        }

        /** The hints for a printer when to let go of a part name pages that are not where they were (ECMA-388, 9.1.4 and 16.4.1). They are optional. */
        fun dropDiscardControl() {
            for (part in listOf("", sequencePart) + documents.map { it.part }) {
                val targets = out.relations(part).filter { it.type.endsWith("/discard-control") }.mapNotNull { it.target }
                if (targets.isEmpty()) continue
                out.unrelate(part) { it.type.endsWith("/discard-control") }
                targets.forEach(::drop)
            }
            // A place to sign on a page that is gone.
            for (d in documents) for (r in out.relations(d.part)) {
                val part = r.target?.takeIf { r.type.endsWith("/signature-definitions") } ?: continue
                for (spot in out.xml(part)?.elements()?.filter { it.localName == "SpotLocation" }?.toList().orEmpty()) {
                    val page = resolvePart(part, spot["PageURI"].orEmpty())
                    if (page == null || pages.any { it.entry.part.sameAs(page) }) continue
                    spot.remove(ownLine = true)
                    out.touch(part)
                }
            }
        }

        /* Flavours. */

        fun convertAll() {
            for (part in out.parts.toList()) {
                val markup = part.endsWith(".rels") || out.typeOf(part)?.startsWith(XpsNames.TYPE_XPS) == true || part.asciiLowercase() == sequencePart.asciiLowercase() ||
                    documents.any { it.part.sameAs(part) } || pages.any { it.entry.part.sameAs(part) }
                if (!markup) continue
                if (out.xml(part)?.let { convert(it, flavor) } == true) out.touch(part)
            }
        }

        /** Gives every namespace and relationship type of XPS in [document] the form of [to]. True when one changed. */
        private fun convert(document: XmlDocument, to: XpsFlavor): Boolean {
            var changed = false
            for (e in document.elements()) for ((name, value) in e.attributes) {
                if (name != "xmlns" && !name.startsWith("xmlns:") && !(name == "Type" && e.localName == "Relationship")) continue
                val new = renamespace(value, to)
                if (new != value) { e[name] = new; changed = true }
            }
            return changed
        }

        private fun renamespace(name: String, to: XpsFlavor): String {
            val from = to.other.namespace
            return if (name == from || name.startsWith("$from/")) to.namespace + name.substring(from.length) else name
        }
    }

    internal companion object {
        private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

        fun flavorOf(namespace: String?): XpsFlavor = if (namespace == XpsFlavor.OpenXps.namespace) XpsFlavor.OpenXps else XpsFlavor.Microsoft

        fun corePart(files: XpsFiles): String? = files.relations("").firstOrNull { XpsNames.isCoreProperties(it.type) }?.target

        fun isSigned(files: XpsFiles): Boolean = files.relations("").any { it.type.startsWith(XpsNames.REL_SIGNATURES) }

        private fun startOf(files: XpsFiles): String? = files.relations("").firstOrNull { it.type.endsWith("/" + XpsNames.FIXED) }?.target

        /** The fixed documents of a package with their pages, the same ones that the reader finds and in its order. */
        fun pagesOf(files: XpsFiles, sequence: String): List<Pair<Document, List<Origin>>> {
            val out = ArrayList<Pair<Document, List<Origin>>>()
            for (reference in files.xml(sequence)?.root?.childrenNamed("DocumentReference").orEmpty()) {
                val part = resolvePart(sequence, reference["Source"].orEmpty()) ?: continue
                val root = files.xml(part)?.root?.takeIf { it.localName == "FixedDocument" } ?: continue
                val document = Document(files, part)
                val pages = root.childrenNamed("PageContent").mapIndexedNotNull { i, e ->
                    val page = resolvePart(part, e["Source"].orEmpty()) ?: return@mapIndexedNotNull null
                    Origin(files, document, page, i, e.child("PageContent.LinkTargets")?.childrenNamed("LinkTarget").orEmpty().mapNotNull { it["Name"] })
                }
                out += document to pages
            }
            return out
        }
    }
}

/** The tree of a flat list of outline entries, each with its level, its title and its target (ECMA-388, 9.1.11.2). */
internal fun <T> outlineTree(entries: List<Triple<String?, String, String>>, make: (title: String, target: String, children: List<T>) -> T): List<T> {
    val levels = IntArray(entries.size) { entries[it].first?.trim()?.toIntOrNull() ?: 1 }
    // Where the entries below each one end: at the next one that is no deeper. From the last to the first, each step
    // goes from one such end to the next, so all of them take one pass.
    val ends = IntArray(entries.size)
    for (i in entries.indices.reversed()) {
        var end = i + 1
        while (end < entries.size && levels[end] > levels[i]) end = ends[end]
        ends[i] = end
    }
    fun items(from: Int, to: Int, depth: Int): List<T> {
        val out = ArrayList<T>()
        var i = from
        while (i < to) {
            // A hostile outline can go down thousands of levels, which a recursion must not follow. What is deeper stays on one level.
            val end = if (depth < 64) ends[i] else i + 1
            out += make(entries[i].second, entries[i].third, items(i + 1, end, depth + 1))
            i = end
        }
        return out
    }
    return items(0, entries.size, 0)
}
