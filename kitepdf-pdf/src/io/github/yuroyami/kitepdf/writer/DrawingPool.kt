package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.Sha1
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteImageIdentity
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.contentIdentity

/**
 * What the drawings of one document share: each font, image, gradient, mask and form is an object of
 * the file once, however many pages use it.
 *
 * @param alloc a new object number.
 * @param emit takes the object of a number. An object that grows, such as a font, comes again under
 *   its number.
 */
internal class DrawingPool(private val alloc: () -> Long, private val emit: (Long, PdfObject) -> Unit) {

    var options: PdfDrawingOptions = PdfDrawingOptions()

    val fonts = DrawingFonts({ options }, alloc, emit)

    private val byContent = HashMap<String, PdfReference>()
    private val images = HashMap<Any, ImageXObject?>()
    private val shadings = HashMap<Pair<KiteShading, Boolean>, PdfReference?>()
    private val masks = HashMap<Pair<KiteDisplayList.Mask, Int>, PdfReference>()

    /** In how many forms the one being written sits. A reader stops at some depth, KitePDF's own at 28. */
    private var depth = 0
    val isDeep: Boolean get() = depth >= MOST_FORMS

    private val warned = HashSet<String>()

    fun warn(message: String) {
        if (!warned.add(message)) return
        kiteWarn { "pdf: $message" }
        options.onWarning?.invoke(message)
    }

    /** [value] as an object of the file, or the object that is there already with the same bytes. */
    fun shared(value: PdfObject): PdfReference {
        val hash = Sha1.hash(PdfObjectWriter.toBytes(value))
        val key = CharArray(hash.size) { (hash[it].toInt() and 0xFF).toChar() }.concatToString()
        return byContent.getOrPut(key) { alloc().let { emit(it, value); PdfReference(it, 0) } }
    }

    fun image(image: KiteImageData, painted: Boolean): ImageXObject? {
        val key: KiteImageIdentity = image.contentIdentity
        return images.getOrPut(key) { DrawingImages.write(image, if (painted) options.jpegQuality else null, ::shared) }
    }

    /** Lets go of what belongs to one page alone. What is in the file stays known by its content. */
    fun pageDone() {
        shadings.clear()
        masks.clear()
    }

    /** The shading as an object, or null when it paints nothing. With [gray], see [DrawingWriter]. */
    fun shading(shading: KiteShading, gray: Boolean): PdfReference? =
        shadings.getOrPut(shading to gray) { DrawingShadings.write(shading, gray, ::shared)?.let(::shared) }

    /** The dictionary that `/SMask` of a graphics state names (ISO 32000-1, 11.6.5.2, Table 144). */
    fun mask(mask: KiteDisplayList.Mask, digits: Int, bounds: KiteRectangle): PdfReference =
        masks.getOrPut(mask to depth) { shared(DrawingMasks.write(this, mask, digits, bounds)) }

    /**
     * What [draw] writes as a form in the space of the drawing (ISO 32000-1, 8.10). It is a
     * transparency group, so the alpha of the state that paints it counts once for all of it.
     */
    fun form(box: KiteRectangle, isolated: Boolean, knockout: Boolean, digits: Int, gray: Boolean, logicalText: Boolean, draw: (DrawingWriter) -> Unit): PdfReference {
        val writer = DrawingWriter(this, digits, box, gray, logicalText, inKnockout = knockout, inForm = true)
        depth++
        try { draw(writer) } finally { depth-- }
        val group = LinkedHashMap<String, PdfObject>()
        group["S"] = PdfName("Transparency")
        group["CS"] = PdfName("DeviceRGB")
        if (isolated) group["I"] = pdfTrue
        if (knockout) group["K"] = pdfTrue
        return shared(formStream(writer, box, digits, PdfDictionary(group)))
    }

    private fun formStream(writer: DrawingWriter, box: KiteRectangle, digits: Int, group: PdfDictionary): PdfStream {
        val dict = LinkedHashMap<String, PdfObject>()
        dict["Type"] = PdfName("XObject")
        dict["Subtype"] = PdfName("Form")
        dict["BBox"] = pdfNumbers(outward(box.left, digits, up = false), outward(box.bottom, digits, up = false), outward(box.right, digits, up = true), outward(box.top, digits, up = true))
        dict["Group"] = group
        dict["Resources"] = writer.resources()
        return PdfStreams.flate(writer.toByteArray(), dict)
    }

    private companion object {
        /** Forms in forms. A page has fewer, and the form that a page is drawn as counts as one more. */
        const val MOST_FORMS = 24
    }
}
