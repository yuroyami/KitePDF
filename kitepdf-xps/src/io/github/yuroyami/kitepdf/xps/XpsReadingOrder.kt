package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteReadingItem
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteRole
import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.KiteTextBlock
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.readingItems
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/** An element of a page with what a reader hears of it: its words, or the name of the picture that it draws. */
internal class XpsReadElement(val parent: XpsReadElement?, markup: KiteXmlNode.Element?) {
    val children = ArrayList<XpsReadElement>()

    /** The short and the long description of a picture, which a path or a canvas can have (ECMA-388, 16.4.3). */
    val name: String? = markup?.said("automationproperties.name")
    val help: String? = markup?.said("automationproperties.helptext")

    /** The tag of the nearest element that has one. `und`, which a page without a language has to say, is none. */
    val language: String? = when (val own = markup?.attrs?.get("lang")?.trim()) {
        null -> parent?.language
        else -> own.takeUnless { it.isEmpty() || it.equals("und", ignoreCase = true) }
    }

    /** The text of a `Glyphs` element, with where it stands. */
    var run: XpsPlacedRun? = null

    /** The box of all that the element draws. */
    var box: KiteRectangle? = null
    var hasImage: Boolean = false

    /** Every element is heard once, however often the structure names it. */
    var isHeard: Boolean = false

    val isPicture: Boolean get() = hasImage || name != null || help != null

    private fun KiteXmlNode.Element.said(attribute: String): String? =
        if (tag == "path" || tag == "canvas") attrs[attribute]?.trim()?.takeIf { it.isNotEmpty() } else null
}

/** What a walk of a page collects for its reading order. The renderer opens and closes each element on its way. */
internal class XpsReadingPass {
    val root = XpsReadElement(null, null)
    private val named = HashMap<String, XpsReadElement>()
    private var open = root

    operator fun get(name: String): XpsReadElement? = named[name]

    fun open(el: KiteXmlNode.Element) {
        val element = XpsReadElement(open, el)
        open.children += element
        el.attrs["name"]?.trim()?.takeIf { it.isNotEmpty() }?.let { if (it !in named) named[it] = element }
        open = element
    }

    fun close() { open = open.parent ?: root }

    fun text(run: XpsPlacedRun) { open.run = run; drew(run.line.bounds) }

    /** The open element draws in [box], which is null when a clip hides it. */
    fun drew(box: KiteRectangle?, image: Boolean = false) {
        if (image) open.hasImage = true
        var element: XpsReadElement? = open
        while (box != null && element != null) {
            element.box = element.box?.union(box) ?: box
            element = element.parent
        }
    }
}

/** An entry of the outline that leads to the element [target] of a page. */
internal class XpsHeading(val words: String, val level: Int, val target: String)

/** A block of the `StoryFragments` part of a page, with the names of its elements in their order. */
internal class XpsStoryPart(val role: KiteRole, val type: String, val names: List<String>)

/**
 * The reading order of an XPS page (ECMA-388, 16.4.1): the elements that its `StoryFragments` part
 * names, in the order of that part, then the elements that it does not name, in the order of the markup.
 */
internal class XpsReadingOrder(private val pass: XpsReadingPass, headings: List<XpsHeading>) {
    private val headings = headings.toMutableList()
    private val out = ArrayList<KiteReadingItem>()

    fun items(story: List<XpsStoryPart>): List<KiteReadingItem> {
        val named = HashSet<XpsReadElement>()
        for (part in story) part.names.mapNotNullTo(named) { pass[it] }
        val taken = HashSet<XpsReadElement>()
        for (part in story) {
            // A name that no element of the page has is passed over.
            val elements = part.names.mapNotNull { pass[it] }.filter { taken.add(it) }
            val pieces = ArrayList<XpsReadElement>()
            for (element in elements) gather(element, element, named, pieces)
            if (part.role == KiteRole.IMAGE) figure(part, elements, pieces) else paragraph(part, pieces)
        }
        val rest = ArrayList<XpsReadElement>()
        gather(pass.root, pass.root, emptySet(), rest)
        unnamed(rest)
        return out
    }

