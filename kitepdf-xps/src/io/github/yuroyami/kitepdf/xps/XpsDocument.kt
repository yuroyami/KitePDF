@file:OptIn(KiteRawApi::class)

package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteMetadata
import io.github.yuroyami.kitepdf.core.KiteOutlineItem
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureException
import io.github.yuroyami.kitepdf.core.KiteSignatureStatus
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteReadingItem
import io.github.yuroyami.kitepdf.core.KiteWatchedSource
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.RgbColor

/**
 * An XPS or OpenXPS package opened as fixed pages in document-sequence order.
 *
 * The package, sequence, documents and pages follow ECMA-388 §§9, 10. Both
 * Microsoft's 2005 XPS namespace and OpenXPS use this handler. XPS coordinates
 * are 1/96 inch; [XpsPage] exposes points (1/72 inch), as [KitePage] requires.
 *
 * Paths, glyph runs, embedded TrueType/OpenType fonts, image brushes and
 * resource dictionaries render through the same canvas as the other formats.
 * Unsupported or damaged drawing elements are skipped independently, and a
 * missing page stays in its original position as a placeholder. See this
 * module's documentation for the rendering limits; this is not a validator.
 *
 * ```kotlin
 * val document = XpsDocument.open(bytes)
 * document.pages.first().renderTo(canvas)
 * ```
 */
