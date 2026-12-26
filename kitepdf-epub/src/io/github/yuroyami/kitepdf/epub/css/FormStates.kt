package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.epub.script.WhatwgUrl

/**
 * The pseudo-classes of a form control's state (HTML, 4.16.3). A control's checkedness, an option's
 * selectedness, a control's value and the indeterminate flag are what a script set, which
 * [SelectorTree.state] reads, and else what the control's attributes and text say (#552).
 */
internal object FormStates {

    /**
     * The start of the key under which an element's layout attribute map keeps a state that a script set.
     * No attribute name can hold the character, so no selector and no serializer reads it as one.
     */
    const val STATE = "\u0000"

    /** The checkedness of an input: what a script set, else its `checked` attribute (HTML, 4.10.5). */
    private fun checkedness(el: KiteXmlNode.Element, tree: SelectorTree): Boolean =
        tree.state(el, "checked")?.let { it == "1" } ?: (tree.attr(el, "checked") != null)

    /**
     * The value of an input or a textarea: what a script set, else its `value` attribute or its text,
     * sanitized by the input's type as a script reads it (#605).
     */
    private fun value(el: KiteXmlNode.Element, local: String?, tree: SelectorTree): String {
        val raw = tree.state(el, "value")
            ?: if (local == "textarea") el.children.filterIsInstance<KiteXmlNode.Text>().joinToString("") { it.text } else tree.attr(el, "value")
        return FormValues.sanitize(if (local == "textarea") "textarea" else inputType(el, tree), raw.orEmpty()) { tree.attr(el, it) }
    }

    fun matches(kind: PseudoKind, el: KiteXmlNode.Element, tree: SelectorTree): Boolean {
        val local = html(el, tree)
        return when (kind) {
            PseudoKind.CHECKED -> checked(el, local, tree)
            PseudoKind.DEFAULT -> when (local) {
                "input" -> inputType(el, tree).let { (it == "checkbox" || it == "radio") && tree.attr(el, "checked") != null } ||
                    isDefaultButton(el, tree)
                "option" -> tree.attr(el, "selected") != null
                "button" -> isDefaultButton(el, tree)
                else -> false
            }
            PseudoKind.INDETERMINATE -> when (local) {
                // The group holds the radio itself (HTML 4.10.5.1.15), as it does for validity below.
                "input" -> when (inputType(el, tree)) {
                    "checkbox" -> tree.state(el, "indeterminate") == "1"
                    "radio" -> !groupChecked(el, tree)
                    else -> false
                }
                "progress" -> tree.attr(el, "value") == null
                else -> false
            }
            PseudoKind.DISABLED -> local in DISABLEABLE && disabled(el, local!!, tree)
            PseudoKind.ENABLED -> local in DISABLEABLE && !disabled(el, local!!, tree)
            PseudoKind.REQUIRED -> required(el, local, tree)
            PseudoKind.OPTIONAL -> (local == "input" || local == "select" || local == "textarea") && !required(el, local, tree)
            PseudoKind.READ_WRITE -> readWrite(el, local, tree)
            PseudoKind.READ_ONLY -> !readWrite(el, local, tree)
            PseudoKind.PLACEHOLDER_SHOWN -> tree.attr(el, "placeholder") != null && when (local) {
                "input" -> inputType(el, tree) in PLACEHOLDER_TYPES && value(el, local, tree).isEmpty()
                "textarea" -> value(el, local, tree).isEmpty()
                else -> false
            }
            PseudoKind.VALID -> validity(el, local, tree) == true
            PseudoKind.INVALID -> validity(el, local, tree) == false
            PseudoKind.IN_RANGE -> range(el, local, tree) == true
            PseudoKind.OUT_OF_RANGE -> range(el, local, tree) == false
            else -> false
        }
    }

    /** The type of an input, by HTML's keywords, `text` for a missing or unknown one. */
    private fun inputType(el: KiteXmlNode.Element, tree: SelectorTree): String =
        tree.attr(el, "type")?.let(::asciiLower)?.takeIf { it in INPUT_TYPES } ?: "text"

