package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteMetadata
import io.github.yuroyami.kitepdf.core.KiteMotion
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteReadingItem
import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.compression.InflateException
import io.github.yuroyami.kitepdf.core.compression.KiteGzip
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.render.KiteImageAnimation
import io.github.yuroyami.kitecanvas.vector.KiteMatrix

/**
 * A standalone `.svg` file read as a one-page document, so a viewer can open
 * it the same way it opens a PDF or a comic.
 *
 * The page is the SVG's own viewport, 1 px = 1 pt; a viewer scales to fit.
 * Everything is drawn as vectors, so zooming stays sharp. The page gives each
 * `<a>` with an `href` as a link in [KitePage.hyperlinks], and the text it
 * draws in [KitePage.textContent].
 *
 * An SVG with animations moves through [KitePage.motion]. The page itself draws the picture
 * without them.
 *
 * Scripts in the SVG do not run by themselves. `SvgScriptRunner` of `kitepdf-javascript` runs them,
 * and the page then draws what they made of the picture (see [isScripted]).
 *
 * ```kotlin
 * val doc = SvgDocument.open(bytes)
 * doc.pages.single().renderTo(canvas, ctm)
 * ```
 *
 * [edit] changes the image, and [SvgBuilder] makes a new one.
 */
public class SvgDocument private constructor(
    image: SvgImage,
    /** The SVG's text, which its scripts read, kept only for a scripted one. */
    private val source: String?,
    /** The file as it was opened, and the `.svgz` around it when there was one. */
    private val file: ByteArray,
    private val packed: ByteArray?,
) : KiteDocument {

    /** What the page shows now. A script's change puts another in its place, so a render that began goes on with its own. */
    @kotlin.concurrent.Volatile
    internal var shown: Shown = Shown(image, 0, null)
        private set

    private val lock = KiteLock()
    private val listeners = ArrayList<() -> Unit>()

    /** The pictures of `data:` addresses, decoded once for all the images that scripts make of the document. */
    private val pictures = HashMap<String, KiteImageData?>()

    override val pages: List<KitePage> = listOf(SvgPage(this))

    override val pageCount: Int get() = 1

    /**
     * The title, the authors and the language: from the `<title>` and the `xml:lang` of the `<svg>` element, else
     * from its `<metadata>` in Dublin Core, where Inkscape writes them. Empty for a file that says nothing.
     */
    override val metadata: KiteMetadata by lazy {
        try {
            XmlDocument.parse(file).elements().firstOrNull { it.localName.equals("svg", ignoreCase = true) }?.let { SvgMetadataElement(SvgElement(it)).document() }
        } catch (_: Exception) {
            // The reader draws files that are too damaged to be read as XML.
            null
        } ?: KiteMetadata()
    }

    /**
     * True when the SVG has a `script` element or an event attribute such as `onclick`. Its scripts run
     * only through a script handler, such as `SvgScriptRunner` of `kitepdf-javascript` (#1377).
     */
    override fun isScripted(chapter: Int): Boolean = source != null

    /** How many times the SVG's scripts changed what it shows. */
    override val chapterRevision: Int get() = shown.version

    override fun onRevision(listener: () -> Unit): () -> Unit {
        lock.withLock { listeners.add(listener) }
        return { lock.withLock { listeners.remove(listener) } }
    }

    /**
     * The time in milliseconds that the scripts of the SVG see, for the motion of the trees that
     * [replaceTree] gets from now on (#1378). Null while no scripts run.
     */
    @KiteRawApi
    @kotlin.concurrent.Volatile
    public var clock: (() -> Long)? = null

    /** The picture that the page shows now. */
    @KiteRawApi
    public val image: SvgImage get() = shown.image

    /** The text of the SVG, for the DOM that its scripts see, or an empty string for one without scripts. */
    @KiteRawApi
    public val markup: String get() = source.orEmpty()

    /**
     * Shows [tree] from now on, as the SVG's scripts changed it, and tells every listener of
     * [onRevision] (#1377). The document owns [tree] from here. A tree without an `<svg>` shows
     * nothing, at the size the page had. Safe from any thread.
     */
    @KiteRawApi
    public fun replaceTree(tree: KiteXmlNode.Element) {
        val image = SvgImage.findSvg(tree)?.let { SvgImage.fromElement(it, null, ::picture) }
        lock.withLock {
            val before = shown
            val next = image ?: SvgImage.fromElement(
                KiteXmlNode.Element("svg", mapOf("width" to "${before.image.width}", "height" to "${before.image.height}")),
            ) ?: before.image
            shown = Shown(next, before.version + 1, clock)
            listeners.toList()
        }.forEach { it() }
    }

    private fun picture(href: String): KiteImageData? {
        if (!KiteDataUrl.isDataUrl(href)) return null
        lock.withLock { if (href in pictures) return pictures[href] }
        val made = KiteDataUrl.decode(href)?.bytes?.let { KiteImageData.fromEncodedImage(it) }?.takeIf { it.kind == KiteImageData.Kind.RAW }
        lock.withLock {
            // A script that writes a new picture for each frame does not keep them all.
            if (pictures.size >= MAX_PICTURES) pictures.clear()
            pictures[href] = made
        }
        return made
    }

    /** One state of the picture, with what is read of it once: its links and its text. */
    internal class Shown(val image: SvgImage, val version: Int, clock: (() -> Long)?) {
        /** Found when it is first asked for, so a document that nobody plays pays nothing for it. */
        val motion: KiteMotion? by lazy { image.motion?.let { SvgPageMotion(image, version, it, clock) } }
        val linkPass: SvgLinkCanvas by lazy { image.links(KiteMatrix.IDENTITY) }
        val text: KiteStructuredText by lazy { SvgTextContent.of(linkPass).text }
        val reading: List<KiteReadingItem> by lazy { SvgReadingOrder(image::find).items(linkPass.reading) }
        val hyperlinks: List<KiteLink> by lazy {
            linkPass.links.mapNotNull { (href, rect) ->
                if (!href.startsWith("#")) return@mapNotNull KiteLink(rect, uri = href)
                val box = linkPass.ids[href.substring(1)] ?: return@mapNotNull null
                KiteLink(rect, target = KiteBookmark.Page(0), targetY = { box.bottom })
            }
        }
    }

    /**
     * Opens the image to change it (#1376), as it was when it was opened: what its scripts changed since then
     * is not in it. This document stays as it is.
     */
    public fun edit(): SvgEditor = SvgEditor(file, packed)

    public companion object {
        private const val MAX_PICTURES = 64

        /** Whether an element of [root] runs a script: a `script` element, or an event attribute (SVG 2, 15.8). */
        private fun hasScripts(root: KiteXmlNode.Element): Boolean {
            val pending = arrayListOf(root)
            while (pending.isNotEmpty()) {
                val e = pending.removeAt(pending.lastIndex)
                if (e.tag == "script" || e.attrs.keys.any { it.length > 2 && it.startsWith("on") }) return true
                for (c in e.children) if (c is KiteXmlNode.Element) pending += c
            }
            return false
        }

        /** The most markup that an `.svgz` may unpack to. */
        private const val MAX_UNPACKED_BYTES = 256 * 1024 * 1024

        /**
         * Reads [bytes] as an SVG image, or as an `.svgz`, which is one in gzip.
         *
         * @throws KiteFormatException when there is no `<svg>` element to draw.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class)
        public fun open(bytes: ByteArray): SvgDocument {
            val packed = bytes.takeIf(KiteGzip::isGzip)
            val file = if (packed == null) bytes else try {
                KiteGzip.decode(packed, MAX_UNPACKED_BYTES)
            } catch (e: InflateException) {
                throw KiteFormatException("the .svgz of ${bytes.size} bytes does not unpack: ${e.message}")
            }
            val image = SvgImage.parse(file)
                ?: throw KiteFormatException("no <svg> element in ${bytes.size} bytes")
            return SvgDocument(image, if (hasScripts(image.root)) TextEncoding.decode(file) else null, file, packed)
        }

        /** [open], but null instead of an exception on anything unreadable. */
        public fun openOrNull(bytes: ByteArray): SvgDocument? =
            try {
                open(bytes)
            } catch (_: Exception) {
                null
            }
    }
}