public class XpsDocument private constructor(
    override val pages: List<XpsPage>,
    private val packageData: XpsPackage,
    internal val sequencePart: String,
    private val links: XpsLinkIndex,
    private val documentParts: List<String>,
    private val sequenceLanguage: String?,
) : KiteDocument {
    override val pageCount: Int get() = pages.size

    /** The archive, for an editor. */
    internal val zip: ZipReader get() = packageData.zip

    /** Whether the end of the file is missing. The document then has the pages whose parts are in the file (#1438). */
    override val isCutOff: Boolean get() = zip.isCutOff

    /** The package as its parts and relationships, which only the properties, the outline and the signature need. */
    private val files: XpsFiles by lazy { XpsFiles(packageData.zip) }

    /** The core properties of the package (ECMA-376 part 2, 11): the title, the authors and the language. [properties] has all of them. */
    override val metadata: KiteMetadata by lazy {
        val said = properties
        KiteMetadata(title = said.title, authors = said.authors.toList(), language = said.language ?: sequenceLanguage)
    }

    /** All the core properties that the document sets. A change of them stays here: [edit] is for the file. */
    public val properties: XpsMetadata by lazy {
        runCatching { XpsEditor.corePart(files)?.let { files.xml(it) }?.let { XpsMetadata.read(it) } }.getOrNull() ?: XpsMetadata()
    }

    init { links.headings = { headings } }

    /** The outline that the structure of each fixed document holds (ECMA-388, 9.1.11). */
    override val outline: List<KiteOutlineItem> by lazy {
        outlineEntries.flatMap { (part, entries) ->
            outlineTree(entries.map { Triple(it.attrs["outlinelevel"], it.attrs["description"].orEmpty(), it.attrs["outlinetarget"].orEmpty()) }) { title, uri, children ->
                val link = links.link(part, uri, KiteRectangle(0.0, 0.0, 0.0, 0.0))
                KiteOutlineItem(title, (link?.target as? KiteBookmark.Page)?.pageIndex, children, link?.target) { link?.targetY }
            }
        }
    }

    /** The structure part of each fixed document that has one, with the entries of its outline in order. */
    private val outlineEntries: List<Pair<String, List<KiteXmlNode.Element>>> by lazy {
        documentParts.mapNotNull { document ->
            val part = packageData.related(document, XpsNames.STRUCTURE) ?: return@mapNotNull null
            val root = packageData.xml(part)?.elements()?.firstOrNull { it.tag == "documentstructure.outline" }?.elements()?.firstOrNull { it.tag == "documentoutline" }
            part to root?.elements().orEmpty().filter { it.tag == "outlineentry" }
        }
    }

    /**
     * The outline entries that lead to an element, by page. XPS has no other word for a heading, so
     * an element with the words of its entry is one (#1390).
     */
    private val headings: Map<Int, List<XpsHeading>> by lazy {
        val out = HashMap<Int, ArrayList<XpsHeading>>()
        for ((part, entries) in outlineEntries) for (entry in entries) {
            val uri = entry.attrs["outlinetarget"].orEmpty()
            val name = uri.substringAfter('#', "").trim().ifEmpty { continue }
            val page = (links.link(part, uri, KiteRectangle(0.0, 0.0, 0.0, 0.0))?.target as? KiteBookmark.Page)?.pageIndex ?: continue
            val words = XpsReadingOrder.squeezed(entry.attrs["description"].orEmpty()).ifEmpty { continue }
            out.getOrPut(page) { ArrayList() } += XpsHeading(words, (entry.attrs["outlinelevel"]?.trim()?.toIntOrNull() ?: 1).coerceIn(1, 6), name)
        }
        out
    }

    /** Which of the two forms the package has. */
    public val flavor: XpsFlavor by lazy { XpsEditor.flavorOf(files.xml(sequencePart)?.root?.namespace) }

    /** Whether the package has a digital signature. [signatures] has them to check, and an [edit] leaves them out. */
    public val isSigned: Boolean by lazy { XpsEditor.isSigned(files) }

    /** The digital signatures (ECMA-388, 17.2), in the order of the package. [XpsSignature.validate] checks one, and [XpsSigner] adds one. */
    public val signatures: List<XpsSignature> by lazy {
        val origins = files.relations("").filter { it.type == OpcNames.REL_ORIGIN }.mapNotNull { it.target }
        origins.flatMap { origin -> files.relations(origin).filter { it.type == OpcNames.REL_SIGNATURE }.mapNotNull { it.target }.map { origin to it } }
            .distinctBy { it.second.asciiLowercase() }
            .map { (origin, part) ->
                val read = runCatching {
                    val bytes = packageData.read(part) ?: throw XmlSignatureException(KiteSignatureStatus.Malformed, "the package names the signature $part and does not have it")
                    OpcSignature(part, parseXml(bytes, part))
                }.onFailure { if (it !is XmlSignatureException) throw it }
                val request = read.getOrNull()?.xml?.id?.let { id -> signatureRequests.firstOrNull { it.id == id } }
                // The same reading as the pages get, so that what is checked is what is shown.
                XpsSignature(part, read, sequencePart, { OpcParts(packageData.zip.names.toList() + packageData.zip.repeatedNames, packageData::read) }, request, XpsEditor.corePart(files), origin)
            }
    }

    /**
     * The places where the document asks for a signature (ECMA-388, 17.2.2). One is answered when a
     * signature has it as its [XpsSignature.request].
     */
    public val signatureRequests: List<XpsSignatureRequest> by lazy {
        val indices = HashMap<String, Int>()
        pages.forEachIndexed { i, page -> indices.getOrPut(page.part.asciiLowercase()) { i } }
        requestParts(files, documentParts).flatMap { part ->
            files.xml(part)?.let { xml -> XpsSignatureRequest.read(xml, part) { indices[it.asciiLowercase()] } }.orEmpty()
        }
    }

    /**
     * An editor that starts with this document, which stays as it is.
     *
     * @param options how the pages of other documents and the canvases that go in are written.
     */
    public fun edit(options: XpsDrawingOptions = XpsDrawingOptions()): XpsEditor = XpsEditor(packageData.zip, sequencePart, options)

    public companion object {
        /** The parts with the signature requests of [documents]. */
        internal fun requestParts(files: XpsFiles, documents: List<String>): List<String> = documents.flatMap { document ->
            files.relations(document).filter { it.type.endsWith("/" + XpsSignaturePolicy.SIGNATURE_DEFINITIONS) }.mapNotNull { it.target }
        }

        /**
         * Reads the OPC package and its page references (ECMA-388 §§9.1.2-4).
         * Page markup and fonts are decoded lazily when needed.
         *
         * @throws KiteFormatException when no fixed document sequence or page
         * references can be recovered from the package.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class)
        public fun open(bytes: ByteArray): XpsDocument = open(XpsPackage(bytes))

        /**
         * [open] from a [KiteByteSource], holding only the package's directory and the parts that
         * the pages read: each page's markup, font and image is read from [source] when it is drawn
         * (#906). The caller keeps [source] open while it uses the document, and closes it after.
         *
         * @throws KiteFormatException as [open] does.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class)
        public fun open(source: KiteByteSource): XpsDocument = open(ZipReader(KiteWatchedSource(source)))

        /**
         * [open] a package whose archive [zip] has listed already, so that a caller that looked into
         * the archive first does not list it again (#1057). What [zip] reads from stays open while the
         * document is used.
         *
         * @throws KiteFormatException as [open] does.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class)
        public fun open(zip: ZipReader): XpsDocument = open(XpsPackage(zip, watched = zip.watched))

        /** [open] from a [KiteByteSource], but null instead of an exception for an unreadable package. */
        public fun openOrNull(source: KiteByteSource): XpsDocument? = try {
            open(source)
        } catch (_: Exception) {
            null
        }

        private fun open(packageData: XpsPackage): XpsDocument {
            val sequencePart = packageData.sequencePart()
                ?: throw KiteFormatException("xps: no fixed document sequence")
            val sequence = packageData.xml(sequencePart)
                ?: throw KiteFormatException("xps: unreadable fixed document sequence")
            val pages = ArrayList<XpsPage>()
            val links = XpsLinkIndex()
            val documents = ArrayList<String>()
            for (reference in sequence.elements().filter { it.tag == "documentreference" }) {
                val docPart = resolvePart(sequencePart, reference.attrs["source"].orEmpty()) ?: continue
                val document = packageData.xml(docPart)
                if (document?.tag != "fixeddocument") {
                    kiteWarn { "xps: unreadable fixed document '$docPart'" }
                    continue
                }
                documents.add(docPart)
                for (page in document.elements().filter { it.tag == "pagecontent" }) {
                    val part = resolvePart(docPart, page.attrs["source"].orEmpty()) ?: continue
                    // The names that links can point at on this page.
                    val targets = page.elements().filter { it.tag == "pagecontent.linktargets" }
                        .flatMap { it.elements() }.filter { it.tag == "linktarget" }.mapNotNull { it.attrs["name"] }
                    links.addPage(docPart, part, pages.size, targets)
                    pages.add(XpsPage(packageData, part, page.number("width", 816.0), page.number("height", 1056.0), links))
                }
            }
            if (pages.isEmpty()) throw KiteFormatException("xps: no page references")
            links.pages = pages
            return XpsDocument(pages, packageData, sequencePart, links, documents, sequence.attrs["lang"])
        }

        /** [open], but null instead of an exception for an unreadable package. */
        public fun openOrNull(bytes: ByteArray): XpsDocument? = try {
            open(bytes)
        } catch (_: Exception) {
            null
        }

        /**
         * Recognizes an OPC fixed document sequence without loading any pages.
         * A ZIP signature or a filename alone is insufficient (ECMA-388 §9).
         */
        public fun isXps(bytes: ByteArray): Boolean = runCatching {
            XpsPackage(bytes).sequencePart() != null
        }.getOrDefault(false)
    }
}

