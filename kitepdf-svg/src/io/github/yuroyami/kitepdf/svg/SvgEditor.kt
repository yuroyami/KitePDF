package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.compression.KiteGzip
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList.Item
import io.github.yuroyami.kitepdf.core.write
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlText

/**
 * Changes an SVG image. [SvgDocument.edit] opens one:
 *
 * ```kotlin
 * val editor = SvgDocument.open(bytes).edit()
 * editor.selectFirst("#logo > path.mark")?.setFill(SvgPaint.of(teal))
 * editor.append { text("Draft", x = 10.0, y = 20.0, fontSize = 12.0) }
 * val changed = editor.save()
 * ```
 *
 * What nobody changes stays as it was, byte for byte: elements that KitePDF does not know, comments, the
 * order of attributes and white space. A change of an attribute changes the start tag that it is in, and
 * nothing else. The document that the editor comes from does not change, and [save] can be called again
 * and again. One editor is for one thread at a time.
 */
public class SvgEditor internal constructor(private val source: ByteArray, private val packed: ByteArray?) {

    private val document: XmlDocument = XmlDocument.parse(source)
    private val original: String = document.toString()

    /** The `<svg>` element. */
    public val root: SvgElement = SvgElement(
        document.elements().firstOrNull { it.localName.equals("svg", ignoreCase = true) } ?: throw KiteFormatException("There is no <svg> element"),
    )

    private val known = HashMap<String, XmlElement>()

    /* Finding elements. */

    /** The first element with the `id` [id], or null. */
    public fun byId(id: String): SvgElement? = all().firstOrNull { it.id == id || it["xml:id"] == id }

    /** The elements called [tag], such as `path`, in the order of the markup. A prefix does not count. */
    public fun byTag(tag: String): List<SvgElement> = all().filter { it.tag == tag }.toList()

    /** The elements that have [name] in their `class`. */
    public fun byClass(name: String): List<SvgElement> = all().filter { name in it.classes }.toList()

    /**
     * The elements that a CSS [selector] takes, in the order of the markup. It knows types, `*`, `#id`,
     * `.class`, `[name]`, `[name="value"]` and the tests `~=`, `|=`, `^=`, `$=` and `*=`, the combinators
     * (a space, `>`, `+` and `~`), lists with commas, `:not()`, `:is()`, `:first-child`, `:last-child`, `:only-child`,
     * `:nth-child()`, `:nth-last-child()`, `:first-of-type`, `:last-of-type`, `:empty`, `:any-link` and `:root`. Lists
     * in brackets go up to 8 deep. An attribute with a prefix is written as in the markup: `[xlink:href^="#"]`.
     *
     * @throws IllegalArgumentException for anything else, with the place where it stops being a selector.
     */
    public fun select(selector: String): List<SvgElement> = SvgSelector.of(selector, XmlTree).let { s -> val round = SelectorRound(XmlTree); all().filter { s.matches(it.xml, round) }.toList() }

    /** The first element that [selector] takes, or null. */
    public fun selectFirst(selector: String): SvgElement? = SvgSelector.of(selector, XmlTree).let { s -> val round = SelectorRound(XmlTree); all().firstOrNull { s.matches(it.xml, round) } }

    private fun all(): Sequence<SvgElement> = sequenceOf(root) + root.descendants()

    /* Changing the tree. */

    /** Draws [content] after everything in [parent], so over it, and returns the new elements. */
    public fun append(parent: SvgElement = root, content: SvgScope.() -> Unit): List<SvgElement> {
        requireHere(parent)
        return make(parent.xml, content).onEach { parent.xml.append(it.xml, ownLine = true) }
    }

    /** Draws [content] right before [sibling], so under it, and returns the new elements. */
    public fun insertBefore(sibling: SvgElement, content: SvgScope.() -> Unit): List<SvgElement> {
        val home = parentOf(sibling)
        return make(home, content).onEach { home.insertBefore(it.xml, sibling.xml, ownLine = true) }
    }

