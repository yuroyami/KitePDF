package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.OutlineFont
import io.github.yuroyami.kitepdf.core.font.OutlineFonts
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteImageFile
import io.github.yuroyami.kitepdf.core.render.KiteImageFiles
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.toPathData
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** XPS counts in 1/96 inch and KitePDF in points. */
internal const val UNITS_PER_POINT = 96.0 / 72.0

/** Points on the page to units of XPS. */
internal val TO_UNITS: KiteMatrix = KiteMatrix.scaling(UNITS_PER_POINT, UNITS_PER_POINT)
private val TO_POINTS: KiteMatrix = KiteMatrix.scaling(1 / UNITS_PER_POINT, 1 / UNITS_PER_POINT)

/** A matrix between points as the same matrix between units. */
internal fun KiteMatrix.inUnits(): KiteMatrix = TO_UNITS.concat(this).concat(TO_POINTS)

/** A number that is already in units, to a thousandth. */
internal fun num(v: Double): String = v.toPlainDecimal(3)

/** A length in points, in units. */
internal fun units(points: Double): String = num(points * UNITS_PER_POINT)

/** The six numbers of a matrix (ECMA-388, 14.4.1). The first four scale what they multiply, so they are finer. */
internal fun KiteMatrix.markup(): String =
    "${a.toPlainDecimal(7)},${b.toPlainDecimal(7)},${c.toPlainDecimal(7)},${d.toPlainDecimal(7)},${e.toPlainDecimal(4)},${f.toPlainDecimal(4)}"

internal fun KiteRectangle.markup(): String = "${num(left)},${num(bottom)},${num(width)},${num(height)}"

internal fun KiteRectangle.inUnits(): KiteRectangle = normalized().let {
    KiteRectangle(it.left * UNITS_PER_POINT, it.bottom * UNITS_PER_POINT, it.right * UNITS_PER_POINT, it.top * UNITS_PER_POINT)
}

/** Abbreviated geometry with its fill rule: `F1` is the nonzero one, and even-odd the default (ECMA-388, 11.2.3). */
internal fun KitePath.data(matrix: KiteMatrix, evenOdd: Boolean): String {
    val data = toPathData(matrix)
    return if (evenOdd || data.isEmpty()) data else "F1 $data"
}

/** `#AARRGGBB`, or `#RRGGBB` for an opaque colour (ECMA-388, 15.2.1). */
internal fun hex(color: RgbColor, alpha: Double = 1.0): String {
    fun byte(v: Double) = (v.coerceIn(0.0, 1.0) * 255 + 0.5).toInt().toString(16).padStart(2, '0').uppercase()
    val rgb = byte(color.r) + byte(color.g) + byte(color.b)
    val a = byte(alpha)
    return if (a == "FF") "#$rgb" else "#$a$rgb"
}

/** The length of the longer side of the unit square under this matrix. */
internal val KiteMatrix.reach: Double get() = max(sqrt(a * a + b * b), sqrt(c * c + d * d))

/** Whether this matrix keeps every angle, so that a line keeps its width in each direction. */
internal val KiteMatrix.keepsAngles: Boolean
    get() {
        val slack = 1e-6 * reach
        return (abs(a - d) <= slack && abs(b + c) <= slack) || (abs(a + d) <= slack && abs(b - c) <= slack)
    }

/**
 * Markup in pieces, because some of it is known only when every page is: the part name of a font and
 * the numbers of its glyphs after it was cut, and where a page is that a link leads to.
 */
internal class XpsMarkup {
    private val chunks = ArrayList<Any>()
    private var text = StringBuilder()

    val isEmpty: Boolean get() = chunks.isEmpty() && text.isEmpty()

    fun add(s: String): XpsMarkup { text.append(s); return this }

    /** [write] gives this piece when the page is written. It has to be escaped. */
    fun later(write: () -> String): XpsMarkup { close(); chunks.add(write); return this }

