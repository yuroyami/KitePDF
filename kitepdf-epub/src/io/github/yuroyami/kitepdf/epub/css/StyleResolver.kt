package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

import io.github.yuroyami.kitepdf.core.css.CssValues
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.epub.GeneralCategory
import io.github.yuroyami.kitepdf.epub.appendCodePoint
import io.github.yuroyami.kitepdf.epub.codePointsOf
import io.github.yuroyami.kitepdf.epub.script.ScriptDom
import io.github.yuroyami.kitepdf.svg.SvgHostFont
import io.github.yuroyami.kitepdf.svg.SvgSiblings

/** The property of the reader's own rules that sets the colour of text and keeps its alpha (#1231). */
internal const val READER_COLOR_PROPERTY = "-kite-text-color"

/** The property that keeps a text field on one line, whose value is the end of the line that shows (#1423). */
private const val FIELD_LINE = "-kite-field-line"
/** The reader's `text-align` for body text, which leaves a centred or an end-aligned block as the book sets it (#1212). */
internal const val READER_ALIGN_PROPERTY = "-kite-text-align"

/** The properties whose percentages are of the containing block's width, resolved again by the layout (#838). */
internal val WIDTH_PERCENT_PROPERTIES: Set<String> = setOf(
    "width", "min-width", "max-width", "text-indent",
    "margin-top", "margin-right", "margin-bottom", "margin-left",
    "padding-top", "padding-right", "padding-bottom", "padding-left",
)

/**
 * The offsets and heights, whose percentages the layout resolves for a box out of the flow or a
 * relative one, against its containing block (CSS 2.1, 9.3.2 and 10.5; #1210).
 */
private val PLACED_PERCENT_PROPERTIES: Set<String> = setOf("left", "right", "top", "bottom", "height", "min-height", "max-height")

/**
 * The cascade. Given the UA sheet plus the document's author CSS, computes a
 * [ComputedStyle] for each element: match rules, pick a winner per property by
 * (origin/importance, specificity, source order), apply onto a style seeded with
 * the parent's inherited values, resolving lengths against the element's own
 * font size (so `em` and `%` mean the right thing).
 *
 * Cascade precedence (low→high): UA normal < author normal < author important <
 * UA important. Inline `style=""` counts as author CSS with above-selector
 * specificity.
 */