    /**
     * Adds to [pieces] what a reader hears of [element], in the order of the markup. An element that
     * the structure names itself, in [named], is left for its own place there.
     */
    private fun gather(element: XpsReadElement, from: XpsReadElement, named: Set<XpsReadElement>, pieces: MutableList<XpsReadElement>) {
        if (element !== from && element in named) return
        if (!element.isHeard && (element.isPicture || element.run != null)) {
            element.isHeard = true
            pieces += element
        }
        for (child in element.children) gather(child, from, named, pieces)
    }

    /** One item with the words of all its text, and each picture in it at its place before or after them. */
    private fun paragraph(part: XpsStoryPart, pieces: List<XpsReadElement>) {
        val text = pieces.filter { it.run != null }
        for (piece in pieces) {
            if (piece.isPicture) picture(piece, part.type)
            if (piece === text.firstOrNull()) text(text, part.role, part.type)
        }
    }

    /** One picture with the names of all in it, and then the text in it. */
    private fun figure(part: XpsStoryPart, elements: List<XpsReadElement>, pieces: List<XpsReadElement>) {
        if (elements.isEmpty()) return
        val pictures = pieces.filter { it.isPicture }
        out += KiteReadingItem(
            role = KiteRole.IMAGE,
            text = pictures.mapNotNull { it.name }.joinToString(" "),
            sourceType = part.type,
            language = (pictures.firstOrNull { it.name != null } ?: elements[0]).language,
            bounds = boxOf(pictures.ifEmpty { elements }),
            description = pictures.mapNotNull { it.help }.joinToString(" ").ifEmpty { null },
        )
        text(pieces.filter { it.run != null }, KiteRole.TEXT, part.type)
    }

    /** What no structure names: each picture is an item of its own, and so is each paragraph of the text between two pictures. */
    private fun unnamed(pieces: List<XpsReadElement>) {
        var at = 0
        while (at < pieces.size) {
            var end = at
            while (end < pieces.size && pieces[end].run != null) end++
            if (end > at) paragraphs(pieces.subList(at, end)) else picture(pieces[end++], null)
            at = end
        }
    }

    /** The paragraphs that [pieces] make on the page. A line that is a heading by the outline is an item of its own. */
    private fun paragraphs(pieces: List<XpsReadElement>) {
        val owners = pieces.associateBy { it.run }
        for (block in XpsTextLines.blocks(pieces.mapNotNull { it.run })) {
            val lines = block.map { line -> line.runs.mapNotNull { owners[it] } }
            val whole = lines.flatten()
            if (headings.isEmpty() || headingAt(whole, block.joinToString(" ") { it.join().text }) >= 0) { text(whole, KiteRole.TEXT, null); continue }
            val open = ArrayList<XpsReadElement>()
            for ((i, line) in lines.withIndex()) {
                val isHeading = headingAt(line, block[i].join().text) >= 0
                if (isHeading && open.isNotEmpty()) { text(open, KiteRole.TEXT, null); open.clear() }
                open += line
                if (isHeading) { text(open, KiteRole.TEXT, null); open.clear() }
            }
            if (open.isNotEmpty()) text(open, KiteRole.TEXT, null)
        }
    }

    private fun picture(piece: XpsReadElement, type: String?) {
        out += KiteReadingItem(
            role = KiteRole.IMAGE, text = piece.name.orEmpty(), sourceType = type,
            language = piece.language, bounds = piece.box, description = piece.help,
        )
    }

    /** The words of [pieces] as one item, or none when they are blank. */
    private fun text(pieces: List<XpsReadElement>, role: KiteRole, type: String?) {
        // The words are in the lines of textContent, so a word in two pieces is one word (#1145).
        val block = KiteTextBlock(XpsTextLines.blocks(pieces.mapNotNull { it.run }).flatten().map { it.join() })
        // A paragraph with a word of another language has the one that most of its letters are in.
        val language = pieces.groupBy { it.language }.maxByOrNull { (_, of) -> of.sumOf { it.run?.line?.text?.length ?: 0 } }?.key
        val item = KiteStructuredText(listOf(block)).readingItems(language).firstOrNull() ?: return
        val level = headingLevel(pieces, item.text).takeIf { role == KiteRole.TEXT && type != HEADER && type != FOOTER && type != FIGURE } ?: 0
        out += KiteReadingItem(
            role = if (level > 0) KiteRole.HEADING else role, text = item.text, headingLevel = level,
            sourceType = type, language = language, bounds = item.bounds,
        )
    }

