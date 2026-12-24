package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteMediaType
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlText
import kotlin.io.encoding.Base64

/** What the elements of one image share while they are made: its ids, its definitions, and how it writes names. */
internal class SvgHome(
    val ids: SvgIds,
    /** The prefix of the SVG elements with its colon, or empty. */
    val prefix: String,
    /** The prefixes that markup from outside can use here, by namespace declaration. */
    private val declarations: Map<String, String>,
    /** Whether a definition that was made before is still in the image. */
    private val isThere: (XmlElement) -> Boolean,
    /** Called when markup needs `xlink:` and nothing declares it. */
    private val declareXlink: () -> Unit,
    private val known: HashMap<String, XmlElement> = HashMap(),
) {
    /** Definitions that are not in the image yet, in order. */
    val pending: ArrayList<XmlElement> = ArrayList()

    fun element(name: String, vararg attributes: Pair<String, String?>): XmlElement = XmlElement(prefix + name, *attributes)

    /** Keeps [element] as a definition, once however often the same one is made, and gives its id. Its first attribute is an empty `id`. */
    fun define(element: XmlElement, idPrefix: String): String {
        val key = element.markup
        known[key]?.takeIf { it in pending || isThere(it) }?.let { return it["id"]!! }
        val id = ids.next(idPrefix)
        element["id"] = id
        known[key] = element
        pending.add(element)
        return id
    }

    /** Appends [markup] to [parent] after the check that it is well formed and brings no id that is there already. */
    fun append(parent: XmlElement, markup: String) {
        val extra = if ("xlink:" in markup && "xmlns:xlink" !in declarations) mapOf("xmlns:xlink" to XLINK_NS) else emptyMap()
        val open = (declarations + extra).entries.joinToString("", "<x", ">") { (k, v) -> " $k=\"${XmlEscape.attribute(v)}\"" }
        KiteXml.wellFormednessErrors("$open$markup</x>", 1).firstOrNull()?.let { e ->
            val column = if (e.line == 1) e.column - open.length else e.column
            throw IllegalArgumentException("The markup is not well formed: ${e.message}, at line ${e.line}, column $column")
        }
        val fresh = XmlDocument.parse("$open$markup</x>").root.descendants().mapNotNull { it["id"] ?: it["xml:id"] }.toList()
        val twice = fresh.firstOrNull { it in ids } ?: fresh.groupBy { it }.entries.firstOrNull { it.value.size > 1 }?.key
        require(twice == null) { "The markup has the id \"$twice\", which is in the image already" }
        fresh.forEach(ids::take)
        if (extra.isNotEmpty()) declareXlink()
        parent.appendMarkup(markup)
    }
}

/**
 * Draws SVG elements, for [SvgBuilder.draw] and for the insertions of an [SvgEditor]. The origin is at the
 * top left and y runs down. Each call puts one element after those before it, over them, and returns it
 * for what the call has no parameter for:
 *
 * ```kotlin
 * val sky = linearGradient(0.0, 0.0, 0.0, 100.0) { stop(0.0, RgbColor.WHITE); stop(1.0, blue) }
 * rect(0.0, 0.0, 200.0, 100.0, fill = sky).id = "sky"
 * group(transform = KiteMatrix.translation(20.0, 10.0), opacity = 0.8) {
 *     path("M0 0L40 20L0 40Z", fill = SvgPaint.of(red), stroke = SvgStroke(RgbColor.BLACK, width = 2.0))
 * }
 * ```
 *
 * A gradient, a pattern, a clip, a mask, a marker and a symbol are definitions. They stand in `<defs>`, once
 * each, get an id by themselves, and a later call takes the value that comes back.
 *
 * A null `fill` or `stroke` says nothing, so the element takes that of the group around it. Without
 * one, SVG fills with black and draws no line. A number that is not finite is refused.
 */
public class SvgScope internal constructor(private val parent: XmlElement, private val home: SvgHome) {

    /* Shapes. */

    /** A rectangle, with round corners for an [rx] and [ry] above 0. */
    public fun rect(
        x: Double, y: Double, width: Double, height: Double, rx: Double = 0.0, ry: Double = rx,
        fill: SvgPaint? = null, stroke: SvgStroke? = null,
    ): SvgElement {
        requireSize("The width", width); requireSize("The height", height); requireSize("rx", rx); requireSize("ry", ry)
        return shape(
            fill, stroke, "rect", "x" to unlessZero(x), "y" to unlessZero(y), "width" to number(width), "height" to number(height),
            "rx" to unlessZero(rx), "ry" to if (ry == rx) null else number(ry),
        )
    }

