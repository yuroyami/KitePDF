package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PageLayout
import io.github.yuroyami.kitepdf.PageMode
import io.github.yuroyami.kitepdf.PageLabelRange
import io.github.yuroyami.kitepdf.PageLabelTree
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.PdfPermissions.Companion.toP
import io.github.yuroyami.kitepdf.PdfViewerPreferences
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteDocumentPlan
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KitePaperSize
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.write

/**
 * Creates a brand-new PDF from scratch, the full (non-incremental) write path.
 *
 * ```
 * val bytes = PdfBuilder()
 *     .setInfo(title = "Demo", author = "KitePDF")
 *     .page { text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "Hello, world!") }
 *     .build()
 * ```
 *
 * Builds the object graph (catalog → page tree → pages, each with an inlined
 * `/Resources` and a content stream), then serializes a complete file: header,
 * objects, a classic xref table, and a trailer. Page content is drawn with
 * [ContentStreamBuilder]; text uses a standard 14 font, or an [EmbeddedFont] that the
 * builder embeds, subset or whole. A page can also be a page of any document that
 * KitePDF opens ([addPage]), or what an app draws on a canvas ([drawnPage]).
 *
 * Content streams are FlateDecode-compressed by default (see [build]).
 */
public class PdfBuilder private constructor(private val sink: KiteByteSink?) {

    public constructor() : this(null)

    /**
     * A page as it was added. One with [drawn] is a drawing and has resources of its own. The sizes are
     * points, and [unit] says how many of them one unit of the page in the file is. [source] is what drew a
     * page with parts of the structure or with [annotations], and [resourceNames] the resources it uses.
     */
    private class PageSpec(
        val width: Double, val height: Double, var content: ByteArray?, val hasTransparency: Boolean, val drawn: PdfDictionary? = null, val fit: Fit? = null,
        val resourceNames: Set<String> = emptySet(), val source: ContentStreamBuilder? = null, val annotations: List<Pair<PdfNewAnnotation, PdfAnnotationInfo>> = emptyList(),
    ) {
        val unit: Int = userUnitOf(width, height)

        /** The number of the content once it is in the file. */
        var contentNumber: Long? = null
    }

    /** A link of page [page], in points, whose entries are known once every page has its number. */
    private class LinkSpec(val page: Int, val rect: KiteRectangle, val entries: () -> Target?)

    /** Where a link leads: to an address, or to the height [top] in points on a page of this document. */
    private class Target(val uri: String?, val page: Int = -1, val top: Double? = null)

    private val pages = ArrayList<PageSpec>()
    private val fontResourceNames = LinkedHashMap<StandardFont, String>()
    private val embeddedFontNames = LinkedHashMap<EmbeddedFont, String>()
    private val embeddedUsage = LinkedHashMap<EmbeddedFont, EmbeddedFontUsage>()
    private val imageResourceNames = LinkedHashMap<PdfImage, String>()
    private val alphaResourceNames = LinkedHashMap<Pair<Double, Double>, String>()
    private val infoEntries = LinkedHashMap<String, PdfObject>()

    /* The drawings number their objects from 3 on, after the catalog and the page tree. */
    private var nextDrawingObject = 3L
    private val drawingObjects = LinkedHashMap<Long, PdfObject>()
    private val pool = DrawingPool({ nextDrawingObject++ }) { number, value -> if (sink == null) drawingObjects[number] = value else file().write(number, value) }
    private val drawings = PlacedDrawings(pool)
    private val drawingNames: NamedDrawings = NamedDrawings(drawings) { "Fm${drawingCount++ + 1}" }
    private var drawingCount = 0

    private val links = ArrayList<LinkSpec>()
    private val catalogEntries = LinkedHashMap<String, PdfObject>()

    private var writer: PdfFileWriter? = null

    /** The file under construction, for [write]. */
    private fun file(): PdfFileWriter = writer ?: PdfFileWriter(sink!!, encryptSpec).also { writer = it }

    private var encryptSpec: EncryptSpec? = null

