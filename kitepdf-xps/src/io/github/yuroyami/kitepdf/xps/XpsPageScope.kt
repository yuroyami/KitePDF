package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteGradientSpread
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.core.xml.XmlEscape

/**
 * Draws one page, for [XpsBuilder.page], a stamp of [XpsEditor], and a [XpsBrush.Visual].
 *
 * Every number is in points, from the top left of the page with y down, as `KitePage.displayWidth`
 * counts. What is drawn later covers what was drawn before.
 *
 * ```kotlin
 * val font = font(ttfBytes)
 * text("Hello", x = 72.0, y = 100.0, font = font, size = 24.0)
 * path("M72 120L300 120", stroke = XpsStroke(RgbColor.BLACK, width = 2.0))
 * link("https://example.org") { text("example.org", 72.0, 150.0, font, 12.0) }
 * ```
 */
public class XpsPageScope internal constructor(
    internal val draft: XpsPageDraft,
    private var out: XpsMarkup,
    /** Inside a visual brush and a dictionary, where nothing can have a name or a link. */
    private val inBrush: Boolean = false,
) {
    /** The width of the page. */
    public val width: Double get() = draft.width

    /** The height of the page. */
    public val height: Double get() = draft.height

    /** The part of the page that has content, for a printer. Null says nothing. */
    public var contentBox: KiteRectangle?
        get() = draft.contentBox
        set(value) {
            val b = value?.normalized()
            require(b == null || (b.left >= 0 && b.bottom >= 0 && b.right <= width && b.top <= height)) { "The content box $b leaves the page of $width by $height points" }
            draft.contentBox = b
        }

    /** The page with what is cut off around it, so it starts at 0 or before and ends at the edge or after it. Null when nothing is. */
    public var bleedBox: KiteRectangle?
        get() = draft.bleedBox
        set(value) {
            val b = value?.normalized()
            require(b == null || (b.left <= 0 && b.bottom <= 0 && b.right >= width && b.top >= height)) { "The bleed box $b does not hold the page of $width by $height points" }
            draft.bleedBox = b
        }

    /** The BCP 47 tag of the language of the page. Null takes the one of the document. */
    public var language: String?
        get() = draft.language
        set(value) { draft.language = value }

    /** A name for the page, which [XpsLink.Name] leads to. */
    public var name: String?
        get() = draft.name
        set(value) {
            if (value == draft.name) return
            requirePlace("A page name")
            draft.name?.let { draft.entry.names.remove(it); draft.entry.linkTargets.remove(it) }
            draft.name = null
            if (value != null) { draft.addName(value); draft.name = value }
        }

    /** The settings for a printer that this page needs, as a `PrintTicket` document. */
    public var printTicket: ByteArray?
        get() = draft.printTicket
        set(value) { requirePlace("A print ticket"); draft.printTicket = value?.also(::requirePrintTicket) }

    /** The font in the file [bytes]. The same array gives the same font, however often it is asked for. */
    public fun font(bytes: ByteArray): XpsTypeface = draft.pool.load(bytes)

    /* Drawing. */

    /**
     * Draws a path in the abbreviated syntax of XPS, which is that of SVG for `M`, `L`, `H`, `V`,
     * `C`, `Q`, `S`, `A` and `Z` (ECMA-388, 11.2.3). `F1` at the start sets the nonzero fill rule.
     *
     * @param name what a link can lead to, by [XpsLink.Name].
     * @param description what the drawing shows, for a reader who cannot see it. A line or a frame needs none,
     *   and a drawing of several paths has it on the [group] around them.
     * @param longDescription more about it than a name should hold (ECMA-388, 16.4.3).
     */
    public fun path(
        data: String, fill: XpsBrush? = null, stroke: XpsStroke? = null, name: String? = null,
        description: String? = null, longDescription: String? = null,
    ) {
        require(DATA.matches(data)) { "\"${data.take(60)}\" is not path data: it starts with M" }
        val geometry = XpsPaths.parse(data)
        path(geometry.path, fill, stroke, geometry.evenOdd, name, description, longDescription)
    }

    /** Draws [path]. [description] and [longDescription] say what it shows, for a reader who cannot see it. */
    public fun path(
        path: KitePath, fill: XpsBrush? = null, stroke: XpsStroke? = null, evenOdd: Boolean = false, name: String? = null,
        description: String? = null, longDescription: String? = null,
    ) {
        val data = path.data(TO_UNITS, evenOdd)
        if (data.isEmpty() || (fill == null && stroke == null)) return
        element("Path", name) {
            attribute("Data", data)
            describe(description, longDescription)
            stroke?.let(::strokeAttributes)
            fill?.let { brush("Path.Fill", "Fill", it) }
            stroke?.let { brush("Path.Stroke", "Stroke", it.brush) }
        }
    }

    /** Draws a rectangle. */
    public fun rectangle(x: Double, y: Double, width: Double, height: Double, fill: XpsBrush? = null, stroke: XpsStroke? = null, name: String? = null) {
        path(KitePath.Builder().apply { rectangle(x, y, width, height) }.build(), fill, stroke, name = name)
    }

    /**
     * Draws one line of text with its baseline from ([x], [y]), and gives its width.
     *
     * The characters go through the character map of [font], with its kerning and its accents.
     * Right-to-left text comes out in its order. A script whose letters change by their neighbours,
     * such as Arabic, needs a shaper: see [glyphs].
     *
     * @param rightToLeft the direction of the line, for one that has both. Null takes it from the first letter.
     */
    public fun text(
        text: String, x: Double, y: Double, font: XpsTypeface, size: Double, fill: XpsBrush = XpsBrush.Black,
        style: XpsStyleSimulation = XpsStyleSimulation.None, kerning: Boolean = true, rightToLeft: Boolean? = null, name: String? = null,
    ): Double {
        val runs = layoutText(font, text, kerning, rightToLeft, style.isBold)
        requireSize(size)
        var at = x
        val draw = {
            for (run in runs) {
                val width = run.width * size / 100.0
                run(run.glyphs, if (run.rightToLeft) at + width else at, y, font, size, fill, style, run.rightToLeft, sideways = false, name.takeIf { runs.size == 1 }, null)
                at += width
            }
        }
        // A line of several directions is several elements, which take one name together.
        if (runs.size > 1 && name != null) group(name = name) { draw() } else draw()
        return at - x
    }

    /** The width that [text] gives, without drawing it. */
    public fun textWidth(text: String, font: XpsTypeface, size: Double, style: XpsStyleSimulation = XpsStyleSimulation.None, kerning: Boolean = true): Double =
        layoutText(font, text, kerning, null, style.isBold).sumOf { it.width } * size / 100.0

    /**
     * Draws glyphs that the caller has shaped, from ([x], [y]) on the baseline, in the order of
     * their text. A run that is [rightToLeft] starts at its right end.
     *
     * @param sideways turns each glyph a quarter to the left and hangs it from the middle of its top,
     *   for vertical text inside a [group] that turns the line to the right. Such a run goes left to right.
     * @param language the BCP 47 tag of the run, when it is not that of the page.
     */
    public fun glyphs(
        glyphs: List<XpsGlyph>, x: Double, y: Double, font: XpsTypeface, size: Double, fill: XpsBrush = XpsBrush.Black,
        style: XpsStyleSimulation = XpsStyleSimulation.None, rightToLeft: Boolean = false, sideways: Boolean = false,
        name: String? = null, language: String? = null,
    ) {
        requireSize(size)
        require(!(rightToLeft && sideways)) { "Sideways text runs left to right (ECMA-388, 12.1.6)" }
        var pen = 0.0
        val run = glyphs.map { g ->
            require(g.gid in 0 until font.glyphCount) { "The font has ${font.glyphCount} glyphs, so there is no glyph ${g.gid}" }
            require(g.advance >= 0.0) { "An advance cannot go back. Move a glyph with xOffset, or use rightToLeft" }
            XpsRunGlyph(g.gid, g.text, pen, pen + g.advance / 10.0, g.xOffset / 10.0, g.yOffset / 10.0).also { pen = it.next }
        }
        run(run, x, y, font, size, fill, style, rightToLeft, sideways, name, language)
    }

    private fun run(
        run: List<XpsRunGlyph>, x: Double, y: Double, font: XpsTypeface, size: Double, fill: XpsBrush,
        style: XpsStyleSimulation, rtl: Boolean, sideways: Boolean, name: String?, language: String?,
    ) {
        if (run.isEmpty()) return
        val part = draft.pool.part(font)
        for (g in run) part.use(g.gid, g.text.takeIf { it.isNotEmpty() }?.let { t -> codePointAt(t, 0).takeIf { t.length == if (it > 0xFFFF) 2 else 1 } })
        draft.fonts += part
        element("Glyphs", name) {
            attribute("OriginX", units(x)); attribute("OriginY", units(y))
            attribute("FontRenderingEmSize", units(size))
            attributes.add(" FontUri=\"").later { partUri(part.part) }.add("\"")
            attributes.add(runAttributes(part, run, style.isBold, sideways))
            if (rtl) attribute("BidiLevel", "1")
            if (sideways) attribute("IsSideways", "true")
            style.markup?.let { attribute("StyleSimulations", it) }
            language?.let { attribute("xml:lang", languageTag(it)) }
            brush("Glyphs.Fill", "Fill", fill)
        }
    }

    /**
     * Draws the picture in the file [bytes] into a rectangle.
     *
     * @param description what the picture shows, in a few words, for a reader who cannot see it.
     * @param longDescription more about it, such as what a chart says, which is heard after [description].
     */
    public fun image(
        bytes: ByteArray, x: Double, y: Double, width: Double, height: Double, description: String? = null, name: String? = null,
        longDescription: String? = null,
    ): Unit = image(XpsImage.of(bytes), x, y, width, height, description, name, longDescription)

    /** Draws [image] into a rectangle. */
    public fun image(
        image: XpsImage, x: Double, y: Double, width: Double, height: Double, description: String? = null, name: String? = null,
        longDescription: String? = null,
    ) {
        val box = KiteRectangle(x, y, x + width, y + height)
        element("Path", name) {
            attribute("Data", KitePath.Builder().apply { rectangle(x, y, width, height) }.build().data(TO_UNITS, evenOdd = true))
            describe(description, longDescription)
            brush("Path.Fill", "Fill", XpsBrush.Image(image, box))
        }
    }

    /* What holds others. */

    /**
     * Draws [draw] as one thing.
     *
     * @param opacity from 0 to 1, for all of it together, so that what overlaps inside does not show through.
     * @param mask a brush whose opacity becomes that of what is under it. Its colours do not matter.
     * @param clip where the content shows, in the space inside [transform]. [clipEvenOdd] is its fill rule.
     * @param transform goes from the space of the content to the one around it.
     * @param description what it shows, in a few words, for a reader who cannot see it.
     * @param longDescription more about it, which is heard after [description].
     */
    public fun group(
        opacity: Double = 1.0, mask: XpsBrush? = null, clip: KitePath? = null, clipEvenOdd: Boolean = false,
        transform: KiteMatrix? = null, name: String? = null, description: String? = null, longDescription: String? = null,
        draw: XpsPageScope.() -> Unit,
    ) {
        require(opacity in 0.0..1.0) { "An opacity goes from 0 to 1, not $opacity" }
        val inner = nested { draw() }
        // An empty clip shows nothing, and has no markup.
        if (inner.isEmpty || clip?.isEmpty() == true) return
        element("Canvas", name) {
            if (opacity < 1.0) attribute("Opacity", opacity.toPlainDecimal(4))
            transform?.let { attribute("RenderTransform", invertible(it).inUnits().markup()) }
            clip?.let { attribute("Clip", it.data(TO_UNITS, clipEvenOdd)) }
            describe(description, longDescription)
            mask?.let { brush("Canvas.OpacityMask", "OpacityMask", it) }
            children.add(inner)
        }
    }

    /** Makes what [draw] draws a link to an address outside the document, such as `https://example.org`. */
    public fun link(uri: String, draw: XpsPageScope.() -> Unit): Unit = link(XpsLink.Address(uri), draw)

    /** Makes what [draw] draws a link to [target]. */
    public fun link(target: XpsLink, draw: XpsPageScope.() -> Unit) {
        requirePlace("A link")
        val inner = nested { draw() }
        if (inner.isEmpty) return
        val to = draft.bind(target)
        element("Canvas", null) {
            attributes.later { draft.address(to)?.let { " FixedPage.NavigateUri=\"${XmlEscape.attribute(it)}\"" }.orEmpty() }
            children.add(inner)
        }
    }

    /**
     * Says what [draw] draws is, so that a reader can go through the page in order, whatever order
     * it was drawn in (ECMA-388, 16.1).
     *
     * A list holds items, a table rows and a row cells. The other blocks are in them, in a section,
     * or on their own. What is drawn right in an item, a cell or a section counts as a paragraph.
     *
     * @param rowSpan how many rows a table cell covers.
     * @param columnSpan how many columns a table cell covers.
     */
    public fun block(kind: XpsBlock, rowSpan: Int = 1, columnSpan: Int = 1, draw: XpsPageScope.() -> Unit) {
        requirePlace("The reading order")
        require(!draft.isStamp) { "What goes on a page that is there already comes after or before its content in the reading order" }
        val above = story
        val at = above?.block
        val fits = when (kind) {
            XpsBlock.Header, XpsBlock.Footer -> above == null
            XpsBlock.Section -> at == null || at == XpsBlock.Header || at == XpsBlock.Footer
            XpsBlock.ListItem -> at == XpsBlock.List
            XpsBlock.TableRow -> at == XpsBlock.Table
            XpsBlock.TableCell -> at == XpsBlock.TableRow
            else -> at !in setOf(XpsBlock.List, XpsBlock.Table, XpsBlock.TableRow, XpsBlock.Paragraph, XpsBlock.Figure)
        }
        require(fits) { "A $kind cannot be in ${if (at == null) "the page itself" else "a $at"}" }
        require(rowSpan >= 1 && columnSpan >= 1) { "A cell covers one row and one column at least" }
        val spans = if (kind != XpsBlock.TableCell) "" else (if (rowSpan > 1) " RowSpan=\"$rowSpan\"" else "") + if (columnSpan > 1) " ColumnSpan=\"$columnSpan\"" else ""
        val node = XpsStoryNode(kind, spans)
        when {
            above != null -> above.children += node
            kind == XpsBlock.Header || kind == XpsBlock.Footer -> draft.fragments += node
            else -> (draft.fragments.firstOrNull { it.block == null } ?: XpsStoryNode(null).also { draft.fragments += it }).children += node
        }
        story = node
        try { draw() } finally { story = above }
    }

    /**
     * Puts [brush] into the resource dictionary of the page and gives a brush that refers to it. For
     * a gradient or a picture that many elements use, which is then in the page once.
     */
    public fun shared(brush: XpsBrush): XpsBrush {
        if (brush is XpsBrush.Shared) return brush
        val key = "B${++draft.keys}"
        // Written on its own first, because a visual brush can put a brush of its own into the dictionary.
        val markup = XpsMarkup().also { writeBrush(it, brush, key) }
        draft.dictionary.add(markup)
        return XpsBrush.Shared(draft, key, brush)
    }

    /**
     * Draws a page of any document, such as an SVG logo or a page of a PDF, with its top left at
     * ([x], [y]) and [scale] times its size. Text stays text, and text that the page has and does not draw goes
     * along unseen. See [XpsCanvas] for what becomes pixels.
     */
    public fun page(page: KitePage, x: Double = 0.0, y: Double = 0.0, scale: Double = 1.0) {
        require(scale > 0.0) { "A scale is above 0, not $scale" }
        val place = KiteMatrix(scale, 0.0, 0.0, scale, x, y)
        canvas(KiteRectangle(x, y, x + page.displayWidth * scale, y + page.displayHeight * scale)) {
            page.renderTo(it, place.concat(page.displayToDeviceBase()))
            it.unpaintedTextOf(page, place)
        }
    }

    /**
     * Gives [draw] a canvas to draw on, whose device space is points of this page. What is drawn
     * outside [bounds] is left out.
     */
    public fun canvas(bounds: KiteRectangle = KiteRectangle(0.0, 0.0, width, height), draw: (XpsCanvas) -> Unit) {
        val canvas = XpsCanvas(this, bounds)
        draw(canvas)
        val markup = XpsMarkup()
        canvas.finish(markup)
        if (markup.isEmpty) return
        if (story == null) out.add(markup) else element("Canvas", null) { children.add(markup) }
    }

    /* Writing. */

    private var story: XpsStoryNode? = null

    private fun requirePlace(what: String) = require(!inBrush) { "$what has no place inside a brush" }

    private fun requireSize(size: Double) = require(size > 0.0 && size.isFinite()) { "Text needs a size above 0, not $size" }

    /** What [draw] draws, apart. An element inside another is a part of that one for the reading order. */
    private fun nested(draw: () -> Unit): XpsMarkup {
        val before = out
        val order = story
        val inner = XpsMarkup()
        out = inner
        // An element around it gets the name, so what is inside needs none.
        story = null
        try { draw() } finally { out = before; story = order }
        return inner
    }

    /** An element under construction, whose property elements go before its content. */
    internal inner class Element {
        val attributes = XpsMarkup()
        val properties = XpsMarkup()
        val children = XpsMarkup()

        fun attribute(name: String, value: String) { attributes.add(" ").add(name).add("=\"").add(XmlEscape.attribute(value)).add("\"") }

        /** The short and the long text alternative of a path or a canvas (ECMA-388, 16.4.3). `Glyphs` has none, because its text speaks. */
        fun describe(short: String?, long: String?) {
            short?.let { attribute("AutomationProperties.Name", plainText(it)) }
            long?.let { attribute("AutomationProperties.HelpText", plainText(it)) }
        }

        /** [brush] as the attribute [attribute], or as the property element [property] when it needs more than one word. */
        fun brush(property: String, attribute: String, brush: XpsBrush) {
            when {
                brush is XpsBrush.Shared -> {
                    require(brush.page === draft) { "The brush is in the dictionary of another page" }
                    attribute(attribute, "{StaticResource ${brush.key}}")
                }
                brush is XpsBrush.Solid -> attribute(attribute, hex(brush.color, brush.opacity))
                else -> { properties.add("<$property>"); writeBrush(properties, brush, null); properties.add("</$property>") }
            }
        }

        fun strokeAttributes(stroke: XpsStroke) {
            attribute("StrokeThickness", (stroke.width * UNITS_PER_POINT).toPlainDecimal(4))
            if (stroke.startCap != XpsLineCap.Flat) attribute("StrokeStartLineCap", stroke.startCap.name)
            if (stroke.endCap != XpsLineCap.Flat) attribute("StrokeEndLineCap", stroke.endCap.name)
            if (stroke.join != XpsLineJoin.Miter) attribute("StrokeLineJoin", stroke.join.name)
            else if (stroke.miterLimit != 10.0) attribute("StrokeMiterLimit", stroke.miterLimit.toPlainDecimal(4))
            val dashes = stroke.dashes?.takeIf { d -> d.any { it > 0.0 } } ?: return
            attribute("StrokeDashArray", dashMarkup(dashes, stroke.width))
            if (stroke.dashOffset != 0.0) attribute("StrokeDashOffset", (stroke.dashOffset / stroke.width).toPlainDecimal(5))
            if (stroke.dashCap != XpsLineCap.Flat) attribute("StrokeDashCap", stroke.dashCap.name)
        }
    }

    internal fun element(tag: String, name: String?, build: Element.() -> Unit) {
        var given = name
        if (given != null) { requirePlace("A name"); draft.addName(given) }
        // The reading order names every element that is not inside a named one.
        story?.let { node ->
            var home = node
            if (node.block in CONTAINERS) home = XpsStoryNode(XpsBlock.Paragraph).also { node.children += it }
            require(home.block == XpsBlock.Paragraph || home.block == XpsBlock.Figure) { "A ${node.block} holds other blocks, and nothing is drawn right in it" }
            val label = given?.takeIf { it[0] != '_' } ?: run {
                require(given == null) { "The name $given starts with _, which the reading order does not take" }
                draft.pool.nextName().also { draft.entry.names += it }
            }
            given = label
            home.names += label
        }
        val e = Element().apply(build)
        out.add("<").add(tag).add(e.attributes)
        given?.let { out.add(" Name=\"").add(XmlEscape.attribute(it)).add("\"") }
        if (e.properties.isEmpty && e.children.isEmpty) out.add("/>") else out.add(">").add(e.properties).add(e.children).add("</").add(tag).add(">")
    }

    private fun writeBrush(out: XpsMarkup, brush: XpsBrush, key: String?) {
        val head = StringBuilder()
        fun attribute(name: String, value: String) { head.append(' ').append(name).append("=\"").append(XmlEscape.attribute(value)).append('"') }
        key?.let { attribute("x:Key", it) }
        fun common() {
            require(brush.opacity in 0.0..1.0) { "An opacity goes from 0 to 1, not ${brush.opacity}" }
            if (brush.opacity < 1.0) attribute("Opacity", brush.opacity.toPlainDecimal(4))
            brush.transform?.let { attribute("Transform", invertible(it).inUnits().markup()) }
        }
        fun gradient(tag: String, stops: List<XpsGradientStop>, spread: KiteGradientSpread, linearLight: Boolean) {
            attribute("MappingMode", "Absolute")
            attribute("SpreadMethod", when (spread) { KiteGradientSpread.Pad -> "Pad"; KiteGradientSpread.Reflect -> "Reflect"; KiteGradientSpread.Repeat -> "Repeat" })
            attribute("ColorInterpolationMode", if (linearLight) "ScRgbLinearInterpolation" else "SRgbLinearInterpolation")
            common()
            out.add("<$tag$head><$tag.GradientStops>")
            for (s in stops) out.add("<GradientStop Color=\"${hex(s.color, s.alpha)}\" Offset=\"${s.offset.toPlainDecimal(6)}\"/>")
            out.add("</$tag.GradientStops></$tag>")
        }
        fun tile(viewbox: KiteRectangle, viewport: KiteRectangle, tile: XpsTileMode) {
            attribute("Viewbox", viewbox.markup()); attribute("Viewport", viewport.inUnits().markup())
            if (tile != XpsTileMode.None) attribute("TileMode", tile.name)
            attribute("ViewboxUnits", "Absolute"); attribute("ViewportUnits", "Absolute")
            common()
        }
        when (brush) {
            is XpsBrush.Solid -> { attribute("Color", hex(brush.color)); common(); out.add("<SolidColorBrush$head/>") }
            is XpsBrush.LinearGradient -> {
                attribute("StartPoint", "${units(brush.x0)},${units(brush.y0)}"); attribute("EndPoint", "${units(brush.x1)},${units(brush.y1)}")
                gradient("LinearGradientBrush", brush.stops, brush.spread, brush.linearLight)
            }
            is XpsBrush.RadialGradient -> {
                attribute("Center", "${units(brush.centerX)},${units(brush.centerY)}"); attribute("GradientOrigin", "${units(brush.focusX)},${units(brush.focusY)}")
                attribute("RadiusX", units(brush.radiusX)); attribute("RadiusY", units(brush.radiusY))
                gradient("RadialGradientBrush", brush.stops, brush.spread, brush.linearLight)
            }
            is XpsBrush.Image -> {
                val image = draft.pool.use(brush.image).also { draft.images += it }
                attribute("ImageSource", partUri(image.part))
                val box = brush.viewbox?.normalized() ?: KiteRectangle(0.0, 0.0, image.width.toDouble(), image.height.toDouble())
                tile(KiteRectangle(box.left * image.unitX, box.bottom * image.unitY, box.right * image.unitX, box.top * image.unitY), brush.viewport, brush.tile)
                out.add("<ImageBrush$head/>")
            }
            is XpsBrush.Visual -> {
                tile(brush.viewbox.inUnits(), brush.viewport, brush.tile)
                val inner = XpsMarkup()
                XpsPageScope(draft, inner, inBrush = true).apply(brush.draw)
                out.add("<VisualBrush$head><VisualBrush.Visual><Canvas>").add(inner).add("</Canvas></VisualBrush.Visual></VisualBrush>")
            }
            is XpsBrush.Shared -> writeBrush(out, brush.brush, key)
        }
    }

    internal companion object {
        private val CONTAINERS = setOf(XpsBlock.Section, XpsBlock.ListItem, XpsBlock.TableCell, XpsBlock.Header, XpsBlock.Footer)

        /** A move first, then the commands of ECMA-388, table 11-6, and numbers. */
        private val DATA = Regex("""\s*(F\s*[01]\s*)?[Mm][\s,0-9+\-.eEMmLlHhVvCcQqSsAaZz]*""")

        private fun invertible(m: KiteMatrix): KiteMatrix {
            require(m.invert() != null) { "The matrix $m flattens what it maps" }
            return m
        }

        /** Dashes in line widths, always an even number of them (ECMA-388, 18.6.9). */
        fun dashMarkup(dashes: List<Double>, width: Double): String =
            (if (dashes.size % 2 == 0) dashes else dashes + dashes).joinToString(" ") { (it / width).toPlainDecimal(5) }
    }
}

/** Refuses what is not a `PrintTicket` document, which a printer would stumble on. */
internal fun requirePrintTicket(xml: ByteArray) {
    val root = runCatching { io.github.yuroyami.kitepdf.core.xml.XmlDocument.parse(xml).root }.getOrNull()
    require(root?.localName == "PrintTicket") { "A print ticket is an XML document with a PrintTicket element" }
}