    fun add(other: XpsMarkup): XpsMarkup {
        if (other.isEmpty) return this
        close()
        chunks.add(other)
        return this
    }

    private fun close() {
        if (text.isEmpty()) return
        chunks.add(text.toString())
        text = StringBuilder()
    }

    fun writeTo(out: StringBuilder) {
        for (c in chunks) when (c) {
            is String -> out.append(c)
            is XpsMarkup -> c.writeTo(out)
            else -> @Suppress("UNCHECKED_CAST") out.append((c as () -> String)())
        }
        out.append(text)
    }

    override fun toString(): String = StringBuilder().also(::writeTo).toString()
}

/** The relationships of one part (ECMA-376 part 2, 9.3). */
internal class XpsRelationships {
    private val all = LinkedHashSet<Pair<String, String>>()
    val isEmpty: Boolean get() = all.isEmpty()

    /** [part] is a part name without its leading slash. */
    fun add(type: String, part: String) { all += type to partUri(part) }

    override fun toString(): String = buildString {
        append(XML_HEAD).append("<Relationships xmlns=\"").append(XpsNames.RELATIONSHIPS).append("\">")
        var n = 0
        for ((type, target) in all) append(relationship("R${++n}", type, target))
        append("</Relationships>")
    }

    companion object {
        fun relationship(id: String, type: String, target: String): String =
            "<Relationship Type=\"$type\" Target=\"${XmlEscape.attribute(target)}\" Id=\"$id\"/>"

        /** Where the relationships of [part] are. The empty name is the package itself. */
        fun partOf(part: String): String = part.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } + "_rels/" + part.substringAfterLast('/') + ".rels"
    }
}

/** An absolute reference to [part], with the characters escaped that a URI does not take. */
internal fun partUri(part: String): String = "/" + escapeUri(part, keep = "/")