    /**
     * Encrypt the document with the V5/AES-256 (R6, PDF 2.0) Standard Security
     * Handler. Every string and stream is encrypted; the file opens with either
     * password. [permissions] maps to the advisory `/P` flags. [random] feeds
     * the file key, salts and per-object IVs and must be backed by the caller's
     * platform CSPRNG. It is deliberately required: Kotlin's `Random.Default`
     * makes no cryptographic guarantee. A seeded random is appropriate only for
     * reproducible test fixtures. Only AES-256 is offered on the create path:
     * there is no reason to mint new documents with weaker legacy schemes.
     */
    public fun encrypt(
        userPassword: String,
        ownerPassword: String = userPassword,
        permissions: io.github.yuroyami.kitepdf.PdfPermissions = io.github.yuroyami.kitepdf.PdfPermissions.allowAll,
        encryptMetadata: Boolean = true,
        random: kotlin.random.Random,
    ): PdfBuilder {
        check(writer == null) { "encrypt() comes before the first page, because the pages are in the file already" }
        encryptSpec = EncryptSpec(
            userPassword.encodeToByteArray(),
            ownerPassword.encodeToByteArray(),
            permissionsToP(permissions),
            encryptMetadata,
            random,
        )
        return this
    }

    /**
     * `/P` from the typed permissions: bits 1-2 clear, bits 7-8 and 13-32 set
     * (reserved, "shall be 1"), permission bits from the flags (Table 22).
     */
    private fun permissionsToP(p: io.github.yuroyami.kitepdf.PdfPermissions): Int = p.toP()

    /** Map a font to its `/Resources` name, assigning F1, F2, … on first use. */
    private fun resolveFont(font: StandardFont): String =
        fontResourceNames.getOrPut(font) { "F${fontResourceNames.size + 1}" }

    /**
     * Map an embedded font to its `/Resources` name (CF1, CF2, …) and a usage
     * sink, registering both on first use. CF-prefixed so it can't collide with
     * the standard-14 F-names.
     */
    private fun resolveEmbedded(font: EmbeddedFont): EmbeddedBinding {
        val name = embeddedFontNames.getOrPut(font) { "CF${embeddedFontNames.size + 1}" }
        val usage = embeddedUsage.getOrPut(font) { EmbeddedFontUsage() }
        return EmbeddedBinding(name, font, usage)
    }

    /** Map a fill and stroke opacity to its `/ExtGState` name, assigning GS1, GS2, … on first use. */
    private fun resolveAlpha(fill: Double, stroke: Double): String =
        alphaResourceNames.getOrPut(fill to stroke) { "GS${alphaResourceNames.size + 1}" }

    /** Map an image to its `/Resources` name, assigning Im1, Im2, … on first use. */
    private fun resolveImage(image: PdfImage): String =
        imageResourceNames.getOrPut(image) { "Im${imageResourceNames.size + 1}" }

    /**
     * Append a page sized [width]×[height] points (default US Letter), drawn by
     * [block]. The block runs immediately, so fonts it uses are registered
     * before [build].
     */
    public fun page(
        width: Double = 612.0,
        height: Double = 792.0,
        block: ContentStreamBuilder.() -> Unit,
    ): PdfBuilder {
        val csb = newPageContent()
        csb.block()
        return addPage(width, height, csb)
    }

    /**
     * A fresh [ContentStreamBuilder] wired to this builder's font/image
     * resources. Pair with [addPage] when page drawing must be driven
     * imperatively, e.g. from a `suspend` layout routine that [page]'s
     * synchronous block can't host. Fonts/images used here are registered when
     * [addPage] commits the builder.
     */
    public fun newPageContent(): ContentStreamBuilder = ContentStreamBuilder(::resolveFont, ::resolveImage, ::resolveEmbedded, ::resolveAlpha, drawingNames)

    /**
     * Commit a page sized [width]×[height] points from [content] (obtained via
     * [newPageContent]). Pages appear in call order. The same content may make several pages, unless it
     * has [ContentStreamBuilder.tagged] parts: an element of the structure stands on one page (ISO
     * 32000-1, 14.7.4), so draw those anew for each page.
     */
    public fun addPage(width: Double = 612.0, height: Double = 792.0, content: ContentStreamBuilder): PdfBuilder {
        require(!content.committed || content.structure.isEmpty() && content.sequences == 0) { "Tagged content makes one page, so draw it anew for the next one" }
        val joined = content.annotations.isNotEmpty() || content.structure.isNotEmpty() || content.sequences > 0
        check(sink == null || !joined) { "a document that is written page by page takes no annotations and no tags. Use build() for it" }
        content.committed = true
        val page = PageSpec(
            width, height, content.toByteArray(), content.hasTransparency,
            resourceNames = content.resourceNames.toSet(), source = content.takeIf { joined }, annotations = content.annotations.toList(),
        )
        require(page.unit == 1 || !joined) { "a page of more than ${MOST_UNITS.toInt()} points takes no annotations and no tags" }
        add(page)
        return this
    }

