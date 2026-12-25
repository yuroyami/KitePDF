package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteScriptControl
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.epub.css.FormStates

/**
 * The form controls of a chapter whose scripts run, as its pages show them and as a viewer lets
 * the reader change them (#1280). A chapter without scripts keeps the layout of its markup.
 */
internal class FormControls(private val dom: ScriptDom) {

    private val tree get() = dom.selectorTree

    /** What the page shows for the control [el], or null for an element that is none. */
    fun shown(el: KiteXmlNode.Element): ScriptDom.Shown? {
        val look = FormStates.lookOf(el, tree) ?: return null
        fun text(name: String, value: String) = ScriptDom.Shown(ScriptDom.CONTROL_STATE, name, KiteXmlNode.Text(value))
        return when (look) {
            FormStates.Look.NONE -> text("none", "")
            FormStates.Look.MARK -> ScriptDom.Shown(ScriptDom.CONTROL_STATE, "mark", mark(FormStates.typeOf(el, tree) == "radio", FormStates.isChecked(el, tree)))
            FormStates.Look.BUTTON -> {
                val type = FormStates.typeOf(el, tree)
                text("button", dom.attr(el, "value") ?: if (type == "submit") "Submit" else if (type == "reset") "Reset" else BLANK)
            }
            FormStates.Look.LIST -> {
                val options = FormStates.optionsOf(el, tree)
                val open = dom.attr(el, "multiple") != null || (dom.attr(el, "size")?.trim()?.toIntOrNull() ?: 0) > 1
                // A list that shows several options at a time shows them all, and one of a single row its choice.
                if (open) text("open", options.joinToString("\n") { (o, chosen, _) -> (if (chosen) "\u2022 " else "\u00A0\u00A0 ") + labelOf(o) }.ifEmpty { BLANK })
                else text("list", options.firstOrNull { it.second }?.let { labelOf(it.first) }.orEmpty().ifEmpty { BLANK })
            }
            FormStates.Look.FIELD, FormStates.Look.AREA -> {
                val name = if (look == FormStates.Look.AREA) "area" else "field"
                val value = FormStates.textOf(el, tree)
                when {
                    look == FormStates.Look.FIELD && value.isNotEmpty() -> text(
                        if (tree.state(el, "end") == "1") "field end" else name,
                        if (FormStates.typeOf(el, tree) == "password") "\u2022".repeat(value.length) else spaced(value),
                    )
                    value.isNotEmpty() -> text(name, value)
                    else -> dom.attr(el, "placeholder")?.takeIf { it.isNotEmpty() }?.let { text("$name placeholder", if (look == FormStates.Look.FIELD) spaced(it) else it) } ?: text(name, BLANK)
                }
            }
        }
    }

    /** Whether [el] is no text field, or one whose text is short enough to fit it at any usual width. */
    fun fits(el: KiteXmlNode.Element): Boolean =
        FormStates.lookOf(el, tree) != FormStates.Look.FIELD || FormStates.textOf(el, tree).length <= SHORT

    /** [s] with the spaces that a line would collapse as spaces that it keeps, as a one-line field shows them (#1423). */
    private fun spaced(s: String): String = if ("  " !in s && '\t' !in s && !s.startsWith(' ') && !s.endsWith(' ')) s else buildString {
        for ((i, c) in s.withIndex()) append(if (c == '\t' || c == ' ' && (i == 0 || i == s.lastIndex || s[i - 1] == ' ' || s[i - 1] == '\t')) '\u00A0' else c)
    }

    /** Whether the document holds a control that its pages show. */
    fun any(): Boolean {
        val stack = arrayListOf(dom.root)
        while (stack.isNotEmpty()) {
            val e = stack.removeAt(stack.lastIndex)
            if (FormStates.lookOf(e, tree) != null) return true
            for (c in e.children) if (c is KiteXmlNode.Element) stack.add(c)
        }
        return false
    }

