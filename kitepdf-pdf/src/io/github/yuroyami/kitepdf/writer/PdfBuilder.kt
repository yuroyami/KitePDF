package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PageLayout
import io.github.yuroyami.kitepdf.PageMode
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.PdfPermissions.Companion.toP
import io.github.yuroyami.kitepdf.PdfViewerPreferences
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KitePage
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
public class PdfBuilder {

    /** A page as it was added. One with [drawn] is a drawing and has resources of its own. */
    private class PageSpec(val width: Double, val height: Double, val content: ByteArray, val hasTransparency: Boolean, val drawn: PdfDictionary? = null, val fit: Fit? = null)

    /** A link of page [page], whose entries are known once every page has its number. */
    private class LinkSpec(val page: Int, val rect: KiteRectangle, val entries: ((Int) -> PdfReference) -> Map<String, PdfObject>?)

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
    private val pool = DrawingPool({ nextDrawingObject++ }) { number, value -> drawingObjects[number] = value }
    private val drawings = PlacedDrawings(pool)
    private val drawingNames: NamedDrawings = NamedDrawings(drawings) { "Fm${drawingCount++ + 1}" }
    private var drawingCount = 0

    private val links = ArrayList<LinkSpec>()
    private val catalogEntries = LinkedHashMap<String, PdfObject>()