    private fun add(page: PageSpec) {
        pages += page
        pool.pageDone()
        if (sink != null) writeContent(page, compress = true) { nextDrawingObject++ }
    }

    private fun writeContent(page: PageSpec, compress: Boolean, allocate: () -> Long): Pair<Long, PdfObject> {
        var body = page.content!!
        // The drawing is in points, and a page with larger units shrinks it to them.
        if (page.unit > 1) body = "${(1.0 / page.unit).precise()} 0 0 ${(1.0 / page.unit).precise()} 0 0 cm\n".encodeToByteArray() + body
        val number = allocate()
        val stream = if (compress) PdfStreams.flate(body) else PdfStreams.raw(body)
        if (sink != null) {
            file().write(number, stream)
            page.contentNumber = number
            page.content = null
        }
        return number to stream
    }

    /* ─── Pages of other formats, and drawings ───────────────────────────── */

    /** How the pages and drawings added after this call go into the file. */
    public fun drawingOptions(options: PdfDrawingOptions): PdfBuilder = apply { pool.options = options }

    /**
     * Appends [page], a page of any document that KitePDF opens: an EPUB, an XPS file, a comic, an SVG
     * image or another PDF. Its text stays text, its shapes stay shapes and its images stay the images
     * they are. Several documents can go into one PDF.
     *
     * The page keeps its own size. With a [width] and a [height] in points it is made as large as it
     * goes without stretching and stands in the middle, and with one of them the other follows.
     *
     * Its links to addresses come along. A link to a place inside its own document needs [pageOf], which
     * says what page of this PDF, counted from 0, the link leads to, or null when that place is not in it.
     * It is asked when the PDF is built, so it can count pages that are added later. For a whole book:
     *
     * ```kotlin
     * for (page in book.pages) pdf.addPage(page) { link ->
     *     val target = link.target ?: link.href?.let(book::bookmarkOf)
     *     target?.let { book.pageIndexOf(book.locate(it)) }
     * }
     * ```
     *
     * A page of a PDF comes as it looks: its forms and notes are part of the picture. [PdfEditor.graftPage]
     * copies such a page with all that it has.
     */
    public fun addPage(page: KitePage, width: Double? = null, height: Double? = null, pageOf: ((link: KiteLink) -> Int?)? = null): PdfBuilder {
        PdfCanvas.requireSize(page.displayWidth, page.displayHeight)
        val ownWidth = page.displayWidth * page.pointsPerUnit
        val ownHeight = page.displayHeight * page.pointsPerUnit
        val w = width ?: if (height == null) ownWidth else height * ownWidth / ownHeight
        val h = height ?: if (width == null) ownHeight else width * ownHeight / ownWidth
        PdfCanvas.requireSize(w, h)
        val found = page.hyperlinks
        val fit = place(page, w, h, ofPdf = page is PdfPage)
        val index = pages.lastIndex
        for (link in found) {
            val uri = link.uri
            if (uri != null) links += LinkSpec(index, fit.rectangle(link.rect)) { Target(uri) }
            else if (pageOf != null) links += LinkSpec(index, fit.rectangle(link.rect)) { pageOf(link)?.let { to -> Target(null, to, topOn(to, link.targetY)) } }
        }
        return this
    }

    /** Draws [page] on a new page of [width] by [height] points, and says where it stands there. */
    private fun place(page: KitePage, width: Double, height: Double, ofPdf: Boolean): Fit {
        val fit = Fit.into(page.displayWidth, page.displayHeight, width, height)
        addDrawn(drawings.canvasOf(page, fit.scale), width, height, fit, ofPdf)
        return fit
    }

    /** The height in points of [y], which runs down a page of another document, on the page [to] that it became. */
    private fun topOn(to: Int, y: Double?): Double? {
        val page = pages.getOrNull(to) ?: return null
        return y?.let { page.fit?.top(it) } ?: page.height
    }