/** [text] with every character that a URI does not take as `%XX` of its UTF-8. [keep] are the reserved ones to leave. */
internal fun escapeUri(text: String, keep: String): String {
    if (text.all { it.isUriCharacter() || it in keep }) return text
    val out = StringBuilder()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val pair = c.isHighSurrogate() && i + 1 < text.length
        if (c.isUriCharacter() || c in keep) out.append(c) else {
            for (b in text.substring(i, i + if (pair) 2 else 1).encodeToByteArray()) out.append('%').append((b.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
        }
        i += if (pair) 2 else 1
    }
    return out.toString()
}

private fun Char.isUriCharacter() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this in "-._~"

/** What the pages of a document under construction share: its pictures and its fonts, each once. */
internal class XpsPool(options: XpsDrawingOptions) {
    val hostOutlines: ((text: String, spec: FontSpec) -> KitePath?)? = options.hostOutlines

    /** How many pixels a point gets where a page has to become pixels. */
    val pixelsPerPoint: Double = options.pixelsPerPoint
    private val jpegQuality = options.jpegQuality
    val outlineFonts = OutlineFonts(hostOutlines)
    private val faces = LinkedHashMap<XpsTypeface, XpsTypefacePart>()
    private val outlines = LinkedHashMap<OutlineFont, XpsOutlinePart>()
    private val loaded = ArrayList<Pair<ByteArray, XpsTypeface>>()
    private var added: XpsImage? = null
    private val files = KiteImageFiles { _, file: KiteImageFile -> added = XpsImage.of(file, jpegQuality) }
    private val ofCanvas = ArrayList<XpsImage>()

    /** The pictures in use, by part name. */
    val images = LinkedHashMap<String, XpsImage>()
    private var names = 0

    /** Names that are in the document already. */
    val taken = HashSet<String>()

    /** A name that no other call gives. */
    fun nextName(): String {
        do names++ while ("Kite$names" in taken)
        return "Kite$names"
    }

    fun load(bytes: ByteArray): XpsTypeface =
        loaded.firstOrNull { it.first === bytes }?.second ?: XpsTypeface.load(bytes).also { loaded += bytes to it }

    fun part(face: XpsTypeface): XpsTypefacePart = faces.getOrPut(face) { XpsTypefacePart(face) }

    fun part(font: OutlineFont): XpsOutlinePart = outlines.getOrPut(font) { XpsOutlinePart(font) }

    fun use(image: XpsImage): XpsImage = images.getOrPut(image.part) { image }

    /** The picture of an image that a canvas got, or null when it has no pixels. */
    fun use(image: KiteImageData): XpsImage? {
        val index = files.add(image)
        if (index < 0) return null
        added?.let { ofCanvas += it; added = null }
        return use(ofCanvas[index])
    }

    /** Names the fonts, now that every glyph is known, and gives their parts to [put]. */
    fun finish(put: (part: String, bytes: ByteArray) -> Unit) {
        for (font in faces.values + outlines.values) {
            val (guid, bytes) = obfuscateFont(font.file())
            font.part = "Resources/Fonts/$guid.odttf"
            put(font.part, bytes)
        }
    }
}

/** A page of the document under construction, which keeps its identity when the pages around it move. */
internal class XpsPageEntry {
    /** The parts of its document and of itself, once they are named. */
    var documentPart: String = ""
    var part: String = ""

    /** The names on it that links lead to. */
    val linkTargets = LinkedHashSet<String>()

    /** The names on it, of the page and of what it draws. */
    val names = LinkedHashSet<String>()

    /** The name that stands for the top of the page. A name that nothing on the page has means that (ECMA-388, 10.2.1.1). */
    var topName: String? = null
}

/** The markup of one page before the names of its fonts are known. */
internal class XpsPageDraft(
    val pool: XpsPool,
    val width: Double,
    val height: Double,
    val entry: XpsPageEntry,
    /** The reference to a target, read when the page is written, or null when the target is gone. */
    val address: (XpsLink) -> String?,
    /** What a target means now, for an editor whose pages move between now and then. */
    val bind: (XpsLink) -> XpsLink = { it },
    /** Goes on a page that is there already, so its reading order is not told here. */
    val isStamp: Boolean = false,
) {
    var contentBox: KiteRectangle? = null
    var bleedBox: KiteRectangle? = null
    var language: String? = null
    var name: String? = null
    var printTicket: ByteArray? = null

    /** The entries of its resource dictionary, and what it draws. */
    val dictionary = XpsMarkup()
    val body = XpsMarkup()
    val fonts = LinkedHashSet<XpsFontPart>()
    val images = LinkedHashSet<XpsImage>()
    val fragments = ArrayList<XpsStoryNode>()
    var keys = 0

    fun addName(name: String) {
        requireXpsName(name)
        require(entry.names.add(name)) { "The page has something called $name already" }
        entry.linkTargets.add(name)
    }

    fun write(flavor: XpsFlavor, fallbackLanguage: String?): String {
        val w = width * UNITS_PER_POINT
        val h = height * UNITS_PER_POINT
        val out = StringBuilder(XML_HEAD)
        out.append("<FixedPage xmlns=\"").append(flavor.namespace).append("\" xmlns:x=\"").append(flavor.keyNamespace)
        out.append("\" Width=\"").append(num(w)).append("\" Height=\"").append(num(h)).append('"')
        contentBox?.let { out.append(" ContentBox=\"").append(it.inUnits().markup()).append('"') }
        bleedBox?.let { out.append(" BleedBox=\"").append(it.inUnits().markup()).append('"') }
        out.append(" xml:lang=\"").append(XmlEscape.attribute(languageTag(language ?: fallbackLanguage))).append('"')
        name?.let { out.append(" Name=\"").append(XmlEscape.attribute(it)).append('"') }
        // Naming the producer helps whoever has to look into a file that prints wrong (ECMA-388, S14.2).
        out.append("><!-- KitePDF -->")
        if (!dictionary.isEmpty) {
            out.append("<FixedPage.Resources><ResourceDictionary>")
            dictionary.writeTo(out)
            out.append("</ResourceDictionary></FixedPage.Resources>")
        }
        body.writeTo(out)
        return out.append("</FixedPage>").toString()
    }

    /** What the page needs. Call it after [write]. */
    fun relationships(flavor: XpsFlavor): XpsRelationships = XpsRelationships().apply {
        for (font in fonts) add(flavor.relationship(XpsNames.RESOURCE), font.part)
        for (image in images) add(flavor.relationship(XpsNames.RESOURCE), image.part)
    }

    /** The reading order of the page (ECMA-388, 9.1.12), or null when it says none. */
    fun story(flavor: XpsFlavor): String? {
        val kept = fragments.filter { it.isFull }
        if (kept.isEmpty()) return null
        val out = StringBuilder(XML_HEAD).append("<StoryFragments xmlns=\"").append(flavor.structureNamespace).append("\">")
        for (f in kept) f.writeTo(out)
        return out.append("</StoryFragments>").toString()
    }
}

/** A tag that XML Schema takes for a language, and `und` for one that nobody told (ECMA-388, 9.3.5). */
internal fun languageTag(tag: String?): String =
    tag?.trim()?.takeIf { t -> t.split('-').all { p -> p.length in 1..8 && p.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } } && t[0].isLetter() } ?: "und"