    // Blink matches no indeterminate checkbox, though its checkedness is true.
    private fun checked(el: KiteXmlNode.Element, local: String?, tree: SelectorTree): Boolean = when (local) {
        "input" -> when (inputType(el, tree)) {
            "checkbox" -> checkedness(el, tree) && tree.state(el, "indeterminate") != "1"
            "radio" -> checkedness(el, tree)
            else -> false
        }
        "option" -> selected(el, tree)
        else -> false
    }

    /**
     * The selectedness of an option (HTML, 4.10.7): what a script or the reader chose, else its
     * `selected` attribute, but that a select of one choice shown at a time has the last option so
     * marked, or else its first enabled option.
     */
    private fun selected(option: KiteXmlNode.Element, tree: SelectorTree): Boolean {
        val select = optionSelect(option, tree) ?: return marked(option, tree)
        return if (tree.attr(select, "multiple") != null) marked(option, tree) else chosen(select, tree) === option
    }

    private fun marked(option: KiteXmlNode.Element, tree: SelectorTree): Boolean =
        tree.state(option, "selected")?.let { it == "1" } ?: (tree.attr(option, "selected") != null)

    /** The chosen option of a [select] of one choice, or null. A script that set a value no option has cleared the choice, until the options change (#1270). */
    private fun chosen(select: KiteXmlNode.Element, tree: SelectorTree): KiteXmlNode.Element? =
        tree.memo("chosen", select) { listOfNotNull(findChosen(select, tree)) }.firstOrNull()

    private fun findChosen(select: KiteXmlNode.Element, tree: SelectorTree): KiteXmlNode.Element? {
        val options = options(select, tree)
        options.lastOrNull { marked(it, tree) }?.let { return it }
        if ((tree.attr(select, "size")?.trim()?.toIntOrNull() ?: 0) > 1 || tree.state(select, "none") != null) return null
        return options.firstOrNull { !disabled(it, "option", tree) }
    }

    private fun optionSelect(option: KiteXmlNode.Element, tree: SelectorTree): KiteXmlNode.Element? {
        var p = parentElement(option) ?: return null
        if (html(p, tree) == "optgroup") p = parentElement(p) ?: return null
        return p.takeIf { html(it, tree) == "select" }
    }

    /** The list of options of a select: its option children and those of its optgroup children. */
    private fun options(select: KiteXmlNode.Element, tree: SelectorTree): List<KiteXmlNode.Element> {
        val out = ArrayList<KiteXmlNode.Element>()
        for (c in select.children) if (c is KiteXmlNode.Element) when (html(c, tree)) {
            "option" -> out.add(c)
            "optgroup" -> for (o in c.children) if (o is KiteXmlNode.Element && html(o, tree) == "option") out.add(o)
        }
        return out
    }

    /**
     * Whether a control is disabled (HTML, 4.10.18.5): by its own `disabled` attribute, or an option's
     * optgroup's, or a disabled fieldset around it, unless it sits in that fieldset's first legend.
     */
    private fun disabled(el: KiteXmlNode.Element, local: String, tree: SelectorTree): Boolean {
        if (tree.attr(el, "disabled") != null) return true
        if (local == "option") return parentElement(el)?.let { html(it, tree) == "optgroup" && tree.attr(it, "disabled") != null } ?: false
        if (local == "optgroup") return false
        var child = el
        var p = parentElement(el)
        while (p != null) {
            if (html(p, tree) == "fieldset" && tree.attr(p, "disabled") != null) {
                val legend = p.children.firstOrNull { it is KiteXmlNode.Element && html(it, tree) == "legend" }
                if (child !== legend) return true
            }
            child = p
            p = parentElement(p)
        }
        return false
    }

    private fun required(el: KiteXmlNode.Element, local: String?, tree: SelectorTree): Boolean = when (local) {
        "input" -> inputType(el, tree) in REQUIRED_TYPES && tree.attr(el, "required") != null
        "select", "textarea" -> tree.attr(el, "required") != null
        else -> false
    }