    /**
     * Appends the pages of [document], a document of any format, as [addPage] does, with the links
     * between them and the outline, which goes after the entries that [outline] set. A PDF brings its page
     * labels too, unless [pageLabels] sets some.
     *
     * The title, the authors, the language and the reading direction go along where nothing is set yet.
     *
     * ```kotlin
     * PdfBuilder().addDocument(book).addDocument(comic, pages = listOf(0, 1)).build()
     * ```
     *
     * @param pages the indices of the pages to take, in order, or null for all of them. A link to a page
     *   that is not among them is left out.
     * @param sizeOf the size that a page gets. What it draws is made as large as it goes without
     *   stretching, and stands in the middle. Null keeps the size of each page.
     */
    public fun addDocument(document: KiteDocument, pages: List<Int>? = null, sizeOf: ((KitePage) -> KitePaperSize)? = null): PdfBuilder =
        addDocument(KiteDocumentPlan(document, pages), sizeOf)

    /** [addDocument] with the pages of a [plan], for a caller that follows the work and takes the failures. */
    @KiteRawApi
    public fun addDocument(plan: KiteDocumentPlan, sizeOf: ((KitePage) -> KitePaperSize)? = null): PdfBuilder {
        val source = plan.document
        val first = pages.size
        for (at in 0 until plan.size) {
            plan.take(at) { page ->
                val size = plan.sizeAt(at, sizeOf)
                val found = plan.links(at)
                val fit = place(page, size.width, size.height, ofPdf = source is PdfDocument)
                for (link in found) {
                    val place = link.place
                    links += LinkSpec(first + at, fit.rectangle(link.rect)) {
                        if (place == null) Target(link.uri) else Target(null, first + place.position, topOn(first + place.position, place.top))
                    }
                }
            } ?: plan.sizeAt(at, sizeOf).let { add(PageSpec(it.width, it.height, ByteArray(0), false)) }
        }
        fun items(from: List<KiteDocumentPlan.Entry>): List<PdfOutlineItem> = from.map { entry ->
            val to = entry.place?.let { first + it.position }
            PdfOutlineItem(entry.title, to, to?.let { topOn(it, entry.place?.top) }, children = items(entry.children), open = false)
        }
        outlineItems = outlineItems + items(plan.outline)
        labelLike((source as? PdfDocument)?.pageLabels ?: PageLabelTree.EMPTY, plan.indices, first)
        val said = source.metadata
        if ("Title" !in infoEntries) said.title?.let { setInfo(title = it) }
        if ("Author" !in infoEntries && said.authors.isNotEmpty()) setInfo(author = said.authors.joinToString(", "))
        if ("Lang" !in catalogEntries) said.language?.trim()?.takeIf(::isLanguageTag)?.let(::language)
        if (said.rightToLeft && "ViewerPreferences" !in catalogEntries) viewerPreferences(PdfViewerPreferences(direction = PdfViewerPreferences.ReadingDirection.RightToLeft))
        return this
    }

    /** Labels the pages from [first] on as [tree] labels the pages [taken] in their own document. */
    private fun labelLike(tree: PageLabelTree, taken: List<Int>, first: Int) {
        if (tree.isEmpty) {
            if (sourceLabels.isNotEmpty()) sourceLabels += PdfPageLabel(first, start = first + 1)
            return
        }
        if (first > 0 && sourceLabels.isEmpty()) sourceLabels += PdfPageLabel(0)
        var before: PageLabelRange? = null
        var number = 0
        taken.forEachIndexed { at, index ->
            val range = tree.rangeOf(index) ?: PageLabelRange(0, PageLabelRange.NumberStyle.Decimal, "", 1)
            val own = range.start + index - range.firstPageIndex
            val last = before
            if (last == null || last.style != range.style || last.prefix != range.prefix || (range.style != null && own != number + 1)) {
                sourceLabels += PdfPageLabel(first + at, range.style?.let { PdfPageLabel.Style.valueOf(it.name) }, range.prefix, own.coerceAtLeast(1))
            }
            before = range
            number = own
        }
    }

    /**
     * Appends a page of [width] by [height] points that [draw] draws with the calls of a [KiteCanvas].
     * The origin is the top left corner and y runs down, and the matrix that [draw] gets says so.
     *
     * ```kotlin
     * builder.drawnPage(400.0, 300.0) { canvas, ctm ->
     *     canvas.fillPath(circle, ctm, RgbColor(0.8, 0.1, 0.1), evenOdd = false)
     * }
     * ```
     */
    public fun drawnPage(width: Double, height: Double, draw: (canvas: KiteCanvas, ctm: KiteMatrix) -> Unit): PdfBuilder {
        PdfCanvas.requireSize(width, height)
        return addPage(drawings.canvas(width, height, draw))
    }