    /** Draws [content] right after [sibling], so over it, and returns the new elements. */
    public fun insertAfter(sibling: SvgElement, content: SvgScope.() -> Unit): List<SvgElement> {
        val home = parentOf(sibling)
        var last = sibling.xml
        return make(home, content).onEach { home.insertAfter(it.xml, last, ownLine = true); last = it.xml }
    }

    /** Takes [element] out, with everything in it. A reference to it stays, and shows nothing. */
    public fun remove(element: SvgElement) {
        parentOf(element)
        element.xml.remove(ownLine = true)
    }

    /** Moves [element] into [parent], in front of [before] or after everything else there. */
    public fun move(element: SvgElement, parent: SvgElement, before: SvgElement? = null) {
        parentOf(element)
        requireHere(parent)
        require(before == null || before.xml.parent === parent.xml) { "The element to go before is not in the new parent" }
        require(generateSequence(parent.xml) { it.parent }.none { it === element.xml }) { "An element cannot go into itself" }
        if (before == element) return
        element.xml.remove(ownLine = true)
        if (before != null) parent.xml.insertBefore(element.xml, before.xml, ownLine = true) else parent.xml.append(element.xml, ownLine = true)
    }

    /**
     * Puts a copy of [element] right after it and returns the copy. The ids in the copy are new, and what
     * refers to one of them inside the copy follows.
     */
    public fun copy(element: SvgElement): SvgElement {
        val home = parentOf(element)
        val copy = element.xml.copy()
        // The copy takes along the declarations around the element, which it has here anyway.
        for ((name, value) in copy.attributes) {
            if ((name == "xmlns" || name.startsWith("xmlns:")) && element.xml[name] == null && home.namespaceOf(name.substringAfter(':', "")) == value) copy[name] = null
        }
        val taken = ids()
        SvgReferences.renameIds(copy, idsIn(copy).associateWith { taken.next("$it-") })
        home.insertAfter(copy, element.xml, ownLine = true)
        return SvgElement(copy)
    }

    /** Puts [elements], which have one parent, into a new group at the place of the first of them, and returns the group. */
    public fun wrap(elements: List<SvgElement>): SvgElement {
        require(elements.isNotEmpty()) { "A group needs an element" }
        val home = parentOf(elements[0])
        require(elements.all { it.xml.parent === home }) { "The elements are not in one parent" }
        val group = XmlElement(elements[0].prefixed("g"))
        val inside = home.elements.filter { e -> elements.any { it.xml === e } }
        home.insertBefore(group, inside[0])
        for (e in inside) {
            e.remove(ownLine = e !== inside[0])
            group.append(e)
        }
        return SvgElement(group)
    }

    /** Adds [css] to the image as a style sheet of its own, after those that are there. */
    public fun addStyle(css: String): SvgElement {
        val style = XmlElement(root.prefixed("style")).also { it.append(XmlText(css)) }
        val last = root.xml.childrenNamed("style").lastOrNull()
        val first = root.xml.elements.firstOrNull { it.localName !in NOTES }
        when {
            last != null -> root.xml.insertAfter(style, last, ownLine = true)
            first != null -> root.xml.insertBefore(style, first, ownLine = true)
            else -> root.xml.append(style, ownLine = true)
        }
        return SvgElement(style)
    }

    /* Size and place. */

    /** The width that the image has now, in CSS pixels. */
    public val width: Double get() = size().first

    /** The height that the image has now, in CSS pixels. */
    public val height: Double get() = size().second

    /** The part of the drawing that shows, in the units of the drawing, or null when the image names none and shows it from (0, 0) to its size. */
    public val viewBox: KiteRectangle?
        get() = root["viewBox"]?.trim()?.split(SEPARATOR)?.map { it.toDoubleOrNull() ?: return null }
            ?.takeIf { it.size == 4 && it.all(Double::isFinite) && it[2] > 0.0 && it[3] > 0.0 }?.let { (x, y, w, h) -> KiteRectangle(x, y, x + w, y + h) }

