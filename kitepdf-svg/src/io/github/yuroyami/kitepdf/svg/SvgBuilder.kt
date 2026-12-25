package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.compression.KiteGzip
import io.github.yuroyami.kitepdf.core.write
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlText

/**
 * Makes an SVG image of [width] by [height].
 *
 * ```kotlin
 * val svg = SvgBuilder(width = 200.0, height = 100.0)
 *     .title("A kite")
 *     .description("A red kite over a hill")
 *     .draw {
 *         val sky = linearGradient(0.0, 0.0, 0.0, 100.0) { stop(0.0, RgbColor.WHITE); stop(1.0, blue, opacity = 0.5) }
 *         rect(0.0, 0.0, 200.0, 100.0, fill = sky)
 *         link("https://example.org") {
 *             text("Fly", x = 10.0, y = 90.0, fontSize = 14.0) { span(" high", bold = true) }
 *         }
 *     }
 *     .build()
 * ```
 *
 * The same calls give the same bytes. To change an image that is there, use [SvgDocument.edit].
 *
 * @param unit the unit of the size. The drawing itself has no unit: it fills the size.
 */
public class SvgBuilder(private val width: Double, private val height: Double, private val unit: SvgUnit = SvgUnit.Pixels) {

    private val root: XmlElement
    private val content = XmlElement("g")
    private val definitions = ArrayList<XmlElement>()
    private val sheets = ArrayList<XmlElement>()
    private val home: SvgHome

    init {
        require(width > 0.0 && height > 0.0 && width.isFinite() && height.isFinite()) { "An SVG image of $width by $height is not possible: both have to be above 0" }
        root = XmlElement(
            "svg", "xmlns" to SVG_NS, "width" to number(width) + unit.suffix, "height" to number(height) + unit.suffix,
            "viewBox" to "0 0 ${number(width)} ${number(height)}",
        )
        home = SvgHome(SvgIds("kite-"), "", mapOf("xmlns" to SVG_NS), isThere = { e -> definitions.any { it === e } }, declareXlink = { root["xmlns:xlink"] = XLINK_NS })
    }

    /** The title, which a browser shows and a screen reader reads. */
    public fun title(text: String): SvgBuilder = metadata { title = text }

    /** What the image shows, for those who cannot see it. */
    public fun description(text: String): SvgBuilder = metadata { description = text }

    /** What the image says about itself. A second call starts with what the first one said. */
    public fun metadata(change: SvgMetadata.() -> Unit): SvgBuilder {
        val element = SvgMetadataElement(SvgElement(root))
        element.write(element.read(), element.read().apply(change))
        return this
    }

    /** The part of the drawing that shows, in the units of the drawing. It fills the size of the image. By default (0, 0) to the size. */
    public fun viewBox(box: KiteRectangle): SvgBuilder {
        root["viewBox"] = viewBoxValue(box)
        return this
    }

    /** How the view box goes into a size of another shape. */
    public fun fit(fit: SvgFit): SvgBuilder {
        root["preserveAspectRatio"] = fitValue(fit)
        return this
    }

    /** An attribute of the `<svg>` element, such as `class` or `role`. Null takes it out. */
    public fun attribute(name: String, value: String?): SvgBuilder {
        require(name != "xmlns" && name != "viewBox" && name != "width" && name != "height") { "$name has a call or a parameter of its own" }
        root[name] = value
        return this
    }

    /**
     * A style sheet for the image: rules of [css] for the classes and the elements in it. An attribute
     * is there for most things too, and more programs that are not browsers read it.
     */
    public fun style(css: String): SvgBuilder {
        if (css.isNotBlank()) sheets.add(XmlElement("style").also { it.append(XmlText(css)) })
        return this
    }

    /** Draws. More calls draw over what is there. */
    public fun draw(content: SvgScope.() -> Unit): SvgBuilder {
        SvgScope(this.content, home).content()
        definitions.addAll(home.pending)
        home.pending.clear()
        return this
    }

    /** The image as an `.svg` file. */
    public fun build(): ByteArray {
        val all = (sequenceOf(content) + content.descendants() + definitions.asSequence().flatMap { sequenceOf(it) + it.descendants() }).mapNotNull { it["id"] }
        val seen = HashSet<String>()
        for (id in all) require(seen.add(id)) { "Two elements have the id \"$id\"" }

        val out = StringBuilder()
        val start = root.copy()
        val notes = start.elements.map { it.markup }
        start.clear()
        start.append(XmlText("\n"))
        val (open, close) = start.markup.let { it.substringBeforeLast("\n") to it.substringAfterLast("\n") }
        out.append(open).append('\n')
        for (note in notes) out.append(note).append('\n')
        for (sheet in sheets) out.append(sheet.markup).append('\n')
        if (definitions.isNotEmpty()) {
            out.append("<defs>\n")
            for (d in definitions) out.append(d.markup).append('\n')
            out.append("</defs>\n")
        }
        for (node in content.children) out.append(node.markup).append('\n')
        out.append(close).append('\n')
        return out.toString().encodeToByteArray()
    }

    /** The image as an `.svgz` file: the same markup in gzip. */
    public fun buildCompressed(): ByteArray = KiteGzip.encode(build())

    /** Writes the `.svg` file to [sink]. */
    public fun buildTo(sink: KiteByteSink) { sink.write(build()) }
}