    /** A canvas of [width] by [height] points to draw a page on, for [addPage]. */
    public fun newPageCanvas(width: Double, height: Double): PdfCanvas = PdfCanvas.of(width, height, pool.options)

    /** Appends the page that was drawn on [canvas]. What is drawn on it later does not show. */
    public fun addPage(canvas: PdfCanvas): PdfBuilder =
        addDrawn(canvas, canvas.width, canvas.height, Fit(1.0, 0.0, 0.0, canvas.height), ofPdf = false)

    private fun addDrawn(canvas: PdfCanvas, width: Double, height: Double, fit: Fit, ofPdf: Boolean): PdfBuilder {
        val page = drawings.page(canvas, fit, ofPdf)
        add(PageSpec(width, height, page.content, page.hasTransparency, page.resources, fit))
        return this
    }

    /* ─── Links ──────────────────────────────────────────────────────────── */

    /** How many pages there are so far. The next page gets this index. */
    public val pageCount: Int get() = pages.size

    /**
     * Makes [rect] of the page at index [page], the last one so far by default, a link to the address
     * [uri]. The rectangle is in points from the lower left corner of the page.
     */
    public fun link(rect: KiteRectangle, uri: String, page: Int = pageCount - 1): PdfBuilder {
        require(uri.isNotBlank()) { "a link needs an address" }
        return link(rect, page) { Target(uri) }
    }

    /**
     * Makes [rect] of the page at index [page], the last one so far by default, a link to the page at
     * index [toPage], which can be added later. [top] is the height on that page, from its lower edge,
     * that comes to the top of the window. Without it the whole page shows.
     */
    public fun link(rect: KiteRectangle, toPage: Int, top: Double? = null, page: Int = pageCount - 1): PdfBuilder {
        require(toPage >= 0) { "pages are counted from 0, got $toPage" }
        return link(rect, page) { Target(null, toPage, top) }
    }

    private fun link(rect: KiteRectangle, page: Int, target: () -> Target): PdfBuilder {
        require(page in pages.indices) { "there is no page $page to put a link on: there are ${pages.size}" }
        require((rect.left + rect.right + rect.top + rect.bottom).isFinite()) { "a link needs a rectangle of numbers, got $rect" }
        links += LinkSpec(page, rect, target)
        return this
    }

    /* ─── How a reader opens the document ────────────────────────────────── */

    /** The language of the document as a tag such as `en-GB` (`/Lang`, ISO 32000-1, 14.9.2), which a reader that speaks goes by. */
    public fun language(tag: String): PdfBuilder {
        require(isLanguageTag(tag)) {
            "a language tag is like \"en\" or \"pt-BR\", got \"$tag\""
        }
        catalogEntries["Lang"] = PdfString(tag.encodeToByteArray())
        return this
    }

    /**
     * How a reader shows and prints the document (`/ViewerPreferences`). For a book or a comic that is
     * read from right to left:
     *
     * ```kotlin
     * builder.viewerPreferences(PdfViewerPreferences(direction = PdfViewerPreferences.ReadingDirection.RightToLeft))
     * ```
     */
    public fun viewerPreferences(preferences: PdfViewerPreferences): PdfBuilder {
        val dict = viewerPreferencesOf(preferences)
        if (dict.isEmpty()) catalogEntries.remove("ViewerPreferences") else catalogEntries["ViewerPreferences"] = dict
        return this
    }

    /** How the pages stand when the document opens (`/PageLayout`), such as two of them side by side. */
    public fun pageLayout(layout: PageLayout): PdfBuilder {
        require(layout != PageLayout.Other) { "PageLayout.Other is not a layout that a PDF can name" }
        catalogEntries["PageLayout"] = PdfName(layout.name)
        return this
    }

    /** What a reader shows beside the pages when the document opens (`/PageMode`), such as the outline. */
    public fun pageMode(mode: PageMode): PdfBuilder {
        require(mode != PageMode.Other) { "PageMode.Other is not a mode that a PDF can name" }
        catalogEntries["PageMode"] = PdfName(mode.name)
        return this
    }

