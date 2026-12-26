package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.epub.CaseMapping
import io.github.yuroyami.kitepdf.epub.css.ComputedStyle
import io.github.yuroyami.kitepdf.epub.css.Display
import io.github.yuroyami.kitepdf.epub.css.TextTransform
import io.github.yuroyami.kitepdf.epub.css.WhiteSpaceMode

/**
 * The text of an element as the page shows it, for `innerText` (HTML, 3.2.7, "get the text steps";
 * #1258). It leaves out what is not rendered, collapses white space as the element's `white-space`
 * says, and puts line breaks for `br` and around blocks, two of them around a paragraph.
 *
 * [styleOf] cascades the style of an element from the elements around it, the nearest first, and the
 * style of its parent. [tagOf] names an HTML element, and answers null for any other.
 */
internal class RenderedText(
    private val styleOf: (KiteXmlNode.Element, List<KiteXmlNode.Element>, ComputedStyle) -> ComputedStyle,
    private val tagOf: (KiteXmlNode.Element) -> String?,
) {
    private val out = StringBuilder()

    /** The line breaks that the next text needs before it, zero for none. */
    private var breaks = 0

    /** Whether collapsed white space comes before the next text. */
    private var space = false

    /** Something the walk has yet to do: a node to read, or the end of an element. */
    private class Step(val node: KiteXmlNode?, val ancestors: List<KiteXmlNode.Element>, val style: ComputedStyle, val end: (() -> Unit)?)

    /** The text of [el], whose own style is [style] and whose ancestors are [ancestors], the nearest first. */
    fun of(el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>, style: ComputedStyle): String {
        val steps = ArrayList<Step>()
        fun children(parent: KiteXmlNode.Element, above: List<KiteXmlNode.Element>, parentStyle: ComputedStyle) {
            val inside = listOf(parent) + above
            for (i in parent.children.indices.reversed()) steps.add(Step(parent.children[i], inside, parentStyle, null))
        }
        if (tagOf(el) !in REPLACED) children(el, ancestors, style)
        while (steps.isNotEmpty()) {
            val step = steps.removeAt(steps.lastIndex)
            step.end?.invoke()
            when (val node = step.node) {
                is KiteXmlNode.Text -> if (step.style.visible) text(node.text, step.style)
                is KiteXmlNode.Element -> {
                    val tag = tagOf(node)
                    if (tag in REPLACED) continue
                    val own = styleOf(node, step.ancestors, step.style)
                    // The layout reads the text of a ruby itself, so its own style sheet hides `rt` from the flow.
                    if (own.display == Display.NONE && tag != "rt") continue
                    if (tag == "br") { flush(); out.append('\n'); continue }
                    val around = when {
                        tag == "p" -> 2
                        tag == "option" || tag == "optgroup" || own.display in BLOCKS -> 1
                        else -> 0
                    }
                    breaks = maxOf(breaks, around)
                    val after: (() -> Unit)? = when {
                        around > 0 -> { { breaks = maxOf(breaks, around) } }
                        own.display == Display.TABLE_CELL && followed(node, step.ancestors, step.style, Display.TABLE_CELL) -> { { flush(); out.append('\t') } }
                        own.display == Display.TABLE_ROW && followed(node, step.ancestors, step.style, Display.TABLE_ROW) -> { { flush(); out.append('\n') } }
                        own.display == Display.TABLE_ROW_GROUP && rowsFollow(node) -> { { flush(); out.append('\n') } }
                        else -> null
                    }
                    if (after != null) steps.add(Step(null, step.ancestors, step.style, after))
                    children(node, step.ancestors, own)
                }
                else -> {}
            }
        }
        return out.toString()
    }

    /** Whether a sibling after [node] shows as [display], so that a tab or a line break parts the two. */
    private fun followed(node: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>, parentStyle: ComputedStyle, display: Display): Boolean {
        val siblings = node.parent?.children ?: return false
        for (i in siblings.indexOfFirst { it === node } + 1 until siblings.size) {
            val next = siblings[i] as? KiteXmlNode.Element ?: continue
            if (styleOf(next, ancestors, parentStyle).display == display) return true
        }
        return false
    }

    /** Whether a row of the same table comes after the row group [node]. */
    private fun rowsFollow(node: KiteXmlNode.Element): Boolean {
        val siblings = node.parent?.children ?: return false
        return siblings.drop(siblings.indexOfFirst { it === node } + 1).any { it is KiteXmlNode.Element && tagOf(it) in ROW_GROUPS }
    }

    /** Writes the line breaks that wait, none at the start of the text. Collapsed space at the end of a line goes. */
    private fun flush() {
        if (breaks > 0) {
            if (out.isNotEmpty()) repeat(breaks) { out.append('\n') }
            breaks = 0
        }
        space = false
    }

    private fun text(data: String, style: ComputedStyle) {
        val keepsSpaces = style.whiteSpace == WhiteSpaceMode.PRE || style.whiteSpace == WhiteSpaceMode.PRE_WRAP
        val keepsLines = keepsSpaces || style.whiteSpace == WhiteSpaceMode.PRE_LINE
        val shown = StringBuilder()
        var i = 0
        while (i < data.length) {
            val c = data[i]
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C') {
                i++
                when {
                    keepsSpaces || (keepsLines && c == '\n') -> { flushBefore(shown, keep = keepsSpaces); shown.append(c) }
                    else -> space = true
                }
                continue
            }
            val atWord = space || (shown.isEmpty() && (breaks > 0 || out.isEmpty() || out.last().isWhitespace())) || (shown.isNotEmpty() && shown.last().isWhitespace())
            flushBefore(shown, keep = true)
            val pair = c.isHighSurrogate() && i + 1 < data.length && data[i + 1].isLowSurrogate()
            val cp = if (pair) 0x10000 + ((c.code - 0xD800) shl 10) + (data[i + 1].code - 0xDC00) else c.code
            val end = i + if (pair) 2 else 1
            shown.append(cased(cp, style, atWord) ?: data.substring(i, end))
            i = end
        }
        out.append(shown)
    }

    /** What stands before the next char of a text whose chars so far are [shown]: line breaks, or a collapsed space when it is to [keep]. */
    private fun flushBefore(shown: StringBuilder, keep: Boolean) {
        if (breaks > 0) {
            flush()
        } else if (space) {
            val last = shown.lastOrNull() ?: out.lastOrNull()
            if (keep && last != null && last != '\n' && last != '\t') shown.append(' ')
            space = false
        }
    }

    private fun cased(cp: Int, style: ComputedStyle, atWord: Boolean): String? = when (style.textTransform) {
        TextTransform.NONE -> null
        TextTransform.UPPERCASE -> CaseMapping.uppercaseFull(cp, style.language)
        TextTransform.LOWERCASE -> CaseMapping.lowercaseFull(cp, style.language)
        TextTransform.CAPITALIZE -> if (atWord) CaseMapping.titlecaseFull(cp, style.language) else null
    }

    private companion object {
        /** The displays that stand on lines of their own. */
        val BLOCKS = setOf(Display.BLOCK, Display.LIST_ITEM, Display.TABLE, Display.FLEX, Display.GRID)

        val ROW_GROUPS = setOf("tbody", "tfoot", "thead", "tr")

        /** The elements whose content a page never shows as text. */
        val REPLACED = setOf("audio", "canvas", "iframe", "img", "input", "meter", "object", "progress", "textarea", "video")
    }
}