    /** Gives the image another size, in CSS pixels. The drawing scales with it. */
    public fun resize(width: Double, height: Double) {
        require(width > 0.0 && height > 0.0) { "An SVG image of $width by $height is not possible: both have to be above 0" }
        // Without a view box the drawing would keep its size, and more or less of it would show.
        if (viewBox == null) root["viewBox"] = viewBoxValue(shown())
        root["width"] = number(width)
        root["height"] = number(height)
    }

    /** Shows [box] of the drawing in the size that the image has. */
    public fun setViewBox(box: KiteRectangle) { root["viewBox"] = viewBoxValue(box) }

    /**
     * Cuts the image to [box], in the units of the drawing. What is drawn keeps its size, so the image gets
     * smaller, and it gets larger for a box past its edges. What is outside stays in the file and does not show.
     */
    public fun crop(box: KiteRectangle) {
        val to = box.normalized()
        val value = viewBoxValue(to)
        val from = shown()
        val (w, h) = size()
        var sx = w / from.width
        var sy = h / from.height
        if (root["preserveAspectRatio"]?.trim()?.startsWith("none") != true) {
            val one = if (root["preserveAspectRatio"]?.contains("slice") == true) maxOf(sx, sy) else minOf(sx, sy)
            sx = one
            sy = one
        }
        root["viewBox"] = value
        // A size in percent is of the page around the image, and stays.
        fun side(name: String, pixels: Double) {
            val raw = root[name]?.trim() ?: return
            val unit = raw.takeLastWhile { it.isLetter() || it == '%' }
            val each = UNITS[unit.lowercase()] ?: return
            root[name] = number(pixels / each) + unit
        }
        side("width", to.width * sx)
        side("height", to.height * sy)
    }

    /**
     * Cuts the image to what is drawn in it, with [margin] units of the drawing around that. False, and no change,
     * for an image that shows nothing. Text counts with the room of its lines, which is a little more than its letters.
     */
    public fun cropToDrawing(margin: Double = 0.0): Boolean {
        require(margin.isFinite()) { "The margin is $margin" }
        val view = shown()
        // At this size a unit of the drawing is a pixel of the page.
        val probe = XmlDocument.parse(document.toString())
        val svg = probe.elements().first { it.localName.equals("svg", ignoreCase = true) }
        svg["viewBox"] = viewBoxValue(view)
        svg["width"] = number(view.width)
        svg["height"] = number(view.height)
        val image = SvgImage.parse(probe.toByteArray()) ?: return false
        val list = KiteDisplayList(KiteRectangle(0.0, 0.0, view.width, view.height), pixelsPerUnit = 1.0)
        image.render(list, KiteMatrix.IDENTITY)
        val box = seen(list.items) ?: return false
        val cut = KiteRectangle(view.left + box.left - margin, view.bottom + box.bottom - margin, view.left + box.right + margin, view.bottom + box.top + margin)
        require(cut.right > cut.left && cut.top > cut.bottom) { "A margin of $margin leaves nothing of the drawing" }
        crop(cut)
        return true
    }

    private fun seen(items: List<Item>): KiteRectangle? = items.fold(null as KiteRectangle?) { all, item ->
        val box = when (item) {
            is Item.Container -> if (item is Item.Group && item.alpha <= 0.0) null else seen(item.items)
            is Item.Fill -> item.box.takeIf { item.alpha > 0.0 }
            is Item.Stroke -> item.box.takeIf { item.alpha > 0.0 }
            is Item.Shade -> item.box.takeIf { item.alpha > 0.0 }
            is Item.Glyphs -> item.box.takeIf { item.alpha > 0.0 }
            is Item.Image -> item.box.takeIf { item.alpha > 0.0 }
        }
        if (box == null) all else all?.union(box) ?: box
    }

    private fun size(): Pair<Double, Double> = SvgImage.parse(document.toString().encodeToByteArray())?.let { it.width to it.height } ?: (300.0 to 150.0)

    private fun shown(): KiteRectangle = viewBox ?: size().let { (w, h) -> KiteRectangle(0.0, 0.0, w, h) }

    /* Another image. */

