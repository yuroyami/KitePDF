package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import io.github.yuroyami.kitepdf.core.zip.ZipPackage

/** An area of a page that leads somewhere, for [XpsBuilder.addPage]. [rect] is in points from the top left, y down. */
public class XpsPageLink(public val rect: KiteRectangle, public val target: XpsLink)

/**
 * Makes an XPS or OpenXPS document.
 *
 * ```kotlin
 * val xps = XpsBuilder()
 *     .metadata { title = "Report"; authors += "Ada" }
 *     .page(595.0, 842.0) {
 *         val font = font(ttfBytes)
 *         text("Hello", x = 72.0, y = 100.0, font = font, size = 24.0)
 *     }
 *     .addPage(pdf.pages.first())
 *     .outline(listOf(XpsOutlineItem("Start", XpsLink.Page(0))))
 *     .build()
 * ```
 *
 * The same calls give the same bytes: nothing here reads the clock or makes a random number.
 *
 * @param flavor which of the two forms to write. OpenXPS is the standard and the default, and Windows
 *   opens it from Windows 8 on. [XpsFlavor.Microsoft] opens in every Windows since Vista.
 * @param options how [addPage] and [XpsPageScope.canvas] write what they draw.
 */
public class XpsBuilder(
    public val flavor: XpsFlavor = XpsFlavor.OpenXps,
    options: XpsDrawingOptions = XpsDrawingOptions(),
) {
    private class FixedDocument(val printTicket: ByteArray?) { val pages = ArrayList<XpsPageDraft>() }

    private val pool = XpsPool(options)
    private val metadata = XpsMetadata()
    private val documents = arrayListOf(FixedDocument(null))
    private var outline: List<XpsOutlineItem> = emptyList()
    private var thumbnail: XpsImage? = null
    private var printTicket: ByteArray? = null
    private val requests = ArrayList<XpsSignatureRequest>()

    private val pages: List<XpsPageDraft> get() = documents.flatMap { it.pages }

    /** How many pages there are so far. The next one has this index. */
    public val pageCount: Int get() = documents.sumOf { it.pages.size }

    /** Sets the title, the authors and what else the core properties hold. */
    public fun metadata(block: XpsMetadata.() -> Unit): XpsBuilder = apply { metadata.block() }

    /** Adds a page of [width] by [height] points that [draw] draws. */
    public fun page(width: Double = 612.0, height: Double = 792.0, draw: XpsPageScope.() -> Unit): XpsBuilder = apply {
        requirePageSize(width, height)
        val draft = XpsPageDraft(pool, width, height, XpsPageEntry(), ::address)
        XpsPageScope(draft, draft.body).draw()
        documents.last().pages += draft
    }

    /**
     * Adds [page], a page of a document of any format, at its own size. Its text stays text, its lines
     * stay lines and its pictures keep their files. [XpsCanvas] says what becomes pixels.
     *
     * @param links the areas that lead somewhere. By default the links of the page to addresses
     *   outside its document; [addDocument] keeps the ones inside it as well.
     * @param names places on the page that [XpsLink.Name] leads to.
     */
    public fun addPage(page: KitePage, links: List<XpsPageLink> = addressesOf(page), names: Map<String, KiteRectangle> = emptyMap()): XpsBuilder =
        page(page.displayWidth, page.displayHeight) { whole(page, links, names) }

    /**
     * Adds the pages of [document] with the links between them and its outline, which goes after the
     * entries that [outline] set. The title, the authors and the language go to the metadata where
     * nothing is set yet.
     *
     * @param pages the indices of the pages to take, in order, or null for all of them. A link to a
     *   page that is not among them is left out.
     */
    public fun addDocument(document: KiteDocument, pages: List<Int>? = null): XpsBuilder = apply {
        val taken = pages ?: document.pages.indices.toList()
        val first = pageCount
        val plan = XpsDocumentPlan(document, taken, pool) { XpsLink.Page(first + it) }
        for (p in plan.pages) addPage(p.page, p.links, p.names)
        outline = outline + plan.outline()
        val said = document.metadata
        if (metadata.title == null) metadata.title = said.title
        if (metadata.authors.isEmpty()) metadata.authors += said.authors
        if (metadata.language == null) metadata.language = said.language
    }

    /**
     * Starts a new fixed document: the pages after this call belong to it. A file holds one or more,
     * and shows their pages one after the other. A printer can treat each as a job of its own.
     *
     * @param printTicket the settings for a printer for all of it, as a `PrintTicket` document.
     */
    public fun newDocument(printTicket: ByteArray? = null): XpsBuilder = apply {
        printTicket?.let(::requirePrintTicket)
        if (documents.last().pages.isEmpty()) documents.removeAt(documents.lastIndex)
        documents += FixedDocument(printTicket)
    }

    /** Sets the outline that a viewer shows beside the pages. */
    public fun outline(items: List<XpsOutlineItem>): XpsBuilder = apply { outline = items }

    /** Sets a small picture of the document, a PNG or a JPEG. */
    public fun thumbnail(bytes: ByteArray): XpsBuilder = apply { thumbnail = thumbnailOf(bytes) }

    /** Sets the settings for a printer for the whole file, as a `PrintTicket` document. */
    public fun printTicket(xml: ByteArray): XpsBuilder = apply { requirePrintTicket(xml); printTicket = xml }

    /**
     * Asks for a signature of the document, such as in a field that [page] draws. Its page can come
     * after this call. Whoever signs answers it with an [XpsSigner].
     */
    public fun signatureRequest(request: XpsSignatureRequest): XpsBuilder = apply {
        request.check()
        require(requests.none { it.id == request.id }) { "The document has a signature request ${request.id} already" }
        requests += request
    }

    /** The file. */
    public fun build(): ByteArray = assemble().toByteArray(metadata.modified)

    /** Writes the file to [sink]. */
    public fun buildTo(sink: KiteByteSink): Unit = assemble().write(sink, metadata.modified)

    /** The reference to [link] in the markup of any part. */
    private fun address(link: XpsLink): String = when (link) {
        is XpsLink.Address -> escapeUri(link.uri, keep = RESERVED)
        is XpsLink.Page -> reference(requireNotNull(pages.getOrNull(link.index)) { "A link leads to page ${link.index}, and there are $pageCount" }.entry, null)
        is XpsLink.Name -> reference(requireNotNull(pages.firstOrNull { link.name in it.entry.names }) { "A link leads to ${link.name}, and nothing has that name" }.entry, link.name)
        is XpsLink.Entry -> reference(link.page, link.name)
    }

    private fun reference(entry: XpsPageEntry, name: String?): String = nameReference(entry, name, pool)

    private fun assemble(): ZipPackage {
        val documents = documents.filter { it.pages.isNotEmpty() }
        require(documents.isNotEmpty()) { "An XPS document needs a page" }
        val names = HashSet<String>()
        for (page in pages) for (name in page.entry.names) require(names.add(name)) { "Two pages have something called $name" }
        documents.forEachIndexed { d, document ->
            document.pages.forEachIndexed { p, page ->
                page.entry.documentPart = "Documents/${d + 1}/FixedDocument.fdoc"
                page.entry.part = "Documents/${d + 1}/Pages/${p + 1}.fpage"
            }
        }
        for (r in requests) require(r.pageIndex == null || r.pageIndex in pages.indices) { "The signature request ${r.id} is on page ${r.pageIndex}, and there are $pageCount" }
        val zip = ZipPackage()
        val parts = XpsParts(zip)
        val fonts = HashMap<String, ByteArray>()
        pool.finish { part, bytes -> fonts[part] = bytes }
        // The pages and the outline first, because they say which places need a name in the documents.
        val markup = pages.associateWith { it.write(flavor, metadata.language) }
        val structures = documents.mapIndexed { d, document ->
            val stories = document.pages.map { it.story(flavor) }
            stories to structureMarkup(flavor, if (d == 0) outline else emptyList(), document.pages.map { it.fragments }, metadata.language, pages[0].entry, ::address)
        }

        val root = XpsRelationships()
        root.add(flavor.relationship(XpsNames.FIXED), SEQUENCE)
        val core = metadata.toXml()
        if (core != null) root.add(XpsNames.REL_CORE_PROPERTIES, CORE)
        thumbnail?.let { root.add(XpsNames.REL_THUMBNAIL, "Metadata/Thumbnail.${it.extension}") }
        zip.put(XpsRelationships.partOf(""), root.toString().encodeToByteArray())
        if (core != null) parts.put(CORE, core.encodeToByteArray(), XpsNames.TYPE_CORE)
        thumbnail?.let { parts.put("Metadata/Thumbnail.${it.extension}", it.bytes, it.mediaType) }

        val sequence = buildString {
            append(XML_HEAD).append("<FixedDocumentSequence xmlns=\"").append(flavor.namespace).append("\">")
            for (d in documents) append("<DocumentReference Source=\"").append(partUri(d.pages[0].entry.documentPart)).append("\"/>")
            append("</FixedDocumentSequence>")
        }
        parts.put(SEQUENCE, sequence.encodeToByteArray(), XpsNames.typeOf("fixeddocumentsequence"))
        fun ticket(xml: ByteArray?, part: String, of: XpsRelationships) {
            if (xml == null) return
            of.add(flavor.relationship(XpsNames.PRINT_TICKET), part)
            parts.put(part, xml, XpsNames.TYPE_TICKET)
        }
        val ofSequence = XpsRelationships()
        ticket(printTicket, "Metadata/Job_PT.xml", ofSequence)
        parts.put(SEQUENCE, ofSequence)

        documents.forEachIndexed { d, document ->
            val folder = "Documents/${d + 1}"
            val part = "$folder/FixedDocument.fdoc"
            parts.put(part, documentMarkup(flavor, document.pages).encodeToByteArray(), XpsNames.typeOf("fixeddocument"))
            val ofDocument = XpsRelationships()
            val (stories, structure) = structures[d]
            if (structure != null) {
                ofDocument.add(flavor.relationship(XpsNames.STRUCTURE), "$folder/Structure/DocumentStructure.struct")
                parts.put("$folder/Structure/DocumentStructure.struct", structure.encodeToByteArray(), XpsNames.typeOf("documentstructure"))
            }
            for (font in document.pages.flatMap { it.fonts }) if (font.previewOnly) ofDocument.add(flavor.relationship(XpsNames.RESTRICTED_FONT), font.part)
            ticket(document.printTicket, "$folder/Metadata/Document_PT.xml", ofDocument)
            // A request without a page goes to the first document.
            val asked = requests.filter { r -> if (r.pageIndex == null) d == 0 else pages[r.pageIndex] in document.pages }
            if (asked.isNotEmpty()) {
                val name = "$folder/SignatureDefinitions.xml"
                ofDocument.add(flavor.relationship(XpsSignaturePolicy.SIGNATURE_DEFINITIONS), name)
                val markup = XpsSignatureRequest.part(flavor, asked.map { it.markup(it.pageIndex?.let { i -> pages[i].entry.part }) })
                parts.put(name, markup.encodeToByteArray(), XpsSignatureRequest.PART_TYPE)
            }
            parts.put(part, ofDocument)
            document.pages.forEachIndexed { p, page ->
                parts.put(page.entry.part, markup.getValue(page).encodeToByteArray(), XpsNames.typeOf("fixedpage"))
                val ofPage = page.relationships(flavor)
                val story = stories[p]
                val storyPart = "$folder/Structure/Fragments/${p + 1}.frag"
                if (story != null) ofPage.add(flavor.relationship(XpsNames.FRAGMENTS), storyPart)
                ticket(page.printTicket, "$folder/Metadata/Page${p + 1}_PT.xml", ofPage)
                parts.put(page.entry.part, ofPage)
                // A part comes right after the first page that needs it.
                for (font in page.fonts) parts.put(font.part, fonts.getValue(font.part), XpsNames.TYPE_FONT)
                for (image in page.images) parts.put(image.part, image.bytes, image.mediaType)
                if (story != null) parts.put(storyPart, story.encodeToByteArray(), XpsNames.typeOf("storyfragments"))
            }
        }
        parts.finish()
        return zip
    }

    internal companion object {
        private const val SEQUENCE = "FixedDocumentSequence.fdseq"
        private const val CORE = "docProps/core.xml"

        /** What has a meaning in a URI and stays as it is. */
        const val RESERVED = ":/?#[]@!$&'()*+,;=%"

        /** A fill that nobody sees, for an area that a link or a name needs. */
        val CLEAR: XpsBrush = XpsBrush.Solid(io.github.yuroyami.kitepdf.core.render.RgbColor.WHITE, 0.0)

        fun boxOf(r: KiteRectangle): KitePath = r.normalized().let { b -> KitePath.Builder().apply { rectangle(b.left, b.bottom, b.width, b.height) }.build() }

        fun addressOrNull(uri: String): XpsLink? = try { XpsLink.Address(uri.trim()) } catch (_: IllegalArgumentException) { null }

        fun addressesOf(page: KitePage): List<XpsPageLink> =
            page.hyperlinks.mapNotNull { link -> link.uri?.let(::addressOrNull)?.let { XpsPageLink(link.rect, it) } }

        fun thumbnailOf(bytes: ByteArray): XpsImage =
            XpsImage.of(bytes).also { require(it.extension != "tif") { "A thumbnail is a PNG or a JPEG (ECMA-388, 9.1.6)" } }

        private fun hasTarget(item: XpsOutlineItem): Boolean = item.target != null || item.children.any(::hasTarget)

        fun requirePageSize(width: Double, height: Double) =
            require(width * UNITS_PER_POINT >= 1.0 && height * UNITS_PER_POINT >= 1.0 && (width + height).isFinite()) { "A page is at least 0.75 by 0.75 points, not $width by $height" }

        /** The reference to [name] on the page [entry], or to the top of the page, which notes that the page needs an entry for it. */
        fun nameReference(entry: XpsPageEntry, name: String?, pool: XpsPool): String {
            val to = name ?: entry.topName ?: pool.nextName().also { entry.topName = it }
            entry.linkTargets += to
            return partUri(entry.documentPart) + "#" + to
        }

        fun documentMarkup(flavor: XpsFlavor, pages: List<XpsPageDraft>): String = buildString {
            append(XML_HEAD).append("<FixedDocument xmlns=\"").append(flavor.namespace).append("\">")
            for (p in pages) append(pageContent(p, targets = p.entry.linkTargets))
            append("</FixedDocument>")
        }

        fun pageContent(page: XpsPageDraft, targets: Collection<String>): String = buildString {
            append("<PageContent Source=\"").append(partUri(page.entry.part)).append("\" Width=\"").append(units(page.width))
                .append("\" Height=\"").append(units(page.height)).append('"')
            if (targets.isEmpty()) { append("/>"); return@buildString }
            append("><PageContent.LinkTargets>")
            for (t in targets) append("<LinkTarget Name=\"").append(XmlEscape.attribute(t)).append("\"/>")
            append("</PageContent.LinkTargets></PageContent>")
        }

        /** The outline and the stories of a document (ECMA-388, 9.1.11), or null when it has neither. */
        fun structureMarkup(
            flavor: XpsFlavor, outline: List<XpsOutlineItem>, fragments: List<List<XpsStoryNode>>, language: String?, first: XpsPageEntry, address: (XpsLink) -> String?,
        ): String? {
            val stories = LinkedHashMap<String, ArrayList<Int>>()
            fragments.forEachIndexed { page, all -> for (f in all) if (f.isFull) stories.getOrPut(f.block?.name ?: "Content") { ArrayList() }.let { if (it.lastOrNull() != page + 1) it += page + 1 } }
            if (outline.isEmpty() && stories.isEmpty()) return null
            return buildString {
                append(XML_HEAD).append("<DocumentStructure xmlns=\"").append(flavor.structureNamespace).append("\">")
                if (outline.isNotEmpty()) append("<DocumentStructure.Outline>").append(outlineMarkup("", outline, language, first, address)).append("</DocumentStructure.Outline>")
                for ((name, pages) in stories) {
                    append("<Story StoryName=\"").append(name).append("\">")
                    for (p in pages) append("<StoryFragmentReference Page=\"").append(p).append("\"/>")
                    append("</Story>")
                }
                append("</DocumentStructure>")
            }
        }

        /** A `DocumentOutline` whose names carry [prefix], which is empty or ends in a colon. */
        fun outlineMarkup(prefix: String, items: List<XpsOutlineItem>, language: String?, first: XpsPageEntry, address: (XpsLink) -> String?): String = buildString {
            /** The reference of [item], of the first item under it that has one, or null. */
            fun reference(item: XpsOutlineItem): String? = item.target?.let(address) ?: item.children.firstNotNullOfOrNull(::reference)
            fun write(list: List<XpsOutlineItem>, level: Int) {
                for (item in list) {
                    // A line whose target went away goes too. One that never had a target leads to the first page.
                    val to = reference(item) ?: if (hasTarget(item)) continue else address(XpsLink.Entry(first, null)).orEmpty()
                    append('<').append(prefix).append("OutlineEntry OutlineLevel=\"").append(level).append("\" OutlineTarget=\"")
                        .append(XmlEscape.attribute(to)).append("\" Description=\"").append(XmlEscape.attribute(plainText(item.title))).append("\"/>")
                    write(item.children, level + 1)
                }
            }
            append('<').append(prefix).append("DocumentOutline xml:lang=\"").append(XmlEscape.attribute(languageTag(language))).append("\">")
            write(items, 1)
            append("</").append(prefix).append("DocumentOutline>")
        }
    }
}

/** Draws all of [page] with its links and the places on it that have a name, both as fills that nobody sees. */
internal fun XpsPageScope.whole(page: KitePage, links: List<XpsPageLink>, names: Map<String, KiteRectangle>) {
    page(page)
    for ((name, at) in names) path(XpsBuilder.boxOf(at), XpsBuilder.CLEAR, name = name)
    for (link in links) link(link.target) { path(XpsBuilder.boxOf(link.rect), XpsBuilder.CLEAR) }
}