/** The single page of an [SvgDocument]: the SVG viewport, painted as vectors. */
public class SvgPage internal constructor(
    private val document: SvgDocument,
) : KitePage {

    private val image: SvgImage get() = document.shown.image

    /** Moves each time a script changes the picture, so a viewer draws the page again. */
    override val contentVersion: Int get() = document.shown.version

    /** The width in user units, which are CSS pixels. */
    override val displayWidth: Double get() = image.width

    /** The height in user units, which are CSS pixels. */
    override val displayHeight: Double get() = image.height

    /**
     * 0.75, because a CSS pixel is 1/96 inch and a point is 1/72 (CSS Values 4, 6.2). So an image of 96 by
     * 96 pixels is an inch wide in a PDF, and `toPng(scale = 96.0 / 72.0)` gives it at its own size in pixels.
     */
    override val pointsPerUnit: Double get() = POINTS_PER_PIXEL

    /**
     * SVG display space is already top-left and y-down, which is what the page
     * contract asks for, so the base is the identity, as it is for a comic page.
     * A flip here turned every standalone SVG upside down (#96).
     */
    override fun displayToDeviceBase(): KiteMatrix = KiteMatrix.IDENTITY

    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix): Unit = render(canvas, deviceCtm, null)

    /** [renderTo] that stops before the next element once [cancellation] reads true (#370). */
    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation): Unit =
        render(canvas, deviceCtm, cancellation)

    private fun render(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation?) {
        // A script may put another image in place while this one draws.
        val image = image
        image.drawPage(canvas, deviceCtm, cancellation) { image.render(canvas, deviceCtm, SvgImage.Resources(), stop = cancellation) }
    }

    /** The animated images of this picture and of the SVGs in it, each once (#939). */
    override val animations: List<KiteImageAnimation> get() = image.animations()

    /** The text the image draws, for search and selection (#523). */
    override fun textContent(): KiteStructuredText = document.shown.text

    /**
     * The pictures and the text of the image in document order, with the names, descriptions and roles that its
     * source gives (SVG-AAM 1.0, #1390). For an image that a script changes, those of the picture as it is now.
     */
    override fun readingOrder(): List<KiteReadingItem> = document.shown.reading

    /**
     * Each `<a>` with an `href`, over the box of what it draws. A link to `#id` brings the
     * element with that id to the top of the view. Any other link leaves the document (#433).
     */
    override val hyperlinks: List<KiteLink> get() = document.shown.hyperlinks

    /** The animations of the SVG, SMIL and CSS, or null for one that stands still (#1378). A script's change gives another motion. */
    override val motion: KiteMotion? get() = document.shown.motion
}

/** A CSS pixel in points: 1/96 inch. */
internal const val POINTS_PER_PIXEL: Double = 0.75