    /** `:read-write`: a mutable text control, or an element an editing host holds (HTML, 4.16.3 and 6.8.1). */
    private fun readWrite(el: KiteXmlNode.Element, local: String?, tree: SelectorTree): Boolean {
        when (local) {
            "input" -> return inputType(el, tree) in READONLY_TYPES && tree.attr(el, "readonly") == null && !disabled(el, local, tree)
            "textarea" -> return tree.attr(el, "readonly") == null && !disabled(el, local, tree)
        }
        var e: KiteXmlNode.Element? = el
        while (e != null) {
            when (tree.attr(e, "contenteditable")?.let(::asciiLower)) {
                "", "true", "plaintext-only" -> return true
                "false" -> return false
            }
            e = parentElement(e)
        }
        return false
    }

    /**
     * Whether a candidate for constraint validation satisfies its constraints (HTML, 4.10.21). A form or
     * a fieldset is invalid when a control in it is. Null for an element that is neither.
     */
    private fun validity(el: KiteXmlNode.Element, local: String?, tree: SelectorTree): Boolean? = when (local) {
        "form", "fieldset" -> !anyInvalid(el, tree)
        "input", "select", "textarea", "button" -> if (!candidate(el, local, tree)) null else controlValid(el, local, tree)
        else -> null
    }

    private fun anyInvalid(el: KiteXmlNode.Element, tree: SelectorTree): Boolean = firstUnder(el) { c ->
        val local = html(c, tree)
        local in CONTROLS && candidate(c, local!!, tree) && !controlValid(c, local, tree)
    } != null

    /**
     * The first element under [top] in tree order that passes [test], or null. It holds its way on a list,
     * as a script can nest elements deeper than the stack goes.
     */
    private inline fun firstUnder(top: KiteXmlNode.Element, test: (KiteXmlNode.Element) -> Boolean): KiteXmlNode.Element? {
        val open = ArrayList<Iterator<KiteXmlNode>>()
        open.add(top.children.iterator())
        while (open.isNotEmpty()) {
            val children = open.last()
            if (!children.hasNext()) { open.removeAt(open.lastIndex); continue }
            val c = children.next() as? KiteXmlNode.Element ?: continue
            if (test(c)) return c
            open.add(c.children.iterator())
        }
        return null
    }

    private fun candidate(el: KiteXmlNode.Element, local: String, tree: SelectorTree): Boolean {
        if (disabled(el, local, tree)) return false
        var p = parentElement(el)
        while (p != null) { if (html(p, tree) == "datalist") return false; p = parentElement(p) }
        return when (local) {
            "input" -> inputType(el, tree).let { it != "hidden" && it != "reset" && it != "button" && !(it in READONLY_TYPES && tree.attr(el, "readonly") != null) }
            "button" -> (tree.attr(el, "type")?.let(::asciiLower) ?: "submit").let { it != "reset" && it != "button" }
            "textarea" -> tree.attr(el, "readonly") == null
            else -> true
        }
    }

    private fun controlValid(el: KiteXmlNode.Element, local: String, tree: SelectorTree): Boolean =
        problems(el, tree).all { it == PATTERN_UNKNOWN }

    /** Whether the constraint validation of a form looks at [el] (HTML, 4.10.21.1; #1255). */
    fun willValidate(el: KiteXmlNode.Element, tree: SelectorTree): Boolean = html(el, tree).let { it in CONTROLS && candidate(el, it!!, tree) }

    /** The kinds of controls that show their value: a check box or a radio button is a [MARK]. */
    enum class Look { FIELD, AREA, LIST, BUTTON, MARK, NONE }

    /** How the control [el] looks on a page, or null when it is no control that shows its value (HTML, 15.5; #1280). */
    fun lookOf(el: KiteXmlNode.Element, tree: SelectorTree): Look? = when (html(el, tree)) {
        "textarea" -> Look.AREA
        "select" -> Look.LIST
        "input" -> when (inputType(el, tree)) {
            "hidden", "image", "file" -> Look.NONE
            "submit", "reset", "button" -> Look.BUTTON
            "checkbox", "radio" -> Look.MARK
            else -> Look.FIELD
        }
        else -> null
    }