    /**
     * Puts the drawing of [other] into [parent], with its top left corner at ([x], [y]) and in a size of [width] by
     * [height], as an `<svg>` element, which is returned. Without a size it keeps its own. [fit] says how it goes into
     * a size of another shape.
     *
     * An id that is in this image already gets a new name, and every reference to it follows. The same goes for
     * a class, so that no style sheet of one image takes the elements of the other by their classes. Rules of
     * [other] that name neither a class nor an id, such as `path { fill: red }`, stay with its own
     * elements, and its `:root` is the element that is returned. Such a rule in this image also reaches what comes in.
     */
    public fun merge(
        other: SvgDocument, x: Double = 0.0, y: Double = 0.0, width: Double? = null, height: Double? = null,
        fit: SvgFit = SvgFit.Contain, parent: SvgElement = root,
    ): SvgElement {
        requireHere(parent)
        val from = other.edit()
        val (w, h) = from.size()
        val both = width ?: height?.let { it * w / h } ?: w
        val tall = height ?: width?.let { it * h / w } ?: h
        requireSize("The width", both)
        requireSize("The height", tall)
        val view = from.shown()
        val part = from.root.xml.copy()
        part["viewBox"] = viewBoxValue(view)
        part["x"] = number(x)
        part["y"] = number(y)
        part["width"] = number(both)
        part["height"] = number(tall)
        part["preserveAspectRatio"] = fitValue(fit)
        part["version"] = null
        // A file that leaves its namespace out is drawn all the same, and here it is in the one of the parent.
        if (part.prefix.isEmpty() && part["xmlns"] == null && parent.xml.namespaceOf("") != SVG_NS) part["xmlns"] = SVG_NS
        for ((name, value) in part.attributes) {
            if ((name == "xmlns" || name.startsWith("xmlns:")) && parent.xml.namespaceOf(name.substringAfter(':', "")) == value) part[name] = null
        }

        val taken = ids()
        SvgReferences.renameIds(part, idsIn(part).filter { it in taken }.associateWith { taken.next("$it-") })
        separateClasses(part)
        parent.xml.append(part, ownLine = true)
        return SvgElement(part)
    }

    private fun separateClasses(part: XmlElement) {
        fun sheets(e: XmlElement) = (sequenceOf(e) + e.descendants()).filter { it.localName == "style" }.toList()
        fun classes(e: XmlElement) = (sequenceOf(e) + e.descendants()).flatMap { SvgElement(it).classes }.toSet() + sheets(e).flatMap { SvgCss.classesOf(it.text) }
        val here = classes(root.xml)
        val theirs = classes(part)
        val names = SvgIds().also { ids -> (here + theirs).forEach(ids::take) }
        val renamed = theirs.filter { it in here }.associateWith { names.next("$it-") }
        val sheets = sheets(part)
        // The root of the other image is an element like others here, so its rules find it by a class.
        val top = names.next("root")
        fun rooted(css: String) = SvgCss.mapSelectors(css) { SvgCss.rootAs(it, top) }
        val hasRoot = sheets.any { rooted(it.text) != it.text }
        val own = if (sheets.any { SvgCss.reachesAll(rooted(it.text)) }) names.next("part") else null
        if (renamed.isEmpty() && own == null && !hasRoot) return
        for (e in sequenceOf(part) + part.descendants()) {
            val element = SvgElement(e)
            val before = element.classes
            val after = before.map { renamed[it] ?: it } + listOfNotNull(top.takeIf { hasRoot && e === part }, own.takeIf { e.localName !in NOTES })
            if (after != before) element.classes = after
        }
        for (sheet in sheets) SvgReferences.changeText(sheet) { css ->
            val apart = rooted(SvgCss.mapSelectors(css) { s -> SvgCss.mapNames(s, '.') { renamed[it] ?: it } })
            if (own != null) SvgCss.narrow(apart, own) else apart
        }
    }

    /* What the image says about itself. */

    /** The title of the image. Null takes it out. */
    public var title: String?
        get() = metadata().title
        set(value) { metadata { title = value } }

