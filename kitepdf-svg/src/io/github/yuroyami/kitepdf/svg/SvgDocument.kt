package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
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
 * ```kotlin
 * val doc = SvgDocument.open(bytes)
 * doc.pages.single().renderTo(canvas, ctm)
 * ```
 */
public class SvgDocument private constructor(
    private val image: SvgImage,
) : KiteDocument {

    override val pages: List<KitePage> = listOf(SvgPage(image))

    override val pageCount: Int get() = 1

    public companion object {

        /**
         * Reads [bytes] as an SVG image.
         *
         * @throws KiteFormatException when there is no `<svg>` element to draw.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class)
        public fun open(bytes: ByteArray): SvgDocument {
            val image = SvgImage.parse(bytes)
                ?: throw KiteFormatException("no <svg> element in ${bytes.size} bytes")
            return SvgDocument(image)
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
    private val image: SvgImage,
) : KitePage {

    override val displayWidth: Double get() = image.width
    override val displayHeight: Double get() = image.height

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
        canvas.beginPage(displayWidth, displayHeight, deviceCtm)
        // An image decode reads the cancellation too, so one large embedded image cannot hold the render (#905).
        io.github.yuroyami.kitepdf.core.runCancellableDecodes(cancellation) {
            image.render(canvas, deviceCtm, SvgImage.Resources(), stop = cancellation)
        }
        canvas.endPage()
    }

    /** The animated images of this picture and of the SVGs in it, each once (#939). */
    override val animations: List<KiteImageAnimation> get() = image.animations()

    private val linkPass: SvgLinkCanvas by lazy { image.links(KiteMatrix.IDENTITY) }

    private val text: KiteStructuredText by lazy { SvgTextContent.of(linkPass).text }

    /** The text the image draws, for search and selection (#523). */
    override fun textContent(): KiteStructuredText = text

    /**
     * Each `<a>` with an `href`, over the box of what it draws. A link to `#id` brings the
     * element with that id to the top of the view. Any other link leaves the document (#433).
     */
    override val hyperlinks: List<KiteLink> by lazy {
        linkPass.links.mapNotNull { (href, rect) ->
            if (!href.startsWith("#")) return@mapNotNull KiteLink(rect, uri = href)
            val box = linkPass.ids[href.substring(1)] ?: return@mapNotNull null
            KiteLink(rect, target = KiteBookmark.Page(0), targetY = { box.bottom })
        }
    }
}