    /** Set document metadata (`/Info`). Only non-null fields are written. */
    public fun setInfo(
        title: String? = null,
        author: String? = null,
        subject: String? = null,
        keywords: String? = null,
        creator: String? = null,
        producer: String? = null,
    ): PdfBuilder {
        fun put(key: String, value: String?) {
            if (value != null) infoEntries[key] = PdfString(PdfText.encodeTextString(value))
        }
        put("Title", title)
        put("Author", author)
        put("Subject", subject)
        put("Keywords", keywords)
        put("Creator", creator)
        put("Producer", producer)
        return this
    }

    /** Document parts the editor writes once the pages are built (#921). */
    private val parts = ArrayList<PdfEditor.() -> Unit>()

    private var outlineItems: List<PdfOutlineItem> = emptyList()
    private var labels: List<PdfPageLabel>? = null

    /** The labels that the documents of [addDocument] brought. */
    private var sourceLabels: List<PdfPageLabel> = emptyList()

    private fun later(part: PdfEditor.() -> Unit): PdfBuilder = apply {
        check(sink == null) { "a document that is written page by page takes no attachments and no XMP packet. Use build() for it, or add them with PdfEditor" }
        parts += part
    }

    /** Embeds an attachment, as [PdfEditor.setAttachment] does. */
    public fun attach(
        name: String,
        bytes: ByteArray,
        mimeType: String? = null,
        description: String? = null,
        relationship: String? = null,
    ): PdfBuilder = later { setAttachment(name, bytes, mimeType, description, relationship = relationship) }

    /**
     * Gives the document an outline, as [PdfEditor.setOutline] does; page indexes count the pages built.
     * The top of an item is in points, also on a page so large that its units are not.
     */
    public fun outline(items: List<PdfOutlineItem>): PdfBuilder = apply { outlineItems = items }

    /** Labels the pages, as [PdfEditor.setPageLabels] does. */
    public fun pageLabels(labels: List<PdfPageLabel>): PdfBuilder = apply { this.labels = labels }

    /** Sets the XMP metadata packet, as [PdfEditor.setXmpMetadata] does. */
    public fun xmpMetadata(xml: String): PdfBuilder = later { setXmpMetadata(xml) }

    /**
     * Serialize the document. When [compress] is true (default), each page's
     * content stream is FlateDecode-compressed.
     */
    public fun build(compress: Boolean = true): ByteArray {
        val out = ByteArrayBuilder(1024)
        buildPages(compress) { bytes, offset, length -> out.append(bytes, offset, length) }
        val built = out.toByteArray()
        if (!needsEditor) return built
        val structure = StructureWriter(pages.map { it.source })
        // The parts go in through the editor, which writes them as it writes them into any document.
        val spec = encryptSpec
        val doc = PdfDocument.open(built, password = spec?.userPassword ?: ByteArray(0))
        val editor = doc.edit(spec?.random)
        val annotations = pages.mapIndexed { i, page -> page.annotations.map { (annotation, info) -> editor.addAnnotation(doc.pages[i], annotation, info) } }
        structure.write(editor, doc.pages.map { it.reference!! }, annotations, showTitle = "Title" in infoEntries)
        for (part in parts) editor.part()
        return editor.saveRewritten()
    }

    /** Whether the document has what only an editor writes: [parts], and the annotations and the structure of its pages. */
    private val needsEditor: Boolean get() = parts.isNotEmpty() || pages.any { it.source != null }

    /** [build], with the file going to [sink]. The pages are in memory until then. [write] keeps none. */
    public fun buildTo(sink: KiteByteSink) {
        if (needsEditor) sink.write(build()) else buildPages(compress = true, sink)
    }