internal class StyleResolver(
    authorRules: List<StyleRule>,
    private val rootFontSizePt: Double,
    private val refWidthPt: Double,
    private val baseDirection: Direction = Direction.LTR,
    /** Percentage `height`/`min-height`/`max-height` resolve against this (the page content height); 0 disables them. */
    private val refHeightPt: Double = 0.0,
    /** Reader-app override rules ([Origin.READER]); they outrank author-important. */
    readerRules: List<StyleRule> = emptyList(),
    /**
     * False drops publisher CSS entirely: author rules AND inline `style=""`
     * attributes are ignored, leaving UA + reader rules only (the reader
     * setting `usePublisherCss = false`).
     */
    private val useAuthorCss: Boolean = true,
    /**
     * Multiplies the font sizes and line heights that the book gives in absolute units (`pt`,
     * `px`, `in`, `cm`, `mm`, `pc`, `Q`), so a reader's larger text also enlarges a book that
     * fixes its sizes. 1.0 keeps them as authored.
     */
    private val fixedSizeScale: Double = 1.0,
    /** False for a document that lays out horizontally whatever its `writing-mode` says: a frame's or a pre-paginated chapter's. */
    private val vertical: Boolean = true,
) {
    /** The text that the `var()` references of this document may still stand for. */
    private var substitution = CustomProperties.Budget()

    private val rules: List<StyleRule> =
        (UaStylesheet.rules + (if (useAuthorCss) authorRules else emptyList()) + readerRules).filter { rule ->
            // A page is a screen of the content area's size (CSS Conditional Rules 3, 6; #841).
            rule.media.all { MediaQueries.matches(it, refWidthPt, refHeightPt) }
        }

    fun initial(): ComputedStyle = ComputedStyle.initial(rootFontSizePt, direction = baseDirection)

    /** One selector of the rule at [order] in [rules]. */
    private class Indexed(val order: Int, val selector: Selector)

    /**
     * The selectors of [rules] by the id, else a class, else the tag of their subject compound,
     * and the rest in [any], as Blink's RuleSet and Gecko's selector maps keep them (#856). An
     * element is tested only against the selectors that can match it, not every rule of the book.
     */
    private class RuleIndex(entries: List<Indexed>) {
        private val byId = HashMap<String, MutableList<Indexed>>()
        private val byClass = HashMap<String, MutableList<Indexed>>()
        private val byTag = HashMap<String, MutableList<Indexed>>()
        private val any = ArrayList<Indexed>()

        init {
            for (e in entries) {
                val subject = e.selector.parts.last()
                val id = subject.conditions.firstNotNullOfOrNull { (it as? IdCondition)?.id }
                val cls = subject.conditions.firstNotNullOfOrNull { (it as? ClassCondition)?.name }
                when {
                    id != null -> byId.getOrPut(id) { ArrayList() } += e
                    cls != null -> byClass.getOrPut(cls) { ArrayList() } += e
                    // A layout tree names its elements in any case, so the tag is the key in lower case.
                    subject.tag != null -> byTag.getOrPut(asciiLower(subject.tag)) { ArrayList() } += e
                    else -> any += e
                }
            }
        }

        /** The selectors that may match [el], in no particular order. */
        fun candidates(el: KiteXmlNode.Element, visit: (Indexed) -> Unit) {
            any.forEach(visit)
            byTag[asciiLower(el.tag)]?.forEach(visit)
            el.attrs["id"]?.let { byId[it] }?.forEach(visit)
            val classes = el.attrs["class"] ?: return
            var seen: HashSet<String>? = null
            for (name in classes.split(' ', '\t', '\n', '\r', '\u000C')) {
                if (name.isEmpty()) continue
                val list = byClass[name] ?: continue
                // A class written twice must not offer its rules twice.
                if (seen == null) seen = HashSet()
                if (seen.add(name)) list.forEach(visit)
            }
        }
    }

    /** The rules that style an element, and those of its `::before` and `::after`. */
    private val elementIndex: RuleIndex by lazy { index { it.pseudoElement == null } }
    private val beforeIndex: RuleIndex by lazy { index { it.pseudoElement == PseudoSide.BEFORE } }
    private val afterIndex: RuleIndex by lazy { index { it.pseudoElement == PseudoSide.AFTER } }
    private val firstLineIndex: RuleIndex by lazy { index { it.pseudoElement == PseudoSide.FIRST_LINE } }
    private val firstLetterIndex: RuleIndex by lazy { index { it.pseudoElement == PseudoSide.FIRST_LETTER } }

    private fun index(keep: (Selector) -> Boolean): RuleIndex = RuleIndex(
        rules.flatMapIndexed { order, rule -> rule.selectors.filter(keep).map { Indexed(order, it) } },
    )

    /** How many selectors this resolver has tested against an element, which a test counts (#856). */
    internal var selectorTests = 0

    /** The layout's tree, with the places of its elements among their siblings counted once for this resolver (#990). */
    private val matchContext = MatchContext(PassTree(), null, NthIndex { it.tag })

    /** The highest specificity by which each rule of [index] matches [el], by the rule's order. */
    private fun matchedRules(index: RuleIndex, el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>): Map<Int, Int> {
        val matched = HashMap<Int, Int>()
        index.candidates(el) { e ->
            selectorTests++
            val spec = e.selector.specificity
            if ((matched[e.order] ?: -1) < spec && e.selector.matches(el, matchContext)) matched[e.order] = spec
        }
        return matched
    }

    /**
     * What `rem` means: the computed font size of the root element, once it is styled, and the
     * initial font size, the reader's, inside the root's own `font-size` (CSS Values and Units 4,
     * 6.1.1; #850).
     */
    private var remPt: Double = rootFontSizePt

    /**
     * The viewport that `vw`, `vh`, `vmin` and `vmax` measure: the page's content area. Without a
     * content height, a `vh` takes the width, as on a square page (#849).
     */
    private val viewportW: Double get() = refWidthPt
    private val viewportH: Double get() = if (refHeightPt > 0.0) refHeightPt else refWidthPt

    /**
     * The writing mode the document lays out in: the first vertical one of its root element, of its
     * body or of the body's first element (CSS Writing Modes 3, 8; #507). The elements after that
     * one take their sides and sizes turned to it (#1237).
     */
    var principalMode: WritingMode = WritingMode.HORIZONTAL
        private set
    private var inBody = false

    /** What a percentage of the inline and the block size is of, in the layout's axes: the page's content area, turned with a vertical chapter. */
    private val refInlinePt: Double get() = if (principalMode == WritingMode.HORIZONTAL) refWidthPt else viewportH
    private val refBlockPt: Double get() = if (principalMode == WritingMode.HORIZONTAL) refHeightPt else refWidthPt

    /**
     * The style of an anonymous box with [display] inside a box styled [parent]: inherited
     * properties come from [parent], the others take their initial values (CSS 2.1, 17.2.1).
     */
    fun anonymous(parent: ComputedStyle, display: Display): ComputedStyle = build(parent, emptyList()).copy(display = display)

    /** A style that [read] gave, with what the resolver keeps from the elements above for those below. */
    class Read(val style: ComputedStyle, internal val remPt: Double, internal val mode: WritingMode, internal val inBody: Boolean)

    /**
     * The style of [el] outside the order of the document, as a new resolver answers it: only the
     * elements above, whose last gave [above], count, and no element that was read before (#1264).
     */
    fun read(el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>, above: Read?): Read {
        remPt = above?.remPt ?: rootFontSizePt
        principalMode = above?.mode ?: WritingMode.HORIZONTAL
        inBody = above?.inBody ?: false
        substitution = CustomProperties.Budget()
        counters.clear()
        counted.clear()
        val style = compute(el, ancestors, above?.style ?: initial())
        return Read(style, remPt, principalMode, inBody)
    }

    /** [ancestors]: immediate parent first, outward to the root. [parent] = its computed style. */
    fun compute(el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>, parent: ComputedStyle): ComputedStyle {
        val offered = offeredTo(el, ancestors)
        val root = ancestors.isEmpty()
        if (root) remPt = rootFontSizePt
        // Names lose their prefix, so xml:lang reads as lang; an empty value means unknown (HTML, 3.2.6.2).
        val lang = el.attrs["lang"]?.trim()
        val declared = inCascadeOrder(offered)
        val custom = CustomProperties.of(parent.customProperties, declared, substitution)
        val cascaded = withoutReferences(declared, custom)
        countersOf(el, ancestors, cascaded, scopeRoot = ancestors.firstOrNull())
        // The HTML `dir` attribute wins over the CSS `direction` property. `dir="auto"`, and a `bdi`
        // without `dir`, take the direction of the first strong character of the text (HTML, 3.2.6.4).
        val tag = el.tag.lowercase().substringAfter(':')
        val dir = el.attrs["dir"]?.trim()?.lowercase()
        val direction = when (dir) {
            "rtl" -> Direction.RTL
            "ltr" -> Direction.LTR
            "auto" -> autoDirection(el)
            else -> if (tag == "bdi") autoDirection(el) else null
        }
        if (vertical && principalMode == WritingMode.HORIZONTAL && (ancestors.size < 2 || ancestors.size == 2 && !inBody)) {
            cascaded.lastOrNull { (p, v) -> p in WRITING_MODE_NAMES && writingModeOf(v) != null }?.let { principalMode = writingModeOf(it.second)!! }
        }
        val built = build(parent, cascaded, custom, direction).let {
            // The overflow of these two is that of the page, which cuts nothing: the text goes on on the next (CSS Overflow 3, 3.3).
            if (it.clipsOverflow && (tag == "html" && root || tag == "body" && ancestors.size == 1)) it.copy(clipsOverflow = false) else it
        }
        if (ancestors.size == 2 && built.display != Display.NONE) inBody = true
        val cs = if (lang == null) built else built.copy(language = lang.ifEmpty { null })
        if (root) remPt = cs.fontSizePt
        // HTML, 15.3.5: `[dir]` and `bdi` isolate their content, and `bdo` overrides it, under any
        // author `unicode-bidi` (#932).
        val bidi = cascaded.lastOrNull { it.first == "unicode-bidi" }?.second?.let(::unicodeBidiOf)
            ?: when {
                tag == "bdo" -> UnicodeBidi.BIDI_OVERRIDE
                tag == "bdi" || dir != null -> UnicodeBidi.ISOLATE
                else -> UnicodeBidi.NORMAL
            }
        return if (bidi == cs.unicodeBidi) cs else cs.copy(unicodeBidi = bidi)
    }

    /** Every declaration for [el], from the hints of its attributes, the rules and its own `style`. */
    private fun offeredTo(el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>, hints: Boolean = true): List<Offered> {
        val offered = ArrayList<Offered>()
        fun offer(prop: String, v: String, weight: Long) { offered.add(Offered(prop, v, weight)) }

        if (hints) presentationalHints(el, ancestors, ::offer)
        // ::before/::after selectors style generated content ([computePseudo]), never the element itself.
        val matched = matchedRules(elementIndex, el, ancestors)
        for (order in matched.keys.sorted()) {
            val rule = rules[order]
            val spec = matched.getValue(order)
            for (d in rule.declarations) offer(d.property, d.value, weight(rule.origin, d.important, spec, order))
        }
        if (useAuthorCss) el.attrs["style"]?.let { inline ->
            val decls = CssParser.parse("*{$inline}", Origin.INLINE).firstOrNull()?.declarations.orEmpty()
            for (d in decls) offer(d.property, d.value, weight(Origin.INLINE, d.important, INLINE_SPEC, rules.size + 1))
        }
        return offered
    }

    /** The mode a `writing-mode` value names, SVG 1.1's names included, or null for one that is not valid (CSS Writing Modes 3, 3.1). */
    private fun writingModeOf(v: String): WritingMode? = when (v.trim().lowercase()) {
        "horizontal-tb", "lr", "lr-tb", "rl", "rl-tb" -> WritingMode.HORIZONTAL
        "vertical-rl", "tb-rl", "tb" -> WritingMode.VERTICAL_RL
        "vertical-lr", "tb-lr" -> WritingMode.VERTICAL_LR
        else -> null
    }

    private fun unicodeBidiOf(v: String): UnicodeBidi? = when (v.trim().lowercase()) {
        "normal" -> UnicodeBidi.NORMAL
        "embed" -> UnicodeBidi.EMBED
        "isolate", "-webkit-isolate" -> UnicodeBidi.ISOLATE
        "bidi-override" -> UnicodeBidi.BIDI_OVERRIDE
        "isolate-override", "-webkit-isolate-override" -> UnicodeBidi.ISOLATE_OVERRIDE
        "plaintext", "-webkit-plaintext" -> UnicodeBidi.PLAINTEXT
        else -> null
    }

    /**
     * The direction of the first strong character of [el]'s text, past `bdi`, `script`, `style`,
     * `textarea` and the elements that set their own `dir`, or LTR when it has none (HTML, 3.2.6.4).
     */
    private fun autoDirection(el: KiteXmlNode.Element): Direction = firstStrong(el)?.let { if (it) Direction.RTL else Direction.LTR } ?: Direction.LTR

    private fun firstStrong(el: KiteXmlNode.Element): Boolean? {
        for (c in el.children) when (c) {
            is KiteXmlNode.Text -> {
                var k = 0
                while (k < c.text.length) {
                    val ch = c.text[k]
                    val cp = if (ch.isHighSurrogate() && k + 1 < c.text.length && c.text[k + 1].isLowSurrogate()) {
                        k++
                        0x10000 + ((ch.code - 0xD800) shl 10) + (c.text[k].code - 0xDC00)
                    } else ch.code
                    k++
                    when (io.github.yuroyami.kitepdf.core.text.Bidi.classify(cp)) {
                        io.github.yuroyami.kitepdf.core.text.Bidi.L -> return false
                        io.github.yuroyami.kitepdf.core.text.Bidi.R, io.github.yuroyami.kitepdf.core.text.Bidi.AL -> return true
                    }
                }
            }
            is KiteXmlNode.Element -> {
                val tag = c.tag.lowercase().substringAfter(':')
                val skip = tag in AUTO_SKIPPED || c.attrs["dir"]?.trim()?.lowercase() in VALID_DIRS
                if (!skip) firstStrong(c)?.let { return it }
            }
            else -> {}
        }
        return null
    }

    /**
     * HTML presentational hints (`table[border]`, `[cellpadding]`,
     * `[cellspacing]`, `td/tr[valign]`) at the LOWEST cascade weight, so any
     * real CSS declaration overrides them. Common in pre-CSS-era books.
     */
    private fun presentationalHints(
        el: KiteXmlNode.Element,
        ancestors: List<KiteXmlNode.Element>,
        offer: (String, String, Long) -> Unit,
    ) {
        // Author origin at specificity 0, before every real author rule: hints
        // beat the UA sheet but lose to any author declaration (CSS 2.1 §6.4.4).
        val w = 1L shl 56
        fun borderAll(px: String) {
            for (side in listOf("top", "right", "bottom", "left")) {
                offer("border-$side-width", px, w)
                offer("border-$side-style", "solid", w)
            }
        }
        // HTML, 15 (Rendering): the presentational attributes of older books, below every author rule (#843).
        fun attr(name: String) = el.attrs[name]?.trim()?.takeIf { it.isNotEmpty() }
        fun dimension(v: String): String? {
            val t = v.trim()
            val n = t.removeSuffix("%").trim().toDoubleOrNull()?.takeIf { it >= 0.0 && it.isFinite() } ?: return null
            return if (t.endsWith("%")) "$n%" else "${n}px"
        }
        el.attrs[FormStates.STATE + ScriptDom.CONTROL_STATE]?.let { controlHints(el, it) { p, v -> offer(p, v, w) } }
        val align = attr("align")?.lowercase()
        // 15.3.7: the type of a list and of an item. A letter's case picks the case of the numbers (#1218).
        if (el.tag in LIST_TAGS) attr("type")?.let { type ->
            val style = when (type) {
                "1" -> "decimal"
                "a" -> "lower-alpha"
                "A" -> "upper-alpha"
                "i" -> "lower-roman"
                "I" -> "upper-roman"
                else -> type.lowercase().takeIf { it == "disc" || it == "circle" || it == "square" || it == "none" }
            }
            style?.let { offer("list-style-type", it, w) }
        }
        // 15.3.8: valign on a table's parts, whose cells inherit it (#1228).
        if (el.tag in VALIGN_TAGS) attr("valign")?.let { offer("vertical-align", it, w) }
        // 15.4.3: the size of a picture, which any size of the book beats, an auto one too (#1211).
        if (el.tag == "img" || el.tag == "image") {
            attr("width")?.let(::pictureDimension)?.let { offer("width", it, w) }
            attr("height")?.let(::pictureDimension)?.let { offer("height", it, w) }
        }
        // The size attributes of an <svg> are presentation attributes too (SVG 2, 8.2), and so are its opacity,
        // which its box applies (SVG 2, 14.1), and its font size, which its size in em counts from.
        if (el.tag == "svg") {
            attr("width")?.let { v -> svgDimension(v) ?: dimension(v)?.takeIf { v.endsWith('%') && it != "0.0%" } }?.let { offer("width", it, w) }
            attr("height")?.let(::svgDimension)?.let { offer("height", it, w) }
            attr("opacity")?.let { offer("opacity", it, w) }
            attr("transform")?.let(::svgTransform)?.let { offer("transform", it, w) }
            attr("transform-origin")?.let { v -> offer("transform-origin", v.split(' ', ',').filter(String::isNotEmpty).joinToString(" ") { if (it.toDoubleOrNull() == null) it else "${it}px" }, w) }
            attr("display")?.let { offer("display", it, w) }
            attr("font-size")?.let { offer("font-size", if (it.toDoubleOrNull() == null) it else "${it}px", w) }
        }
        when (el.tag) {
            // 15.3.3: align on div, p and the headings is text-align.
            "div", "p", "h1", "h2", "h3", "h4", "h5", "h6", "caption", "legend", "td", "th", "tr", "thead", "tbody", "tfoot" ->
                when (align) {
                    "left", "right", "center", "justify" -> offer("text-align", align, w)
                    "middle" -> offer("text-align", "center", w)
                }
            // 15.4.3: an image aligned left or right floats there.
            "img", "object", "embed", "iframe" -> if (align == "left" || align == "right") offer("float", align, w)
            // 15.3.11: a rule's width and its alignment through its margins.
            "hr" -> {
                attr("width")?.let(::dimension)?.let { offer("width", it, w) }
                when (align) {
                    "left" -> { offer("margin-left", "0", w); offer("margin-right", "auto", w) }
                    "right" -> { offer("margin-left", "auto", w); offer("margin-right", "0", w) }
                    "center" -> { offer("margin-left", "auto", w); offer("margin-right", "auto", w) }
                }
            }
            // 15.3.4: the font element.
            "font" -> {
                attr("color")?.let { offer("color", it, w) }
                attr("face")?.let { offer("font-family", it, w) }
                attr("size")?.let(::fontSizeHint)?.let { offer("font-size", it, w) }
            }
        }
        if (el.tag in BGCOLOR_TAGS) attr("bgcolor")?.let { offer("background-color", it, w) }
        if (el.tag in SIZED_TABLE_TAGS) {
            attr("width")?.let(::dimension)?.let { offer("width", it, w) }
            attr("height")?.let(::dimension)?.let { offer("height", it, w) }
        }
        if (el.tag == "tr") attr("height")?.let(::dimension)?.let { offer("height", it, w) }
        when (el.tag) {
            // 15.3.4: clear on a line break ends the text beside the floats (#1176).
            "br" -> when (val side = attr("clear")?.lowercase()) {
                "left", "right" -> offer("clear", side, w)
                "all", "both" -> offer("clear", "both", w)
            }
            "table" -> {
                el.attrs["border"]?.toDoubleOrNull()?.takeIf { it > 0 }?.let { borderAll("${it}px") }
                el.attrs["cellspacing"]?.toDoubleOrNull()?.let { offer("border-spacing", "${it}px", w) }
                // 15.3.8: a centred table takes auto margins, and one aligned left or right floats.
                when (align) {
                    "center" -> { offer("margin-left", "auto", w); offer("margin-right", "auto", w) }
                    "left", "right" -> offer("float", align, w)
                }
            }
            "td", "th" -> {
                val table = ancestors.firstOrNull { it.tag == "table" }
                // table[border] gives every cell a thin border (HTML's rule).
                table?.attrs?.get("border")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { borderAll("1px") }
                table?.attrs?.get("cellpadding")?.toDoubleOrNull()?.let { p ->
                    for (side in listOf("top", "right", "bottom", "left")) offer("padding-$side", "${p}px", w)
                }
            }
        }
    }

    /** The look of a form control of a chapter with scripts, which any rule of the book overrides (HTML, 15.5; #1280). */
    private fun controlHints(el: KiteXmlNode.Element, look: String, offer: (String, String) -> Unit) {
        if (look == "none") return offer("display", "none")
        offer("display", "inline-block")
        // A control stays whole at the end of a page (CSS Fragmentation 3, 4.1; #1424).
        offer("break-inside", "avoid")
        if (look == "mark") {
            for (side in listOf("left", "right")) offer("margin-$side", "3px")
            return
        }
        for (side in listOf("top", "right", "bottom", "left")) {
            offer("border-$side-width", "1px")
            offer("border-$side-style", "solid")
            offer("border-$side-color", "#767676")
            offer("padding-$side", if (side == "top" || side == "bottom") "1px" else if (look == "button") "6px" else "2px")
        }
        offer("background-color", if (look == "button") "#efefef" else "#ffffff")
        offer("color", if (look.endsWith("placeholder")) "#757575" else "#000000")
        offer("text-indent", "0")
        offer("text-align", if (look == "button") "center" else "start")
        fun count(name: String, otherwise: Int) = el.attrs[name]?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: otherwise
        when (look.substringBefore(' ')) {
            // A character is about half an em wide, as `size` and `cols` count them.
            "field" -> { offer("width", "${count("size", 20) * 0.5}em"); offer(FIELD_LINE, if (look.endsWith(" end")) "end" else "start"); offer("overflow", "hidden") }
            "area" -> {
                offer("width", "${count("cols", 20) * 0.5}em")
                offer("min-height", "${count("rows", 2) * 1.2}em")
                offer("white-space", "pre-wrap")
            }
            "open" -> offer("white-space", "pre")
            "list" -> { offer("min-width", "1em"); offer("white-space", "pre") }
            else -> offer("white-space", "pre")
        }
    }

    /** A dimension of a picture as a CSS length or percentage (HTML, 2.3.4.4): the number at the start of [v], a share when a percent sign follows it. */
    private fun pictureDimension(v: String): String? {
        val m = PICTURE_DIMENSION.find(v) ?: return null
        val n = m.groupValues[1].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        return if (m.groupValues[2].isNotEmpty()) "$n%" else "${n}px"
    }

    /** A size of an inline `<svg>` as CSS has it, where a bare number is CSS pixels. Null for a percentage, which a height has nothing to count from. */
    private fun svgDimension(v: String): String? {
        val s = v.trim().takeIf { it.isNotEmpty() && !it.endsWith('%') } ?: return null
        val n = s.toDoubleOrNull() ?: return s
        return if (n.isFinite() && n > 0.0) "${n}px" else null
    }

    /**
     * A `transform` attribute as CSS writes it: units for the numbers, a comma between them, and a rotation about a
     * point in three parts. Null for one in error, which does nothing (CSS Transforms 1, 8).
     */
    private fun svgTransform(v: String): String? {
        val out = StringBuilder()
        var i = 0
        /** Goes past white space and one comma, and says whether there was a comma. */
        fun gap(): Boolean {
            var comma = false
            while (i < v.length && (v[i].isWhitespace() || v[i] == ',' && !comma)) if (v[i++] == ',') comma = true
            return comma
        }
        if (gap()) return null
        while (i < v.length) {
            val name = v.substring(i, v.indexOf('(', i).takeIf { it in i..i + LONGEST_FUNCTION } ?: return null)
            i += name.length + 1
            if (gap()) return null
            val n = ArrayList<String>()
            var comma = false
            while (i < v.length && v[i] != ')') {
                val number = SVG_NUMBER.matchAt(v, i) ?: return null
                n += number.value
                i = number.range.last + 1
                comma = gap()
            }
            if (i == v.length || comma || n.size !in (SVG_FUNCTIONS[name.trim()] ?: return null)) return null
            i++
            if (gap() && i == v.length) return null
            when (name.trim()) {
                "translate" -> out.append("translate(${n.joinToString(",") { "${it}px" }}) ")
                "rotate" -> if (n.size == 3) out.append("translate(${n[1]}px,${n[2]}px) rotate(${n[0]}deg) translate(${-n[1].toDouble()}px,${-n[2].toDouble()}px) ")
                    else out.append("rotate(${n[0]}deg) ")
                "skewX", "skewY" -> out.append("${name.trim()}(${n[0]}deg) ")
                else -> out.append("${name.trim()}(${n.joinToString(",")}) ")
            }
        }
        return out.trim().toString().ifEmpty { null }
    }

    /** Whether a rule declares a `content` before or after what [el] holds. It runs no counter, as [computePseudo] does. */
    fun mayGenerate(el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>): Boolean =
        listOf(beforeIndex, afterIndex).any { index -> matchedRules(index, el, ancestors).keys.any { order -> rules[order].declarations.any { it.property == "content" } } }

    /**
     * Generated content for [el]'s `::before`/`::after` ([side]), or null when
     * no rule with a usable `content:` applies. The pseudo's style inherits
     * from its originating element ([elementStyle]), per spec. A `url()` content
     * value makes the rule inert, as do `none`/`normal`; `counter()` and
     * `counters()` print the counters in scope (#934). The text can be empty, as that of a line or a
     * bullet that a book draws with `content: ""` is (#1470).
     */
    fun computePseudo(
        el: KiteXmlNode.Element,
        ancestors: List<KiteXmlNode.Element>,
        elementStyle: ComputedStyle,
        side: PseudoSide,
        /** The style that [el] has on the first line of its block, when that has one of its own. */
        firstLine: ComputedStyle? = null,
    ): PseudoContent? {
        val offered = ArrayList<Offered>()
        val matched = matchedRules(if (side == PseudoSide.BEFORE) beforeIndex else afterIndex, el, ancestors)
        for (order in matched.keys.sorted()) {
            val rule = rules[order]
            val spec = matched.getValue(order)
            for (d in rule.declarations) offered.add(Offered(d.property, d.value, weight(rule.origin, d.important, spec, order)))
        }
        val declared = inCascadeOrder(offered)
        val custom = CustomProperties.of(elementStyle.customProperties, declared, substitution)
        val ordered = withoutReferences(declared, custom)
        // The last `content` in cascade order wins even when it is one this resolver cannot draw,
        // such as a counter, which then makes the rule inert.
        val raw = ordered.lastOrNull { it.first == "content" }?.second ?: return null
        val parts = parseContentValue(raw) ?: return null
        // An empty table on the line is an empty inline-block.
        val inLine = ordered.lastOrNull { it.first == "display" }?.second?.trim()?.lowercase() == "inline-table"
        val style = build(elementStyle, ordered.filter { it.first != "content" }, custom).let { if (inLine && it.display == Display.TABLE) it.copy(display = Display.INLINE_BLOCK) else it }
        // The pseudo-element is the element's first or last child, so its counters run there (#934).
        countersOf(null, listOf(el) + ancestors, ordered, scopeRoot = el)
        val content = generate(parts, el, ancestors, style.quotes)
        return PseudoContent(style, content, firstLine?.let { build(it, ordered.filter { (p, _) -> p != "content" }, custom) })
    }

    /**
     * What the rules for the first line or the first letter ([side]) of the block [el] declare of the
     * properties that apply there, in cascade order, or null when no rule matches (CSS 2.1, 5.12.1
     * and 5.12.2; #1188). [fragmentStyle] makes a style of it.
     */
    fun fragmentRules(el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>, side: PseudoSide): FragmentRules? {
        val matched = matchedRules(if (side == PseudoSide.FIRST_LINE) firstLineIndex else firstLetterIndex, el, ancestors)
        if (matched.isEmpty()) return null
        val offered = ArrayList<Offered>()
        for (order in matched.keys.sorted()) {
            val rule = rules[order]
            for (d in rule.declarations) {
                if (!d.property.startsWith("--") && !appliesIn(side, d.property)) continue
                offered.add(Offered(d.property, d.value, weight(rule.origin, d.important, matched.getValue(order), order)))
            }
        }
        return if (offered.isEmpty()) null else FragmentRules(inCascadeOrder(offered))
    }

    private fun appliesIn(side: PseudoSide, property: String): Boolean =
        FIRST_LINE_PROPERTIES.any { property.startsWith(it) } || (side == PseudoSide.FIRST_LETTER && FIRST_LETTER_PROPERTIES.any { property.startsWith(it) })

    /** The style of the first line or the first letter that [rules] are for, whose text stands in an element of style [parent]. */
    fun fragmentStyle(rules: FragmentRules, parent: ComputedStyle): ComputedStyle {
        val custom = CustomProperties.of(parent.customProperties, rules.declared, substitution)
        return build(parent, withoutReferences(rules.declared, custom), custom)
    }

    /**
     * The rules of the document's own style sheets that declare a property SVG reads, with their
     * place in the cascade, for an SVG the document includes (#509). The user-agent sheet is
     * HTML's, and a reader's rules are for the book's text, so neither reaches the SVG.
     */
    private val svgRules: List<IndexedValue<StyleRule>> by lazy {
        rules.withIndex().filter { (_, rule) -> rule.origin == Origin.AUTHOR && rule.declarations.any { it.property in SVG_PROPERTIES || CustomProperties.isCustom(it.property) } }
    }

    /**
     * The SVGs of the document that includes [svg], with what its style sheets declare for each of
     * their elements, as a `style` attribute holds it, for the SVG to cascade with its own styles
     * (EPUB 3.3, SVG embedded by inclusion, #509). The outermost `svg` is a box of this document's
     * layout, which already applies its box properties. One index serves every SVG of the document,
     * since they can name each other's ids and a book can hold thousands.
     */
    fun svgSiblings(svg: KiteXmlNode.Element): SvgSiblings {
        val document = generateSequence(svg) { it.parent }.last()
        siblings?.takeIf { it.first === document }?.let { return it.second }
        val styles = HashMap<KiteXmlNode.Element, String>()
        val texts = HashMap<List<String?>, String>()
        // Each element, and whether an SVG holds it.
        val pending = arrayListOf(document to false)
        val passedOn = HashMap<KiteXmlNode.Element, PassedOn>()
        val variables = HashMap<KiteXmlNode.Element, Map<String, String>>()
        val fonts = HashMap<KiteXmlNode.Element, SvgHostFont>()
        val overflows = HashMap<KiteXmlNode.Element, Pair<String?, String?>>()
        while (pending.isNotEmpty()) {
            val (el, inside) = pending.removeAt(pending.lastIndex)
            val inSvg = inside || el.tag == "svg"
            if (inSvg) {
                val outer = if (inside) null else inheritedBySvg(el.parent, passedOn)
                if (outer != null) {
                    if (outer.variables.isNotEmpty()) variables[el] = outer.variables
                    fonts[el] = outer.font
                }
                svgDeclarations(el, root = !inside, outer?.properties.orEmpty(), overflows = overflows, known = texts)?.let { styles[el] = it }
            }
            for (child in el.children) if (child is KiteXmlNode.Element) pending.add(child to inSvg)
        }
        return SvgSiblings(
            document, if (styles.isEmpty()) null else styles::get, keyframesIn(rules), if (variables.isEmpty()) null else variables::get, fonts::get,
        ).also { siblings = document to it }
    }

    /** What the document gives an `svg` that a script changes: the declarations of an element of it, and the font around it. */
    class LiveSvgHost(
        val style: ((KiteXmlNode.Element) -> String?)?, val font: SvgHostFont,
        /** Whether a rule or its `style` says how large the box of the `svg` is. */
        val sized: Boolean = false,
    )

    /** What the style sheets declare for an [svg] that a script changes: each element is matched when it is asked for (#1377). */
    fun liveSvgHost(svg: KiteXmlNode.Element): LiveSvgHost {
        val outer = inheritedBySvg(svg.parent, HashMap())
        return LiveSvgHost(liveSvgHostStyle(svg, outer), outer.font, boxOf(svg).first.keys.any { it in SIZES })
    }

    private fun liveSvgHostStyle(svg: KiteXmlNode.Element, outer: PassedOn): ((KiteXmlNode.Element) -> String?)? {
        if (svgRules.isEmpty() && outer.properties.isEmpty() && outer.variables.isEmpty() && overflowOf(svg, HashMap()) == null) return null
        // The custom properties come first, so that the rules for the svg itself win over them.
        val variables = outer.variables.filter { (name, value) -> svgSubstitution.take(name.length + value.length) }
            .map { (name, value) -> "$name: $value" }.joinToString("; ")
        return { el ->
            // A script makes the same element cascade again and again, so what it takes is no share of a budget.
            val own = svgDeclarations(el, root = el === svg, if (el === svg) outer.properties else emptyMap(), once = false)
            if (el === svg && variables.isNotEmpty()) listOfNotNull(variables, own).joinToString("; ") else own
        }
    }

    /**
     * What the rules of the author and its own `style` declare for [svg] as a box of the page, each property with the
     * value that wins, and whether one of the rules names its tag, so that it is lost on another element (#1442).
     */
    fun boxOf(svg: KiteXmlNode.Element): Pair<Map<String, String>, Boolean> {
        val above = generateSequence(svg.parent) { it.parent }.takeWhile { !it.tag.startsWith('#') }.toList()
        val declared = LinkedHashMap<String, String>()
        for ((name, value) in inCascadeOrder(offeredTo(svg, above, hints = false))) { declared.remove(name); declared[name] = value }
        val named = matchedRules(elementIndex, svg, above).keys.any { order ->
            rules[order].let { rule -> rule.origin == Origin.AUTHOR && rule.selectors.any { it.parts.last().tag != null && it.matches(svg, matchContext) } }
        }
        return declared to named
    }

    /** The last document [svgSiblings] indexed. */
    private var siblings: Pair<KiteXmlNode.Element, SvgSiblings>? = null

    /** What an SVG inherits: the [properties] that SVG reads, the custom properties, [variables], and the font size, [fontPt], beside that of the root element, [rootPt]. */
    private class PassedOn(val properties: Map<String, String>, val variables: Map<String, String>, val fontPt: Double, val rootPt: Double) {
        val font: SvgHostFont get() = SvgHostFont(fontPt / PT_PER_PX, rootPt / PT_PER_PX)
    }

    /** The text that custom properties may still take on their way into the SVGs of the document. */
    private val svgSubstitution = CustomProperties.Budget()

    /**
     * What an SVG in [el], an element of the document, inherits of `color` and of the properties that only SVG reads,
     * such as `fill`, of the custom properties and of the font size (SVG 2, 13.2; CSS Cascade 4, 7.2; CSS Variables 1,
     * 2; #1385, #1345, #1421). [known] keeps the answer of each element.
     */
    private fun inheritedBySvg(el: KiteXmlNode.Element?, known: HashMap<KiteXmlNode.Element, PassedOn>): PassedOn {
        val chain = generateSequence(el) { it.parent }.takeWhile { it !in known }.toList()
        var out = chain.lastOrNull()?.parent.let { if (chain.isEmpty()) el else it }?.let(known::get) ?: PassedOn(PAGE_FONT, emptyMap(), rootFontSizePt, rootFontSizePt)
        for (e in chain.asReversed()) {
            val winners = svgWinners(e, root = false, inline = true)
            val declared = winners.filterKeys(CustomProperties::isCustom).map { (name, d) -> name to d.value }
            val variables = CustomProperties.of(out.variables, declared, svgSubstitution)
            val own = winners.filterKeys { it in INHERITED_BY_SVG }
            val above = generateSequence(e.parent) { it.parent }.takeWhile { !it.tag.startsWith('#') }.toList()
            var fontPt = out.fontPt
            // The font comes from every style sheet, because a heading or an `em` has it from none of the book's (#1463).
            val face = HashMap<String, String>()
            for ((name, d) in inCascadeOrder(offeredTo(e, above))) {
                if (name != "font-size" && name !in FONT_FACE) continue
                val value = CustomProperties.substitute(d, variables, svgSubstitution) ?: continue
                if (name == "font-size") resolveFontSize(value, out.fontPt, out.rootPt)?.let { fontPt = it } else face[name] = value
            }
            // The `dir` of HTML is the direction of the text in the figure too.
            val dir = e.attrs["dir"]?.trim()?.lowercase()?.takeIf { it == "rtl" || it == "ltr" }
            val rootPt = if (above.isEmpty() && !e.tag.startsWith('#')) fontPt else out.rootPt
            if (own.isNotEmpty() || face.isNotEmpty() || dir != null || variables !== out.variables || fontPt != out.fontPt || rootPt != out.rootPt) {
                val next = HashMap(out.properties)
                for ((name, value) in face) when (value.trim().lowercase()) {
                    "inherit", "unset" -> Unit
                    "initial" -> next.remove(name)
                    else -> next[name] = value
                }
                for ((name, d) in own) {
                    // A declaration whose variable has no value is unset, so the property inherits (CSS Variables 1, 3.1).
                    val value = CustomProperties.substitute(d.value, variables, svgSubstitution) ?: continue
                    when (value.trim().lowercase()) {
                        "inherit", "unset" -> Unit
                        // As the colour itself it means the one of the parent (CSS Color 4, 6.2).
                        "currentcolor" -> if (name != "color") next[name] = value
                        "initial" -> next.remove(name)
                        else -> next[name] = if (name in SVG_LENGTHS) inPixels(value, fontPt, rootPt) else value
                    }
                }
                dir?.let { next["direction"] = it }
                out = PassedOn(next, variables, fontPt, rootPt)
            }
            known[e] = out
        }
        return out
    }

    /** [value] with its lengths in the units of a font as pixels, because an element inherits a length as computed (CSS Cascade 4, 4.4; #1421). */
    private fun inPixels(value: String, fontPt: Double, rootPt: Double): String = FONT_LENGTH.replace(value) { m ->
        val (before, number, unit) = m.destructured
        val points = CssValues.length(number + unit, fontPt, rootPt, 0.0, viewportW, viewportH)
        if (points == null) m.value else "$before${points / PT_PER_PX}px"
    }

    /**
     * What the style sheets declare for [el] of an SVG. An outermost `svg`, the [root], also takes what it
     * is [inherited], where neither a rule nor an attribute of its own gives the property. The custom properties
     * of an answer that is read [once] count in the budget of the document. [known] keeps the answers by what is in
     * them, so that the many elements of one rule share one text, which can be long.
     */
    private fun svgDeclarations(
        el: KiteXmlNode.Element, root: Boolean, inherited: Map<String, String>, once: Boolean = true,
        overflows: HashMap<KiteXmlNode.Element, Pair<String?, String?>> = HashMap(), known: HashMap<List<String?>, String>? = null,
    ): String? {
        val winner = svgWinners(el, root, inline = false)
            .filter { (name, d) -> !CustomProperties.isCustom(name) || !once || svgSubstitution.take(name.length + d.value.length) }
        val taken = inherited.filterKeys { it !in winner && it !in el.attrs && !(it in MARKER_LONGHANDS && "marker" in el.attrs) }
        // What it computes to counts, whatever the svg's own style says, because only the document knows what it inherits.
        val overflow = if (root) overflowOf(el, overflows)?.let { "overflow: ${if (it == VISIBLE to VISIBLE) VISIBLE else "hidden"} !important" } else null
        if (winner.isEmpty() && taken.isEmpty()) return overflow
        fun joined() = (listOfNotNull(overflow) + taken.map { (name, value) -> "$name: $value" } +
            winner.entries.map { (name, d) -> "$name: ${d.value}" + if (d.important) " !important" else "" }).joinToString("; ")
        if (known == null) return joined()
        val parts = ArrayList<String?>()
        parts += overflow
        for ((name, value) in taken) { parts += name; parts += value; parts += null }
        for ((name, d) in winner) { parts += name; parts += d.value; parts += if (d.important) "!" else null }
        return known.getOrPut(parts, ::joined)
    }

    /**
     * The `overflow-x` and `overflow-y` that [svg] has, or null when nothing declares one (CSS Overflow 3, 3.1; #1414).
     * [known] keeps those of the elements above it, which many of them share.
     */
    private fun overflowOf(svg: KiteXmlNode.Element, known: HashMap<KiteXmlNode.Element, Pair<String?, String?>>): Pair<String, String>? {
        var (x, y) = ownOverflow(svg) ?: return null
        var at = svg.parent
        while ((x == null || y == null) && at != null && !at.tag.startsWith('#')) {
            val above = known.getOrPut(at) { ownOverflow(at!!) ?: (VISIBLE to VISIBLE) }
            x = x ?: above.first
            y = y ?: above.second
            at = at.parent
        }
        return (x ?: VISIBLE) to (y ?: VISIBLE)
    }

    /** The two values that [el] declares, null for one that it inherits. Null when it declares none. */
    private fun ownOverflow(el: KiteXmlNode.Element): Pair<String?, String?>? {
        val above = generateSequence(el.parent) { it.parent }.takeWhile { !it.tag.startsWith('#') }.toList()
        val attribute = if (el.tag == "svg") el.attrs["overflow"]?.let { listOf("overflow" to it) }.orEmpty() else emptyList()
        val declared = attribute + inCascadeOrder(offeredTo(el, above)).filter { it.first == "overflow" || it.first == "overflow-x" || it.first == "overflow-y" }
        if (declared.isEmpty()) return null
        val variables by lazy(LazyThreadSafetyMode.NONE) { inheritedBySvg(el, HashMap()).variables }
        var x: String? = if (el.tag == "svg") "hidden" else VISIBLE
        var y = x
        for ((name, raw) in declared) {
            val value = if (raw.contains("var(", ignoreCase = true)) CustomProperties.substitute(raw, variables, svgSubstitution) ?: "unset" else raw
            val words = value.trim().lowercase().split(' ').filter { it.isNotEmpty() }
            if (words.isEmpty() || words.any { it !in OVERFLOWS }) continue
            fun used(word: String): String? = when (word) {
                "inherit" -> null
                "initial", "unset" -> VISIBLE
                else -> word
            }
            if (name != "overflow-y") x = used(words.first())
            if (name != "overflow-x") y = used(words.last())
        }
        return x to y
    }

    /** The declaration of each SVG property that wins for [el], among the author's rules and, for [inline], its `style`. */
    private fun svgWinners(el: KiteXmlNode.Element, root: Boolean, inline: Boolean): Map<String, Declaration> {
        val bestWeight = HashMap<String, Long>()
        val winner = LinkedHashMap<String, Declaration>()
        fun offer(d: Declaration, w: Long) {
            if (root && d.property == "overflow") return
            if ((d.property !in SVG_PROPERTIES && !CustomProperties.isCustom(d.property)) || (root && d.property in BOX_PROPERTIES)) return
            // The shorthand competes as each of its longhands, or the order of the two would be lost here.
            for (name in if (d.property == "marker") MARKER_LONGHANDS else listOf(d.property)) {
                val prev = bestWeight[name]
                if (prev == null || w >= prev) { bestWeight[name] = w; winner.remove(name); winner[name] = d }
            }
        }
        for ((order, rule) in svgRules) {
            var spec = -1
            for (sel in rule.selectors) if (sel.pseudoElement == null && sel.matches(el, matchContext)) spec = maxOf(spec, sel.specificity)
            if (spec < 0) continue
            for (d in rule.declarations) offer(d, weight(rule.origin, d.important, spec, order))
        }
        if (inline && useAuthorCss) el.attrs["style"]?.let { style ->
            for (d in CssParser.parse("*{$style}", Origin.INLINE).firstOrNull()?.declarations.orEmpty()) {
                offer(d, weight(Origin.INLINE, d.important, INLINE_SPEC, rules.size + 1))
            }
        }
        // In the order of the cascade, because `animation` in a later rule sets what `animation-delay` set before it.
        return winner.entries.sortedBy { bestWeight.getValue(it.key) }.associate { it.key to it.value }
    }

    /**
     * How deep in quotations the generated content so far stands: each `open-quote` goes one level
     * in and each `close-quote` one out (CSS Generated Content 3, 2.4). The box builder asks for
     * the generated content of each element once and in document order, and a resolver serves
     * one build, so the count runs through the document as the spec counts it (#511).
     */
    private var quoteDepth = 0

    /**
     * One counter instance (CSS Lists and Counters 3, 4.4): its [name], the element whose children
     * its scope covers, null for the whole document, and its value.
     */
    private class Counter(val name: String, val scopeRoot: KiteXmlNode.Element?, var value: Int)

    /**
     * The counters in scope, outermost first. The box builder asks for each element's style and
     * generated content once and in document order, as [quoteDepth] needs too, so the counters
     * run through the document as CSS counts them (#934).
     */
    private val counters = ArrayList<Counter>()

    /** The elements whose counter properties ran, so a second style lookup of one does not count it again. */
    private val counted = HashSet<KiteXmlNode.Element>()

    /**
     * Applies the `counter-reset`, `counter-increment` and `counter-set` of [cascaded], in that
     * order (CSS Lists and Counters 3, 4.3), for [el] with [ancestors] (null for a pseudo-element,
     * whose ancestors then start with its element). A new counter's scope is the children of
     * [scopeRoot]: the element's parent, so the element, its descendants and its later siblings.
     */
    private fun countersOf(el: KiteXmlNode.Element?, ancestors: List<KiteXmlNode.Element>, cascaded: List<Pair<String, String>>, scopeRoot: KiteXmlNode.Element?) {
        if (el != null && !counted.add(el)) return
        // A counter whose scope this place has left goes: its root is no ancestor any more.
        counters.removeAll { it.scopeRoot != null && ancestors.none { a -> a === it.scopeRoot } }
        fun last(prop: String) = cascaded.lastOrNull { it.first == prop }?.second
        val reset = last("counter-reset")?.let { counterList(it, 0) }
        val increment = last("counter-increment")?.let { counterList(it, 1) }
        val set = last("counter-set")?.let { counterList(it, 0) }
        if (reset == null && increment == null && set == null) return
        reset?.forEach { (name, value) ->
            val sibling = counters.lastOrNull { it.name == name }?.takeIf { it.scopeRoot === scopeRoot }
            if (sibling != null) sibling.value = value else counters += Counter(name, scopeRoot, value)
        }
        increment?.forEach { (name, by) -> instance(name, scopeRoot).value += by }
        set?.forEach { (name, value) -> instance(name, scopeRoot).value = value }
    }

    /** The innermost counter [name] in scope, made at [scopeRoot] with 0 when there is none (4.4.1). */
    private fun instance(name: String, scopeRoot: KiteXmlNode.Element?): Counter =
        counters.lastOrNull { it.name == name } ?: Counter(name, scopeRoot, 0).also { counters += it }

    /** A `counter-*` value: names, each with an optional integer, else [default]; `none` is empty. */
    private fun counterList(v: String, default: Int): List<Pair<String, Int>>? {
        val words = v.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        if (words.size == 1 && words[0].lowercase() == "none") return emptyList()
        val out = ArrayList<Pair<String, Int>>()
        var i = 0
        while (i < words.size) {
            val name = words[i]
            if (name.toIntOrNull() != null || name.lowercase() in setOf("none", "inherit", "initial", "unset")) return null
            val value = words.getOrNull(i + 1)?.toIntOrNull()
            out += name to (value ?: default)
            i += if (value != null) 2 else 1
        }
        return out
    }

    /** The text of [parts], for [el] with the `quotes` value [quotes], moving [quoteDepth] as its quote marks do. */
    private fun generate(parts: List<ContentPart>, el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>, quotes: List<String>?): String {
        val marks by lazy { quotes ?: quoteMarks(contentLanguage(el, ancestors)) }
        fun mark(level: Int, close: Boolean): String {
            if (marks.size < 2) return ""
            return marks[2 * minOf(level, marks.size / 2 - 1) + if (close) 1 else 0]
        }
        val sb = StringBuilder()
        for (part in parts) when (part) {
            is ContentPart.Text -> sb.append(part.text)
            is ContentPart.Attr -> el.attrs[part.name]?.let(sb::append)
            ContentPart.OpenQuote -> sb.append(mark(quoteDepth++, close = false))
            ContentPart.NoOpenQuote -> quoteDepth++
            ContentPart.CloseQuote -> if (quoteDepth > 0) sb.append(mark(--quoteDepth, close = true))
            ContentPart.NoCloseQuote -> if (quoteDepth > 0) quoteDepth--
            // CSS Lists and Counters 3, 4.6: the innermost value, or every value outermost first.
            is ContentPart.CounterValue -> {
                val type = part.style
                if (part.separator == null) sb.append(CounterStyles.format(instance(part.name, el).value, type))
                else {
                    val all = counters.filter { it.name == part.name }.ifEmpty { listOf(instance(part.name, el)) }
                    sb.append(all.joinToString(part.separator) { CounterStyles.format(it.value, type) })
                }
            }
        }
        return sb.toString()
    }

    /** One component of a `content` value. */
    private sealed class ContentPart {
        class Text(val text: String) : ContentPart()
        class Attr(val name: String) : ContentPart()
        object OpenQuote : ContentPart()
        object CloseQuote : ContentPart()
        object NoOpenQuote : ContentPart()
        object NoCloseQuote : ContentPart()
        /** `counter(name, style)`, or with a [separator] `counters(name, separator, style)` (#934). */
        class CounterValue(val name: String, val separator: String?, val style: ListType) : ContentPart()
    }

    /**
     * `content:` value → its components: quoted strings (CSS escapes decoded), `attr(name)` and
     * the quote keywords, `counter()` and `counters()`; `none`/`normal` and anything with `url()`
     * return null (rule inert).
     */
    private fun parseContentValue(v: String): List<ContentPart>? {
        val s = v.trim()
        val lower = s.lowercase()
        if (lower == "none" || lower == "normal") return null
        if ("url(" in lower) return null
        val parts = ArrayList<ContentPart>()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val keyword = QUOTE_KEYWORDS.entries.firstOrNull { (word, _) ->
                lower.startsWith(word, i) && (i + word.length == s.length || !isNameChar(s[i + word.length]))
            }
            when {
                c.isWhitespace() -> i++
                c == '"' || c == '\'' -> {
                    var j = i + 1
                    while (j < s.length && s[j] != c) { if (s[j] == '\\' && j + 1 < s.length) j++; j++ }
                    if (j >= s.length) return null // unterminated string
                    parts += ContentPart.Text(cssUnescape(s.substring(i + 1, j)))
                    i = j + 1
                }
                lower.startsWith("counter(", i) || lower.startsWith("counters(", i) -> {
                    val open = s.indexOf('(', i)
                    val close = closingParen(s, open)
                    if (close < 0) return null
                    val args = splitArgs(s.substring(open + 1, close))
                    val plural = lower.startsWith("counters(", i)
                    val name = args.getOrNull(0)?.takeIf { it.isNotEmpty() && !it.startsWith('"') && !it.startsWith('\'') } ?: return null
                    val separator = if (plural) args.getOrNull(1)?.let(::stringOf) ?: return null else null
                    val styleArg = args.getOrNull(if (plural) 2 else 1)
                    val style = if (styleArg == null) ListType.DECIMAL else parseListType(styleArg) ?: return null
                    if (args.size > (if (plural) 3 else 2)) return null
                    parts += ContentPart.CounterValue(name, separator, style)
                    i = close + 1
                }
                lower.startsWith("attr(", i) -> {
                    val close = s.indexOf(')', i)
                    if (close < 0) return null
                    parts += ContentPart.Attr(s.substring(i + 5, close).trim().trim('"', '\'').lowercase())
                    i = close + 1
                }
                keyword != null -> { parts += keyword.value; i += keyword.key.length }
                else -> return null // unknown component: whole value inert
            }
        }
        return parts.ifEmpty { null }
    }

    private fun isNameChar(c: Char) = c.isLetterOrDigit() || c == '-' || c == '_'

    /** The index of the `)` that closes the `(` at [open], past quoted strings, or -1. */
    private fun closingParen(s: String, open: Int): Int {
        var i = open + 1
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' || c == '\'' -> { i++; while (i < s.length && s[i] != c) { if (s[i] == '\\') i++; i++ } }
                c == ')' -> return i
            }
            i++
        }
        return -1
    }

    /** Comma-separated arguments, trimmed, with commas inside strings kept. */
    private fun splitArgs(s: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '"' || c == '\'') {
                val start = i
                i++
                while (i < s.length && s[i] != c) { if (s[i] == '\\') i++; i++ }
                sb.append(s, start, minOf(i + 1, s.length))
            } else if (c == ',') {
                out += sb.toString().trim(); sb.clear()
            } else sb.append(c)
            i++
        }
        out += sb.toString().trim()
        return out
    }

    /** The text of a quoted CSS string [arg], escapes decoded, or null when it is no string. */
    private fun stringOf(arg: String): String? {
        if (arg.length < 2 || (arg[0] != '"' && arg[0] != '\'') || arg.last() != arg[0]) return null
        return cssUnescape(arg.substring(1, arg.length - 1))
    }

    /**
     * A `quotes` value: `none`, `auto`, or pairs of strings, open then close for each level
     * (CSS Generated Content 3, 2.4). Anything else keeps [current].
     */
    private fun quotesValue(v: String, current: List<String>?): List<String>? {
        when (v.lowercase()) {
            "none" -> return emptyList()
            "auto" -> return null
        }
        val marks = ArrayList<String>()
        var i = 0
        while (i < v.length) {
            val c = v[i]
            when {
                c.isWhitespace() -> i++
                c == '"' || c == '\'' -> {
                    var j = i + 1
                    while (j < v.length && v[j] != c) { if (v[j] == '\\' && j + 1 < v.length) j++; j++ }
                    if (j >= v.length) return current
                    marks += cssUnescape(v.substring(i + 1, j))
                    i = j + 1
                }
                else -> return current
            }
        }
        return if (marks.isNotEmpty() && marks.size % 2 == 0) marks else current
    }

    /** Decode CSS string escapes: `\HHHHHH` (optional trailing space) and `\c` literals. */
    private fun cssUnescape(s: String): String {
        if ('\\' !in s) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\' || i + 1 >= s.length) { sb.append(c); i++; continue }
            val d = s[i + 1]
            if (isHex(d)) {
                var j = i + 1
                val hex = StringBuilder()
                while (j < s.length && hex.length < 6 && isHex(s[j])) { hex.append(s[j]); j++ }
                if (j < s.length && s[j] == ' ') j++ // one terminating space is eaten
                val cp = hex.toString().toIntOrNull(16)
                if (cp != null && cp in 1..0x10FFFF) {
                    if (cp < 0x10000) sb.append(cp.toChar())
                    else {
                        val v = cp - 0x10000
                        sb.append(((v shr 10) + 0xD800).toChar()).append(((v and 0x3FF) + 0xDC00).toChar())
                    }
                }
                i = j
            } else {
                sb.append(d); i += 2
            }
        }
        return sb.toString()
    }

    private fun isHex(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    /** A declaration that matches an element, with its place in the cascade. */
    private class Offered(val property: String, val value: String, val weight: Long)

    /**
     * Each declaration of [offered] as a property and its value, from the lowest cascade weight to
     * the highest and, at one weight, in the order they were written (#575). The sort is stable.
     */
    private fun inCascadeOrder(offered: List<Offered>): List<Pair<String, String>> =
        offered.sortedBy { it.weight }.map { it.property to it.value }

    /** [declared] without its custom properties and with each `var()` replaced from [custom] (#1180). */
    private fun withoutReferences(declared: List<Pair<String, String>>, custom: Map<String, String>): List<Pair<String, String>> {
        if (declared.none { (p, v) -> CustomProperties.isCustom(p) || CustomProperties.hasReference(v) }) return declared
        return declared.flatMap { (p, v) ->
            when {
                CustomProperties.isCustom(p) -> emptyList()
                CustomProperties.hasReference(v) -> CssParser.substituted(p, CustomProperties.substitute(v, custom, substitution))
                else -> listOf(p to v)
            }
        }
    }

    /**
     * The style that [declarations], in cascade order, give an element whose parent is styled
     * [parent]. Each declaration applies in turn, so the last one wins, and one whose value this
     * resolver cannot read changes nothing and leaves the value before it, as CSS drops an invalid
     * declaration. A shorthand and its longhand meet in the same order (#575).
     */
    private fun build(
        parent: ComputedStyle, declarations: List<Pair<String, String>>, custom: Map<String, String> = parent.customProperties,
        /** The direction that the element's `dir` gives it, over its `direction`. */
        direction: Direction? = null,
    ): ComputedStyle {
        val b = Builder(parent)
        b.custom = custom
        // font-size first: everything else's `em`/`%` resolves against the new size.
        for ((prop, v) in declarations) if (prop == "font-size") resolveFontSize(v, parent.fontSizePt)?.let { b.fontSizePt = it }
        // The direction next, because a flow-relative side means a different side in each (#1181).
        for ((prop, v) in declarations) if (prop == "direction") apply(b, prop, v)
        direction?.let { b.direction = it }
        for ((prop, v) in declarations) if (prop != "font-size" && prop != "direction") {
            apply(b, FlowSides.slot(prop, principalMode, b.direction), v)
        }
        return b.build()
    }

    /** The transform parser, with lengths in this element's font. */
    private fun transforms(b: Builder) = b.fontSizePt.let { font -> TransformParser { value, whole -> CssValues.length(value, font, remPt, whole, viewportW, viewportH) } }

    /** The background parser, with lengths in this element's font. */
    private fun backgrounds(b: Builder) = BackgroundParser { CssValues.length(it, b.fontSizePt, remPt, 0.0, viewportW, viewportH) }

    /**
     * The `background` shorthand: the colour, and for each layer its image, position, size after a
     * slash and repeat (#503). As in CSS, the shorthand resets what it does not name, the colour
     * included, and one with a part that is not valid changes nothing (CSS Backgrounds 3, 3.10;
     * #1224). A valid image that this engine does not paint leaves the colour beside it, and
     * without a colour the whole declaration goes, as an engine without that image drops it.
     */
    private fun backgroundShorthand(b: Builder, v: String) {
        val parser = backgrounds(b)
        val images = ArrayList<CssBackgroundImage?>()
        val sizes = ArrayList<CssBackgroundSize>()
        val xs = ArrayList<CssOffset>()
        val ys = ArrayList<CssOffset>()
        val repeats = ArrayList<Pair<Boolean, Boolean>>()
        var color: String? = null
        var unpainted = false
        for (layer in CssParser.splitTopLevel(v, ',').map { it.trim() }) {
            var image: CssBackgroundImage? = null
            val position = ArrayList<String>()
            val size = ArrayList<String>()
            var inSize = false
            var repeat: Pair<Boolean, Boolean>? = null
            for (token in CssParser.splitTopLevel(layer.replace(WHITESPACE, " "), ' ').filter { it.isNotBlank() }) {
                val lower = token.trim().lowercase()
                if (lower.startsWith("url(") || lower.startsWith("linear-gradient(")) {
                    image = parser.image(token)
                    continue
                }
                if (lower == "none") continue
                if (UNPAINTED_IMAGES.any { lower.startsWith(it) }) { unpainted = true; continue }
                if (CssValues.alpha(lower) != null || CssParser.isCurrentColor(lower)) {
                    if (color != null) return
                    color = lower
                    continue
                }
                // A slash starts the size, with or without spaces around it.
                for ((i, part) in lower.split('/').withIndex()) {
                    if (i > 0) inSize = true
                    if (part.isEmpty()) continue
                    when {
                        parser.repeat(part) != null -> repeat = parser.repeat(part)
                        part == "cover" || part == "contain" || part == "auto" -> size += part
                        part in POSITION_WORDS || parser.offset(part) != null -> if (inSize) size += part else position += part
                        part !in BACKGROUND_WORDS -> return
                    }
                }
            }
            images += image
            sizes += size.takeIf { it.isNotEmpty() }?.let { parser.size(it.joinToString(" ")) } ?: CssBackgroundSize()
            val (x, y) = position.takeIf { it.isNotEmpty() }?.let { parser.position(it.joinToString(" ")) } ?: (CssOffset.ZERO to CssOffset.ZERO)
            xs += x
            ys += y
            repeats += repeat ?: (true to true)
        }
        if (unpainted && color == null) return
        b.backgroundCurrent = color != null && CssParser.isCurrentColor(color)
        b.backgroundColor = color?.takeUnless { CssParser.isCurrentColor(it) }?.let(::background)
        // A value with no layer at all still leaves one of each, so a later longhand finds a value for its layers.
        b.bgImages = images
        b.bgSizes = sizes.ifEmpty { listOf(CssBackgroundSize()) }
        b.bgXs = xs.ifEmpty { listOf(CssOffset.ZERO) }
        b.bgYs = ys.ifEmpty { listOf(CssOffset.ZERO) }
        b.bgRepeats = repeats.ifEmpty { listOf(true to true) }
    }

    /** One radius: a length in points, or a percentage of the box's side, or null when it is neither. */
    private fun radiusValue(b: Builder, raw: String): CssRadius? {
        val t = raw.trim()
        if (t.endsWith('%')) return t.dropLast(1).trim().toDoubleOrNull()?.takeIf { it >= 0.0 }?.let { CssRadius(it / 100.0, percent = true) }
        return CssValues.length(t, b.fontSizePt, remPt, 0.0, viewportW, viewportH)?.takeIf { it >= 0.0 }?.let { CssRadius(it, percent = false) }
    }

    /** A `border-*-radius` longhand: one radius, or a horizontal and a vertical one. */
    private fun cornerValue(b: Builder, v: String): Pair<CssRadius, CssRadius>? {
        val parts = v.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        if (parts.size !in 1..2) return null
        val rx = radiusValue(b, parts[0]) ?: return null
        val ry = parts.getOrNull(1)?.let { radiusValue(b, it) ?: return null } ?: rx
        return rx to ry
    }

    /**
     * The `border-radius` shorthand: one to four horizontal radii for top-left, top-right,
     * bottom-right and bottom-left, then after a slash the vertical ones (CSS Backgrounds 3, 5.1).
     */
    private fun radiiValue(b: Builder, v: String): CornerRadii? {
        fun corners(part: String): List<CssRadius>? {
            val values = part.trim().split(WHITESPACE).filter { it.isNotEmpty() }.map { radiusValue(b, it) ?: return null }
            return when (values.size) {
                1 -> List(4) { values[0] }
                2 -> listOf(values[0], values[1], values[0], values[1])
                3 -> listOf(values[0], values[1], values[2], values[1])
                4 -> values
                else -> null
            }
        }
        val halves = v.split('/')
        if (halves.size > 2) return null
        val x = corners(halves[0]) ?: return null
        val y = halves.getOrNull(1)?.let { corners(it) ?: return null } ?: x
        return CornerRadii(x, y)
    }

    /**
     * The `box-shadow` list: each shadow is two to four lengths, a colour and `inset`, in any
     * order of the colour and the keyword (CSS Backgrounds 3, 7.1). Null when a shadow is not valid.
     */
    private fun shadowsValue(b: Builder, v: String): List<BoxShadow>? {
        if (v.trim().lowercase() == "none") return emptyList()
        return CssParser.splitTopLevel(v, ',').map { part ->
            var inset = false
            var color: io.github.yuroyami.kitepdf.core.render.RgbColor? = null
            var alpha = 1.0
            val lengths = ArrayList<Double>()
            for (token in CssParser.splitTopLevel(part.trim().replace(WHITESPACE, " "), ' ')) {
                val t = token.trim()
                if (t.isEmpty()) continue
                val length = CssValues.length(t, b.fontSizePt, remPt, 0.0, viewportW, viewportH)
                when {
                    t.equals("inset", ignoreCase = true) -> inset = true
                    length != null && lengths.size < 4 -> lengths += length
                    t.equals("currentcolor", ignoreCase = true) -> color = null
                    CssValues.alpha(t) != null -> {
                        color = CssValues.color(t)
                        alpha = CssValues.alpha(t) ?: 1.0
                    }
                    else -> return null
                }
            }
            if (lengths.size < 2) return null
            BoxShadow(lengths[0], lengths[1], lengths.getOrElse(2) { 0.0 }.coerceAtLeast(0.0), lengths.getOrElse(3) { 0.0 }, color, alpha, inset)
        }
    }

    /** A CSS `opacity`: a number or a percentage, clamped to 0..1, or null when it is neither. */
    private fun opacityValue(v: String): Double? {
        val t = v.trim()
        val n = if (t.endsWith('%')) t.dropLast(1).trim().toDoubleOrNull()?.div(100.0) else t.toDoubleOrNull()
        return n?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
    }

    /** Applies one declaration to [b], its property already in the layout's axes (see [FlowSides]). */
    private fun apply(b: Builder, prop: String, v: String) {
        // The CSS-wide keywords mean the same on every property, so they are read here (CSS Cascade 4, 7.3, #579).
        when (val keyword = v.trim().lowercase()) {
            "inherit", "initial", "unset" -> {
                val name = prop.removePrefix("-webkit-").removePrefix("-epub-")
                val inherit = keyword == "inherit" || keyword == "unset" && name in INHERITED
                takeValue(b, name, if (inherit) Builder(b.parent).takeAll(b.parent) else Builder(initial()))
                return
            }
        }
        fun len(ref: Double) = CssValues.length(v, b.fontSizePt, remPt, ref, viewportW, viewportH)
        // A percentage of a width is of the containing block's, which the layout knows: the value
        // resolves here against the page, and the share stays for the layout (CSS 2.1, 8.3, 8.4, 10.2, 16.1; #838).
        if (prop in WIDTH_PERCENT_PROPERTIES || prop in PLACED_PERCENT_PROPERTIES) {
            b.percents.remove(prop)
            val t = v.trim()
            if (t.endsWith("%")) t.dropLast(1).trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.let { b.percents[prop] = it / 100.0 }
        }
        when (prop) {
            "display" -> parseDisplay(v)?.let { b.display = it }
            "font-weight" -> fontWeightOf(v, b.parent.fontWeight)?.let { b.fontWeight = it; b.bold = it >= 600 }
            "font-style" -> b.italic = when (v.trim().lowercase()) {
                "italic", "oblique" -> true
                "normal" -> false
                else -> b.italic
            }
            "font-family" -> { b.fontFamily = parseFamily(v); b.fontFamilyNames = specificFamilies(v) }
            // `currentcolor` on `color` itself is the parent's (CSS Color 4, 6.2), which the builder starts from.
            "color" -> if (CssParser.isCurrentColor(v)) { b.color = b.parent.color; b.colorAlpha = b.parent.colorAlpha }
                else inkOf(v)?.let { b.color = it.color; b.colorAlpha = it.alpha }
            // The reader's text colour changes the colour alone, so transparent text stays hidden (#1231).
            READER_COLOR_PROPERTY -> CssValues.color(v)?.let { b.color = it }
            "background-color" -> if (CssParser.isCurrentColor(v)) { b.backgroundColor = null; b.backgroundCurrent = true }
                else if (CssValues.alpha(v) != null) { b.backgroundColor = background(v); b.backgroundCurrent = false }
            "background" -> backgroundShorthand(b, v)
            "background-image" -> b.bgImages = backgrounds(b).images(v)
            "transform", "-webkit-transform" -> transforms(b).transform(v)?.let { b.transform = it.takeIf { list -> list.isNotEmpty() } }
            "translate" -> transforms(b).translate(v)?.let { b.translate = it.firstOrNull() }
            "rotate" -> transforms(b).rotate(v)?.let { b.rotate = it.firstOrNull() }
            "scale" -> transforms(b).scale(v)?.let { b.scale = it.firstOrNull() }
            "transform-origin", "-webkit-transform-origin" -> transforms(b).let { read ->
                val z = read.originDepth(v)
                if (z != null) read.origin(v, backgrounds(b))?.let { b.transformOrigin = it; b.transformOriginZ = z }
            }
            "background-size" -> backgrounds(b).sizes(v)?.let { b.bgSizes = it }
            "background-position" -> backgrounds(b).positions(v)?.let { p -> b.bgXs = p.map { it.first }; b.bgYs = p.map { it.second } }
            "background-position-x" -> backgrounds(b).offsets(v)?.let { b.bgXs = it }
            "background-position-y" -> backgrounds(b).offsets(v)?.let { b.bgYs = it }
            "background-repeat" -> backgrounds(b).repeats(v)?.let { b.bgRepeats = it }
            "text-align" -> parseAlign(v)?.let { b.textAlign = it }
            FIELD_LINE -> b.fieldLine = if (v == "end") FieldLine.END else FieldLine.START
            READER_ALIGN_PROPERTY -> parseAlign(v)?.let { b.readerAlign = it }
            "caption-side" -> when (v.trim().lowercase()) {
                "top", "block-start" -> b.captionBottom = false
                "bottom", "block-end" -> b.captionBottom = true
            }
            "overflow-wrap", "word-wrap" -> when (v.trim().lowercase()) {
                "normal" -> b.overflowWrap = false
                "break-word", "anywhere" -> b.overflowWrap = true
            }
            "word-break", "-epub-word-break" -> when (v.trim().lowercase()) {
                "normal" -> b.wordBreak = WordBreak.NORMAL
                "break-all" -> b.wordBreak = WordBreak.BREAK_ALL
                "keep-all" -> b.wordBreak = WordBreak.KEEP_ALL
                "break-word" -> b.wordBreak = WordBreak.BREAK_WORD
            }
            "line-break", "-epub-line-break", "-webkit-line-break" -> when (v.trim().lowercase()) {
                "auto" -> b.lineBreak = LineBreak.AUTO
                "loose" -> b.lineBreak = LineBreak.LOOSE
                "normal" -> b.lineBreak = LineBreak.NORMAL
                "strict" -> b.lineBreak = LineBreak.STRICT
                "anywhere" -> b.lineBreak = LineBreak.ANYWHERE
            }
            // EPUB 3's own names: vertical-right and use-glyph-orientation for mixed, sideways-right for sideways.
            "text-orientation", "-epub-text-orientation", "-webkit-text-orientation" -> when (v.trim().lowercase()) {
                "mixed", "vertical-right", "use-glyph-orientation" -> b.textOrientation = TextOrientation.MIXED
                "upright" -> b.textOrientation = TextOrientation.UPRIGHT
                "sideways", "sideways-right" -> b.textOrientation = TextOrientation.SIDEWAYS
            }
            "text-underline-position", "-epub-text-underline-position", "-webkit-text-underline-position" ->
                parseUnderlinePosition(v)?.let { b.underlinePosition = it }
            "text-emphasis-style", "-epub-text-emphasis-style", "-webkit-text-emphasis-style" -> when (v.trim().lowercase()) {
                "none" -> b.emphasisStyle = null
                else -> parseEmphasisStyle(words(v))?.let { b.emphasisStyle = it }
            }
            "text-emphasis-color", "-epub-text-emphasis-color", "-webkit-text-emphasis-color" -> when (v.trim().lowercase()) {
                "currentcolor" -> b.emphasisColor = null
                else -> inkOf(v)?.let { b.emphasisColor = it }
            }
            // The shorthand sets the style and the colour and leaves the position (3.4).
            "text-emphasis", "-epub-text-emphasis", "-webkit-text-emphasis" ->
                parseEmphasis(v)?.let { (style, color) -> b.emphasisStyle = style; b.emphasisColor = color }
            "text-emphasis-position", "-epub-text-emphasis-position", "-webkit-text-emphasis-position" ->
                parseEmphasisPosition(v)?.let { b.emphasisPosition = it }
            "text-combine-upright", "-epub-text-combine-horizontal", "-webkit-text-combine-upright" -> when (v.trim().lowercase()) {
                "none" -> b.textCombineUpright = false
                "all" -> b.textCombineUpright = true
            }
            // EPUB 3.0's name, from an older draft: `horizontal`, with a count of characters that is not read.
            "-epub-text-combine", "-webkit-text-combine" -> {
                val w = words(v.lowercase())
                when {
                    w == listOf("none") -> b.textCombineUpright = false
                    w.firstOrNull() == "horizontal" && (w.size == 1 || w.size == 2 && (w[1].toIntOrNull() ?: 0) > 0) -> b.textCombineUpright = true
                }
            }
            "text-align-last", "-epub-text-align-last" -> when (v.trim().lowercase()) {
                "auto" -> b.textAlignLast = null
                else -> parseAlign(v)?.let { b.textAlignLast = it }
            }
            "text-indent" -> len(refInlinePt)?.let { b.textIndentPt = it }
            "line-height" -> resolveLineHeight(b, v)
            "margin-top" -> if (v.trim().lowercase() == "auto") { b.marginTopAuto = true; b.marginTop = 0.0 } else len(refInlinePt)?.let { b.marginTop = it; b.marginTopAuto = false }
            "margin-bottom" -> if (v.trim().lowercase() == "auto") { b.marginBottomAuto = true; b.marginBottom = 0.0 } else len(refInlinePt)?.let { b.marginBottom = it; b.marginBottomAuto = false }
            "margin-left" -> if (v.trim().lowercase() == "auto") { b.marginLeftAuto = true; b.marginLeft = 0.0 } else len(refInlinePt)?.let { b.marginLeft = it; b.marginLeftAuto = false }
            "margin-right" -> if (v.trim().lowercase() == "auto") { b.marginRightAuto = true; b.marginRight = 0.0 } else len(refInlinePt)?.let { b.marginRight = it; b.marginRightAuto = false }
            "padding-top" -> len(refInlinePt)?.let { b.paddingTop = it }
            "padding-right" -> len(refInlinePt)?.let { b.paddingRight = it }
            "padding-bottom" -> len(refInlinePt)?.let { b.paddingBottom = it }
            "padding-left" -> len(refInlinePt)?.let { b.paddingLeft = it }
            "white-space" -> parseWhiteSpace(v)?.let { b.whiteSpace = it }
            "list-style-type" -> parseListType(v)?.let { b.listType = it }
            "vertical-align" -> when (v.trim().lowercase()) {
                "super" -> b.verticalAlign = CssVAlign.SUPER
                "sub" -> b.verticalAlign = CssVAlign.SUB
                "top" -> b.verticalAlign = CssVAlign.TOP
                "middle" -> b.verticalAlign = CssVAlign.MIDDLE
                "bottom" -> b.verticalAlign = CssVAlign.BOTTOM
                "baseline" -> { b.verticalAlign = CssVAlign.BASELINE; b.raisePt = 0.0; b.raiseShare = null }
                "text-top" -> b.verticalAlign = CssVAlign.TEXT_TOP
                "text-bottom" -> b.verticalAlign = CssVAlign.TEXT_BOTTOM
                else -> {
                    // A length, or a share of the element's own line height, which is known once every property is (CSS 2.1, 10.8.1; #1204).
                    val share = v.trim().takeIf { it.endsWith('%') }?.dropLast(1)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }?.div(100.0)
                    val raise = if (share == null) len(0.0) else 0.0
                    if (raise != null) { b.verticalAlign = CssVAlign.LENGTH; b.raisePt = raise; b.raiseShare = share }
                }
            }
            // The element's own lines. A descendant cannot cancel lines an ancestor
            // propagates with `none` (CSS Text Decoration 3, 2.1); build() adds those.
            "text-decoration", "text-decoration-line" -> {
                val s = v.lowercase()
                b.ownUnderline = "underline" in s
                b.ownLineThrough = "line-through" in s
                b.ownOverline = "overline" in s
            }
            "text-decoration-color" -> if (CssParser.isCurrentColor(v)) b.decorationColor = null else inkOf(v)?.let { b.decorationColor = it }
            "border-top-width" -> borderW(b, v)?.let { b.borderTopW = it }
            "border-right-width" -> borderW(b, v)?.let { b.borderRightW = it }
            "border-bottom-width" -> borderW(b, v)?.let { b.borderBottomW = it }
            "border-left-width" -> borderW(b, v)?.let { b.borderLeftW = it }
            "border-top-style" -> borderStyle(v)?.let { b.borderTopStyle = it }
            "border-right-style" -> borderStyle(v)?.let { b.borderRightStyle = it }
            "border-bottom-style" -> borderStyle(v)?.let { b.borderBottomStyle = it }
            "border-left-style" -> borderStyle(v)?.let { b.borderLeftStyle = it }
            "border-top-color" -> if (CssParser.isCurrentColor(v)) b.borderTopColor = null else inkOf(v)?.let { b.borderTopColor = it }
            "border-right-color" -> if (CssParser.isCurrentColor(v)) b.borderRightColor = null else inkOf(v)?.let { b.borderRightColor = it }
            "border-bottom-color" -> if (CssParser.isCurrentColor(v)) b.borderBottomColor = null else inkOf(v)?.let { b.borderBottomColor = it }
            "border-left-color" -> if (CssParser.isCurrentColor(v)) b.borderLeftColor = null else inkOf(v)?.let { b.borderLeftColor = it }
            "box-sizing", "-webkit-box-sizing", "-moz-box-sizing" -> when (v.trim().lowercase()) {
                "border-box" -> b.borderBox = true
                "content-box" -> b.borderBox = false
            }
            "width" -> b.widthPt = sizeValue(b, v, refInlinePt)
            "max-width" -> b.maxWidthPt = sizeValue(b, v, refInlinePt)
            "min-width" -> b.minWidthPt = sizeValue(b, v, refInlinePt)
            // Percentage heights resolve against the page CONTENT height (the
            // nearest definite vertical reference in a paginated reader).
            "height" -> b.heightPt = heightValue(b, v)
            "min-height" -> b.minHeightPt = heightValue(b, v)
            "max-height" -> b.maxHeightPt = heightValue(b, v)
            "break-before", "page-break-before" -> b.breakBefore = forcesBreak(v)
            "break-after", "page-break-after" -> b.breakAfter = forcesBreak(v)
            "break-inside", "page-break-inside" -> b.breakInsideAvoid = v.trim().lowercase() == "avoid"
            // A positive integer, and anything else is not valid.
            "orphans" -> v.trim().toIntOrNull()?.takeIf { it > 0 }?.let { b.orphans = it }
            "widows" -> v.trim().toIntOrNull()?.takeIf { it > 0 }?.let { b.widows = it }
            "direction" -> when (v.trim().lowercase()) { "rtl" -> b.direction = Direction.RTL; "ltr" -> b.direction = Direction.LTR }
            "hyphens", "-webkit-hyphens", "-epub-hyphens" -> b.hyphensAuto = v.trim().lowercase() == "auto"
            "float" -> b.cssFloat = when (v.trim().lowercase()) {
                "left" -> CssFloat.LEFT; "right" -> CssFloat.RIGHT
                "inline-start" -> if (b.direction == Direction.RTL) CssFloat.RIGHT else CssFloat.LEFT
                "inline-end" -> if (b.direction == Direction.RTL) CssFloat.LEFT else CssFloat.RIGHT
                else -> CssFloat.NONE
            }
            "clear" -> b.clear = when (v.trim().lowercase()) {
                "left" -> CssClear.LEFT; "right" -> CssClear.RIGHT
                "inline-start" -> if (b.direction == Direction.RTL) CssClear.RIGHT else CssClear.LEFT
                "inline-end" -> if (b.direction == Direction.RTL) CssClear.LEFT else CssClear.RIGHT
                "both" -> CssClear.BOTH; else -> CssClear.NONE
            }
            "z-index" -> b.zIndex = v.trim().toIntOrNull()
            "opacity" -> opacityValue(v)?.let { b.opacity = it }
            "visibility" -> when (v.trim().lowercase()) {
                "hidden", "collapse" -> b.visible = false
                "visible" -> b.visible = true
            }
            "border-radius" -> radiiValue(b, v)?.let { b.radii = it }
            "border-top-left-radius" -> cornerValue(b, v)?.let { (rx, ry) -> b.radii = (b.radii ?: CornerRadii.ZERO).with(0, rx, ry) }
            "border-top-right-radius" -> cornerValue(b, v)?.let { (rx, ry) -> b.radii = (b.radii ?: CornerRadii.ZERO).with(1, rx, ry) }
            "border-bottom-right-radius" -> cornerValue(b, v)?.let { (rx, ry) -> b.radii = (b.radii ?: CornerRadii.ZERO).with(2, rx, ry) }
            "border-bottom-left-radius" -> cornerValue(b, v)?.let { (rx, ry) -> b.radii = (b.radii ?: CornerRadii.ZERO).with(3, rx, ry) }
            "box-shadow", "-webkit-box-shadow" -> shadowsValue(b, v)?.let { b.shadows = it }
            // A scroll container clips too, and a page cannot scroll, so every value but visible clips.
            "overflow", "overflow-x", "overflow-y" -> when (v.trim().lowercase().substringBefore(' ')) {
                "hidden", "clip", "scroll", "auto" -> b.clipsOverflow = true
                "visible" -> if (prop == "overflow") b.clipsOverflow = false
            }
            "position" -> b.position = when (v.trim().lowercase()) {
                "absolute" -> CssPosition.ABSOLUTE; "fixed" -> CssPosition.FIXED
                "relative" -> CssPosition.RELATIVE; else -> CssPosition.STATIC
            }
            "left" -> b.leftPt = sizeValue(b, v, refInlinePt)
            "top" -> b.topPt = sizeValue(b, v, refBlockPt)
            "right" -> b.rightPt = sizeValue(b, v, refInlinePt)
            "bottom" -> b.bottomPt = sizeValue(b, v, refBlockPt)
            "image-rendering" -> when (v.trim().lowercase()) {
                "pixelated", "crisp-edges", "optimizespeed", "-webkit-optimize-contrast", "-moz-crisp-edges" -> b.smoothImages = false
                "auto", "smooth", "high-quality", "optimizequality" -> b.smoothImages = true
            }
            "box-decoration-break", "-webkit-box-decoration-break" -> b.sidesOnEachLine = v.trim().lowercase() == "clone"
            "backface-visibility", "-webkit-backface-visibility" -> b.hidesBack = v.trim().lowercase() == "hidden"
            "transform-style", "-webkit-transform-style" -> b.keepsSpace = v.trim().lowercase() == "preserve-3d"
            // These flatten what is inside, and the engine draws none of them on a box of HTML (CSS Transforms 2, 5.1).
            "clip-path", "filter", "mask", "mask-image", "-webkit-mask-image" -> if (v.trim().lowercase() != "none") b.flattens = true
            "mix-blend-mode" -> if (v.trim().lowercase() != "normal") b.flattens = true
            "isolation" -> if (v.trim().lowercase() == "isolate") b.flattens = true
            "object-fit" -> b.objectFit = when (v.trim().lowercase()) {
                "contain" -> ObjectFit.CONTAIN; "cover" -> ObjectFit.COVER; else -> ObjectFit.FILL
            }
            in WRITING_MODE_NAMES -> writingModeOf(v)?.let { b.writingMode = it }
            "quotes" -> b.quotes = quotesValue(v.trim(), b.quotes)
            "text-transform" -> parseTextTransform(v)?.let { (case, wide) -> b.textTransform = case; b.fullWidth = wide }
            "letter-spacing" -> b.letterSpacingPt =
                if (v.trim().lowercase() == "normal") 0.0 else len(b.fontSizePt) ?: b.letterSpacingPt
            "word-spacing" -> b.wordSpacingPt =
                if (v.trim().lowercase() == "normal") 0.0 else len(b.fontSizePt) ?: b.wordSpacingPt
            // A count of spaces, or a length; neither may be negative (CSS Text 3, 4.2; #847).
            "tab-size", "-moz-tab-size", "-o-tab-size" -> {
                val n = v.trim().toDoubleOrNull()
                if (n != null) {
                    if (n >= 0.0 && n.isFinite()) { b.tabSpaces = n; b.tabLengthPt = null }
                } else {
                    len(b.fontSizePt)?.takeIf { it >= 0.0 && it.isFinite() }?.let { b.tabLengthPt = it }
                }
            }
            "font-variant", "font-variant-caps" -> when (v.trim().lowercase()) {
                "small-caps" -> b.smallCaps = true
                "normal", "none" -> b.smallCaps = false
            }
            "font-synthesis" -> FontSynthesis.of(v)?.let { b.synthesis = it }
            "font-synthesis-weight", "font-synthesis-style", "font-synthesis-small-caps" -> {
                val on = when (v.trim().lowercase()) { "auto" -> true; "none" -> false; else -> null }
                if (on != null) b.synthesis = when (prop) {
                    "font-synthesis-weight" -> b.synthesis.copy(weight = on)
                    "font-synthesis-style" -> b.synthesis.copy(style = on)
                    else -> b.synthesis.copy(smallCaps = on)
                }
            }
            "border-collapse" -> when (v.trim().lowercase()) {
                "collapse" -> b.borderCollapse = true
                "separate" -> b.borderCollapse = false
            }
            "border-spacing" -> len(b.fontSizePt)?.let { b.borderSpacingPt = it.coerceAtLeast(0.0) }
            "table-layout" -> b.tableLayoutFixed = v.trim().lowercase() == "fixed"
            else -> if (prop.removePrefix("-webkit-") in FlexValues.PROPERTIES) {
                FlexValues.apply(b.flex, prop, v) { CssValues.length(it, b.fontSizePt, remPt, refInlinePt, viewportW, viewportH) }?.let { b.flex = it }
            } else if (prop.removePrefix("-webkit-") in COLUMN_PROPERTIES) {
                columnValue(b, prop.removePrefix("-webkit-"), v)
            } else if (prop in GridValues.PROPERTIES) {
                GridValues.apply(b.grid, prop, v) { CssValues.length(it, b.fontSizePt, remPt, refInlinePt, viewportW, viewportH) }?.let { b.grid = it }
            }
        }
    }

    /**
     * Sets on [dst] what property [name], without a prefix, sets, to its value in [src]: the parent's
     * style for `inherit` and the initial style for `initial` (#579). A shorthand sets each of its
     * longhands, and a name this resolver does not read changes nothing.
     */
    private fun takeValue(dst: Builder, name: String, src: Builder) {
        if (name in WIDTH_PERCENT_PROPERTIES || name in PLACED_PERCENT_PROPERTIES) {
            dst.percents.remove(name)
            src.percents[name]?.let { dst.percents[name] = it }
        }
        when (name) {
            "display" -> dst.display = src.display
            "font-weight" -> { dst.bold = src.bold; dst.fontWeight = src.fontWeight }
            "font-style" -> dst.italic = src.italic
            "font-family" -> { dst.fontFamily = src.fontFamily; dst.fontFamilyNames = src.fontFamilyNames }
            "font-variant", "font-variant-caps" -> dst.smallCaps = src.smallCaps
            "font-synthesis" -> dst.synthesis = src.synthesis
            "font-synthesis-weight" -> dst.synthesis = dst.synthesis.copy(weight = src.synthesis.weight)
            "font-synthesis-style" -> dst.synthesis = dst.synthesis.copy(style = src.synthesis.style)
            "font-synthesis-small-caps" -> dst.synthesis = dst.synthesis.copy(smallCaps = src.synthesis.smallCaps)
            "color" -> { dst.color = src.color; dst.colorAlpha = src.colorAlpha }
            "background-color" -> { dst.backgroundColor = src.backgroundColor; dst.backgroundCurrent = src.backgroundCurrent }
            "background" -> {
                dst.backgroundColor = src.backgroundColor; dst.backgroundCurrent = src.backgroundCurrent; dst.bgImages = src.bgImages; dst.bgSizes = src.bgSizes
                dst.bgXs = src.bgXs; dst.bgYs = src.bgYs; dst.bgRepeats = src.bgRepeats
            }
            "background-image" -> dst.bgImages = src.bgImages
            "background-size" -> dst.bgSizes = src.bgSizes
            "background-position" -> { dst.bgXs = src.bgXs; dst.bgYs = src.bgYs }
            "background-position-x" -> dst.bgXs = src.bgXs
            "background-position-y" -> dst.bgYs = src.bgYs
            "background-repeat" -> dst.bgRepeats = src.bgRepeats
            "transform" -> dst.transform = src.transform
            "translate" -> dst.translate = src.translate
            "rotate" -> dst.rotate = src.rotate
            "scale" -> dst.scale = src.scale
            "transform-origin" -> { dst.transformOrigin = src.transformOrigin; dst.transformOriginZ = src.transformOriginZ }
            "text-align" -> dst.textAlign = src.textAlign
            "caption-side" -> dst.captionBottom = src.captionBottom
            "text-align-last" -> dst.textAlignLast = src.textAlignLast
            "text-indent" -> dst.textIndentPt = src.textIndentPt
            "line-height" -> { dst.lineHeightPt = src.lineHeightPt; dst.lineHeightFactor = src.lineHeightFactor }
            "white-space" -> dst.whiteSpace = src.whiteSpace
            "overflow-wrap", "word-wrap" -> dst.overflowWrap = src.overflowWrap
            "word-break" -> dst.wordBreak = src.wordBreak
            "line-break" -> dst.lineBreak = src.lineBreak
            "text-transform" -> { dst.textTransform = src.textTransform; dst.fullWidth = src.fullWidth }
            "letter-spacing" -> dst.letterSpacingPt = src.letterSpacingPt
            "word-spacing" -> dst.wordSpacingPt = src.wordSpacingPt
            "tab-size", "-moz-tab-size", "-o-tab-size" -> { dst.tabSpaces = src.tabSpaces; dst.tabLengthPt = src.tabLengthPt }
            "image-rendering" -> dst.smoothImages = src.smoothImages
            "hyphens" -> dst.hyphensAuto = src.hyphensAuto
            "direction" -> dst.direction = src.direction
            "writing-mode" -> dst.writingMode = src.writingMode
            "text-orientation" -> dst.textOrientation = src.textOrientation
            "text-combine-upright", "text-combine-horizontal", "text-combine" -> dst.textCombineUpright = src.textCombineUpright
            "text-underline-position" -> dst.underlinePosition = src.underlinePosition
            "text-emphasis" -> { dst.emphasisStyle = src.emphasisStyle; dst.emphasisColor = src.emphasisColor }
            "text-emphasis-style" -> dst.emphasisStyle = src.emphasisStyle
            "text-emphasis-color" -> dst.emphasisColor = src.emphasisColor
            "text-emphasis-position" -> dst.emphasisPosition = src.emphasisPosition
            "text-decoration", "text-decoration-line" -> {
                dst.ownUnderline = src.ownUnderline; dst.ownLineThrough = src.ownLineThrough; dst.ownOverline = src.ownOverline
            }
            "text-decoration-color" -> dst.decorationColor = src.decorationColor
            "quotes" -> dst.quotes = src.quotes
            "visibility" -> dst.visible = src.visible
            "list-style-type", "list-style" -> dst.listType = src.listType
            "vertical-align" -> { dst.verticalAlign = src.verticalAlign; dst.raisePt = src.raisePt; dst.raiseShare = null }
            "margin-top" -> { dst.marginTop = src.marginTop; dst.marginTopAuto = src.marginTopAuto }
            "margin-right" -> { dst.marginRight = src.marginRight; dst.marginRightAuto = src.marginRightAuto }
            "margin-bottom" -> { dst.marginBottom = src.marginBottom; dst.marginBottomAuto = src.marginBottomAuto }
            "margin-left" -> { dst.marginLeft = src.marginLeft; dst.marginLeftAuto = src.marginLeftAuto }
            "padding-top" -> dst.paddingTop = src.paddingTop
            "padding-right" -> dst.paddingRight = src.paddingRight
            "padding-bottom" -> dst.paddingBottom = src.paddingBottom
            "padding-left" -> dst.paddingLeft = src.paddingLeft
            "border-top-width" -> dst.borderTopW = src.borderTopW
            "border-right-width" -> dst.borderRightW = src.borderRightW
            "border-bottom-width" -> dst.borderBottomW = src.borderBottomW
            "border-left-width" -> dst.borderLeftW = src.borderLeftW
            "border-top-style" -> dst.borderTopStyle = src.borderTopStyle
            "border-right-style" -> dst.borderRightStyle = src.borderRightStyle
            "border-bottom-style" -> dst.borderBottomStyle = src.borderBottomStyle
            "border-left-style" -> dst.borderLeftStyle = src.borderLeftStyle
            "border-top-color" -> dst.borderTopColor = src.borderTopColor
            "border-right-color" -> dst.borderRightColor = src.borderRightColor
            "border-bottom-color" -> dst.borderBottomColor = src.borderBottomColor
            "border-left-color" -> dst.borderLeftColor = src.borderLeftColor
            "border-radius" -> dst.radii = src.radii
            "border-top-left-radius" -> dst.radii = corner(dst.radii, src.radii, 0)
            "border-top-right-radius" -> dst.radii = corner(dst.radii, src.radii, 1)
            "border-bottom-right-radius" -> dst.radii = corner(dst.radii, src.radii, 2)
            "border-bottom-left-radius" -> dst.radii = corner(dst.radii, src.radii, 3)
            "border-collapse" -> dst.borderCollapse = src.borderCollapse
            "border-spacing" -> dst.borderSpacingPt = src.borderSpacingPt
            "box-shadow" -> dst.shadows = src.shadows
            "box-sizing", "-moz-box-sizing" -> dst.borderBox = src.borderBox
            "width" -> dst.widthPt = src.widthPt
            "min-width" -> dst.minWidthPt = src.minWidthPt
            "max-width" -> dst.maxWidthPt = src.maxWidthPt
            "height" -> dst.heightPt = src.heightPt
            "min-height" -> dst.minHeightPt = src.minHeightPt
            "max-height" -> dst.maxHeightPt = src.maxHeightPt
            "break-before", "page-break-before" -> dst.breakBefore = src.breakBefore
            "break-after", "page-break-after" -> dst.breakAfter = src.breakAfter
            "break-inside", "page-break-inside" -> dst.breakInsideAvoid = src.breakInsideAvoid
            "orphans" -> dst.orphans = src.orphans
            "widows" -> dst.widows = src.widows
            "float" -> dst.cssFloat = src.cssFloat
            "clear" -> dst.clear = src.clear
            "position" -> dst.position = src.position
            "left" -> dst.leftPt = src.leftPt
            "top" -> dst.topPt = src.topPt
            "right" -> dst.rightPt = src.rightPt
            "bottom" -> dst.bottomPt = src.bottomPt
            "z-index" -> dst.zIndex = src.zIndex
            "opacity" -> dst.opacity = src.opacity
            "overflow", "overflow-x", "overflow-y" -> dst.clipsOverflow = src.clipsOverflow
            "box-decoration-break", "-webkit-box-decoration-break" -> dst.sidesOnEachLine = src.sidesOnEachLine
            "backface-visibility", "-webkit-backface-visibility" -> dst.hidesBack = src.hidesBack
            "transform-style", "-webkit-transform-style" -> dst.keepsSpace = src.keepsSpace
            "object-fit" -> dst.objectFit = src.objectFit
            "table-layout" -> dst.tableLayoutFixed = src.tableLayoutFixed
            "flex-direction" -> dst.flex = dst.flex.copy(direction = src.flex.direction)
            "flex-wrap" -> dst.flex = dst.flex.copy(wrap = src.flex.wrap)
            "flex-flow" -> dst.flex = dst.flex.copy(direction = src.flex.direction, wrap = src.flex.wrap)
            "justify-content" -> dst.flex = dst.flex.copy(justify = src.flex.justify)
            "align-items" -> dst.flex = dst.flex.copy(alignItems = src.flex.alignItems)
            "align-self" -> dst.flex = dst.flex.copy(alignSelf = src.flex.alignSelf)
            "align-content" -> dst.flex = dst.flex.copy(alignContent = src.flex.alignContent, contentBySide = src.flex.contentBySide)
            "gap", "grid-gap" -> dst.flex = dst.flex.copy(
                rowGap = src.flex.rowGap, columnGap = src.flex.columnGap, columnGapNormal = src.flex.columnGapNormal,
            )
            "row-gap", "grid-row-gap" -> dst.flex = dst.flex.copy(rowGap = src.flex.rowGap)
            "column-gap", "grid-column-gap" -> dst.flex = dst.flex.copy(columnGap = src.flex.columnGap, columnGapNormal = src.flex.columnGapNormal)
            "order" -> dst.flex = dst.flex.copy(order = src.flex.order)
            "flex-grow" -> dst.flex = dst.flex.copy(grow = src.flex.grow)
            "flex-shrink" -> dst.flex = dst.flex.copy(shrink = src.flex.shrink)
            "flex-basis" -> dst.flex = dst.flex.copy(basis = src.flex.basis)
            "flex" -> dst.flex = dst.flex.copy(grow = src.flex.grow, shrink = src.flex.shrink, basis = src.flex.basis)
            "grid-template-columns" -> dst.grid = dst.grid.copy(columns = src.grid.columns)
            "grid-template-rows" -> dst.grid = dst.grid.copy(rows = src.grid.rows)
            "grid-auto-columns" -> dst.grid = dst.grid.copy(autoColumns = src.grid.autoColumns)
            "grid-auto-rows" -> dst.grid = dst.grid.copy(autoRows = src.grid.autoRows)
            "justify-items" -> dst.grid = dst.grid.copy(justifyItems = src.grid.justifyItems)
            "justify-self" -> dst.grid = dst.grid.copy(justifySelf = src.grid.justifySelf)
            "grid-column-start" -> dst.grid = dst.grid.copy(columnStart = src.grid.columnStart)
            "grid-column-end" -> dst.grid = dst.grid.copy(columnEnd = src.grid.columnEnd)
            "grid-row-start" -> dst.grid = dst.grid.copy(rowStart = src.grid.rowStart)
            "grid-row-end" -> dst.grid = dst.grid.copy(rowEnd = src.grid.rowEnd)
            "grid-column" -> dst.grid = dst.grid.copy(columnStart = src.grid.columnStart, columnEnd = src.grid.columnEnd)
            "grid-row" -> dst.grid = dst.grid.copy(rowStart = src.grid.rowStart, rowEnd = src.grid.rowEnd)
            "grid-area" -> dst.grid = dst.grid.copy(
                columnStart = src.grid.columnStart, columnEnd = src.grid.columnEnd, rowStart = src.grid.rowStart, rowEnd = src.grid.rowEnd,
            )
            "column-count" -> dst.columnCount = src.columnCount
            "column-width" -> dst.columnWidth = src.columnWidth
            "columns" -> { dst.columnCount = src.columnCount; dst.columnWidth = src.columnWidth }
            "column-rule" -> { dst.ruleWidth = src.ruleWidth; dst.ruleStyle = src.ruleStyle; dst.ruleColor = src.ruleColor }
            "column-rule-width" -> dst.ruleWidth = src.ruleWidth
            "column-rule-style" -> dst.ruleStyle = src.ruleStyle
            "column-rule-color" -> dst.ruleColor = src.ruleColor
            "column-span" -> dst.columnSpanAll = src.columnSpanAll
        }
    }

    /** [into] with corner [k], 0 top-left to 3 bottom-left, as [from] has it. */
    private fun corner(into: CornerRadii?, from: CornerRadii?, k: Int): CornerRadii {
        val f = from ?: CornerRadii.ZERO
        return (into ?: CornerRadii.ZERO).with(k, f.x[k], f.y[k])
    }

    private fun forcesBreak(v: String): Boolean =
        v.trim().lowercase() in setOf("always", "page", "left", "right", "recto", "verso")

    private fun borderW(b: Builder, v: String): Double? = when (v.trim().lowercase()) {
        "thin" -> 0.75
        "medium" -> 2.25
        "thick" -> 3.75
        else -> CssValues.length(v, b.fontSizePt, remPt, refInlinePt, viewportW, viewportH)
    }

    /** A `border-style` value, or null for one that is not a style, which leaves the declaration out. */
    private fun borderStyle(v: String): BorderStyle? = when (v.trim().lowercase()) {
        "none" -> BorderStyle.NONE
        "hidden" -> BorderStyle.HIDDEN
        "solid" -> BorderStyle.SOLID
        "double" -> BorderStyle.DOUBLE
        "dashed" -> BorderStyle.DASHED
        "dotted" -> BorderStyle.DOTTED
        "ridge" -> BorderStyle.RIDGE
        "outset" -> BorderStyle.OUTSET
        "groove" -> BorderStyle.GROOVE
        "inset" -> BorderStyle.INSET
        else -> null
    }

    /** The multi-column properties (CSS Multi-column Layout 1, #34). A value that is not valid changes nothing. */
    private fun columnValue(b: Builder, prop: String, v: String) {
        val t = v.trim().lowercase()
        fun count(w: String): Int? = w.toIntOrNull()?.takeIf { it >= 1 }
        fun width(w: String): Double? = CssValues.length(w, b.fontSizePt, remPt, refInlinePt, viewportW, viewportH)?.takeIf { it > 0.0 && it.isFinite() }
        fun rule(w: String): Boolean {
            borderStyle(w)?.let { b.ruleStyle = it; return true }
            if (CssParser.isCurrentColor(w)) { b.ruleColor = null; return true }
            inkOf(w)?.let { b.ruleColor = it; return true }
            borderW(b, w)?.takeIf { it >= 0.0 }?.let { b.ruleWidth = it; return true }
            return false
        }
        when (prop) {
            "column-count" -> if (t == "auto") b.columnCount = null else count(t)?.let { b.columnCount = it }
            "column-width" -> if (t == "auto") b.columnWidth = null else width(t)?.let { b.columnWidth = it }
            "columns" -> {
                // A width and a count in either order, `auto` for either (2.3).
                var c: Int? = null
                var w: Double? = null
                for (word in t.split(WHITESPACE).filter { it.isNotEmpty() }) {
                    if (word == "auto") continue
                    count(word)?.let { c = it } ?: width(word)?.let { w = it } ?: return
                }
                b.columnCount = c
                b.columnWidth = w
            }
            "column-rule" -> {
                val words = t.split(WHITESPACE).filter { it.isNotEmpty() }
                b.ruleWidth = 2.25; b.ruleStyle = BorderStyle.NONE; b.ruleColor = null
                for (word in words) if (!rule(word)) return
            }
            "column-rule-width" -> borderW(b, t)?.takeIf { it >= 0.0 }?.let { b.ruleWidth = it }
            "column-rule-style" -> borderStyle(t)?.let { b.ruleStyle = it }
            "column-rule-color" -> if (CssParser.isCurrentColor(t)) b.ruleColor = null else inkOf(t)?.let { b.ruleColor = it }
            "column-span" -> when (t) {
                "all" -> b.columnSpanAll = true
                "none" -> b.columnSpanAll = false
            }
        }
    }

    private fun sizeValue(b: Builder, v: String, ref: Double): Double? = when (v.trim().lowercase()) {
        "auto", "none" -> null
        else -> CssValues.length(v, b.fontSizePt, remPt, ref, viewportW, viewportH)
    }

    /** Block size: percentages against [refBlockPt] (null when it is 0). */
    private fun heightValue(b: Builder, v: String): Double? {
        val s = v.trim()
        if (s.endsWith("%")) {
            if (refBlockPt <= 0.0) return null
            return s.dropLast(1).toDoubleOrNull()?.let { it / 100.0 * refBlockPt }
        }
        return sizeValue(b, s, refBlockPt)
    }

    /** The size [v] gives, or null for a value this resolver cannot read. */
    private fun resolveFontSize(v: String, parentPt: Double, rootPt: Double = remPt): Double? {
        val s = v.trim().lowercase()
        if (s == "inherit" || s == "unset") return parentPt
        if (s == "initial") return rootFontSizePt
        CssValues.fontSizeKeyword(s, parentPt, rootFontSizePt)?.let { return it }
        val pt = CssValues.length(s, parentPt, rootPt, parentPt, viewportW, viewportH) ?: return null
        return if (isAbsoluteLength(s)) pt * fixedSizeScale else pt
    }

    /** Whether [s] is one number with an absolute unit, which [fixedSizeScale] applies to. */
    private fun isAbsoluteLength(s: String): Boolean {
        val unit = s.takeLastWhile { it.isLetter() }
        return unit in ABSOLUTE_UNITS && s.dropLast(unit.length).toDoubleOrNull() != null
    }

    private fun resolveLineHeight(b: Builder, v: String) {
        val s = v.trim().lowercase()
        when {
            s == "normal" -> { b.lineHeightPt = null; b.lineHeightFactor = null }
            // A number inherits as the number, and each element multiplies it by its own font size (#831).
            CssValues.number(s) != null -> CssValues.number(s)!!.takeIf { it >= 0.0 && it.isFinite() }?.let { b.lineHeightFactor = it; b.lineHeightPt = it * b.fontSizePt }
            else -> CssValues.length(s, b.fontSizePt, remPt, b.fontSizePt, viewportW, viewportH)?.let {
                b.lineHeightPt = if (isAbsoluteLength(s)) it * fixedSizeScale else it
                b.lineHeightFactor = null
            }
        }
    }

    private fun weight(origin: Origin, important: Boolean, spec: Int, order: Int): Long {
        val rank = when {
            origin == Origin.UA && !important -> 0
            origin == Origin.READER -> 3 // user preference: above author-important
            origin != Origin.UA && !important -> 1
            origin != Origin.UA && important -> 2
            else -> 4 // UA important stays the ceiling (CSS 2.1 §6.4.2)
        }
        return (rank.toLong() shl 56) or ((spec.toLong() and 0xFFFFFF) shl 24) or (order.toLong() and 0xFFFFFF)
    }

    private fun parseDisplay(v: String): Display? = when (v.trim().lowercase()) {
        "none" -> Display.NONE
        "inline" -> Display.INLINE
        "inline-block" -> Display.INLINE_BLOCK
        "list-item" -> Display.LIST_ITEM
        "flex", "-webkit-flex" -> Display.FLEX
        "grid" -> Display.GRID
        "block", "flow-root", "table-caption" -> Display.BLOCK
        "table", "inline-table" -> Display.TABLE
        "table-row" -> Display.TABLE_ROW
        "table-cell" -> Display.TABLE_CELL
        "table-row-group" -> Display.TABLE_ROW_GROUP
        "table-header-group" -> Display.TABLE_HEADER_GROUP
        "table-footer-group" -> Display.TABLE_FOOTER_GROUP
        "table-column", "table-column-group" -> Display.NONE // structural, no rendered content
        else -> null
    }

    /**
     * A `font-weight` value as a number (CSS Fonts 4, 2.2): the keywords, a number from 1 to 1000,
     * or `bolder` and `lighter` relative to the [parent] weight by the table of 2.2.1.
     */
    private fun fontWeightOf(v: String, parent: Int): Int? = when (v.trim().lowercase()) {
        "normal" -> 400
        "bold" -> 700
        "bolder" -> when { parent < 350 -> 400; parent < 550 -> 700; else -> 900 }
        "lighter" -> when { parent < 100 -> parent; parent < 550 -> 100; parent < 750 -> 400; else -> 700 }
        else -> v.trim().toDoubleOrNull()?.takeIf { it in 1.0..1000.0 }?.toInt()
    }

    private val GENERIC_FAMILIES = setOf(
        "serif", "sans-serif", "monospace", "cursive", "fantasy",
        "system-ui", "ui-serif", "ui-sans-serif", "ui-monospace", "emoji", "math", "inherit", "initial",
    )

    private fun specificFamilies(v: String): List<String> {
        val names = ArrayList<String>()
        // CSS Fonts 4, section 5: unavailable families fall through in order;
        // a generic family resolves immediately, so names after it cannot win.
        for (raw in CssParser.splitTopLevel(v, ',')) {
            val token = raw.trim().lowercase()
            if (token in GENERIC_FAMILIES) break
            val family = token.trim('"', '\'')
            if (family.isNotEmpty()) names.add(family)
        }
        return names
    }

    /** The colour [v] names with its alpha, black at 0 for `transparent` (CSS Color 4, 6.4; #1231), or null for one it cannot read. */
    private fun inkOf(v: String): CssColor? = CssValues.alpha(v)?.let { CssColor(CssValues.color(v) ?: CssColor.BLACK.color, it) }

    /** A background colour with its alpha, or null for a transparent or unreadable one (#253). */
    private fun background(v: String): CssColor? = inkOf(v)?.takeIf { it.alpha > 0.0 }

    private fun parseFamily(v: String): GenericFont {
        // A quoted name is a family name even when it reads like a generic one.
        val families = CssParser.splitTopLevel(v, ',').map { it.trim() }.filter { it.isNotEmpty() }
        val generic = families.indexOfFirst { it.lowercase() in GENERIC_FAMILIES }
        // CSS Fonts 4, 4.2: the first generic family always resolves. system-ui is the
        // platform's interface face, a sans-serif on every major platform (#257).
        when (families.getOrNull(generic)?.lowercase()) {
            "serif", "ui-serif" -> return GenericFont.SERIF
            "sans-serif", "system-ui", "ui-sans-serif" -> return GenericFont.SANS
            "monospace", "ui-monospace" -> return GenericFont.MONO
        }
        // No face here for cursive, fantasy, emoji or math: the names before them are the best hint.
        for (raw in if (generic >= 0) families.subList(0, generic) else families) {
            val f = raw.trim('"', '\'').lowercase()
            when {
                "mono" in f || "courier" in f || "consol" in f -> return GenericFont.MONO
                "sans" in f || "arial" in f || "helvetica" in f ||
                    "verdana" in f || "tahoma" in f || "segoe" in f || "calibri" in f || "gothic" in f -> return GenericFont.SANS
                "serif" in f || "times" in f || "georgia" in f || "garamond" in f -> return GenericFont.SERIF
            }
        }
        return GenericFont.SERIF
    }

    private fun parseAlign(v: String): TextAlign? = when (v.trim().lowercase()) {
        "left" -> TextAlign.LEFT
        "right" -> TextAlign.RIGHT
        "start" -> TextAlign.START
        "end" -> TextAlign.END
        "center" -> TextAlign.CENTER
        "justify" -> TextAlign.JUSTIFY
        else -> null
    }

    /** The space-separated words of [v], each function such as `rgb(0, 0, 255)` one word. */
    private fun words(v: String): List<String> = CssParser.splitTopLevel(v.trim(), ' ').map { it.trim() }.filter { it.isNotEmpty() }

    /** The text of a CSS string, `'x'` or `"x"`, or null when [w] is not one. */
    private fun quotedText(w: String): String? =
        if (w.length >= 2 && (w[0] == '\'' || w[0] == '"') && w.last() == w[0]) w.substring(1, w.length - 1) else null

    /**
     * `text-emphasis-style` from its words: a string alone, or `filled` or `open` and a shape, either
     * or both, or null for anything else (CSS Text Decoration 3, 3.1, #508). A string draws its first
     * character, with any combining marks after it.
     */
    private fun parseEmphasisStyle(words: List<String>): EmphasisStyle? {
        words.singleOrNull()?.let(::quotedText)?.let { s ->
            val cps = codePointsOf(s)
            val end = cps.drop(1).takeWhile { GeneralCategory.of(it).code.startsWith("M") }.size + 1
            return EmphasisStyle(custom = buildString { cps.take(end).forEach { appendCodePoint(this, it) } })
        }
        var filled: Boolean? = null
        var shape: EmphasisShape? = null
        for (w in words) when (val k = w.lowercase()) {
            "filled", "open" -> { if (filled != null) return null; filled = k == "filled" }
            else -> { if (shape != null) return null; shape = EmphasisShape.entries.firstOrNull { it.keyword == k } ?: return null }
        }
        return if (filled == null && shape == null) null else EmphasisStyle(filled ?: true, shape)
    }

    /**
     * The `text-emphasis` shorthand: a style, `none` or neither, and a colour or none, in either
     * order (3.4). A part it leaves out takes its initial value: no marks, or the text's colour.
     */
    private fun parseEmphasis(v: String): Pair<EmphasisStyle?, CssColor?>? {
        val style = ArrayList<String>()
        var none = false
        var color: CssColor? = null
        var sawColor = false
        for (w in words(v)) {
            val k = w.lowercase()
            when {
                k == "none" -> { if (none || style.isNotEmpty()) return null; none = true }
                k == "filled" || k == "open" || EmphasisShape.entries.any { it.keyword == k } || quotedText(w) != null -> {
                    if (none) return null
                    style += w
                }
                sawColor -> return null
                k == "currentcolor" -> sawColor = true
                else -> { color = inkOf(w) ?: return null; sawColor = true }
            }
        }
        if (!none && style.isEmpty() && !sawColor) return null
        return (if (style.isEmpty()) null else parseEmphasisStyle(style) ?: return null) to color
    }

    /** `text-emphasis-position`: `over` or `under`, with `right`, `left` or neither, which means `right` (3.3). */
    private fun parseEmphasisPosition(v: String): EmphasisPosition? {
        var over: Boolean? = null
        var right: Boolean? = null
        for (w in v.trim().lowercase().split(' ', '\t', '\n').filter { it.isNotEmpty() }) when (w) {
            "over", "under" -> { if (over != null) return null; over = w == "over" }
            "right", "left" -> { if (right != null) return null; right = w == "right" }
            else -> return null
        }
        return EmphasisPosition(over ?: return null, right ?: true)
    }

    /**
     * `text-underline-position`: `auto`, `from-font`, or `under` with or without one of `left` and
     * `right`, in either order, or null for anything else (CSS Text Decoration 3 and 4, #508).
     * `from-font` has no font metric here to read, so it places the line as `auto` does.
     */
    private fun parseUnderlinePosition(v: String): UnderlinePosition? {
        val words = v.trim().lowercase().split(' ', '\t', '\n').filter { it.isNotEmpty() }
        if (words.singleOrNull() in setOf("auto", "from-font")) return UnderlinePosition.AUTO
        var under = false
        var side: UnderlineSide? = null
        for (w in words) when (w) {
            "under" -> { if (under) return null; under = true }
            "left", "right" -> { if (side != null) return null; side = if (w == "left") UnderlineSide.LEFT else UnderlineSide.RIGHT }
            else -> return null
        }
        return if (under || side != null) UnderlinePosition(under, side) else null
    }

    /**
     * `text-transform`: a case, `full-width` (EPUB's `-epub-fullwidth`), both, or `none`, or null
     * for a value that holds another word (CSS Text 3, 2.1, #508). `full-size-kana` is read and
     * has no effect.
     */
    private fun parseTextTransform(v: String): Pair<TextTransform, Boolean>? {
        val words = v.trim().lowercase().split(' ', '\t', '\n').filter { it.isNotEmpty() }
        if (words.singleOrNull() == "none") return TextTransform.NONE to false
        var case: TextTransform? = null
        var wide = false
        var kana = false
        for (w in words) when (w) {
            "uppercase", "lowercase", "capitalize" -> {
                if (case != null) return null
                case = when (w) { "uppercase" -> TextTransform.UPPERCASE; "lowercase" -> TextTransform.LOWERCASE; else -> TextTransform.CAPITALIZE }
            }
            "full-width", "-epub-fullwidth" -> { if (wide) return null; wide = true }
            "full-size-kana" -> { if (kana) return null; kana = true }
            else -> return null
        }
        return if (words.isEmpty()) null else (case ?: TextTransform.NONE) to wide
    }

    private fun parseWhiteSpace(v: String): WhiteSpaceMode? = when (v.trim().lowercase()) {
        "normal" -> WhiteSpaceMode.NORMAL
        "pre" -> WhiteSpaceMode.PRE
        "nowrap" -> WhiteSpaceMode.NOWRAP
        "pre-wrap" -> WhiteSpaceMode.PRE_WRAP
        "pre-line" -> WhiteSpaceMode.PRE_LINE
        else -> null
    }

    private fun parseListType(v: String): ListType? = when (v.trim().lowercase()) {
        "disc" -> ListType.DISC
        "circle" -> ListType.CIRCLE
        "square" -> ListType.SQUARE
        "decimal", "decimal-leading-zero" -> ListType.DECIMAL
        "lower-roman" -> ListType.LOWER_ROMAN
        "upper-roman" -> ListType.UPPER_ROMAN
        "lower-alpha", "lower-latin" -> ListType.LOWER_ALPHA
        "upper-alpha", "upper-latin" -> ListType.UPPER_ALPHA
        "none" -> ListType.NONE
        else -> null
    }

    /** Mutable working style: inherited fields seeded from the parent, the rest initial. */
    private inner class Builder(val parent: ComputedStyle) {
        /** The custom properties of the element, resolved (#1180). */
        var custom: Map<String, String> = parent.customProperties
        var fontSizePt = parent.fontSizePt
        var bold = parent.bold
        var fontWeight = parent.fontWeight // inherited
        var synthesis = parent.synthesis // inherited
        var italic = parent.italic
        var fontFamily = parent.fontFamily
        var color = parent.color
        var colorAlpha = parent.colorAlpha
        var textAlign = parent.textAlign
        var textIndentPt = parent.textIndentPt
        /** The width percentages of this element by property, of which only `text-indent` inherits (#838). */
        val percents: MutableMap<String, Double> = parent.percents?.get("text-indent")?.let { mutableMapOf("text-indent" to it) } ?: mutableMapOf()
        var lineHeightPt = parent.lineHeightPt
        var lineHeightFactor = parent.lineHeightFactor
        var language = parent.language
        var whiteSpace = parent.whiteSpace
        var listType = parent.listType
        // Non-inherited → initial values.
        var ownUnderline = false
        var ownLineThrough = false
        var ownOverline = false
        var decorationColor: CssColor? = null
        var display = Display.INLINE
        var backgroundColor: CssColor? = null
        var backgroundCurrent = false // `background-color: currentcolor`
        var marginTop = 0.0; var marginRight = 0.0; var marginBottom = 0.0; var marginLeft = 0.0
        var paddingTop = 0.0; var paddingRight = 0.0; var paddingBottom = 0.0; var paddingLeft = 0.0
        var verticalAlign = CssVAlign.BASELINE
        var raisePt = 0.0 // not inherited
        var raiseShare: Double? = null // not inherited
        var captionBottom = parent.captionBottom // inherited
        /** The reader's alignment of body text, which only this element's own text takes, or null (#1212). */
        var readerAlign: TextAlign? = null
        // Border width defaults to `medium`; it only occupies space when its style is visible.
        var borderTopW = 2.25; var borderRightW = 2.25; var borderBottomW = 2.25; var borderLeftW = 2.25
        var borderTopStyle = BorderStyle.NONE; var borderRightStyle = BorderStyle.NONE
        var borderBottomStyle = BorderStyle.NONE; var borderLeftStyle = BorderStyle.NONE
        var borderTopColor: CssColor? = null; var borderRightColor: CssColor? = null
        var borderBottomColor: CssColor? = null; var borderLeftColor: CssColor? = null
        var widthPt: Double? = null; var heightPt: Double? = null; var maxWidthPt: Double? = null
        var borderBox = false // not inherited
        var breakBefore = false; var breakAfter = false; var breakInsideAvoid = false
        var marginLeftAuto = false; var marginRightAuto = false
        var marginTopAuto = false; var marginBottomAuto = false
        var fontFamilyNames = parent.fontFamilyNames
        var direction = parent.direction
        var hyphensAuto = parent.hyphensAuto
        var orphans = parent.orphans; var widows = parent.widows
        var position = CssPosition.STATIC // not inherited
        var leftPt: Double? = null; var topPt: Double? = null; var rightPt: Double? = null; var bottomPt: Double? = null
        var objectFit = ObjectFit.FILL // not inherited
        var sidesOnEachLine = false // not inherited
        var hidesBack = false // not inherited
        var keepsSpace = false // not inherited
        var flattens = false // not inherited
        var writingMode = parent.writingMode // inherited
        var textTransform = parent.textTransform // inherited
        var fullWidth = parent.fullWidth // inherited
        var letterSpacingPt = parent.letterSpacingPt // inherited
        var wordSpacingPt = parent.wordSpacingPt // inherited
        var tabSpaces = parent.tabSpaces // inherited
        var smoothImages = parent.smoothImages // inherited
        var tabLengthPt = parent.tabLengthPt // inherited
        var smallCaps = parent.smallCaps // inherited
        var minWidthPt: Double? = null; var minHeightPt: Double? = null; var maxHeightPt: Double? = null
        var borderCollapse = parent.borderCollapse // inherited
        var borderSpacingPt = parent.borderSpacingPt // inherited
        var cssFloat = CssFloat.NONE // not inherited
        var clear = CssClear.NONE // not inherited
        var tableLayoutFixed = false // not inherited
        var zIndex: Int? = null // not inherited
        var opacity = 1.0 // not inherited
        var visible = parent.visible // inherited
        var clipsOverflow = false // not inherited
        var radii: CornerRadii? = null // not inherited
        var shadows: List<BoxShadow> = emptyList() // not inherited
        // Not inherited. Each list has a value for each layer of bgImages, and repeats when it is shorter (CSS Backgrounds 3, 3.1).
        var bgImages: List<CssBackgroundImage?> = emptyList()
        var bgSizes = listOf(CssBackgroundSize())
        var bgXs = listOf(CssOffset.ZERO)
        var bgYs = listOf(CssOffset.ZERO)
        var bgRepeats = listOf(true to true)
        var transform: List<CssTransform>? = null // not inherited
        var translate: CssTransform? = null // not inherited
        var rotate: CssTransform? = null // not inherited
        var scale: CssTransform? = null // not inherited
        var transformOrigin = CssOffset.HALF to CssOffset.HALF // not inherited
        var transformOriginZ = 0.0 // not inherited
        var flex = FlexStyle() // not inherited
        var grid = GridStyle() // not inherited
        var columnCount: Int? = null // not inherited
        var columnWidth: Double? = null // not inherited
        var ruleWidth = 2.25 // medium; not inherited
        var ruleStyle = BorderStyle.NONE // not inherited
        var ruleColor: CssColor? = null // currentColor; not inherited
        var columnSpanAll = false // not inherited
        var quotes = parent.quotes // inherited
        var textAlignLast = parent.textAlignLast // inherited
        var overflowWrap = parent.overflowWrap // inherited
        var fieldLine = parent.fieldLine // inherited
        var wordBreak = parent.wordBreak // inherited
        var lineBreak = parent.lineBreak // inherited
        var textOrientation = parent.textOrientation // inherited
        var underlinePosition = parent.underlinePosition // inherited
        var emphasisStyle = parent.emphasisStyle // inherited
        var emphasisColor = parent.emphasisColor // inherited
        var emphasisPosition = parent.emphasisPosition // inherited
        var textCombineUpright = parent.textCombineUpright // inherited

        /**
         * This builder with every value of [s], those that do not inherit too, as `inherit` reads
         * them on any property (#579). A line [s] draws counts as its own.
         */
        fun takeAll(s: ComputedStyle): Builder = apply {
            percents.clear()
            s.percents?.let { percents.putAll(it) }
            display = s.display; backgroundColor = s.backgroundColor
            ownUnderline = s.underline != null; ownLineThrough = s.lineThrough != null; ownOverline = s.overline != null
            decorationColor = (s.underline ?: s.lineThrough ?: s.overline)?.let { CssColor(it.color, it.alpha) }
            marginTop = s.marginTopPt; marginRight = s.marginRightPt; marginBottom = s.marginBottomPt; marginLeft = s.marginLeftPt
            marginLeftAuto = s.marginLeftAuto; marginRightAuto = s.marginRightAuto
            marginTopAuto = s.marginTopAuto; marginBottomAuto = s.marginBottomAuto
            paddingTop = s.paddingTopPt; paddingRight = s.paddingRightPt; paddingBottom = s.paddingBottomPt; paddingLeft = s.paddingLeftPt
            verticalAlign = s.verticalAlign; raisePt = s.raisePt; raiseShare = null
            captionBottom = s.captionBottom
            orphans = s.orphans; widows = s.widows
            borderTopW = s.borderTop.width; borderTopStyle = s.borderTop.style; borderTopColor = s.borderTop.let { CssColor(it.color, it.alpha) }
            borderRightW = s.borderRight.width; borderRightStyle = s.borderRight.style; borderRightColor = s.borderRight.let { CssColor(it.color, it.alpha) }
            borderBottomW = s.borderBottom.width; borderBottomStyle = s.borderBottom.style; borderBottomColor = s.borderBottom.let { CssColor(it.color, it.alpha) }
            borderLeftW = s.borderLeft.width; borderLeftStyle = s.borderLeft.style; borderLeftColor = s.borderLeft.let { CssColor(it.color, it.alpha) }
            widthPt = s.widthPt; heightPt = s.heightPt; maxWidthPt = s.maxWidthPt
            minWidthPt = s.minWidthPt; minHeightPt = s.minHeightPt; maxHeightPt = s.maxHeightPt
            borderBox = s.borderBox != null
            s.borderBox?.let {
                widthPt = it.width; heightPt = it.height; maxWidthPt = it.maxWidth
                minWidthPt = it.minWidth; minHeightPt = it.minHeight; maxHeightPt = it.maxHeight
            }
            breakBefore = s.breakBefore; breakAfter = s.breakAfter; breakInsideAvoid = s.breakInsideAvoid
            position = s.position; leftPt = s.leftPt; topPt = s.topPt; rightPt = s.rightPt; bottomPt = s.bottomPt
            objectFit = s.objectFit; sidesOnEachLine = s.sidesOnEachLine; hidesBack = s.hidesBack; keepsSpace = s.keepsSpace; cssFloat = s.cssFloat; clear = s.clear; tableLayoutFixed = s.tableLayoutFixed
            zIndex = s.zIndex; opacity = s.opacity; clipsOverflow = s.clipsOverflow; radii = s.radii; shadows = s.shadows
            val layers = s.backgroundLayers
            bgImages = layers.map { it.image }
            if (layers.isNotEmpty()) {
                bgSizes = layers.map { it.size }; bgXs = layers.map { it.x }; bgYs = layers.map { it.y }
                bgRepeats = layers.map { it.repeatX to it.repeatY }
            }
            translate = s.placed.getOrNull(0); rotate = s.placed.getOrNull(1); scale = s.placed.getOrNull(2)
            transform = s.transform?.drop(s.placed.count { it != null })?.ifEmpty { null }; transformOrigin = s.transformOrigin; transformOriginZ = s.transformOriginZ; flex = s.flex; grid = s.grid
            columnCount = s.columns.count; columnWidth = s.columns.width; columnSpanAll = s.columns.spanAll
            s.columns.rule?.let { ruleWidth = it.width; ruleStyle = it.style; ruleColor = CssColor(it.color, it.alpha) }
        }

        fun build(): ComputedStyle {
            // CSS Flexible Box Layout 1, 4: an in-flow child of a flex container is a flex item. It is
            // blockified, and float does not apply to it (#33). A grid item is the same (CSS Grid 1, 6, #35).
            val flexItem = (parent.display == Display.FLEX || parent.display == Display.GRID) &&
                position != CssPosition.ABSOLUTE && position != CssPosition.FIXED
            if (flexItem) {
                cssFloat = CssFloat.NONE
                if (display == Display.INLINE || display == Display.INLINE_BLOCK) display = Display.BLOCK
            }
            // CSS 2.1, 9.7: float does not apply to an absolute box.
            if (position == CssPosition.ABSOLUTE || position == CssPosition.FIXED) cssFloat = CssFloat.NONE
            val outOfFlow = position == CssPosition.ABSOLUTE || position == CssPosition.FIXED || cssFloat != CssFloat.NONE
            // CSS Text Decoration 3, 2.1: lines reach in-flow descendants only, never the
            // contents of an inline block or of a floated or positioned box (#265).
            val inherits = display != Display.INLINE_BLOCK && !outOfFlow
            // CSS 2.1, 9.7: a floated or absolute inline box computes to a block, so it leaves its line (#1192).
            val fromLine = outOfFlow && (display == Display.INLINE || display == Display.INLINE_BLOCK)
            if (fromLine) display = Display.BLOCK
            readerAlign?.let {
                val end = if (direction == Direction.RTL) TextAlign.LEFT else TextAlign.RIGHT
                if (textAlign != TextAlign.CENTER && textAlign != TextAlign.END && textAlign != end) { textAlign = it; textAlignLast = null }
            }
            val lineHeight = lineHeightFactor?.let { it * fontSizePt } ?: lineHeightPt
            val raise = raiseShare?.let { it * (lineHeight ?: (fontSizePt * NORMAL_LINE_HEIGHT)) } ?: raisePt
            val ink = CssColor(color, colorAlpha)
            val line = decorationColor ?: ink
            val own = DecorationLine(line.color, fontSizePt, raised = verticalAlign != CssVAlign.BASELINE, alpha = line.alpha)
            fun edge(width: Double, own: CssColor?, style: BorderStyle) = (own ?: ink).let { Edge(width, it.color, style, it.alpha) }
            val underline = if (ownUnderline) own.copy(position = underlinePosition) else parent.underline.takeIf { inherits }
            val lineThrough = if (ownLineThrough) own else parent.lineThrough.takeIf { inherits }
            // An overline switches sides with a vertical underline that moves to the right (3.4).
            val overline = if (ownOverline) own.copy(position = underlinePosition) else parent.overline.takeIf { inherits }
            // A box that is cut or faded as one is flat, whatever it says (CSS Transforms 2, 5.1).
            val around = if (parent.keepsSpace && !parent.clipsOverflow && parent.opacity >= 1.0) parent.transformsAround + parent.transform.orEmpty() else emptyList()
            return ComputedStyle(
                display,
                fontSizePt, bold, italic, fontFamily, color, if (backgroundCurrent) ink.takeIf { it.alpha > 0.0 } else backgroundColor,
                textAlign, textIndentPt, lineHeight,
                marginTop, marginRight, marginBottom, marginLeft,
                paddingTop, paddingRight, paddingBottom, paddingLeft,
                if (fieldLine == null) whiteSpace else WhiteSpaceMode.NOWRAP, listType, verticalAlign, underline,
                edge(borderTopW, borderTopColor, borderTopStyle),
                edge(borderRightW, borderRightColor, borderRightStyle),
                edge(borderBottomW, borderBottomColor, borderBottomStyle),
                edge(borderLeftW, borderLeftColor, borderLeftStyle),
                widthPt, heightPt, maxWidthPt,
                breakBefore, breakAfter, breakInsideAvoid,
                marginLeftAuto, marginRightAuto,
                fontFamilyNames,
                direction,
                hyphensAuto,
                position, leftPt, topPt, rightPt, bottomPt, objectFit, sidesOnEachLine, hidesBack, writingMode,
                textTransform, letterSpacingPt, wordSpacingPt, smallCaps,
                minWidthPt, minHeightPt, maxHeightPt,
                borderCollapse, borderSpacingPt,
                cssFloat, clear, tableLayoutFixed, lineThrough, zIndex,
                opacity, visible, clipsOverflow, radii, shadows,
                bgImages.mapIndexedNotNull { i, image ->
                    image?.let {
                        val (repeatX, repeatY) = bgRepeats[i % bgRepeats.size]
                        CssBackgroundLayer(it, bgSizes[i % bgSizes.size], bgXs[i % bgXs.size], bgYs[i % bgYs.size], repeatX, repeatY)
                    }
                },
                // The properties of their own come first (CSS Transforms 2, 9).
                (listOfNotNull(translate, rotate, scale) + transform.orEmpty()).ifEmpty { if (hidesBack && around.isNotEmpty()) emptyList() else null }, transformOrigin,
                flex, grid,
                Columns(
                    count = columnCount, width = columnWidth,
                    rule = edge(ruleWidth, ruleColor, ruleStyle).takeIf { it.visible && ruleWidth > 0.0 },
                    spanAll = columnSpanAll,
                ),
                quotes = quotes,
                placed = if (translate == null && rotate == null && scale == null) emptyList() else listOf(translate, rotate, scale),
                textAlignLast = textAlignLast,
                overflowWrap = overflowWrap,
                fieldLine = fieldLine,
                wordBreak = wordBreak,
                fullWidth = fullWidth,
                lineBreak = lineBreak,
                textOrientation = textOrientation,
                underlinePosition = underlinePosition,
                overline = overline,
                emphasisStyle = emphasisStyle,
                emphasisColor = emphasisColor,
                emphasisPosition = emphasisPosition,
                textCombineUpright = textCombineUpright,
                tabSpaces = tabSpaces,
                smoothImages = smoothImages,
                percents = percents.takeIf { it.isNotEmpty() }?.toMap(),
                fontWeight = fontWeight,
                synthesis = synthesis,
                tabLengthPt = tabLengthPt,
                lineHeightFactor = lineHeightFactor,
                language = language,
                customProperties = custom,
                flow = principalMode,
                keepsSpace = keepsSpace && !flattens,
                transformsAround = around,
                transformOriginZ = transformOriginZ,
                borderBox = if (borderBox) BorderBoxSizes(widthPt, minWidthPt, maxWidthPt, heightPt, minHeightPt, maxHeightPt) else null,
                colorAlpha = colorAlpha,
                marginTopAuto = marginTopAuto,
                marginBottomAuto = marginBottomAuto,
                fromLine = fromLine,
                raisePt = raise,
                captionBottom = captionBottom,
                orphans = orphans,
                widows = widows,
            ).withContentSizes()
        }
    }

    /**
     * A `font[size]` value as a `font-size` (HTML, 15.3.4): 1 to 7, or a step from 3 with a sign,
     * each to the keyword of its size; anything else gives nothing.
     */
    private fun fontSizeHint(v: String): String? {
        val t = v.trim()
        val n = t.toIntOrNull() ?: return null
        val size = (if (t.startsWith("+") || t.startsWith("-")) 3 + n else n).coerceIn(1, 7)
        return FONT_SIZES[size - 1]
    }

    companion object {
        /** CSS pixels are 96 to the inch, and points 72. */
        const val PT_PER_PX = 0.75

        /** What `dir="auto"` skips when it looks for the first strong character (HTML, 3.2.6.4). */
        val ABSOLUTE_UNITS = setOf("px", "pt", "pc", "in", "cm", "mm", "q")
        val AUTO_SKIPPED = setOf("bdi", "script", "style", "textarea")
        val VALID_DIRS = setOf("ltr", "rtl", "auto")

        val LIST_TAGS = setOf("ol", "ul", "li", "dir", "menu")
        val VALIGN_TAGS = setOf("thead", "tbody", "tfoot", "tr", "td", "th")
        val PICTURE_DIMENSION = Regex("^\\s*\\+?([0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)\\s*(%?)")

        /** The elements whose `bgcolor` is their background colour (HTML, 15.3.8 and 15.3.1). */
        val BGCOLOR_TAGS = setOf("body", "table", "thead", "tbody", "tfoot", "tr", "td", "th")

        /** The table elements whose `width` and `height` are their sizes (HTML, 15.3.8). */
        val SIZED_TABLE_TAGS = setOf("table", "td", "th", "col")

        /** The sizes of `font[size]` 1 to 7 (HTML, 15.3.4). */
        val FONT_SIZES = listOf("x-small", "small", "medium", "large", "x-large", "xx-large", "xxx-large")

        /** The properties that size a box. */
        val SIZES = listOf("", "min-", "max-").flatMap { at -> listOf("width", "height", "inline-size", "block-size").map { at + it } }.toSet()

        /** The properties an SVG reads from a style sheet, as `SvgStyles` in kitepdf-svg lists them. */
        val SVG_PROPERTIES = setOf(
            "color", "fill", "stroke", "stroke-width", "opacity", "fill-opacity", "stroke-opacity",
            "fill-rule", "display", "visibility", "transform", "clip-path", "font-size", "font-family",
            "font-weight", "font-style", "text-anchor", "stroke-dasharray", "stroke-dashoffset",
            "stroke-linecap", "stroke-linejoin", "stroke-miterlimit", "stop-color", "stop-opacity",
            "mask", "mask-type", "filter", "flood-color", "flood-opacity", "lighting-color",
            "color-interpolation-filters", "mix-blend-mode", "isolation", "image-rendering", "pointer-events",
            "marker", "marker-start", "marker-mid", "marker-end", "clip-rule", "overflow", "vector-effect", "paint-order",
            "transform-origin", "transform-box", "translate", "rotate", "scale",
            "letter-spacing", "word-spacing", "dominant-baseline", "alignment-baseline", "baseline-shift",
            "text-decoration", "text-decoration-line", "white-space", "direction", "unicode-bidi",
            // What moves an element (#1378).
            "animation", "animation-name", "animation-duration", "animation-timing-function", "animation-delay",
            "animation-iteration-count", "animation-direction", "animation-fill-mode", "animation-play-state",
            "-webkit-animation", "-webkit-animation-name", "-webkit-animation-duration", "-webkit-animation-timing-function",
            "-webkit-animation-delay", "-webkit-animation-iteration-count", "-webkit-animation-direction",
            "-webkit-animation-fill-mode", "-webkit-animation-play-state",
            "offset", "offset-path", "offset-distance", "offset-rotate",
        )

        /**
         * The inherited ones among them that an `svg` takes from the HTML around it: `color`, which gives
         * `currentColor`, and those that no element of HTML reads. The font and the visibility of the text
         * around it are not handed on.
         */
        val INHERITED_BY_SVG = setOf(
            "color", "fill", "stroke", "stroke-width", "fill-opacity", "stroke-opacity", "fill-rule", "clip-rule", "text-anchor",
            "stroke-dasharray", "stroke-dashoffset", "stroke-linecap", "stroke-linejoin", "stroke-miterlimit",
            "color-interpolation-filters", "image-rendering", "marker-start", "marker-mid", "marker-end", "paint-order",
            "letter-spacing", "word-spacing", "dominant-baseline", "white-space", "direction",
        )

        /** Those of them that take a length, which is inherited as computed. */
        val SVG_LENGTHS = setOf("stroke-width", "stroke-dasharray", "stroke-dashoffset", "letter-spacing", "word-spacing")

        /** A number with a unit that a font gives: what stands before it, the number and the unit. */
        val FONT_LENGTH = Regex("(^|[\\s,(+*/-])((?:\\d+\\.?\\d*|\\.\\d+)(?:e[-+]?\\d+)?)(rem|em|ex|ch)(?![\\w-])", RegexOption.IGNORE_CASE)

        /** What `marker` sets (SVG 2, 13.7.1). */
        val MARKER_LONGHANDS = listOf("marker-start", "marker-mid", "marker-end")

        /** The font of a page that names none, which its SVGs share. */
        private val PAGE_FONT = mapOf("font-family" to "serif")

        /** What an SVG inherits of the font besides its size. */
        val FONT_FACE = setOf("font-family", "font-weight", "font-style")

        /** The functions of a `transform` attribute, each with how many numbers it can have. */
        private val SVG_FUNCTIONS = mapOf(
            "translate" to setOf(1, 2), "scale" to setOf(1, 2), "rotate" to setOf(1, 3), "skewX" to setOf(1), "skewY" to setOf(1), "matrix" to setOf(6),
        )
        /** The name and some white space before its parenthesis. */
        private const val LONGEST_FUNCTION = 64
        private val SVG_NUMBER = Regex("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")

        const val VISIBLE = "visible"
        val OVERFLOWS = setOf(VISIBLE, "hidden", "clip", "scroll", "auto", "overlay", "inherit", "initial", "unset")

        /** What the layout applies to the outermost `svg` as a box, so the SVG must not apply it again. */
        val BOX_PROPERTIES = setOf("display", "visibility", "opacity", "transform", "translate", "rotate", "scale")

        private val QUOTE_KEYWORDS = linkedMapOf(
            "open-quote" to ContentPart.OpenQuote, "close-quote" to ContentPart.CloseQuote,
            "no-open-quote" to ContentPart.NoOpenQuote, "no-close-quote" to ContentPart.NoCloseQuote,
        )
        /** The images of CSS Images 3 and 4 that a valid `background` may hold and this engine does not paint. */
        val UNPAINTED_IMAGES = listOf("radial-gradient(", "conic-gradient(", "repeating-", "image-set(", "cross-fade(")
        /** The attachments and boxes of a `background` layer, which are read and change nothing here. */
        val BACKGROUND_WORDS = setOf("scroll", "fixed", "local", "border-box", "padding-box", "content-box")
        val WRITING_MODE_NAMES = setOf("writing-mode", "-webkit-writing-mode", "-epub-writing-mode")
        val POSITION_WORDS = setOf("left", "right", "top", "bottom", "center")
        const val INLINE_SPEC = 0xFFFFFF
        val WHITESPACE = Regex("[ \\t\\n\\u000B\\u000C\\r]+")

        /** What starts the name of a property that applies to `::first-line` (CSS 2.1, 5.12.1), and what else does to `::first-letter` (5.12.2). */
        val FIRST_LINE_PROPERTIES = listOf(
            "font", "color", "background", "word-spacing", "letter-spacing", "text-decoration", "text-transform", "text-emphasis",
            "text-underline", "line-height", "vertical-align", "opacity",
        )
        val FIRST_LETTER_PROPERTIES = listOf("float", "margin", "padding", "border", "-webkit-border")

        /** The properties that inherit, without a prefix, which `unset` inherits (#579). */
        val INHERITED = setOf(
            "color", "font-family", "font-size", "font-style", "font-weight", "font-variant", "font-variant-caps",
            "font-synthesis", "font-synthesis-weight", "font-synthesis-style", "font-synthesis-small-caps",
            "text-align", "text-align-last", "text-indent", "line-height", "white-space", "overflow-wrap", "word-wrap",
            "word-break", "line-break", "text-transform", "letter-spacing", "word-spacing", "hyphens", "direction",
            "tab-size", "writing-mode", "text-orientation", "text-combine-upright", "text-combine-horizontal", "text-combine",
            "text-underline-position", "text-emphasis", "text-emphasis-style", "text-emphasis-color", "text-emphasis-position",
            "quotes", "visibility", "orphans", "widows", "caption-side", "list-style-type", "list-style", "border-collapse", "border-spacing",
        )

        /** The multi-column properties, read with or without the `-webkit-` prefix (#34). */
        val COLUMN_PROPERTIES = setOf(
            "column-count", "column-width", "columns", "column-rule", "column-rule-width", "column-rule-style",
            "column-rule-color", "column-span",
        )
    }
}

/** A resolved `::before`/`::after`: its computed style plus the text to inject. */
internal class PseudoContent(
    val style: ComputedStyle,
    val text: String,
    /** Its style on the first line of the block, when that line has a style of its own. */
    val firstLineStyle: ComputedStyle? = null,
)

/** The declarations of a `::first-line` or a `::first-letter`, in cascade order. */
internal class FragmentRules(val declared: List<Pair<String, String>>)