    /**
     * The level of the outline entry that leads to an element of [pieces] and says the same [text].
     * An outline can lead anywhere, so only the same words make a heading.
     */
    private fun headingLevel(pieces: List<XpsReadElement>, text: String): Int? {
        val at = headingAt(pieces, text)
        return if (at < 0) null else headings.removeAt(at).level
    }

    /** Which of the [headings] left is that of [pieces], or -1 for none. */
    private fun headingAt(pieces: List<XpsReadElement>, text: String): Int {
        if (headings.isEmpty()) return -1
        val words = squeezed(text)
        return headings.indexOfFirst { heading ->
            val target = if (heading.words == words) pass[heading.target] else null
            target != null && pieces.any { piece -> generateSequence(piece) { it.parent }.any { it === target } }
        }
    }

    private fun boxOf(elements: List<XpsReadElement>): KiteRectangle? =
        elements.mapNotNull { it.box }.reduceOrNull { a, b -> a.union(b) }

    companion object {
        private const val HEADER = "Header"
        private const val FOOTER = "Footer"
        private const val FIGURE = "Figure"

        /** [text] without its white space, which the runs of a line and an outline set in ways of their own. */
        fun squeezed(text: String): String = text.filterNot { it.isWhitespace() }

        /** The reading order that the part [root] gives, or null when it is no `StoryFragments` part. */
        fun story(root: KiteXmlNode.Element?): List<XpsStoryPart>? {
            if (root?.tag != "storyfragments") return null
            val out = ArrayList<XpsStoryPart>()
            val budget = XpsRenderBudget()
            for (fragment in root.elements()) {
                if (fragment.tag != "storyfragment") continue
                val type = when (fragment.attrs["fragmenttype"]) { HEADER -> HEADER; FOOTER -> FOOTER; else -> "Paragraph" }
                read(fragment, KiteRole.TEXT, type, out, budget, 0)
            }
            return out
        }

        /** Adds the blocks in [el], whose paragraphs are of [role] and [type]. */
        private fun read(el: KiteXmlNode.Element, role: KiteRole, type: String, out: MutableList<XpsStoryPart>, budget: XpsRenderBudget, depth: Int) {
            if (depth > 64 || !budget.take()) { kiteWarn { "xps: the structure of the page is too deep or too large" }; return }
            // The schema puts names only into paragraphs and figures. One elsewhere counts as a paragraph.
            val names = el.elements().filter { it.tag == "namedelement" }.mapNotNull { it.attrs["namereference"]?.trim() }
            if (!budget.take(names.size)) return
            if (names.isNotEmpty()) out += XpsStoryPart(role, type, names)
            for (child in el.elements()) when (child.tag) {
                "namedelement" -> {}
                "figurestructure" -> read(child, KiteRole.IMAGE, FIGURE, out, budget, depth + 1)
                "tablecellstructure" -> read(child, KiteRole.TABLE_CELL, "TableCell", out, budget, depth + 1)
                "listitemstructure" -> {
                    val first = out.size
                    read(child, KiteRole.LIST_ITEM, "ListItem", out, budget, depth + 1)
                    val marker = child.attrs["marker"]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    // The marker comes before the words of the first paragraph of the item, or alone when a list or a figure comes first.
                    val head = out.getOrNull(first)
                    val leads = child.elements().firstOrNull()?.tag.let { it == "paragraphstructure" || it == "namedelement" }
                    if (leads && head?.type == "ListItem") {
                        if (marker !in head.names) out[first] = XpsStoryPart(head.role, head.type, listOf(marker) + head.names)
                    } else out.add(first, XpsStoryPart(KiteRole.LIST_ITEM, "ListItem", listOf(marker)))
                }
                else -> read(child, role, type, out, budget, depth + 1)
            }
        }
    }
}