/** A fixed page, with display coordinates in points (ECMA-388 §10.3). */
public class XpsPage internal constructor(
    private val packageData: XpsPackage,
    internal val part: String,
    private val fallbackWidth: Double,
    private val fallbackHeight: Double,
    private val linkIndex: XpsLinkIndex = XpsLinkIndex(),
) : KitePage {
    /**
     * The size from the start tag of the page, read from the first bytes of its part only, so a
     * layout that measures many pages does not parse each one (#385). The full parse stands in
     * when those bytes hold no whole tag, and the PageContent size when the page has none.
     */
    private val size: Pair<Double, Double> by packageData.lazily {
        val root = (packageData.rootTag(part) ?: packageData.page(part))?.takeIf { it.tag == "fixedpage" }
        (root?.number("width", fallbackWidth) ?: fallbackWidth) to (root?.number("height", fallbackHeight) ?: fallbackHeight)
    }
    private val width: Double get() = size.first.positive()
    private val height: Double get() = size.second.positive()
    override val displayWidth: Double get() = width * POINTS_PER_UNIT
    override val displayHeight: Double get() = height * POINTS_PER_UNIT
    override fun displayToDeviceBase(): KiteMatrix = KiteMatrix.IDENTITY

    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix): Unit = render(canvas, deviceCtm, null)

    /** [renderTo] that stops before the next element once [cancellation] reads true (#370). */
    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation): Unit =
        render(canvas, deviceCtm, cancellation)

    private fun render(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation?) {
        canvas.beginPage(displayWidth, displayHeight, deviceCtm)
        try {
            val page = packageData.page(part)
            if (page == null) {
                val sheet = KitePath.Builder().apply { rectangle(0.0, 0.0, displayWidth, displayHeight) }.build()
                canvas.fillPath(sheet, deviceCtm, RgbColor(0.9, 0.9, 0.9), false)
            } else {
                val ctm = deviceCtm.concat(KiteMatrix.scaling(POINTS_PER_UNIT, POINTS_PER_UNIT))
                val clip = KitePath.Builder().apply { rectangle(0.0, 0.0, width, height) }.build()
                canvas.pushClip(clip, ctm, false)
                try {
                    // An image decode reads the cancellation too, so one large image cannot hold the render (#905).
                    io.github.yuroyami.kitepdf.core.runCancellableDecodes(cancellation) {
                        XpsRenderer(packageData, part, cancellation).render(page, canvas, ctm)
                    }
                } finally { canvas.popClip() }
            }
        } finally { canvas.endPage() }
    }

    /** Built once, on first use: a selection drag asks for it at the rate of pointer events (#380). */
    private val text: KiteStructuredText by packageData.lazily {
        packageData.page(part)?.let {
            XpsRenderer(packageData, part).text(it, KiteMatrix.scaling(POINTS_PER_UNIT, POINTS_PER_UNIT))
        } ?: KiteStructuredText(emptyList())
    }

    override fun textContent(): KiteStructuredText = text

    /**
     * The content in the order of the page's `StoryFragments` part, with the paragraphs, list items, table
     * cells and figures that it names, then what the part leaves out in the order of the markup. A page
     * without the part goes by its markup (ECMA-388, 16.4.1, #1390).
     */
    override fun readingOrder(): List<KiteReadingItem> = reading

    private val reading: List<KiteReadingItem> by lazy {
        val page = packageData.page(part) ?: return@lazy emptyList()
        val pass = XpsRenderer(packageData, part).reading(page, KiteMatrix.scaling(POINTS_PER_UNIT, POINTS_PER_UNIT))
        val story = packageData.related(part, XpsNames.FRAGMENTS)?.let { XpsReadingOrder.story(packageData.xml(it)) }
        XpsReadingOrder(pass, linkIndex.headingsOf(this)).items(story.orEmpty())
    }

    /** Built once, on first use: the page's links and the boxes of its named elements (#433). */
    private val linkPass: XpsLinkPass by packageData.lazily {
        packageData.page(part)?.let {
            XpsRenderer(packageData, part).links(it, KiteMatrix.scaling(POINTS_PER_UNIT, POINTS_PER_UNIT))
        } ?: XpsLinkPass()
    }

    /**
     * Each element with a `FixedPage.NavigateUri`, over the box of what it draws. A link with a
     * scheme leaves the document. A relative one leads to a page, or to the element whose `Name`
     * it gives, and brings that element to the top of the view (#433).
     */
    override val hyperlinks: List<KiteLink> by packageData.lazily {
        linkPass.links.mapNotNull { (uri, rect) -> linkIndex.link(part, uri, rect) }
    }

    /** Where the element named [name] is drawn on this page, in display space, or null. */
    internal fun namedBox(name: String): KiteRectangle? = linkPass.names[name]

    private fun Double.positive(): Double = if (isFinite() && this > 0) this else 1.0

    private companion object { const val POINTS_PER_UNIT = 72.0 / 96.0 }
}

internal fun io.github.yuroyami.kitepdf.core.xml.KiteXmlNode.Element.number(name: String, fallback: Double): Double =
    attrs[name]?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: fallback
