package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteReadingItem
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteRole
import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.readingItems
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/** What an element of a drawing holds for a reader: an element inside it or a run of its text. */
internal sealed interface SvgReadPart

/** An element that a walk of the drawing passed, with what it holds in document order. */
internal class SvgReadElement(val el: KiteXmlNode.Element?, val parent: SvgReadElement?, private val visible: Boolean) : SvgReadPart {
    val parts = ArrayList<SvgReadPart>()

    /** The box of what the element draws. */
    var box: KiteRectangle? = null

    /** A container that is hidden counts while something in it shows (SVG-AAM, 4.1). */
    val isShown: Boolean get() = visible || parts.any { it is SvgTextRun || it is SvgReadElement && it.isShown }
}

/** Collects the elements of a drawing for its reading order, while [SvgLinkCanvas] goes over it. */
internal class SvgReadingPass {
    val root = SvgReadElement(null, null, visible = false)
    private var open = root

    /** How deep the walk is in what a reader does not hear, such as a marker or the tile of a pattern. */
    private var muted = 0

    /** Whether the open element is heard and has drawn nothing so far. */
    val isBare: Boolean get() = muted == 0 && open.box == null

    /** Enters [el]. A `<symbol>` is heard only as the [instance] that a `<use>` makes of it. */
    fun enter(el: KiteXmlNode.Element, visible: Boolean, inTile: Boolean, instance: Boolean = false) {
        val skipped = muted > 0 || !instance && el.tag.equals("symbol", ignoreCase = true) || inTile || el.tag.lowercase() !in HEARD || el.parent?.tag.equals("marker", ignoreCase = true)
        if (skipped) muted++ else open = SvgReadElement(el, open, visible).also { open.parts += it }
    }

    fun leave() {
        if (muted > 0) muted-- else open = open.parent ?: root
    }

    /** Enters the spans of [text] down to [owner], which holds the next run, and gives their number. */
    fun enterSpans(text: KiteXmlNode.Element, owner: KiteXmlNode.Element, inTile: Boolean): Int {
        val spans = generateSequence(owner) { it.parent }.takeWhile { it !== text }.toList().asReversed()
        for (span in spans) {
            // The runs of one span follow each other, and are still one element.
            val same = (open.parts.lastOrNull() as? SvgReadElement)?.takeIf { muted == 0 && !inTile && it.el === span }
            if (same != null) open = same else enter(span, visible = true, inTile)
        }
        return spans.size
    }

    fun text(run: SvgTextRun) {
        if (muted == 0) open.parts += run
    }

    fun drew(box: KiteRectangle) {
        var element: SvgReadElement? = open
        while (element != null) {
            element.box = element.box?.union(box) ?: box
            element = element.parent
        }
    }

    private companion object {
        /** What is drawn and has a place in the accessibility tree (SVG-AAM, 4.1.1 and 5). KitePDF draws no `foreignObject`. */
        val HEARD = SvgImage.RENDERABLE - "foreignobject" + setOf("symbol", "tspan", "textpath")
    }
}

