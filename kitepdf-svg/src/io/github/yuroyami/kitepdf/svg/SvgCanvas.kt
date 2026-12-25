package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteDocumentPlan
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.drawUnpaintedText
import io.github.yuroyami.kitepdf.core.compression.KiteGzip
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import kotlin.coroutines.cancellation.CancellationException

/**
 * A [KiteCanvas] that writes what is drawn on it as an SVG image of [width] by [height] points. The
 * origin is at the top left, and y runs down.
 *
 * ```kotlin
 * val canvas = SvgCanvas(200.0, 100.0)
 * canvas.fillPath(path, KiteMatrix.IDENTITY, RgbColor.BLACK, evenOdd = false)
 * val svg = canvas.toByteArray()
 * ```
 *
 * [toSvg] does this for a page. To put a drawing between elements of your own, use
 * [SvgScope.canvas] in an [SvgBuilder] or an [SvgEditor].
 */
public class SvgCanvas private constructor(
    public val width: Double,
    public val height: Double,
    private val options: SvgOptions,
    private val list: KiteDisplayList,
) : KiteCanvas by list {

    public constructor(width: Double, height: Double, options: SvgOptions = SvgOptions()) : this(
        width, height, options, recorder(width, height, options),
    )

    /** The image as it is now: the same bytes for the same drawing. More can be drawn after this. */
    public fun toByteArray(): ByteArray = toByteArray("")

    /** Adds the text that [page] has and did not draw here. */
    internal fun unpaintedTextOf(page: KitePage): Unit = page.drawUnpaintedText(list, list)

    /** As above, with [last], some markup, over the drawing. A size in points counts each unit of the drawing as [pointsPerUnit]. */
    internal fun toByteArray(last: String, pointsPerUnit: Double = 1.0): ByteArray {
        val writer = SvgWriter(options, KiteRectangle(0.0, 0.0, width, height), SvgIds())
        writer.write(list.items)
        val out = StringBuilder()
        val size = if (options.unit == SvgUnit.Points) pointsPerUnit else 1.0
        val w = width.toPlainDecimal(4)
        val h = height.toPlainDecimal(4)
        out.append("<svg xmlns=\"").append(SVG_NS).append("\" width=\"").append((width * size).toPlainDecimal(4)).append(options.unit.suffix)
            .append("\" height=\"").append((height * size).toPlainDecimal(4)).append(options.unit.suffix).append("\" viewBox=\"0 0 ").append(w).append(' ').append(h).append("\">\n")
        if (writer.defs.isNotEmpty()) out.append("<defs>\n").append(writer.defs).append("</defs>\n")
        out.append(writer.body).append(last).append("</svg>\n")
        val bytes = out.toString().encodeToByteArray()
        return if (options.compressed) KiteGzip.encode(bytes) else bytes
    }

    internal companion object {
        fun recorder(width: Double, height: Double, options: SvgOptions): KiteDisplayList {
            require(width > 0.0 && height > 0.0 && width.isFinite() && height.isFinite()) { "An SVG image of $width by $height is not possible: both have to be above 0" }
            return KiteDisplayList(KiteRectangle(0.0, 0.0, width, height), options.pixelsPerPoint, options.outlines())
        }
    }
}

/**
 * This page as an SVG image, whatever format the page is of: a PDF, a book, a comic, an XPS or another
 * SVG. Lines, shapes, gradients, clips, masks and text stay what they are, so the image is sharp at
 * every size. The few things that SVG cannot say, such as a mesh of colours, become pixels. Text that
 * the page has and does not draw, such as the recognized text of a scan, is in the image where
 * [SvgOptions.text] keeps text, and nobody sees it.
 *
 * ```kotlin
 * val svg = document.pages[0].toSvg()
 * val forTheWeb = document.pages[0].toSvg(SvgOptions(text = SvgTextMode.OutlinesWithText, links = true))
 * ```
 *
 * The same page gives the same bytes.
 */
public fun KitePage.toSvg(options: SvgOptions = SvgOptions()): ByteArray {
    val canvas = SvgCanvas(displayWidth, displayHeight, options)
    renderTo(canvas, displayToDeviceBase())
    if (options.text != SvgTextMode.Outlines) canvas.unpaintedTextOf(this)
    return canvas.toByteArray(if (options.links) linkMarkup(this) else "", pointsPerUnit)
}

/** A rectangle that shows nothing over each link that leaves the document. A place in the document has no address outside it. */
private fun linkMarkup(page: KitePage): String = buildString {
    val links = try {
        page.hyperlinks
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        kiteWarn { "the links of a page cannot be read, so its image has none: ${failure.message}" }
        return@buildString
    }
    for (link in links) {
        val address = link.uri?.let(::addressIn) ?: continue
        val r = link.rect.normalized()
        if (!(r.width > 0.0 && r.height > 0.0) || !(r.left + r.bottom + r.width + r.height).isFinite()) continue
        append("<a href=\"").append(XmlEscape.attribute(address)).append("\"><rect x=\"").append(r.left.n()).append("\" y=\"").append(r.bottom.n())
            .append("\" width=\"").append(r.width.n()).append("\" height=\"").append(r.height.n()).append("\" fill-opacity=\"0\"/></a>\n")
    }
}

/** [uri] for a link of the image, or null for one that runs a script. One without a scheme leads to a place next to the image, and is written by the same rule. */
private fun addressIn(uri: String): String? = KiteDocumentPlan.addressOf(uri)
    ?: KiteDocumentPlan.addressOf("file:" + uri.trim { it <= ' ' })?.removePrefix("file:")?.takeIf { it.isNotEmpty() && ':' !in it.substringBefore('/') }