    /** The `type` of the input [el]. */
    fun typeOf(el: KiteXmlNode.Element, tree: SelectorTree): String = inputType(el, tree)

    /**
     * The text in the text control [el] as the reader sees it. What the reader typed stays as it was
     * typed, where the `value` of a number field answers nothing for half a number.
     */
    fun textOf(el: KiteXmlNode.Element, tree: SelectorTree): String =
        (if (tree.state(el, "typed") == "1") tree.state(el, "value") else null) ?: value(el, html(el, tree), tree)

    /** Whether the check box or radio button [el] is checked. */
    fun isChecked(el: KiteXmlNode.Element, tree: SelectorTree): Boolean = checkedness(el, tree)

    /** The options of the select [el], in order. */
    fun optionList(el: KiteXmlNode.Element, tree: SelectorTree): List<KiteXmlNode.Element> = options(el, tree)

    /** The chosen options of the select [el], in order. */
    fun chosenOptions(el: KiteXmlNode.Element, tree: SelectorTree): List<KiteXmlNode.Element> =
        if (tree.attr(el, "multiple") != null) options(el, tree).filter { marked(it, tree) } else listOfNotNull(chosen(el, tree))

    /** Whether the option [el] is chosen by what a script or the reader did, or else by its `selected` attribute. */
    fun isMarked(el: KiteXmlNode.Element, tree: SelectorTree): Boolean = marked(el, tree)

    /** The select that the option [el] belongs to, or null. */
    fun selectOf(el: KiteXmlNode.Element, tree: SelectorTree): KiteXmlNode.Element? = optionSelect(el, tree)

    /** The options of the select [el], in order, each with whether it is chosen and whether the reader can choose it. */
    fun optionsOf(el: KiteXmlNode.Element, tree: SelectorTree): List<Triple<KiteXmlNode.Element, Boolean, Boolean>> {
        val options = options(el, tree)
        val one = if (tree.attr(el, "multiple") == null) chosen(el, tree) else null
        return options.map { Triple(it, if (tree.attr(el, "multiple") != null) marked(it, tree) else it === one, !disabled(it, "option", tree)) }
    }

    /** Whether the reader can change [el]: a text control that is not read-only, or a select, and neither disabled. */
    fun isEditable(el: KiteXmlNode.Element, tree: SelectorTree): Boolean = when (val local = html(el, tree)) {
        "input", "textarea" -> readWrite(el, local, tree)
        "select" -> !disabled(el, local, tree)
        else -> false
    }

    /**
     * What is wrong with the value of [el], as the names of `ValidityState` (HTML, 4.10.21.1; #1255), and
     * [PATTERN_UNKNOWN] for a pattern that only a script's own `RegExp` can match.
     */
    fun problems(el: KiteXmlNode.Element, tree: SelectorTree): List<String> {
        val local = html(el, tree)
        val out = ArrayList<String>()
        if (!tree.state(el, "custom").isNullOrEmpty()) out += "customError"
        if (local !in CONTROLS || local == "button") return out
        if (required(el, local, tree) && missing(el, local!!, tree)) out += "valueMissing"
        if (local == "select") return out
        val value = value(el, local, tree)
        // Text of the reader that is no value of its type, such as half a number (HTML, 4.10.5.1.12; #1426).
        if (value.isEmpty() && local == "input" && inputType(el, tree) in PARSED_TYPES && tree.state(el, "typed") == "1" && !tree.state(el, "value").isNullOrEmpty()) {
            out += "badInput"
        }
        if (value.isEmpty()) return out
        val type = if (local == "textarea") "textarea" else inputType(el, tree)
        // Only what the reader typed is too long or too short.
        if ((type == "textarea" || type in PATTERN_TYPES) && tree.state(el, "typed") == "1") {
            fun limit(name: String) = tree.attr(el, name)?.trim()?.toIntOrNull()?.takeIf { it >= 0 }
            limit("maxlength")?.let { if (value.length > it) out += "tooLong" }
            limit("minlength")?.let { if (value.length < it) out += "tooShort" }
        }
        when (type) {
            "email" -> if (addresses(el, value, tree).any { !isEmail(it) }) out += "typeMismatch"
            "url" -> if (WhatwgUrl.parse(value) == null) out += "typeMismatch"
        }
        val pattern = if (type in PATTERN_TYPES) tree.attr(el, "pattern") else null
        if (pattern != null) {
            when (InputPattern.match(pattern, value, if (type == "email") addresses(el, value, tree) else listOf(value))) {
                InputPattern.Answer.OK -> {}
                InputPattern.Answer.OFF -> out += "patternMismatch"
                InputPattern.Answer.UNKNOWN -> out += PATTERN_UNKNOWN
            }
        }
        val number = FormValues.numeric(type, value) ?: return out
        val min = tree.attr(el, "min")?.let { FormValues.numeric(type, it) }
        val max = tree.attr(el, "max")?.let { FormValues.numeric(type, it) }
        // The range of a time goes around midnight when its end is before its start (HTML, 4.10.5.1.10).
        if (type == "time" && min != null && max != null && max < min) {
            if (number > max && number < min) { out += "rangeUnderflow"; out += "rangeOverflow" }
        } else {
            if (min != null && number < min) out += "rangeUnderflow"
            if (max != null && number > max) out += "rangeOverflow"
        }
        if (FormValues.offStep(type, number) { tree.attr(el, it) }) out += "stepMismatch"
        return out
    }