/** An element of the reading order, with the names of what it covers. */
internal class XpsStoryNode(val block: XpsBlock?, val attributes: String = "") {
    val children = ArrayList<XpsStoryNode>()
    val names = ArrayList<String>()

    /** The schema wants something in every block, and one that drew nothing says nothing. */
    val isFull: Boolean get() = names.isNotEmpty() || children.any { it.isFull }

    fun writeTo(out: StringBuilder) {
        val tag = block?.tag ?: "StoryFragment"
        val fragment = block == null || block == XpsBlock.Header || block == XpsBlock.Footer
        out.append('<').append(tag)
        if (fragment) {
            val type = block?.name ?: "Content"
            out.append(" StoryName=\"").append(type).append("\" FragmentType=\"").append(type).append('"')
        }
        out.append(attributes).append('>')
        if (block == XpsBlock.Table) out.append("<TableRowGroupStructure>")
        for (n in names) out.append("<NamedElement NameReference=\"").append(XmlEscape.attribute(n)).append("\"/>")
        for (c in children) if (c.isFull || c.block == XpsBlock.TableCell) c.writeTo(out)
        if (block == XpsBlock.Table) out.append("</TableRowGroupStructure>")
        out.append("</").append(tag).append('>')
    }
}

/** The parts of a new package with their content types. */
internal class XpsParts(private val zip: ZipPackage) {
    private val defaults = LinkedHashMap<String, String>()
    private val overrides = LinkedHashMap<String, String>()

    init { defaults["rels"] = XpsNames.TYPE_RELATIONSHIPS }

    fun put(part: String, bytes: ByteArray, type: String) {
        val extension = part.substringAfterLast('.')
        if (extension == "xml") overrides[part] = type else defaults[extension] = type
        if (part !in zip) zip.put(part, bytes)
    }

    fun put(part: String, relationships: XpsRelationships) {
        if (!relationships.isEmpty) zip.put(XpsRelationships.partOf(part), relationships.toString().encodeToByteArray())
    }

    /** The list of content types, which comes first, so that a reader of a stream knows each part when it comes. */
    fun finish() {
        val xml = buildString {
            append(XML_HEAD).append("<Types xmlns=\"").append(XpsNames.TYPES).append("\">")
            for ((extension, type) in defaults) append("<Default Extension=\"").append(extension).append("\" ContentType=\"").append(type).append("\"/>")
            for ((part, type) in overrides) append("<Override PartName=\"").append(partUri(part)).append("\" ContentType=\"").append(type).append("\"/>")
            append("</Types>")
        }
        zip.put(CONTENT_TYPES, xml.encodeToByteArray(), index = 0)
    }
}

internal const val CONTENT_TYPES = "[Content_Types].xml"