/** Makes the reading order of a drawing from what a [SvgReadingPass] found. */
internal class SvgReadingOrder(
    private val find: (String, KiteXmlNode.Element) -> KiteXmlNode.Element?,
    /** An element whose own meaning is left out, and not what is inside it. */
    private val unsaid: KiteXmlNode.Element? = null,
) {
    private val out = ArrayList<KiteReadingItem>()

    /** Text that no element with a meaning holds, which goes by the blocks that a reader sees. */
    private val plain = ArrayList<SvgTextRun>()
    private val languages = HashMap<SvgTextRun, String?>()

    fun items(pass: SvgReadingPass): List<KiteReadingItem> {
        inside(pass.root)
        flush()
        return out
    }

    private fun inside(node: SvgReadElement) {
        for (part in node.parts) when (part) {
            is SvgTextRun -> plain += part.also { note(it, node) }
            is SvgReadElement -> visit(part)
        }
    }

    private fun note(run: SvgTextRun, node: SvgReadElement) {
        languages[run] = node.el?.let(SvgSemantics::languageOf)
    }

    private fun said(node: SvgReadElement): SvgSemantics = node.el!!.let { el -> SvgSemantics.of(el) { find(it, el) } }

    private fun visit(node: SvgReadElement) {
        val said = said(node)
        if (said.isHidden) return
        if (node.el === unsaid) {
            if (!said.hidesContent) inside(node)
            return
        }
        if (!hasMeaning(node, said)) {
            // A span with a label of its own is a part of the line that it stands in.
            if (node.tag == "text" && hasLabelledSpan(node)) { flush(); words(node, said, KiteRole.TEXT) } else inside(node)
            return
        }
        flush()
        val role = said.role?.let(ROLES::get)
        when {
            said.hidesContent -> picture(node, said)
            (role != null || node.tag in WORDED || said.role in WORDED_ROLES) && hasText(node) -> words(node, said, role ?: KiteRole.TEXT)
            else -> {
                if (node.tag == "image" || said.role in PICTURES || said.name != null || said.description != null) picture(node, said)
                inside(node)
            }
        }
        flush()
    }

    private fun hasMeaning(node: SvgReadElement, said: SvgSemantics): Boolean = !said.isPresentational && node.isShown &&
        (node.tag == "image" || said.name != null || said.description != null || said.role in PICTURES || said.role in ROLES || said.role in WORDED_ROLES)

    private fun picture(node: SvgReadElement, said: SvgSemantics) {
        out += KiteReadingItem(
            role = KiteRole.IMAGE, text = said.name.orEmpty(), sourceType = said.roleDescription ?: said.role,
            language = said.language, bounds = node.box, description = said.description,
        )
    }

    /** One item with the text in [node], or with its label instead, and then what else is in it. */
    private fun words(node: SvgReadElement, said: SvgSemantics, role: KiteRole) {
        val words = ArrayList<String>()
        val runs = ArrayList<SvgTextRun>()
        val later = ArrayList<SvgReadElement>()
        var from = 0
        fun end() {
            for ((block, _) in SvgTextContent.blocksOf(runs.subList(from, runs.size))) words += block.lines.map { it.text }
            from = runs.size
        }
        fun collect(of: SvgReadElement) {
            for (part in of.parts) when (part) {
                is SvgTextRun -> runs += part.also { note(it, of) }
                is SvgReadElement -> {
                    val inner = said(part)
                    when {
                        inner.isHidden -> {}
                        part.tag in SPANS && inner.role !in ROLES -> {
                            val label = inner.label
                            if (label == null || inner.isPresentational) collect(part) else { end(); words += label }
                        }
                        hasMeaning(part, inner) -> later += part
                        else -> collect(part)
                    }
                }
            }
        }
        collect(node)
        end()
        val meant = said.takeUnless { it.isPresentational }
        val text = meant?.label ?: words.joinToString(" ") { it.trim() }.trim()
        if (text.isNotEmpty()) {
            val level = if (role != KiteRole.HEADING) 0 else node.el?.attrs?.get("aria-level")?.trim()?.toIntOrNull()?.takeIf { it > 0 }?.coerceAtMost(6) ?: 2
            out += KiteReadingItem(
                role = role, text = text, headingLevel = level, sourceType = meant?.role,
                language = if (meant?.label != null) said.language else languageOf(runs) ?: said.language,
                bounds = runs.map { it.box }.reduceOrNull { a, b -> a.union(b) } ?: node.box,
                // The words are the name, so a title says more about them.
                description = meant?.description ?: meant?.name?.takeIf { it != text },
            )
        }
        for (part in later) visit(part)
    }

    /** The language that most of the letters in [runs] are in. */
    private fun languageOf(runs: List<SvgTextRun>): String? =
        runs.groupBy { languages[it] }.maxByOrNull { (_, of) -> of.sumOf { it.glyphs.size } }?.key

    private fun flush() {
        if (plain.isEmpty()) return
        for ((block, runs) in SvgTextContent.blocksOf(plain)) out += KiteStructuredText(listOf(block)).readingItems(languageOf(runs.flatten()))
        plain.clear()
    }

    private fun hasText(node: SvgReadElement): Boolean = node.parts.any { part ->
        when (part) {
            is SvgTextRun -> part.glyphs.any { it.text.isNotBlank() }
            is SvgReadElement -> !part.el?.attrs?.get("aria-hidden").equals("true", ignoreCase = true) && hasText(part)
        }
    }

    private fun hasLabelledSpan(node: SvgReadElement): Boolean =
        node.parts.any { it is SvgReadElement && (said(it).label != null || hasLabelledSpan(it)) }

    private val SvgReadElement.tag: String get() = el?.tag?.lowercase().orEmpty()

    private companion object {
        /** The roles that a [KiteRole] has the name of. */
        val ROLES = mapOf(
            "heading" to KiteRole.HEADING, "listitem" to KiteRole.LIST_ITEM, "code" to KiteRole.CODE, "blockquote" to KiteRole.QUOTE,
            "cell" to KiteRole.TABLE_CELL, "gridcell" to KiteRole.TABLE_CELL, "columnheader" to KiteRole.TABLE_CELL,
            "rowheader" to KiteRole.TABLE_CELL, "caption" to KiteRole.CAPTION, "figcaption" to KiteRole.CAPTION,
        )
        val PICTURES = setOf("img", "image", "graphics-document", "graphics-object", "graphics-symbol")
        val SPANS = setOf("tspan", "textpath")

        /** What is heard by the words in it, and not as a picture. */
        val WORDED = setOf("a", "text", "tspan", "textpath")
        val WORDED_ROLES = setOf("link", "button", "tab", "option", "menuitem", "treeitem", "checkbox", "radio", "switch", "tooltip", "paragraph", "note")
    }
}