    /** The addresses in the [value] of an email field, more than one of them with `multiple`. */
    private fun addresses(el: KiteXmlNode.Element, value: String, tree: SelectorTree): List<String> =
        if (tree.attr(el, "multiple") != null) value.split(',').map { it.trim() } else listOf(value)

    /** Whether [s] is a valid email address, as HTML, 4.10.5.1.5 writes it: a loop, as a book gives the text and its length. */
    private fun isEmail(s: String): Boolean {
        val at = s.indexOf('@')
        if (at <= 0 || !(0 until at).all { isAlphanumeric(s[it]) || s[it] in EMAIL_SIGNS }) return false
        var start = at + 1
        while (true) {
            var end = start
            while (end < s.length && (isAlphanumeric(s[end]) || s[end] == '-')) end++
            if (end == start || end - start > 63 || s[start] == '-' || s[end - 1] == '-') return false
            if (end == s.length) return true
            if (s[end] != '.') return false
            start = end + 1
        }
    }

    private fun isAlphanumeric(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

    /** Whether the required control [el] lacks a value. A text control that nobody can change never does (HTML, 4.10.5.3.4). */
    private fun missing(el: KiteXmlNode.Element, local: String, tree: SelectorTree): Boolean = when (local) {
        "input" -> when (inputType(el, tree)) {
            "checkbox" -> !checkedness(el, tree)
            "radio" -> !groupChecked(el, tree)
            "file" -> value(el, local, tree).isEmpty()
            else -> readWrite(el, local, tree) && value(el, local, tree).isEmpty()
        }
        "textarea" -> readWrite(el, local, tree) && value(el, local, tree).isEmpty()
        "select" -> {
            val options = options(el, tree)
            val chosen = chosenOptions(el, tree)
            chosen.isEmpty() || (chosen.size == 1 && chosen[0] === options.firstOrNull() && placeholderOption(el, chosen[0], tree))
        }
        else -> false
    }

    /** Whether [option] is the placeholder label option of [select]: an empty value in a select of one choice shown at a time. */
    private fun placeholderOption(select: KiteXmlNode.Element, option: KiteXmlNode.Element, tree: SelectorTree): Boolean =
        tree.attr(select, "multiple") == null && (tree.attr(select, "size")?.trim()?.toIntOrNull() ?: 1) <= 1 &&
            parentElement(option) === select &&
            (tree.attr(option, "value") ?: option.children.filterIsInstance<KiteXmlNode.Text>().joinToString("") { it.text }).isEmpty()

    /**
     * Whether an input of a number or a date with a range is in it (HTML, 4.10.5.3.7), or null for an element with no
     * range to be in. A range input is always in its range, as its value is clamped to it.
     */
    private fun range(el: KiteXmlNode.Element, local: String?, tree: SelectorTree): Boolean? {
        if (local != "input") return null
        return when (inputType(el, tree)) {
            "range" -> if (candidate(el, local, tree)) true else null
            in NUMBER_TYPES -> {
                if ((tree.attr(el, "min") == null && tree.attr(el, "max") == null) || !candidate(el, local, tree)) return null
                problems(el, tree).none { it == "rangeUnderflow" || it == "rangeOverflow" }
            }
            else -> null
        }
    }

    /**
     * Whether a radio button of the group of [input] is checked, itself or one of its form with its name, or of
     * its tree when it has no form. A page of many asks for each, so one walk finds the checked groups of the tree.
     */
    private fun groupChecked(input: KiteXmlNode.Element, tree: SelectorTree): Boolean {
        val name = tree.attr(input, "name")?.takeIf { it.isNotEmpty() } ?: return checkedness(input, tree)
        var top = input
        while (true) top = top.parent ?: break
        val checked = tree.memo("radios", top) {
            val groups = HashSet<Pair<KiteXmlNode.Element?, String>>()
            firstUnder(top) { c ->
                if (html(c, tree) == "input" && inputType(c, tree) == "radio" && checkedness(c, tree)) tree.attr(c, "name")?.let { groups += formOf(c, tree) to it }
                false
            }
            groups
        }
        return (formOf(input, tree) to name) in checked
    }

    private fun formOf(el: KiteXmlNode.Element, tree: SelectorTree): KiteXmlNode.Element? {
        var p = parentElement(el)
        while (p != null) { if (html(p, tree) == "form") return p; p = parentElement(p) }
        return null
    }

    /** Whether [el] is the default button of its form: the first submit button in it (HTML, 4.10.22.2). */
    private fun isDefaultButton(el: KiteXmlNode.Element, tree: SelectorTree): Boolean {
        if (!isSubmitButton(el, tree)) return false
        val form = formOf(el, tree) ?: return false
        return tree.memo("submit", form) { listOfNotNull(firstUnder(form) { isSubmitButton(it, tree) }) }.firstOrNull() === el
    }

    private fun isSubmitButton(el: KiteXmlNode.Element, tree: SelectorTree): Boolean = when (html(el, tree)) {
        "button" -> (tree.attr(el, "type")?.let(::asciiLower) ?: "submit").let { it != "reset" && it != "button" }
        "input" -> inputType(el, tree).let { it == "submit" || it == "image" }
        else -> false
    }

    private val DISABLEABLE = setOf("button", "input", "select", "textarea", "optgroup", "option", "fieldset")
    private val CONTROLS = setOf("button", "input", "select", "textarea")
    private val INPUT_TYPES = setOf(
        "hidden", "text", "search", "tel", "url", "email", "password", "date", "month", "week", "time", "datetime-local", "number",
        "range", "color", "checkbox", "radio", "file", "submit", "image", "reset", "button",
    )
    private val REQUIRED_TYPES = setOf(
        "text", "search", "tel", "url", "email", "password", "date", "month", "week", "time", "datetime-local", "number",
        "checkbox", "radio", "file",
    )
    private val READONLY_TYPES = setOf(
        "text", "search", "tel", "url", "email", "password", "date", "month", "week", "time", "datetime-local", "number",
    )
    /** The types whose text the reader types and whose value has a form of its own. */
    private val PARSED_TYPES = setOf("number", "date", "month", "week", "time", "datetime-local")
    private val PATTERN_TYPES = setOf("text", "search", "tel", "url", "email", "password")
    private val NUMBER_TYPES = setOf("number", "date", "month", "week", "time", "datetime-local")
    private const val EMAIL_SIGNS = ".!#$%&'*+/=?^_`{|}~-"

    /** What [problems] names a pattern that [InputPattern] does not know: no problem, but a question to the script's `RegExp`. */
    const val PATTERN_UNKNOWN = "patternUnknown"
    private val PLACEHOLDER_TYPES = setOf("text", "search", "tel", "url", "email", "password", "number")
}