    /** What the image shows, for those who cannot see it. Null takes it out. */
    public var description: String?
        get() = metadata().description
        set(value) { metadata { description = value } }

    /**
     * What the image says about itself, changed by [change], which starts with what it says now. A part that stays
     * as it is stays as it is written, and so does everything in the metadata that has no name in [SvgMetadata].
     */
    public fun metadata(change: SvgMetadata.() -> Unit = {}): SvgMetadata {
        val element = SvgMetadataElement(root)
        val after = element.read().apply(change)
        element.write(element.read(), after)
        return after
    }

    /* Saving. */

    /**
     * The image as a file: `.svg`, or `.svgz` when [compress] is set. Without a change these are the bytes that
     * were opened. With one, a file that was in another encoding is UTF-8 now, and its XML declaration says so.
     */
    public fun save(compress: Boolean = false): ByteArray {
        val same = document.toString() == original
        if (same && compress && packed != null) return packed.copyOf()
        val bytes = if (same) source.copyOf() else document.toByteArray()
        return if (compress) KiteGzip.encode(bytes) else bytes
    }

    /** Writes what [save] gives to [sink]. */
    public fun saveTo(sink: KiteByteSink, compress: Boolean = false) { sink.write(save(compress)) }

    /* Helpers. */

    /** Runs [content] for a place in [place], and puts its definitions into the image. */
    private fun make(place: XmlElement, content: SvgScope.() -> Unit): List<SvgElement> {
        val declarations = LinkedHashMap<String, String>()
        for (e in generateSequence(place) { it.parent }) {
            for ((name, value) in e.attributes) if ((name == "xmlns" || name.startsWith("xmlns:")) && name !in declarations) declarations[name] = value
        }
        val prefix = if (place.namespaceOf("") == SVG_NS) "" else declarations.entries.firstOrNull { it.value == SVG_NS && it.key != "xmlns" }?.let { it.key.substring(6) + ":" }.orEmpty()
        val home = SvgHome(
            ids("kite-"), prefix, declarations, isThere = { e -> generateSequence(e) { it.parent }.last().let { it === document.root } },
            declareXlink = { root["xmlns:xlink"] = XLINK_NS }, known = known,
        )
        val holder = XmlElement("g")
        SvgScope(holder, home).content()
        if (home.pending.isNotEmpty()) {
            val defs = root.xml.child("defs") ?: XmlElement(prefix + "defs").also { d ->
                val first = root.xml.elements.firstOrNull { it.localName !in NOTES }
                if (first != null) root.xml.insertBefore(d, first, ownLine = true) else root.xml.append(d, ownLine = true)
            }
            for (d in home.pending) defs.append(d, ownLine = true)
        }
        return holder.elements.onEach { it.remove() }.map(::SvgElement)
    }

    /** The ids that are in use. */
    private fun ids(start: String = ""): SvgIds = SvgIds(start).also { ids -> for (id in idsIn(root.xml)) ids.take(id) }

    private fun idsIn(part: XmlElement): List<String> = (sequenceOf(part) + part.descendants()).mapNotNull { it["id"] ?: it["xml:id"] }.filter { it.isNotEmpty() }.distinct().toList()

    private fun requireHere(element: SvgElement) {
        require(generateSequence(element.xml) { it.parent }.last() === document.root) { "The element is not in this image" }
    }

    private fun parentOf(element: SvgElement): XmlElement {
        requireHere(element)
        require(element != root) { "This cannot be done with the <svg> element of the image" }
        return element.xml.parent!!
    }

    private companion object {
        /** What stands before the drawing by custom. */
        val NOTES = setOf("title", "desc", "metadata", "namedview", "style")
        val SEPARATOR = Regex("[\\s,]+")

        /** CSS pixels in a unit (CSS Values 3, 6.2). */
        val UNITS = mapOf("" to 1.0, "px" to 1.0, "pt" to 4.0 / 3.0, "pc" to 16.0, "in" to 96.0, "cm" to 96.0 / 2.54, "mm" to 96.0 / 25.4, "q" to 96.0 / 101.6)
    }
}