    private fun buildPages(compress: Boolean, to: KiteByteSink) {
        require(pages.isNotEmpty()) { "A PDF must have at least one page." }
        check(sink == null || to === sink) { "write() ends the document by itself" }
        pool.fonts.finish()

        val objects = PagesObjects(if (sink == null) null else file())
        var next = 1L
        fun alloc(): Long = next++

        val catalogNum = alloc()
        val pagesNum = alloc()
        next = nextDrawingObject
        for ((number, value) in drawingObjects) objects.add(number to value)

        // One font object per used standard font.
        val fontNum = LinkedHashMap<StandardFont, Long>()
        for (font in fontResourceNames.keys) {
            val n = alloc()
            fontNum[font] = n
            objects.add(
                n to PdfDictionary(
                    linkedMapOf(
                        "Type" to PdfName("Font"),
                        "Subtype" to PdfName("Type1"),
                        "BaseFont" to PdfName(font.baseFont),
                    ).withTextEncoding(font),
                ),
            )
        }

        // One Type0 font subtree per used embedded font; the returned number is
        // the top-level Type0 dict that the resources dict references.
        val embeddedTypeNum = LinkedHashMap<EmbeddedFont, Long>()
        for (font in embeddedFontNames.keys) {
            embeddedTypeNum[font] = FontEmbedder.embed(
                font,
                embeddedUsage.getValue(font),
                ::alloc,
            ) { n, obj -> objects.add(n to obj) }
        }

        // One image XObject per used image (plus a /SMask sub-image when the
        // image carries an alpha channel). Allocated before the resources dict
        // so it can reference them.
        val imageNum = LinkedHashMap<PdfImage, Long>()
        val profiles = ImageObjects.Profiles()
        for (image in imageResourceNames.keys) imageNum[image] = ImageObjects.write(image, profiles, ::alloc) { n, obj -> objects.add(n to obj) }

        // Every resource by its name, as references to the shared objects above. A page's own
        // dictionary holds the ones its content names (ISO 32000-1, 7.8.3), so the file grows with
        // the pages and not with their square (#1090).
        val fontDict = LinkedHashMap<String, PdfObject>()
        for ((font, resName) in fontResourceNames) {
            fontDict[resName] = PdfReference(fontNum.getValue(font), 0)
        }
        for ((font, resName) in embeddedFontNames) {
            fontDict[resName] = PdfReference(embeddedTypeNum.getValue(font), 0)
        }
        val xobjectDict = LinkedHashMap<String, PdfObject>()
        for ((image, resName) in imageResourceNames) {
            xobjectDict[resName] = PdfReference(imageNum.getValue(image), 0)
        }
        for ((form, resName) in drawingNames.names) xobjectDict[resName] = form
        val states = LinkedHashMap<String, PdfObject>()
        for ((alpha, resName) in alphaResourceNames) {
            states[resName] = alphaState(alpha.first, alpha.second)
        }
        // By the order of first use in the document, whatever order the set of a page has.
        val order = HashMap<String, Int>()
        for (dict in listOf(fontDict, xobjectDict, states)) for (name in dict.keys) order[name] = order.size
        fun resourcesOf(page: PageSpec): PdfDictionary {
            val names = page.resourceNames.filter { it in order }.sortedBy { order.getValue(it) }
            fun used(all: Map<String, PdfObject>): PdfDictionary {
                val entries = LinkedHashMap<String, PdfObject>()
                for (name in names) all[name]?.let { entries[name] = it }
                return PdfDictionary(entries)
            }
            val resources = linkedMapOf<String, PdfObject>("Font" to used(fontDict))
            used(xobjectDict).takeIf { it.map.isNotEmpty() }?.let { resources["XObject"] = it }
            used(states).takeIf { it.map.isNotEmpty() }?.let { resources["ExtGState"] = it }
            return PdfDictionary(resources)
        }

        val contentNums = LongArray(pages.size)
        val pageNums = LongArray(pages.size)
        for ((i, page) in pages.withIndex()) {
            contentNums[i] = page.contentNumber ?: writeContent(page, compress, ::alloc).also(objects::add).first
            pageNums[i] = alloc()
        }
        fun pageReference(index: Int): PdfReference {
            require(index in pages.indices) { "a link leads to page $index, and the document has ${pages.size}" }
            return PdfReference(pageNums[index], 0)
        }
        val annotations = HashMap<Int, ArrayList<PdfObject>>()
        for (link in links) {
            val target = link.entries() ?: continue
            val entries = target.uri?.let(::uriAction) ?: destination(pageReference(target.page), target.top?.let { it / pages[target.page].unit })
            val n = alloc()
            val unit = pages[link.page].unit
            val rect = if (unit == 1) link.rect else link.rect.let { KiteRectangle(it.left / unit, it.bottom / unit, it.right / unit, it.top / unit) }
            objects.add(n to linkAnnotation(rect, entries))
            annotations.getOrPut(link.page) { ArrayList() } += PdfReference(n, 0)
        }
        for ((i, page) in pages.withIndex()) {
            val dict = linkedMapOf(
                "Type" to PdfName("Page"),
                "Parent" to PdfReference(pagesNum, 0),
                "MediaBox" to PdfArray(
                    listOf(PdfReal(0.0), PdfReal(0.0), PdfReal(page.width / page.unit), PdfReal(page.height / page.unit)),
                ),
                "Resources" to (page.drawn ?: resourcesOf(page)),
                "Contents" to PdfReference(contentNums[i], 0),
            )
            // The space that the page blends in, which a reader would otherwise take from its printer or its screen (11.4.7).
            if (page.hasTransparency) dict["Group"] = PdfDictionary(linkedMapOf("S" to PdfName("Transparency"), "CS" to PdfName("DeviceRGB")))
            if (page.unit > 1) dict["UserUnit"] = PdfInt(page.unit.toLong())
            annotations[i]?.let { dict["Annots"] = PdfArray(it) }
            objects.add(pageNums[i] to PdfDictionary(dict))
        }

        objects.add(
            pagesNum to PdfDictionary(
                linkedMapOf(
                    "Type" to PdfName("Pages"),
                    "Kids" to PdfArray(pageNums.map { PdfReference(it, 0) }),
                    "Count" to PdfInt(pageNums.size.toLong()),
                ),
            ),
        )
        val catalog = LinkedHashMap(catalogEntries)
        if (outlineItems.isNotEmpty()) {
            catalog["Outlines"] = writeOutline(outlineItems.map(::inUnits), { PdfReference(alloc(), 0) }, ::pageReference) { at, value -> objects.add(at.objectNumber to value) }
        }
        (labels ?: sourceLabels).takeIf { it.isNotEmpty() }?.let { labels ->
            val n = alloc()
            objects.add(n to pageLabelsOf(labels))
            catalog["PageLabels"] = PdfReference(n, 0)
        }
        objects.add(
            catalogNum to PdfDictionary(
                linkedMapOf<String, PdfObject>(
                    "Type" to PdfName("Catalog"),
                    "Pages" to PdfReference(pagesNum, 0),
                ).apply { putAll(catalog) },
            ),
        )

        var infoNum: Long? = null
        if (infoEntries.isNotEmpty()) {
            infoNum = alloc()
            objects.add(infoNum to PdfDictionary(LinkedHashMap(infoEntries)))
        }

        val out = objects.file ?: PdfFileWriter(to, encryptSpec).also { file -> for ((number, value) in objects.kept.sortedBy { it.first }) file.write(number, value) }
        out.finish(catalogNum, infoNum, last = next - 1)
    }