    /** A circle of the radius [r]. */
    public fun circle(cx: Double, cy: Double, r: Double, fill: SvgPaint? = null, stroke: SvgStroke? = null): SvgElement {
        requireSize("The radius", r)
        return shape(fill, stroke, "circle", "cx" to unlessZero(cx), "cy" to unlessZero(cy), "r" to number(r))
    }

    /** An ellipse. */
    public fun ellipse(cx: Double, cy: Double, rx: Double, ry: Double, fill: SvgPaint? = null, stroke: SvgStroke? = null): SvgElement {
        requireSize("rx", rx); requireSize("ry", ry)
        return shape(fill, stroke, "ellipse", "cx" to unlessZero(cx), "cy" to unlessZero(cy), "rx" to number(rx), "ry" to number(ry))
    }

    /** A straight line. */
    public fun line(x1: Double, y1: Double, x2: Double, y2: Double, stroke: SvgStroke?): SvgElement =
        shape(null, stroke, "line", "x1" to unlessZero(x1), "y1" to unlessZero(y1), "x2" to unlessZero(x2), "y2" to unlessZero(y2))

    /** Lines from point to point: [points] holds x and y in turn. */
    public fun polyline(vararg points: Double, stroke: SvgStroke? = null, fill: SvgPaint? = SvgPaint.None): SvgElement =
        shape(fill, stroke, "polyline", "points" to pointList(points))

    /** The shape inside lines from point to point and back: [points] holds x and y in turn. */
    public fun polygon(vararg points: Double, fill: SvgPaint? = null, stroke: SvgStroke? = null, evenOdd: Boolean = false): SvgElement =
        shape(fill, stroke, "polygon", "fill-rule" to if (evenOdd) "evenodd" else null, "points" to pointList(points))

    /** The shape of the path data [d], such as `M0 0L40 20L0 40Z` (SVG 2, 9.3). With [evenOdd], what an outline goes around twice is a hole. */
    public fun path(d: String, fill: SvgPaint? = null, stroke: SvgStroke? = null, evenOdd: Boolean = false): SvgElement =
        shape(fill, stroke, "path", "fill-rule" to if (evenOdd) "evenodd" else null, "d" to checkedPathData(d))

    /** The shape of [path]. */
    public fun path(path: KitePath, fill: SvgPaint? = null, stroke: SvgStroke? = null, evenOdd: Boolean = false): SvgElement =
        path(checkedPathData(path), fill, stroke, evenOdd)

    /* Text and images. */

    /**
     * Text with the left end of its baseline at ([x], [y]), or its middle or right end as [anchor] says.
     * [spans] adds parts in another style, and text along a path.
     *
     * [fontFamily] is a list as in CSS, such as `"Georgia, serif"`. Whoever opens the image needs the font, so
     * end the list with `serif`, `sans-serif` or `monospace`. Spaces in a row count as one.
     */
    public fun text(
        text: String, x: Double, y: Double, fontSize: Double, fontFamily: String? = null, bold: Boolean = false, italic: Boolean = false,
        anchor: SvgTextAnchor = SvgTextAnchor.Start, fill: SvgPaint? = null, stroke: SvgStroke? = null, spans: SvgTextScope.() -> Unit = {},
    ): SvgElement {
        requireSize("The font size", fontSize)
        val element = shape(
            fill, stroke, "text", "x" to number(x), "y" to number(y), "font-family" to fontFamily, "font-size" to number(fontSize),
            "font-weight" to if (bold) "bold" else null, "font-style" to if (italic) "italic" else null,
            "text-anchor" to anchor.takeIf { it != SvgTextAnchor.Start }?.value,
        )
        if (text.isNotEmpty()) element.xml.append(XmlText(text))
        SvgTextScope(element.xml, home).spans()
        return element
    }

    /**
     * The image file [bytes] in a box: a PNG, a JPEG, a GIF, a WebP or an SVG. The file goes into the
     * image as it is.
     */
    public fun image(bytes: ByteArray, x: Double, y: Double, width: Double, height: Double, fit: SvgFit = SvgFit.Contain): SvgElement {
        requireSize("The width", width); requireSize("The height", height)
        val type = KiteMediaType.ofBytes(bytes)
        require(type != null && type.startsWith("image/")) { "The bytes are no image that is known" }
        return image("data:$type;base64,${Base64.encode(bytes)}", x, y, width, height, fit)
    }

    /** The image at the address [href]. Many programs show no image that is outside the file, and no browser does for an SVG in an `<img>`. */
    public fun image(href: String, x: Double, y: Double, width: Double, height: Double, fit: SvgFit = SvgFit.Contain): SvgElement {
        requireSize("The width", width); requireSize("The height", height)
        return add(
            "image", "x" to unlessZero(x), "y" to unlessZero(y), "width" to number(width), "height" to number(height),
            "preserveAspectRatio" to fitValue(fit), "href" to href,
        )
    }