    /** The box or the ring of a control, with its mark when it is [on], as a drawing 13 pixels wide. */
    private fun mark(radio: Boolean, on: Boolean): KiteXmlNode.Element {
        fun el(tag: String, vararg attrs: Pair<String, String>) = KiteXmlNode.Element(tag, mapOf(*attrs))
        val svg = el("svg", "xmlns" to ScriptDom.SVG_NS, "width" to "13", "height" to "13", "viewBox" to "0 0 13 13")
        fun add(e: KiteXmlNode.Element) { e.parent = svg; svg.children.add(e) }
        if (radio) add(el("circle", "cx" to "6.5", "cy" to "6.5", "r" to "6", "fill" to "#ffffff", "stroke" to "#767676"))
        else add(el("rect", "x" to "0.5", "y" to "0.5", "width" to "12", "height" to "12", "fill" to "#ffffff", "stroke" to "#767676"))
        if (on) {
            if (radio) add(el("circle", "cx" to "6.5", "cy" to "6.5", "r" to "3", "fill" to "#000000"))
            else add(el("path", "d" to "M3 6.5 L5.5 9 L10 3.5", "fill" to "none", "stroke" to "#000000", "stroke-width" to "2"))
        }
        return svg
    }

    /** The label of an option: its `label` attribute, or else its text with white space collapsed (HTML, 4.10.10). */
    private fun labelOf(option: KiteXmlNode.Element): String =
        dom.attr(option, "label")?.takeIf { it.isNotEmpty() } ?: collapsed(dom.textOf(option))

    private fun collapsed(s: String): String = s.split(' ', '\t', '\n', '\u000C', '\r').filter { it.isNotEmpty() }.joinToString(" ")

    /** [el] for a viewer, at [rect] of the page [location], or null when the reader cannot change it. */
    fun control(el: KiteXmlNode.Element, key: String, location: KiteLocation, rect: KiteRectangle): KiteScriptControl? {
        val look = FormStates.lookOf(el, tree) ?: return null
        if (!FormStates.isEditable(el, tree)) return null
        val label = dom.attr(el, "aria-label") ?: labelElement(el)?.let { collapsed(dom.textOf(it)) } ?: dom.attr(el, "title")
        val name = label?.takeIf { it.isNotBlank() }
        if (look == FormStates.Look.LIST) {
            val options = FormStates.optionsOf(el, tree).map { (o, chosen, enabled) -> KiteScriptControl.Option(labelOf(o), chosen, enabled) }
            return KiteScriptControl(
                key, KiteScriptControl.Kind.Choice, options.firstOrNull { it.isSelected }?.label.orEmpty(), location, rect,
                options = options, isMultiple = dom.attr(el, "multiple") != null, label = name,
            )
        }
        if (look != FormStates.Look.FIELD && look != FormStates.Look.AREA) return null
        val area = look == FormStates.Look.AREA
        return KiteScriptControl(
            key, if (area) KiteScriptControl.Kind.TextArea else KiteScriptControl.Kind.TextField, FormStates.textOf(el, tree), location, rect,
            inputType = if (area) "" else FormStates.typeOf(el, tree), maxLength = maxLength(el), label = name,
        )
    }

    /** The `maxlength` of a text control, or null without a valid one (HTML, 4.10.18.3). */
    fun maxLength(el: KiteXmlNode.Element): Int? = dom.attr(el, "maxlength")?.trim()?.toIntOrNull()?.takeIf { it >= 0 }

    /** The label element of [el]: the one that names its id, or else the one around it. */
    private fun labelElement(el: KiteXmlNode.Element): KiteXmlNode.Element? {
        val id = dom.attr(el, "id")
        var root = el
        while (true) {
            val up = root.parent ?: break
            if (dom.nameOf(up).localName == "label" && dom.attr(up, "for") == null) return up
            root = up
        }
        if (id.isNullOrEmpty()) return null
        val stack = arrayListOf(root)
        while (stack.isNotEmpty()) {
            val e = stack.removeAt(stack.lastIndex)
            if (dom.nameOf(e).localName == "label" && dom.attr(e, "for") == id) return e
            for (c in e.children.asReversed()) if (c is KiteXmlNode.Element) stack.add(c)
        }
        return null
    }

    private companion object {
        /** What an empty control shows, which gives it the height of a line. */
        const val BLANK = "\u00A0"

        /** The most characters of a text that needs no look at whether its field is too narrow for it. */
        const val SHORT = 3
    }
}
