package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteMetadata
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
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
    override val metadata: KiteMetadata,
) : KiteDocument {
    override val pageCount: Int get() = pages.size

    public companion object {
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
        public fun open(source: KiteByteSource): XpsDocument = open(ZipReader(source))

        /**
         * [open] a package whose archive [zip] has listed already, so that a caller that looked into
         * the archive first does not list it again (#1057). What [zip] reads from stays open while the
         * document is used.
         *
         * @throws KiteFormatException as [open] does.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class)
        public fun open(zip: ZipReader): XpsDocument = open(XpsPackage(zip))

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
            for (reference in sequence.elements().filter { it.tag == "documentreference" }) {
                val docPart = resolvePart(sequencePart, reference.attrs["source"].orEmpty()) ?: continue
                val document = packageData.xml(docPart)
                if (document?.tag != "fixeddocument") {
                    kiteWarn { "xps: unreadable fixed document '$docPart'" }
                    continue
                }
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
            return XpsDocument(pages, KiteMetadata(language = sequence.attrs["lang"]))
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
    private val part: String,
    private val fallbackWidth: Double,
    private val fallbackHeight: Double,
    private val linkIndex: XpsLinkIndex = XpsLinkIndex(),
) : KitePage {
    /**
     * The size from the start tag of the page, read from the first bytes of its part only, so a
     * layout that measures many pages does not parse each one (#385). The full parse stands in
     * when those bytes hold no whole tag, and the PageContent size when the page has none.
     */
    private val size: Pair<Double, Double> by lazy {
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
    private val text: KiteStructuredText by lazy {
        packageData.page(part)?.let {
            XpsRenderer(packageData, part).text(it, KiteMatrix.scaling(POINTS_PER_UNIT, POINTS_PER_UNIT))
        } ?: KiteStructuredText(emptyList())
    }

    override fun textContent(): KiteStructuredText = text

    /** Built once, on first use: the page's links and the boxes of its named elements (#433). */
    private val linkPass: XpsLinkPass by lazy {
        packageData.page(part)?.let {
            XpsRenderer(packageData, part).links(it, KiteMatrix.scaling(POINTS_PER_UNIT, POINTS_PER_UNIT))
        } ?: XpsLinkPass()
    }

    /**
     * Each element with a `FixedPage.NavigateUri`, over the box of what it draws. A link with a
     * scheme leaves the document. A relative one leads to a page, or to the element whose `Name`
     * it gives, and brings that element to the top of the view (#433).
     */
    override val hyperlinks: List<KiteLink> by lazy {
        linkPass.links.mapNotNull { (uri, rect) -> linkIndex.link(part, uri, rect) }
    }

    /** Where the element named [name] is drawn on this page, in display space, or null. */
    internal fun namedBox(name: String): KiteRectangle? = linkPass.names[name]

    private fun Double.positive(): Double = if (isFinite() && this > 0) this else 1.0

    private companion object { const val POINTS_PER_UNIT = 72.0 / 96.0 }
}

internal fun io.github.yuroyami.kitepdf.core.xml.KiteXmlNode.Element.number(name: String, fallback: Double): Double =
    attrs[name]?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: fallback