    /* Structure. */

    /** Elements that belong together, with what applies to them as a whole. */
    public fun group(
        transform: KiteMatrix? = null, opacity: Double = 1.0, blendMode: KiteBlendMode = KiteBlendMode.Normal,
        clip: SvgClip? = null, mask: SvgMask? = null, content: SvgScope.() -> Unit,
    ): SvgElement {
        val element = add("g")
        if (transform != null) element.transform = transform
        element.opacity = opacity
        element.blendMode = blendMode
        element.setClip(clip)
        element.setMask(mask)
        SvgScope(element.xml, home).content()
        return element
    }

    /** Elements that open the address [href] when somebody clicks one. */
    public fun link(href: String, content: SvgScope.() -> Unit): SvgElement {
        require(href.isNotBlank()) { "The link has no address" }
        val element = add("a", "href" to href)
        SvgScope(element.xml, home).content()
        return element
    }

    /**
     * A drawing that shows only where [use] places it. A [viewBox] lets each use give it another
     * size, and [fit] says how it goes into that size.
     */
    public fun symbol(viewBox: KiteRectangle? = null, fit: SvgFit = SvgFit.Contain, content: SvgScope.() -> Unit): SvgSymbol =
        SvgSymbol(define("symbol", "symbol", "viewBox" to viewBox?.let(::viewBoxValue), "preserveAspectRatio" to fitValue(fit), content = content))

    /** Draws [symbol] with its top left corner at ([x], [y]), in the size given or in that of the whole image. */
    public fun use(symbol: SvgSymbol, x: Double = 0.0, y: Double = 0.0, width: Double? = null, height: Double? = null): SvgElement =
        use(symbol.id, x, y, width, height)

    /** Draws the element with the id [id] once more, moved by ([x], [y]). */
    public fun use(id: String, x: Double = 0.0, y: Double = 0.0, width: Double? = null, height: Double? = null): SvgElement {
        width?.let { requireSize("The width", it) }
        height?.let { requireSize("The height", it) }
        return add(
            "use", "href" to "#$id", "x" to unlessZero(x), "y" to unlessZero(y),
            "width" to width?.let(::number), "height" to height?.let(::number),
        )
    }

    /** [markup] as it is, for what has no call here. It has to be well formed, and its ids new in the image. */
    public fun raw(markup: String): List<SvgElement> {
        val before = parent.children.size
        home.append(parent, markup)
        return parent.children.drop(before).filterIsInstance<XmlElement>().map(::SvgElement)
    }

    /**
     * What [draw] draws on a canvas of [width] by [height], as a group. It gets the matrix to draw with, so
     * the page of any document goes into the image this way:
     *
     * ```kotlin
     * canvas(page.displayWidth, page.displayHeight) { page.renderTo(this, it.concat(page.displayToDeviceBase())) }
     * ```
     */
    public fun canvas(width: Double, height: Double, options: SvgOptions = SvgOptions(), draw: KiteCanvas.(ctm: KiteMatrix) -> Unit): SvgElement {
        val list = SvgCanvas.recorder(width, height, options)
        list.draw(KiteMatrix.IDENTITY)
        val writer = SvgWriter(options, KiteRectangle(0.0, 0.0, width, height), home.ids)
        writer.write(list.items)
        val element = add("g")
        val defs = home.element("defs")
        fun fill(target: XmlElement, markup: CharSequence) {
            if (markup.isEmpty()) return
            target.appendMarkup("\n$markup")
            if (home.prefix.isNotEmpty()) for (e in target.descendants()) e.name = home.prefix + e.name
        }
        fill(defs, writer.defs)
        home.pending.addAll(defs.elements.onEach { it.remove() })
        fill(element.xml, writer.body)
        return element
    }

    /* Definitions. */

    /** Colours along the line from ([x1], [y1]) to ([x2], [y2]). [transform] maps the gradient into its [space]. */
    public fun linearGradient(
        x1: Double, y1: Double, x2: Double, y2: Double, spread: SvgSpread = SvgSpread.Pad, transform: KiteMatrix? = null,
        space: SvgSpace = SvgSpace.User, stops: SvgStops.() -> Unit,
    ): SvgPaint = gradient(
        "linearGradient", stops, "gradientUnits" to space.value.takeIf { space == SvgSpace.User },
        "x1" to number(x1), "y1" to number(y1), "x2" to number(x2), "y2" to number(y2),
        "spreadMethod" to spread.value.takeIf { spread != SvgSpread.Pad }, "gradientTransform" to transform?.let(::matrix),
    )