    /** The top of [item] and of those under it in the units of their pages. */
    private fun inUnits(item: PdfOutlineItem): PdfOutlineItem = PdfOutlineItem(
        item.title, item.pageIndex, item.top?.let { top -> top / (item.pageIndex?.let(pages::getOrNull)?.unit ?: 1) }, item.namedDestination, item.children.map(::inUnits), item.open,
    )

    /** Objects of the file: they go to [file] at once when there is one, and else wait here to go in by their number. */
    private class PagesObjects(val file: PdfFileWriter?) {
        val kept = ArrayList<Pair<Long, PdfObject>>()

        fun add(entry: Pair<Long, PdfObject>) {
            // The content of a page is there already.
            if (file == null) kept.add(entry) else file.write(entry.first, entry.second)
        }
    }

    public companion object {
        /**
         * Writes a document to [sink] while [build] makes it: each page goes out when it is done, so a
         * book of any length needs the memory of one page, of the fonts and of the outline.
         *
         * ```kotlin
         * PdfBuilder.write(sink) {
         *     setInfo(title = "All of it")
         *     addDocument(book)
         * }
         * ```
         *
         * The document is the one that [PdfBuilder.build] gives, with its objects in another order. What
         * needs the whole file is not there: [attach], [xmpMetadata], and the tags and annotations of a
         * page. [link] works. [encrypt] comes before the first page.
         */
        public fun write(sink: KiteByteSink, build: PdfBuilder.() -> Unit) {
            val builder = PdfBuilder(sink)
            builder.apply(build)
            builder.buildPages(compress = true, sink)
        }

        /** The largest side of a page, in units of the page (ISO 32000-1, Annex C, Table C.1). */
        private const val MOST_UNITS = 14400.0

        /** The smallest whole `/UserUnit` with which a page of [width] by [height] points keeps to the limit (14.11.2). */
        private fun userUnitOf(width: Double, height: Double): Int = kotlin.math.ceil(maxOf(width, height) / MOST_UNITS).coerceIn(1.0, 1e9).toInt()

        private fun isLanguageTag(tag: String): Boolean =
            tag.isNotEmpty() && tag.split('-').all { part -> part.length in 1..8 && part.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }
    }
}