    private class EncryptSpec(
        val userPassword: ByteArray,
        val ownerPassword: ByteArray,
        val permissions: Int,
        val encryptMetadata: Boolean,
        val random: kotlin.random.Random,
    )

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
     * [newPageContent]). Pages appear in call order.
     */
    public fun addPage(width: Double = 612.0, height: Double = 792.0, content: ContentStreamBuilder): PdfBuilder {
        pages.add(PageSpec(width, height, content.toByteArray(), content.hasTransparency))
        return this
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
        val drawnWidth = page.displayWidth
        val drawnHeight = page.displayHeight
        PdfCanvas.requireSize(drawnWidth, drawnHeight)
        val w = width ?: if (height == null) drawnWidth else height * drawnWidth / drawnHeight
        val h = height ?: if (width == null) drawnHeight else width * drawnHeight / drawnWidth
        PdfCanvas.requireSize(w, h)
        val fit = Fit.into(drawnWidth, drawnHeight, w, h)
        addDrawn(drawings.canvasOf(page, fit.scale), w, h, fit, ofPdf = page is PdfPage)
        val index = pages.lastIndex
        for (link in page.hyperlinks) {
            val uri = link.uri
            if (uri != null) {
                links += LinkSpec(index, fit.rectangle(link.rect)) { uriAction(uri) }
            } else if (pageOf != null) {
                links += LinkSpec(index, fit.rectangle(link.rect)) { numbers ->
                    pageOf(link)?.let { to ->
                        val number = numbers(to)
                        destination(number, link.targetY?.let { y -> pages[to].fit?.top(y) } ?: pages[to].height)
                    }
                }
            }
        }
        return this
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
        pages += PageSpec(width, height, page.content, page.hasTransparency, page.resources, fit)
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
        return link(rect, page) { uriAction(uri) }
    }

    /**
     * Makes [rect] of the page at index [page], the last one so far by default, a link to the page at
     * index [toPage], which can be added later. [top] is the height on that page, from its lower edge,
     * that comes to the top of the window. Without it the whole page shows.
     */
    public fun link(rect: KiteRectangle, toPage: Int, top: Double? = null, page: Int = pageCount - 1): PdfBuilder {
        require(toPage >= 0) { "pages are counted from 0, got $toPage" }
        return link(rect, page) { numbers -> destination(numbers(toPage), top) }
    }

    private fun link(rect: KiteRectangle, page: Int, entries: ((Int) -> PdfReference) -> Map<String, PdfObject>?): PdfBuilder {
        require(page in pages.indices) { "there is no page $page to put a link on: there are ${pages.size}" }
        require((rect.left + rect.right + rect.top + rect.bottom).isFinite()) { "a link needs a rectangle of numbers, got $rect" }
        links += LinkSpec(page, rect, entries)
        return this
    }

    /* ─── How a reader opens the document ────────────────────────────────── */

    /** The language of the document as a tag such as `en-GB` (`/Lang`, ISO 32000-1, 14.9.2), which a reader that speaks goes by. */
    public fun language(tag: String): PdfBuilder {
        require(tag.isNotEmpty() && tag.split('-').all { part -> part.length in 1..8 && part.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }) {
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

    /** Embeds an attachment, as [PdfEditor.setAttachment] does. */
    public fun attach(
        name: String,
        bytes: ByteArray,
        mimeType: String? = null,
        description: String? = null,
        relationship: String? = null,
    ): PdfBuilder = apply { parts += { setAttachment(name, bytes, mimeType, description, relationship = relationship) } }

    /** Gives the document an outline, as [PdfEditor.setOutline] does; page indexes count the pages built. */
    public fun outline(items: List<PdfOutlineItem>): PdfBuilder = apply { parts += { setOutline(items) } }

    /** Labels the pages, as [PdfEditor.setPageLabels] does. */
    public fun pageLabels(labels: List<PdfPageLabel>): PdfBuilder = apply { parts += { setPageLabels(labels) } }

    /** Sets the XMP metadata packet, as [PdfEditor.setXmpMetadata] does. */
    public fun xmpMetadata(xml: String): PdfBuilder = apply { parts += { setXmpMetadata(xml) } }

    /**
     * Serialize the document. When [compress] is true (default), each page's
     * content stream is FlateDecode-compressed.
     */
    public fun build(compress: Boolean = true): ByteArray {
        val built = buildPages(compress)
        if (parts.isEmpty()) return built
        // The parts go in through the editor, which writes them as it writes them into any document.
        val spec = encryptSpec
        val doc = io.github.yuroyami.kitepdf.PdfDocument.open(built, password = spec?.userPassword ?: ByteArray(0))
        val editor = doc.edit(spec?.random)
        for (part in parts) editor.part()
        return editor.saveRewritten()
    }

    /** [build], with the file going to [sink]. */
    public fun buildTo(sink: KiteByteSink) {
        sink.write(build())
    }

    private fun buildPages(compress: Boolean): ByteArray {
        require(pages.isNotEmpty()) { "A PDF must have at least one page." }
        pool.fonts.finish()

        val objects = ArrayList<Pair<Long, PdfObject>>()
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
        for (image in imageResourceNames.keys) imageNum[image] = ImageObjects.write(image, ::alloc) { n, obj -> objects.add(n to obj) }

        // A single resources dict, inlined into every page (font/image entries
        // are indirect references to the shared objects above).
        val fontDict = LinkedHashMap<String, PdfObject>()
        for ((font, resName) in fontResourceNames) {
            fontDict[resName] = PdfReference(fontNum.getValue(font), 0)
        }
        for ((font, resName) in embeddedFontNames) {
            fontDict[resName] = PdfReference(embeddedTypeNum.getValue(font), 0)
        }
        val resourcesMap = LinkedHashMap<String, PdfObject>()
        resourcesMap["Font"] = PdfDictionary(fontDict)
        if (imageResourceNames.isNotEmpty() || drawingNames.names.isNotEmpty()) {
            val xobjectDict = LinkedHashMap<String, PdfObject>()
            for ((image, resName) in imageResourceNames) {
                xobjectDict[resName] = PdfReference(imageNum.getValue(image), 0)
            }
            for ((form, resName) in drawingNames.names) xobjectDict[resName] = form
            resourcesMap["XObject"] = PdfDictionary(xobjectDict)
        }
        if (alphaResourceNames.isNotEmpty()) {
            val states = LinkedHashMap<String, PdfObject>()
            for ((alpha, resName) in alphaResourceNames) states[resName] = alphaState(alpha.first, alpha.second)
            resourcesMap["ExtGState"] = PdfDictionary(states)
        }
        val resourcesDict = PdfDictionary(resourcesMap)

        val contentNums = LongArray(pages.size)
        val pageNums = LongArray(pages.size)
        for (i in pages.indices) { contentNums[i] = alloc(); pageNums[i] = alloc() }
        fun pageReference(index: Int): PdfReference {
            require(index in pages.indices) { "a link leads to page $index, and the document has ${pages.size}" }
            return PdfReference(pageNums[index], 0)
        }
        val annotations = HashMap<Int, ArrayList<PdfObject>>()
        for (link in links) {
            val entries = link.entries(::pageReference) ?: continue
            val n = alloc()
            objects.add(n to linkAnnotation(link.rect, entries))
            annotations.getOrPut(link.page) { ArrayList() } += PdfReference(n, 0)
        }
        for ((i, page) in pages.withIndex()) {
            objects.add(contentNums[i] to if (compress) PdfStreams.flate(page.content) else PdfStreams.raw(page.content))
            val dict = linkedMapOf(
                "Type" to PdfName("Page"),
                "Parent" to PdfReference(pagesNum, 0),
                "MediaBox" to PdfArray(
                    listOf(PdfReal(0.0), PdfReal(0.0), PdfReal(page.width), PdfReal(page.height)),
                ),
                "Resources" to (page.drawn ?: resourcesDict),
                "Contents" to PdfReference(contentNums[i], 0),
            )
            // The space that the page blends in, which a reader would otherwise take from its printer or its screen (11.4.7).
            if (page.hasTransparency) dict["Group"] = PdfDictionary(linkedMapOf("S" to PdfName("Transparency"), "CS" to PdfName("DeviceRGB")))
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
        objects.add(
            catalogNum to PdfDictionary(
                linkedMapOf<String, PdfObject>(
                    "Type" to PdfName("Catalog"),
                    "Pages" to PdfReference(pagesNum, 0),
                ).apply { putAll(catalogEntries) },
            ),
        )

        var infoNum: Long? = null
        if (infoEntries.isNotEmpty()) {
            infoNum = alloc()
            objects.add(infoNum to PdfDictionary(LinkedHashMap(infoEntries)))
        }

        return serialize(objects, catalogNum, infoNum, maxObjNum = next - 1)
    }

    private fun serialize(
        objects: List<Pair<Long, PdfObject>>,
        catalogNum: Long,
        infoNum: Long?,
        maxObjNum: Long,
    ): ByteArray {
        // Encryption: derive the V5 material, then round-trip it through the
        // read-side handler. Authenticating our own dictionary both validates
        // the creation math and hands back the object-encryption machinery.
        val spec = encryptSpec
        var encryptNum: Long? = null
        var encryptDict: PdfDictionary? = null
        var encryptor: io.github.yuroyami.kitepdf.crypto.Encryptor? = null
        if (spec != null) {
            encryptDict = io.github.yuroyami.kitepdf.crypto.Encryptor.createV5(
                spec.userPassword, spec.ownerPassword, spec.permissions, spec.encryptMetadata, spec.random,
            )
            val handler = io.github.yuroyami.kitepdf.crypto.StandardSecurityHandler(
                encryptDict, fileIdFirst = byteArrayOf(), userPassword = spec.userPassword,
            )
            check(handler.isAuthenticated) { "freshly created /Encrypt material failed to authenticate" }
            encryptor = io.github.yuroyami.kitepdf.crypto.Encryptor(handler, spec.random)
            encryptNum = maxObjNum + 1
        }

        val out = ByteArrayBuilder(1024)
        out.append("%PDF-1.7\n".encodeToByteArray())
        // Binary marker comment: four bytes >= 0x80 so tools treat the file as
        // binary and don't mangle it with text-mode newline translation.
        out.append('%'.code.toByte())
        out.append(byteArrayOf(0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte()))
        out.append('\n'.code.toByte())

        val xrefEntries = ArrayList<ClassicXrefWriter.Entry>(objects.size)
        for ((num, value) in objects.sortedBy { it.first }) {
            xrefEntries.add(ClassicXrefWriter.Entry(num, out.size(), 0))
            out.append("$num 0 obj\n".encodeToByteArray())
            PdfObjectWriter.writeObject(encryptor?.encryptIndirect(num, 0, value) ?: value, out)
            out.append("\nendobj\n".encodeToByteArray())
        }
        // The /Encrypt dictionary itself is never encrypted.
        if (encryptNum != null && encryptDict != null) {
            xrefEntries.add(ClassicXrefWriter.Entry(encryptNum, out.size(), 0))
            out.append("$encryptNum 0 obj\n".encodeToByteArray())
            PdfObjectWriter.writeObject(encryptDict, out)
            out.append("\nendobj\n".encodeToByteArray())
        }

        val xrefOffset = out.size()
        ClassicXrefWriter.write(out, xrefEntries)

        val trailer = LinkedHashMap<String, PdfObject>()
        trailer["Size"] = PdfInt((encryptNum ?: maxObjNum) + 1)
        trailer["Root"] = PdfReference(catalogNum, 0)
        if (infoNum != null) trailer["Info"] = PdfReference(infoNum, 0)
        if (encryptNum != null) trailer["Encrypt"] = PdfReference(encryptNum, 0)
        // A fingerprint of the body so the file carries a /ID (validators expect
        // one, and encrypted files require it).
        trailer["ID"] = DocumentId.generate(out.toByteArray())
        out.append("trailer\n".encodeToByteArray())
        PdfObjectWriter.writeObject(PdfDictionary(trailer), out)
        out.append("\nstartxref\n$xrefOffset\n%%EOF\n".encodeToByteArray())
        return out.toByteArray()
    }
}