    /**
     * Colours from the focal point ([fx], [fy]) out to the circle of radius [r] around ([cx], [cy]). [fr] is
     * the radius of the circle around the focal point where the colours start.
     */
    public fun radialGradient(
        cx: Double, cy: Double, r: Double, fx: Double = cx, fy: Double = cy, fr: Double = 0.0, spread: SvgSpread = SvgSpread.Pad,
        transform: KiteMatrix? = null, space: SvgSpace = SvgSpace.User, stops: SvgStops.() -> Unit,
    ): SvgPaint {
        requireSize("The radius", r); requireSize("fr", fr)
        return gradient(
            "radialGradient", stops, "gradientUnits" to space.value.takeIf { space == SvgSpace.User },
            "cx" to number(cx), "cy" to number(cy), "r" to number(r),
            "fx" to if (fx == cx) null else number(fx), "fy" to if (fy == cy) null else number(fy), "fr" to unlessZero(fr),
            "spreadMethod" to spread.value.takeIf { spread != SvgSpread.Pad }, "gradientTransform" to transform?.let(::matrix),
        )
    }

    /**
     * A tile of [width] by [height] with its first corner at ([x], [y]), again and again in all directions.
     * [space] is that of the tile. What [content] draws is always in the units of the element that is painted.
     */
    public fun pattern(
        x: Double, y: Double, width: Double, height: Double, transform: KiteMatrix? = null, space: SvgSpace = SvgSpace.User, content: SvgScope.() -> Unit,
    ): SvgPaint {
        requireSize("The width", width); requireSize("The height", height)
        return SvgPaint(
            "url(#" + define(
                "pattern", "pattern", "patternUnits" to space.value.takeIf { space == SvgSpace.User },
                "x" to unlessZero(x), "y" to unlessZero(y), "width" to number(width), "height" to number(height),
                "patternTransform" to transform?.let(::matrix), content = content,
            ) + ")",
        )
    }

    /** Shows an element only inside the shapes and the text that [content] draws. Their colours do not count. */
    public fun clipPath(space: SvgSpace = SvgSpace.User, content: SvgScope.() -> Unit): SvgClip =
        SvgClip(define("clipPath", "clip", "clipPathUnits" to space.value.takeIf { space != SvgSpace.User }, content = content))

    /**
     * Shows an element as far as what [content] draws is light: white all of it, black nothing. With [alpha],
     * as far as it is opaque. The mask ends at [region], in the units of the element, or a tenth
     * outside the box of the element when that is null.
     */
    public fun mask(alpha: Boolean = false, region: KiteRectangle? = null, content: SvgScope.() -> Unit): SvgMask {
        val r = region?.normalized()
        return SvgMask(
            define(
                "mask", "mask", "mask-type" to if (alpha) "alpha" else null, "maskUnits" to r?.let { SvgSpace.User.value },
                "x" to r?.let { number(it.left) }, "y" to r?.let { number(it.bottom) }, "width" to r?.let { number(it.width) }, "height" to r?.let { number(it.height) },
                content = content,
            ),
        )
    }

    /**
     * A mark for [SvgElement.setMarkers], [width] by [height] times the width of the line, or in the units of the
     * line when [scalesWithLine] is false. The point ([refX], [refY]) of [viewBox], or of the mark when that is null, lies on
     * the point of the line. [angle] turns it, in degrees. Null turns it along the line, and the one at the start
     * the other way when [reverseAtStart].
     */
    public fun marker(
        refX: Double, refY: Double, width: Double = 3.0, height: Double = 3.0, viewBox: KiteRectangle? = null, angle: Double? = null,
        reverseAtStart: Boolean = false, scalesWithLine: Boolean = true, content: SvgScope.() -> Unit,
    ): SvgMarker {
        requireSize("The width", width); requireSize("The height", height)
        return SvgMarker(
            define(
                "marker", "marker", "viewBox" to viewBox?.let(::viewBoxValue), "refX" to number(refX), "refY" to number(refY),
                "markerWidth" to number(width), "markerHeight" to number(height),
                "markerUnits" to if (scalesWithLine) null else "userSpaceOnUse",
                "orient" to if (angle != null) unlessZero(angle) else if (reverseAtStart) "auto-start-reverse" else "auto", content = content,
            ),
        )
    }

    /* What the calls share. */

    private fun add(name: String, vararg attributes: Pair<String, String?>): SvgElement =
        SvgElement(home.element(name, *attributes).also { parent.append(it) })

    private fun shape(fill: SvgPaint?, stroke: SvgStroke?, name: String, vararg attributes: Pair<String, String?>): SvgElement =
        add(name, *attributes).also { if (fill != null) it.setFill(fill); if (stroke != null) it.setStroke(stroke) }

    private fun define(name: String, idPrefix: String, vararg attributes: Pair<String, String?>, content: SvgScope.() -> Unit): String {
        val element = home.element(name, "id" to "", *attributes)
        SvgScope(element, home).content()
        return home.define(element, idPrefix)
    }

    private fun gradient(name: String, stops: SvgStops.() -> Unit, vararg attributes: Pair<String, String?>): SvgPaint {
        val all = SvgStops().apply(stops).stops
        require(all.isNotEmpty()) { "A gradient needs a stop" }
        val element = home.element(name, "id" to "", *attributes)
        for (s in all) element.append(
            home.element("stop", "offset" to number(s.offset), "stop-color" to s.color.toHex(), "stop-opacity" to if (s.opacity < 1.0) number(s.opacity) else null),
        )
        return SvgPaint("url(#${home.define(element, "gradient")})")
    }

    private fun matrix(m: KiteMatrix): String {
        for (v in doubleArrayOf(m.a, m.b, m.c, m.d, m.e, m.f)) number(v)
        return m.toTransform()
    }

    private fun unlessZero(v: Double): String? = number(v).takeIf { it != "0" }

    private fun pointList(points: DoubleArray): String {
        require(points.size >= 4 && points.size % 2 == 0) { "There are ${points.size} numbers, and two points or more need x and y each" }
        return (points.indices step 2).joinToString(" ") { "${number(points[it])},${number(points[it + 1])}" }
    }
}

internal fun viewBoxValue(box: KiteRectangle): String {
    val b = box.normalized()
    require(b.width > 0.0 && b.height > 0.0) { "The view box $box is empty" }
    return "${number(b.left)} ${number(b.bottom)} ${number(b.width)} ${number(b.height)}"
}

internal fun fitValue(fit: SvgFit): String? = fit.value.takeIf { it != SvgFit.Contain.value }

/** Adds parts to a text, for [SvgScope.text]. */
public class SvgTextScope internal constructor(private val parent: XmlElement, private val home: SvgHome) {

    /** More text in the style that is there. */
    public fun text(text: String) {
        if (text.isNotEmpty()) parent.append(XmlText(text))
    }

    /**
     * Text in a style of its own. What is null stays as it is around it. [x] and [y] start it at another
     * place, and [dx] and [dy] move it from where it would go.
     */
    public fun span(
        text: String, x: Double? = null, y: Double? = null, dx: Double? = null, dy: Double? = null, fontSize: Double? = null, fontFamily: String? = null,
        bold: Boolean? = null, italic: Boolean? = null, fill: SvgPaint? = null, stroke: SvgStroke? = null, spans: SvgTextScope.() -> Unit = {},
    ): SvgElement {
        fontSize?.let { requireSize("The font size", it) }
        val element = home.element(
            "tspan", "x" to x?.let(::number), "y" to y?.let(::number), "dx" to dx?.let(::number), "dy" to dy?.let(::number),
            "font-family" to fontFamily, "font-size" to fontSize?.let(::number),
            "font-weight" to bold?.let { if (it) "bold" else "normal" }, "font-style" to italic?.let { if (it) "italic" else "normal" },
        )
        if (text.isNotEmpty()) element.append(XmlText(text))
        parent.append(element)
        SvgTextScope(element, home).spans()
        return SvgElement(element).also { if (fill != null) it.setFill(fill); if (stroke != null) it.setStroke(stroke) }
    }

    /** Text in a [span] that opens the address [href]. */
    public fun link(href: String, text: String): SvgElement {
        require(href.isNotBlank()) { "The link has no address" }
        val element = home.element("a", "href" to href)
        element.append(XmlText(text))
        parent.append(element)
        return SvgElement(element)
    }

    /** Text along the path data [d], from [startOffset] units after its start. The path itself does not show. */
    public fun onPath(text: String, d: String, startOffset: Double = 0.0): SvgElement {
        val id = home.define(home.element("path", "id" to "", "d" to checkedPathData(d)), "path")
        val element = home.element("textPath", "href" to "#$id", "startOffset" to number(startOffset).takeIf { it != "0" })
        if (text.isNotEmpty()) element.append(XmlText(text))
        parent.append(element)
        return SvgElement(element)
    }

    /** Text along [path]. */
    public fun onPath(text: String, path: KitePath, startOffset: Double = 0.0): SvgElement = onPath(text, checkedPathData(path), startOffset)
}
