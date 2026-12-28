package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.epub.HtmlParser
import io.github.yuroyami.kitepdf.epub.TARGET_STATE
import io.github.yuroyami.kitepdf.epub.indicatedElement
import io.github.yuroyami.kitepdf.epub.resolveSwitches
import io.github.yuroyami.kitepdf.epub.css.FormStates
import io.github.yuroyami.kitepdf.epub.css.Selector
import io.github.yuroyami.kitepdf.epub.css.SelectorTree
import io.github.yuroyami.kitepdf.epub.css.TreeMemo
import io.github.yuroyami.kitepdf.epub.css.asciiLower
import io.github.yuroyami.kitepdf.epub.css.walkUnder

/**
 * The live tree a chapter's scripts read and change (#41): a copy of the chapter's parse that
 * belongs to the scripts alone, so a layout on another thread never sees it change. Each node
 * has a number, which is how the script side names it, and [snapshot] hands the layout a copy
 * of the tree as it stands.
 *
 * An attribute map is never changed in place, only replaced, so a snapshot may share it.
 *
 * The tree has the comments of [commented], the chapter parsed again with them, which the layout's
 * tree drops, and a snapshot drops them again, so a layout never sees one (#544). [markup] is the
 * chapter's text: [commented] is parsed from it when not given, and the tree takes from it the
 * document type, processing instructions and CDATA sections that the layout's parser skips (#546).
 *
 * Each element's attributes are a list of [Attribute], with the namespace, prefix and local name
 * that the document's parser gives each, from the names [commented] keeps as written, and its map
 * is what the layout reads, keyed as the layout's parser keys it: by the local name of what the
 * markup writes, lowercased (#545).
 */
internal class ScriptDom(
    source: KiteXmlNode.Element,
    private val html: Boolean = false,
    commented: KiteXmlNode.Element? = null,
    markup: String? = null,
    /** The address of the document, under which `url()` can name an element of its own. */
    private val address: String? = null,
) {

    private val ids = HashMap<KiteXmlNode, Int>()
    // By number. A number is never given twice, so one the script forgot names nothing (#885).
    private val nodes = HashMap<Int, KiteXmlNode>()
    private var nextId = 0

    /** The element each text node and comment sits in: neither keeps a parent of its own. */
    private val leafParents = HashMap<KiteXmlNode, KiteXmlNode.Element>()

    /** Elements made by a script and not yet in the tree, and every fragment, by number. */
    private val fragments = HashSet<KiteXmlNode.Element>()

    /** The names that elements had so far as properties of the window, at most [MAX_NAMES], and of the document, and those of them that the script side has not taken (#1263). */
    private val windowNames = HashSet<String>()
    private val documentNames = HashSet<String>()
    private val newWindowNames = ArrayList<String>()
    private val newDocumentNames = ArrayList<String>()

    fun takeWindowNames(): List<String> = newWindowNames.toList().also { newWindowNames.clear() }
    fun takeDocumentNames(): List<String> = newDocumentNames.toList().also { newDocumentNames.clear() }

    private fun noteNames(el: KiteXmlNode.Element) {
        if (el.attrs["id"] == null && el.attrs["name"] == null) return
        for (name in windowNamesOf(el)) if (windowNames.size < MAX_NAMES && windowNames.add(name)) newWindowNames.add(name)
        for (name in documentNamesOf(el)) if (documentNames.size < MAX_NAMES && documentNames.add(name)) newDocumentNames.add(name)
    }

    /** The names of [el] as a property of the document: its `name` as one of [DOCUMENT_NAMED], and the `id` of an `object` or of an `img` with a name (HTML, 3.1.7). */
    fun documentNamesOf(el: KiteXmlNode.Element): List<String> {
        val html = nameOf(el).takeIf { it.namespace == XHTML_NS }?.localName
        if (html !in DOCUMENT_NAMED) return emptyList()
        val name = attr(el, "name")?.ifEmpty { null }
        val id = attr(el, "id")?.ifEmpty { null }?.takeIf { html == "object" || html == "img" && name != null }
        return listOfNotNull(name, id)
    }

    /** The names of [el] as a property of the window: its `id`, and its `name` as one of [WINDOW_NAMED] or a frame (HTML, 7.2.2.3). */
    fun windowNamesOf(el: KiteXmlNode.Element): List<String> {
        val html = nameOf(el).takeIf { it.namespace == XHTML_NS }?.localName
        val name = attr(el, "name")?.takeIf { it.isNotEmpty() && (html == "iframe" || html in WINDOW_NAMED) }
        return listOfNotNull(name, attr(el, "id")?.ifEmpty { null })
    }

    /** The fragment that holds what is in each `template` element, which has no children (HTML, 4.12.3; #1275), and the template of each. */
    private val contents = HashMap<KiteXmlNode.Element, KiteXmlNode.Element>()
    private val contentHosts = HashMap<KiteXmlNode.Element, KiteXmlNode.Element>()

    /** Where the last look among the children of an element found a child, so that a walk goes on from there (#1253). */
    private val lastIndex = HashMap<KiteXmlNode.Element, Int>()

    /** The mutation observers, live ranges and node iterators of the scripts, which each change of the tree goes through (#1262). */
    val changes = TreeChanges(this)

    /** The documents a script made, each a tree of its own. */
    private val documents = HashSet<KiteXmlNode.Element>()

    /** The text nodes that are CDATA sections, which the DOM numbers 4 and the layout reads as text (#543). */
    private val cdataSections = HashSet<KiteXmlNode.Text>()

    /** The comment nodes that stand for a processing instruction, each with its target, which the layout drops as it drops a comment. */
    private val instructions = HashMap<KiteXmlNode.Comment, String>()

    /** The comment nodes that stand for a document type, which the layout drops as it drops a comment. */
    private val doctypes = HashMap<KiteXmlNode.Comment, XmlReader.Doctype>()

    /** The XML declaration of each document that a script parsed, which serializing the document writes first, as browsers do. */
    private val declarations = HashMap<KiteXmlNode.Element, String>()

    /** The HTML documents in quirks mode, which their document type, or its lack, set when they were parsed (HTML, 13.2.6.4.1). */
    private val quirksDocuments = HashSet<KiteXmlNode.Element>()

    /**
     * The namespace, prefix and local name of an element (DOM Standard, 4.9), which its tag does
     * not keep: the parser lowercases a name and drops its prefix (#541).
     */
    class Name(val namespace: String?, val prefix: String?, val localName: String)

    private val names = HashMap<KiteXmlNode.Element, Name>()

    /**
     * An attribute as the DOM has it (DOM Standard, 4.9.2): its [namespace], [prefix] and [localName],
     * with the case its markup or a script gave them, which the layout's map does not keep (#545).
     */
    class Attribute(val namespace: String?, val prefix: String?, val localName: String, val value: String) {
        val qualifiedName: String get() = if (prefix == null) localName else "$prefix:$localName"
    }

    /** The attributes of each element, in order, each list replaced and never changed. */
    private val attributeLists = HashMap<KiteXmlNode.Element, List<Attribute>>()

    /** The attributes of the elements of a parse as the markup writes them, until [nameTree] names them. */
    private val written = HashMap<KiteXmlNode.Element, Map<String, String>>()

    /** Each element of the layout's tree, to its element here. */
    var fromLayout: Map<KiteXmlNode.Element, KiteXmlNode.Element> = emptyMap()
        private set

    /** Each element here, to its element in the layout's tree. */
    var toLayout: Map<KiteXmlNode.Element, KiteXmlNode.Element> = emptyMap()
        private set

    /** The parser's `#root` element, which holds `<html>`: what a script calls the document. */
    val root: KiteXmlNode.Element

    /**
     * True once a script changed the tree since the last [snapshot]. The host sets it when the
     * layout shows another tree than this one, so the next snapshot replaces it (#498).
     */
    var dirty: Boolean = false

    /**
     * How many changes a script made to the tree, its attributes and its text, and to the states of its
     * form controls: what follows from any of them is worked out again once this moved.
     */
    var version: Int = 0
        private set

    /**
     * [version] without the states of the form controls: a live collection of the script side reads its nodes
     * again once this moved (#542), and a loop that checks each box of a form does not find them all each time.
     */
    var treeVersion: Int = 0
        private set

    /** How many changes could be to a style sheet: any but one to an attribute of an element that is no `style` and no `link`. */
    private var sheetVersion: Int = 0

    /** The style sheets of the tree the layout has, and what [sheetsChanged] answered at a [sheetVersion]. */
    private var laidSheets: List<Any> = emptyList()
    private var sheetsAnswer: Pair<Int, Boolean> = 0 to false

    private fun changed(sheets: Boolean = true) {
        stateChanged()
        treeVersion++
        if (sheets) sheetVersion++
    }

    /** Whether a script changed a style sheet since the last [snapshot], so that the rules of the layout are not those of the tree (#1249). */
    fun sheetsChanged(): Boolean {
        if (sheetsAnswer.first != sheetVersion) sheetsAnswer = sheetVersion to (sheets() != laidSheets)
        return sheetsAnswer.second
    }

    /** The `style` and `link` elements of the tree, each as its attributes and its text. */
    private fun sheets(): List<Any> {
        val out = ArrayList<Any>()
        walk(root) { n -> if (n is KiteXmlNode.Element && isSheet(n)) { out += n.attrs; for (c in n.children) if (c is KiteXmlNode.Text) out += c.text } }
        return out
    }

    private fun isSheet(el: KiteXmlNode.Element): Boolean = el.tag == "style" || el.tag == "link"

    /** Notes that the layout has the style sheets of the tree as it is. */
    private fun sheetsLaid() {
        laidSheets = sheets()
        sheetsAnswer = sheetVersion to false
    }

    private fun stateChanged() {
        dirty = true
        version++
    }

    /** What reads the live tree between two snapshots, and hears of each change to it (#1377). */
    interface Listener {
        /** The attribute [name] of [el] was set or removed. */
        fun attributeChanged(el: KiteXmlNode.Element, name: String)

        /** [child] came into [parent] or left it. */
        fun childChanged(parent: KiteXmlNode.Element, child: KiteXmlNode.Element)

        /** The text directly in [parent] changed. */
        fun textChanged(parent: KiteXmlNode.Element)
    }

    var listener: Listener? = null

    /** Called after a script set or removed an attribute in no namespace, with its local name (#501). */
    var attributeSet: ((KiteXmlNode.Element, String) -> Unit)? = null

    /**
     * What a canvas element shows, as an `<svg>` that a snapshot puts inside it in place of its
     * fallback content, or null for any other element (#501).
     */
    var canvasContent: ((KiteXmlNode.Element) -> KiteXmlNode.Element?)? = null

    init {
        val from = HashMap<KiteXmlNode.Element, KiteXmlNode.Element>()
        val to = HashMap<KiteXmlNode.Element, KiteXmlNode.Element>()
        val parsed = commented ?: markup?.let { HtmlParser.parse(it, keepComments = true, keepNames = true, html = html).also(::resolveSwitches) }
        root = copy(source, null, from, to, link = true, commented = parsed)
        fromLayout = from
        toLayout = to
        if (markup != null) readPrologue(markup)
        for (c in root.children) if (c is KiteXmlNode.Element) nameTree(c, root, emptyMap(), relayout = false)
        fillTemplates(listOf(root))
        written.clear()
        sheetsLaid()
    }

    /**
     * Adds to the tree what the layout's parser skips (#546). A browser keeps no white space
     * beside the root element. An HTML chapter gets its document type, and with it its mode. An
     * XHTML chapter that is well-formed gets its XML declaration, document type, processing
     * instructions and CDATA sections, from the XML parser's tree where the two trees agree.
     */
    private fun readPrologue(markup: String) {
        for (c in root.children.filter { it is KiteXmlNode.Text && it.text.isBlank() }) {
            root.children.remove(c)
            leafParents.remove(c)
        }
        if (html) {
            val found = HtmlDoctype.read(markup)
            if (found.quirks) quirksDocuments += root
            found.doctype?.let { insertDoctype(root.children, it, found.commentsBefore) }
            for (c in root.children) if (c !is KiteXmlNode.Element) leafParents[c] = root
            return
        }
        val parsed = XmlReader.document(markup)
        if (parsed.error != null) return
        parsed.declaration?.let { declarations[root] = it }
        val pending = ArrayDeque<Pair<KiteXmlNode.Element, List<KiteXmlNode>>>()
        pending.addLast(root to parsed.nodes)
        while (pending.isNotEmpty()) {
            val (live, xml) = pending.removeLast()
            val liveElements = live.children.filterIsInstance<KiteXmlNode.Element>()
            val xmlElements = xml.filterIsInstance<KiteXmlNode.Element>()
            if (liveElements.size != xmlElements.size) continue
            if (liveElements.indices.any { !liveElements[it].tag.equals(parsed.names[xmlElements[it]]?.localName, ignoreCase = true) }) continue
            mergeLeaves(live, xml, parsed)
            for (k in liveElements.indices) pending.addLast(liveElements[k] to xmlElements[k].children)
        }
    }

    /** Puts a node for [doctype] into [children] after its first [commentsBefore] comments, before any element. */
    private fun insertDoctype(children: MutableList<KiteXmlNode>, doctype: XmlReader.Doctype, commentsBefore: Int) {
        val node = KiteXmlNode.Comment("")
        doctypes[node] = doctype
        var at = 0
        var comments = 0
        while (at < children.size && comments < commentsBefore && children[at] is KiteXmlNode.Comment) {
            at++
            comments++
        }
        children.add(at, node)
    }

    /**
     * Swaps each run of [live]'s texts and comments between two elements for the run of [xml] there,
     * when the two hold the same text and comments: the XML run splits that text at its CDATA
     * sections and processing instructions, and has the document type.
     */
    private fun mergeLeaves(live: KiteXmlNode.Element, xml: List<KiteXmlNode>, parsed: XmlReader.Result) {
        fun runs(nodes: List<KiteXmlNode>): List<List<KiteXmlNode>> {
            val out = arrayListOf(ArrayList<KiteXmlNode>())
            for (n in nodes) if (n is KiteXmlNode.Element) out.add(ArrayList()) else out.last().add(n)
            return out
        }
        fun plainComment(n: KiteXmlNode) = n is KiteXmlNode.Comment && n !in parsed.instructions && n !in parsed.doctypes
        val liveRuns = runs(live.children)
        val xmlRuns = runs(xml)
        val children = ArrayList<KiteXmlNode>()
        var element = 0
        val liveElements = live.children.filterIsInstance<KiteXmlNode.Element>()
        var changed = false
        for (r in liveRuns.indices) {
            val mine = liveRuns[r]
            val theirs = xmlRuns[r]
            val special = theirs.any { it in parsed.cdata || it in parsed.instructions || it in parsed.doctypes }
            val same = special &&
                mine.filterIsInstance<KiteXmlNode.Text>().joinToString("") { it.text } == theirs.filterIsInstance<KiteXmlNode.Text>().joinToString("") { it.text } &&
                mine.filterIsInstance<KiteXmlNode.Comment>().map { it.text } == theirs.filter(::plainComment).map { (it as KiteXmlNode.Comment).text }
            if (same) {
                changed = true
                for (n in mine) leafParents.remove(n)
                for (n in theirs) children += when (n) {
                    is KiteXmlNode.Text -> KiteXmlNode.Text(n.text).also { if (n in parsed.cdata) cdataSections += it }
                    else -> KiteXmlNode.Comment((n as KiteXmlNode.Comment).text).also { c ->
                        parsed.instructions[n]?.let { instructions[c] = it }
                        parsed.doctypes[n]?.let { doctypes[c] = it }
                    }
                }
            } else {
                children += mine
            }
            if (r < liveElements.size) children += liveElements[element++]
        }
        if (!changed) return
        live.children.clear()
        live.children += children
        for (c in children) if (c !is KiteXmlNode.Element) leafParents[c] = live
    }

    /** Whether [doc] is an HTML document in quirks mode, whose `compatMode` is `BackCompat`. */
    fun quirks(doc: KiteXmlNode.Element): Boolean = doc in quirksDocuments

    /** The name of [el]: the one it was made with, or else the one its place in the tree gives it. */
    fun nameOf(el: KiteXmlNode.Element): Name = names.getOrPut(el) { parsedName(el, el.parent) }

    /**
     * Names [el] and the elements under it, and their attributes as [written] has them, as the parser
     * names them, with [parent] above it and the namespace prefixes of [scope] declared. Each element
     * whose attributes are named takes the layout's map of them too when [relayout].
     */
    private fun nameTree(
        el: KiteXmlNode.Element,
        parent: KiteXmlNode.Element?,
        scope: Map<String, String>,
        relayout: Boolean,
        html: Boolean = this.html,
    ) {
        // Parents before children, by a loop and a stack of its own, so a script's depth costs no call stack (#955).
        val stack = ArrayList<Triple<KiteXmlNode.Element, KiteXmlNode.Element?, Map<String, String>>>()
        stack.add(Triple(el, parent, scope))
        while (stack.isNotEmpty()) {
            val (e, above, outer) = stack.removeAt(stack.lastIndex)
            val raw = written.remove(e)
            var inScope = outer
            // An XML parser names an element by the declarations of its own attributes, and HTML's names
            // the attributes of an SVG or a MathML element by the element's namespace.
            if (raw != null && !html) {
                inScope = declared(raw, outer)
                attributeLists[e] = xmlAttributes(raw, inScope)
            }
            val name = parsedName(e, above, html)
            names[e] = name
            if (raw != null && html) attributeLists[e] = htmlAttributes(raw, name.namespace)
            if (raw != null && relayout) e.attrs = layoutAttributes(attributes(e), e.attrs)
            noteNames(e)
            for (i in e.children.indices.reversed()) {
                val c = e.children[i]
                if (c is KiteXmlNode.Element) stack.add(Triple(c, e, inScope))
            }
        }
    }

    /** [scope] with the prefixes that the `xmlns:` attributes of [raw] declare, and without those they undeclare. */
    private fun declared(raw: Map<String, String>, scope: Map<String, String>): Map<String, String> {
        if (raw.keys.none { it.startsWith("xmlns:") }) return scope
        val out = HashMap(scope)
        for ((name, value) in raw) if (isDeclaration(name)) {
            if (value.isEmpty()) out.remove(name.substring(6)) else out[name.substring(6)] = value
        }
        return out
    }

    /** The prefixes in scope at [context], as its `xmlns:` attributes and those of the elements above it declare them. */
    private fun scopeAt(context: KiteXmlNode.Element?): Map<String, String> {
        val chain = generateSequence(context) { it.parent }.takeWhile { !it.tag.startsWith('#') }.toList().asReversed()
        val out = HashMap<String, String>()
        for (e in chain) for (a in attributes(e)) if (a.namespace == XMLNS_NS && a.prefix == "xmlns") {
            if (a.value.isEmpty()) out.remove(a.localName) else out[a.localName] = a.value
        }
        return out
    }

    /**
     * The attributes of an element of an XML document whose markup writes [raw], with the prefixes of
     * [scope], as Namespaces in XML names them: its declarations first, in the namespace of `xmlns`,
     * as the parser hands them over apart, then the others in order, a prefixed one in the namespace
     * its prefix is declared for. A name a namespace-aware parser would refuse, of a prefix that is
     * not declared or of two colons, is salvaged as the whole local name of an attribute in no
     * namespace, and of two with one namespace and local name the first is kept.
     */
    private fun xmlAttributes(raw: Map<String, String>, scope: Map<String, String>): List<Attribute> {
        val out = ArrayList<Attribute>(raw.size)
        for ((name, value) in raw) when {
            name == "xmlns" -> out += Attribute(XMLNS_NS, null, name, value)
            isDeclaration(name) -> out += Attribute(XMLNS_NS, "xmlns", name.substring(6), value)
        }
        for ((name, value) in raw) {
            if (name == "xmlns" || isDeclaration(name)) continue
            val colon = name.indexOf(':')
            val prefix = name.takeIf { colon > 0 && colon < name.length - 1 && name.indexOf(':', colon + 1) < 0 }?.substring(0, colon)
            val namespace = if (prefix == "xml") XML_NS else prefix?.let(scope::get)
            val attribute = if (namespace == null) Attribute(null, null, name, value) else Attribute(namespace, prefix, name.substring(colon + 1), value)
            if (out.none { it.namespace == attribute.namespace && it.localName == attribute.localName }) out += attribute
        }
        return out
    }

    /**
     * The attributes of an element in [namespace] of an HTML document whose markup writes [raw], as
     * HTML's parser names them (13.2.5.33 and 13.2.6.3): lowercased, the first of two with one name
     * kept, and on an SVG or a MathML element with the case of SVG's and MathML's own names and the
     * namespaces of the `xlink:`, `xml:` and `xmlns` attributes.
     */
    private fun htmlAttributes(raw: Map<String, String>, namespace: String?): List<Attribute> {
        val out = ArrayList<Attribute>(raw.size)
        val seen = HashSet<String>()
        for ((written, value) in raw) {
            val name = asciiLower(written)
            if (!seen.add(name)) continue
            out += when (namespace) {
                SVG_NS -> foreignAttribute(SVG_ATTRIBUTE_CASE[name] ?: name, value)
                MATHML_NS -> foreignAttribute(if (name == "definitionurl") "definitionURL" else name, value)
                else -> Attribute(null, null, name, value)
            }
        }
        return out
    }

    /** An attribute [name] of an SVG or a MathML element of an HTML document, adjusted as HTML's parser adjusts a foreign attribute. */
    private fun foreignAttribute(name: String, value: String): Attribute = when (name) {
        "xlink:actuate", "xlink:arcrole", "xlink:href", "xlink:role", "xlink:show", "xlink:title", "xlink:type" ->
            Attribute(XLINK_NS, "xlink", name.substring(6), value)
        "xml:lang", "xml:space" -> Attribute(XML_NS, "xml", name.substring(4), value)
        "xmlns" -> Attribute(XMLNS_NS, null, name, value)
        "xmlns:xlink" -> Attribute(XMLNS_NS, "xmlns", "xlink", value)
        else -> Attribute(null, null, name, value)
    }

    /** Whether [name] declares a namespace prefix, as `xmlns:p` does. */
    private fun isDeclaration(name: String): Boolean = name.length > 6 && name.startsWith("xmlns:") && name.indexOf(':', 6) < 0

    /**
     * The attributes of [el], in order. An element no parse or script named them for has those of its
     * layout map, `xmlns` in its namespace and the others in none.
     */
    fun attributes(el: KiteXmlNode.Element): List<Attribute> = attributeLists.getOrPut(el) {
        el.attrs.filterKeys { !it.startsWith(FormStates.STATE) }
            .map { (name, value) -> if (name == "xmlns") Attribute(XMLNS_NS, null, name, value) else Attribute(null, null, name, value) }
    }

    /** The form control state [key] of [el] that a script set, or null while it follows the control's attributes (#552). */
    fun state(el: KiteXmlNode.Element, key: String): String? = el.attrs[FormStates.STATE + key]

    /**
     * Sets the form control state [key] of [el], or forgets it for null. The state sits in the layout's
     * map, where the page and the selectors read it, and stays out of the DOM's attributes (#552).
     */
    fun setState(el: KiteXmlNode.Element, key: String, value: String?, restyle: Boolean = true) {
        if (el.attrs[FormStates.STATE + key] == value) return
        el.attrs = LinkedHashMap(el.attrs).apply { if (value == null) remove(FormStates.STATE + key) else put(FormStates.STATE + key, value) }
        if (restyle) stateChanged()
    }

    /** The element that the fragment of the document's URL indicated when it last changed, which `:target` matches (#550). */
    var target: KiteXmlNode.Element? = null
        private set

    /**
     * Makes the element that [fragment] indicates the target, as scrolling to a fragment does (HTML,
     * 7.4.6.4), or none for null. The layout sees the change only when [restyle], so that a chapter
     * whose style sheets have no `:target` is not laid out again.
     */
    fun retarget(fragment: String?, restyle: Boolean) {
        target?.let { setState(it, TARGET_STATE, null, restyle) }
        target = fragment?.let { f ->
            indicatedElement(root, f, { attr(it, "id") }) { el -> nameOf(el).takeIf { it.localName == "a" && it.namespace == XHTML_NS }?.let { attr(el, "name") } }
        }
        target?.let { setState(it, TARGET_STATE, "", restyle) }
    }

    /** The options of [select] and the chosen ones at one [version] of the tree. */
    class SelectOptions(val select: KiteXmlNode.Element, val version: Int, val options: List<KiteXmlNode.Element>, val ids: List<Int>, val chosen: List<KiteXmlNode.Element>)

    private var selectOptions: SelectOptions? = null

    /** The options of [select], found again only after a change, since a loop over them asks for them at each one (#1270). */
    fun selectOptions(select: KiteXmlNode.Element): SelectOptions {
        selectOptions?.takeIf { it.select === select && it.version == version }?.let { return it }
        val options = FormStates.optionList(select, selectorTree)
        return SelectOptions(select, version, options, options.map(::idOf), FormStates.chosenOptions(select, selectorTree)).also { selectOptions = it }
    }

    /** Whether the option [el] is chosen (HTML, 4.10.10). */
    fun isSelected(el: KiteXmlNode.Element): Boolean {
        val select = FormStates.selectOf(el, selectorTree) ?: return FormStates.isMarked(el, selectorTree)
        if (attr(select, "multiple") != null) return FormStates.isMarked(el, selectorTree)
        return selectOptions(select).chosen.any { it === el }
    }

    /** Chooses [option] of [select] alone, or none of its options for null, which holds until they change. */
    fun choose(select: KiteXmlNode.Element, option: KiteXmlNode.Element?) {
        for (o in FormStates.optionList(select, selectorTree)) setState(o, "selected", if (o === option) "1" else "0")
        setState(select, "none", if (option == null) "1" else null)
    }

    /** An option or a group of them, [child], came to [parent] or left it: a select that had no choice asks for one again (HTML, 4.10.7). */
    private fun optionsChanged(parent: KiteXmlNode.Element, child: KiteXmlNode) {
        if (child !is KiteXmlNode.Element || (child.tag != "option" && child.tag != "optgroup")) return
        val select = if (parent.tag == "optgroup") parent.parent ?: return else parent
        if (select.tag == "select") setState(select, "none", null)
    }

    /** The value of [el]'s attribute [localName] in [namespace], null for none, or null when it has none. */
    fun attr(el: KiteXmlNode.Element, localName: String, namespace: String? = null): String? =
        attributes(el).firstOrNull { it.namespace == namespace && it.localName == localName }?.value

    /** The first attribute of [el] whose qualified name is [qualifiedName], or null (DOM Standard, 4.9). */
    fun attrNamed(el: KiteXmlNode.Element, qualifiedName: String): Attribute? = attributes(el).firstOrNull { it.qualifiedName == qualifiedName }

    /**
     * Sets [el]'s attribute [localName] in [namespace] to [value]: one it has keeps its place, and its
     * prefix unless [replace] puts the attribute of [prefix] in its place, and a new one goes last with
     * [prefix] (DOM Standard, 4.9: set an attribute value, and set an attribute).
     */
    fun setAttr(
        el: KiteXmlNode.Element,
        localName: String,
        value: String,
        namespace: String? = null,
        prefix: String? = null,
        replace: Boolean = false,
    ) {
        val list = attributes(el)
        val at = list.indexOfFirst { it.namespace == namespace && it.localName == localName }
        val out = ArrayList(list)
        if (at >= 0) out[at] = Attribute(namespace, if (replace) prefix else list[at].prefix, localName, value)
        else out += Attribute(namespace, prefix, localName, value)
        changes.attribute(el, localName, namespace, list.getOrNull(at)?.value)
        setAttributes(el, out, localName)
        if (namespace == null) attributeSet?.invoke(el, localName)
    }

    /** Takes [el]'s attribute [localName] in [namespace] off, if it has one. */
    fun removeAttr(el: KiteXmlNode.Element, localName: String, namespace: String? = null) {
        val list = attributes(el)
        val at = list.indexOfFirst { it.namespace == namespace && it.localName == localName }
        if (at < 0) return
        changes.attribute(el, localName, namespace, list[at].value)
        setAttributes(el, list.filterIndexed { i, _ -> i != at }, localName)
        if (namespace == null) attributeSet?.invoke(el, localName)
    }

    private fun setAttributes(el: KiteXmlNode.Element, list: List<Attribute>, name: String) {
        attributeLists[el] = list
        el.attrs = layoutAttributes(list, el.attrs)
        noteNames(el)
        changed(sheets = isSheet(el))
        listener?.attributeChanged(el, name)
    }

    /**
     * [list] as the layout's parser would key it, by the local name of each qualified name, lowercased,
     * the last of two with one key winning, with the form control states of [old].
     */
    private fun layoutAttributes(list: List<Attribute>, old: Map<String, String>): Map<String, String> =
        LinkedHashMap<String, String>(list.size).apply {
            for (a in list) put(a.qualifiedName.substringAfterLast(':').lowercase(), ownReference(a.value))
            // A form control's state outlives a change of its attributes (#552).
            for ((k, v) in old) if (k.startsWith(FormStates.STATE)) put(k, v)
        }

    /** [value] with a `url()` of the document's own address and a fragment as the fragment alone, which is what the renderer looks up (CSS Values 4, 4.5). */
    private fun ownReference(value: String): String =
        if (address == null || "url(" !in value || address !in value) value else value.replace("$address#", "#")

    /**
     * The name a parser gives [el] under [parent]. Its namespace is the one an `xmlns` attribute
     * declares, in an XML document; else SVG's for an `svg` element and MathML's for a `math`
     * one; else HTML's under a point where SVG or MathML holds HTML, as HTML's parser has it;
     * else its parent's, and HTML's at the top. A name in SVG takes the case of SVG's own names,
     * as HTML's parser gives it them, since the tag here is lowercased.
     */
    private fun parsedName(el: KiteXmlNode.Element, parent: KiteXmlNode.Element?, html: Boolean = this.html): Name {
        val outer = parent?.takeIf { it !== root && it.tag != FRAGMENT && it !in documents }?.let(::nameOf)
        val declared = if (html) null else attr(el, "xmlns", XMLNS_NS)
        val namespace = when {
            declared != null -> declared.ifEmpty { null }
            el.tag == "svg" -> SVG_NS
            el.tag == "math" -> MATHML_NS
            outer == null || parent == null -> XHTML_NS
            outer.namespace == SVG_NS && (parent.tag == "foreignobject" || (html && (parent.tag == "desc" || parent.tag == "title"))) -> XHTML_NS
            outer.namespace == MATHML_NS && parent.tag in MATHML_TEXT && el.tag != "mglyph" && el.tag != "malignmark" -> XHTML_NS
            outer.namespace == MATHML_NS && parent.tag == "annotation-xml" &&
                attr(parent, "encoding")?.lowercase().let { it == "text/html" || it == "application/xhtml+xml" } -> XHTML_NS
            else -> outer.namespace
        }
        return Name(namespace, null, if (namespace == SVG_NS) SVG_TAG_CASE[el.tag] ?: el.tag else el.tag)
    }

    private fun isTemplate(el: KiteXmlNode.Element): Boolean =
        el.tag == "template" && nameOf(el).let { it.namespace == XHTML_NS && it.localName == "template" }

    /** The fragment that holds what is in the `template` element [el], or null for any other element (HTML, 4.12.3; #1275). */
    fun contentOf(el: KiteXmlNode.Element): KiteXmlNode.Element? = contents[el]
        ?: if (isTemplate(el)) createFragment().also { contents[el] = it; contentHosts[it] = el } else null

    /** The nodes that the markup of [el] holds: the content of a template, or the children of any other element. */
    fun markupChildren(el: KiteXmlNode.Element): List<KiteXmlNode> = (contentOf(el) ?: el).children

    /**
     * Moves the children of every `template` element at and under [nodes], as a parser made them, into
     * its content, where the parser of a browser puts them. The names of the nodes are known by now.
     */
    private fun fillTemplates(nodes: List<KiteXmlNode>) {
        val templates = ArrayList<KiteXmlNode.Element>()
        for (n in nodes) walk(n) { if (it is KiteXmlNode.Element && it.children.isNotEmpty() && isTemplate(it)) templates += it }
        for (t in templates) {
            val content = contentOf(t) ?: continue
            val children = t.children.toList()
            t.children.clear()
            for (c in children) append(content, c)
        }
    }

    fun idOf(node: KiteXmlNode): Int = ids.getOrPut(node) { val id = nextId++; nodes[id] = node; id }

    /** How many nodes have a number, which a test counts (#885). */
    internal val numbered: Int get() = nodes.size

    /** Told of each element that [purge] forgets, so the canvas host can drop its context (#885). */
    var purged: ((KiteXmlNode.Element) -> Unit)? = null

    /** The top of the tree of [node], which for a node in a template is the tree of the template, whose content lives as long. */
    private fun rootOf(node: KiteXmlNode): KiteXmlNode {
        var at: KiteXmlNode = node
        while (true) at = parentOf(at) ?: contentHosts[at] ?: return at
    }

    /** Whether [node] is in the document or in a document a script made, which keep their nodes. */
    private fun isKept(node: KiteXmlNode): Boolean {
        val top = rootOf(node)
        return top === root || top in documents || top in changes.held(::rootOf)
    }

    /**
     * For each of [idList], -1 when a document holds its node, else the index of its node's tree
     * among the trees of these ids: what the script's sweep groups its wrappers by (#885).
     */
    fun sweepTrees(idList: List<Int>): List<Int> {
        val trees = HashMap<KiteXmlNode, Int>()
        val held = changes.held(::rootOf)
        return idList.map { id ->
            val node = nodes[id] ?: return@map -1
            val top = rootOf(node)
            if (top === root || top in documents || top in held) -1 else trees.getOrPut(top) { trees.size }
        }
    }

    /** The numbers of every numbered node in each tree outside every document that one of [idList] is in (#885). */
    fun trees(idList: List<Int>): List<List<Int>> {
        val seen = HashSet<KiteXmlNode>()
        val out = ArrayList<List<Int>>()
        val held = changes.held(::rootOf)
        for (id in idList) {
            val node = nodes[id] ?: continue
            val top = rootOf(node)
            if (top === root || top in documents || top in held || !seen.add(top)) continue
            val numbers = ArrayList<Int>()
            walk(top) { n -> ids[n]?.let { numbers += it } }
            if (numbers.isNotEmpty()) out += numbers
        }
        return out
    }

    /**
     * Forgets the tree that the node [id] is in, when no document holds it: the script holds no
     * wrapper of any node in it, so nothing can reach it again (#885).
     */
    fun purge(id: Int) {
        val node = nodes[id] ?: return
        if (isKept(node)) return
        val gone = ArrayList<KiteXmlNode>()
        walk(rootOf(node)) { gone += it }
        for (n in gone) {
            ids.remove(n)?.let { nodes.remove(it) }
            changes.purged(n)
            when (n) {
                is KiteXmlNode.Element -> {
                    lastIndex.remove(n)
                    contents.remove(n)?.let { contentHosts.remove(it) }
                    fragments.remove(n); names.remove(n); attributeLists.remove(n); written.remove(n)
                    declarations.remove(n); quirksDocuments.remove(n)
                    purged?.invoke(n)
                }
                is KiteXmlNode.Text -> { leafParents.remove(n); cdataSections.remove(n) }
                is KiteXmlNode.Comment -> { leafParents.remove(n); instructions.remove(n); doctypes.remove(n) }
            }
        }
    }

    /** About how many bytes the trees hold, those outside every document too, with what the scripts follow in them. */
    fun bytes(): Long {
        var sum = changes.bytes()
        val seen = HashSet<KiteXmlNode>()
        fun add(top: KiteXmlNode) = walk(top) { if (seen.add(it)) sum += bytesOf(it) }
        add(root)
        for (d in documents) add(d)
        for (n in nodes.values) if (n !in seen) add(rootOf(n))
        return sum
    }

    /** About how many bytes [node] holds, with its subtree. */
    fun bytesUnder(node: KiteXmlNode): Long {
        var sum = 0L
        walk(node) { sum += bytesOf(it) }
        return sum
    }

    /** What [node] holds without its children. */
    fun bytesOf(node: KiteXmlNode): Long = when (node) {
        is KiteXmlNode.Text -> ScriptMemory.LEAF + ScriptMemory.of(node.text)
        is KiteXmlNode.Comment -> ScriptMemory.LEAF + ScriptMemory.of(node.text)
        is KiteXmlNode.Element -> {
            var sum = ScriptMemory.ELEMENT + ScriptMemory.of(node.tag)
            for ((name, value) in node.attrs) sum += ScriptMemory.ATTRIBUTE + ScriptMemory.of(name) + ScriptMemory.of(value)
            sum
        }
    }

    private fun walk(top: KiteXmlNode, visit: (KiteXmlNode) -> Unit) {
        val pending = ArrayDeque<KiteXmlNode>()
        pending.addLast(top)
        while (pending.isNotEmpty()) {
            val n = pending.removeLast()
            visit(n)
            if (n is KiteXmlNode.Element) {
                for (c in n.children) pending.addLast(c)
                contents[n]?.let(pending::addLast)
            }
        }
    }

    fun node(id: Int): KiteXmlNode? = nodes[id]

    fun element(id: Int): KiteXmlNode.Element? = node(id) as? KiteXmlNode.Element

    fun parentOf(node: KiteXmlNode): KiteXmlNode.Element? = when (node) {
        is KiteXmlNode.Element -> node.parent
        is KiteXmlNode.Text, is KiteXmlNode.Comment -> leafParents[node]
    }

    /**
     * The place of [child] among the children of its parent [parent], or -1. The search starts at both ends
     * and goes both ways from the place of the last one, so a loop over a long list, which asks for a
     * neighbour each time, looks at a few children and not at all of them (#1253).
     */
    private fun indexIn(parent: KiteXmlNode.Element, child: KiteXmlNode): Int {
        val children = parent.children
        val size = children.size
        if (size <= SHORT_LIST) return children.indexOfFirst { it === child }
        val hint = (lastIndex[parent] ?: 0).coerceIn(0, size - 1)
        for (d in 0 until size) {
            for (i in intArrayOf(d, size - 1 - d, hint - d, hint + d)) {
                if (i in 0 until size && children[i] === child) {
                    lastIndex[parent] = i
                    return i
                }
            }
        }
        return -1
    }

    /** The first child of [parent], or the last when [last], an element when [elementsOnly], or null. */
    fun child(parent: KiteXmlNode.Element, last: Boolean, elementsOnly: Boolean): KiteXmlNode? = when {
        last -> parent.children.lastOrNull { !elementsOnly || it is KiteXmlNode.Element }
        else -> parent.children.firstOrNull { !elementsOnly || it is KiteXmlNode.Element }
    }

    /** The nearest sibling of [node] before it, or after it when [next], an element when [elementsOnly], or null. */
    fun sibling(node: KiteXmlNode, next: Boolean, elementsOnly: Boolean): KiteXmlNode? {
        val parent = parentOf(node) ?: return null
        val children = parent.children
        val step = if (next) 1 else -1
        var i = indexIn(parent, node) + step
        while (i in children.indices) {
            if (!elementsOnly || children[i] is KiteXmlNode.Element) return children[i]
            i += step
        }
        return null
    }

    /**
     * 9 for the document, 11 for a fragment, 1 for an element, 3 for text, 4 for a CDATA section, 7 for a
     * processing instruction, 8 for a comment and 10 for a document type, as the DOM numbers them.
     */
    fun kind(node: KiteXmlNode): Int = when {
        node === root || node in documents -> 9
        node is KiteXmlNode.Text -> if (node in cdataSections) 4 else 3
        node is KiteXmlNode.Comment -> if (node in instructions) 7 else if (node in doctypes) 10 else 8
        node in fragments && (node as KiteXmlNode.Element).tag == FRAGMENT -> 11
        else -> 1
    }

    /** Every text under [node], in order, or a text node's or a comment's own data. */
    fun textOf(node: KiteXmlNode): String = when (node) {
        is KiteXmlNode.Text -> node.text
        is KiteXmlNode.Comment -> node.text
        is KiteXmlNode.Element -> buildString { appendText(node, this) }
    }

    /** The text under [el] in document order. A loop and a stack of its own walk the tree, so a script's depth costs no call stack (#955). */
    private fun appendText(el: KiteXmlNode.Element, out: StringBuilder) {
        val stack = ArrayList<Iterator<KiteXmlNode>>()
        stack.add(el.children.toList().iterator())
        while (stack.isNotEmpty()) {
            val it = stack.last()
            if (!it.hasNext()) { stack.removeAt(stack.lastIndex); continue }
            when (val c = it.next()) {
                is KiteXmlNode.Text -> out.append(c.text)
                is KiteXmlNode.Comment -> {}
                is KiteXmlNode.Element -> stack.add(c.children.toList().iterator())
            }
        }
    }

    fun setText(node: KiteXmlNode, text: String) {
        when (node) {
            is KiteXmlNode.Text -> replaceData(node, 0, node.text.length, text)
            is KiteXmlNode.Comment -> replaceData(node, 0, node.text.length, text)
            is KiteXmlNode.Element -> replaceAll(node, if (text.isEmpty()) emptyList() else listOf(KiteXmlNode.Text(text)))
        }
        changed()
    }

    /** The data of [node], a text node or a comment, with [count] code units at [offset] replaced by [data] (DOM Standard, 4.10, "replace data"). */
    fun replaceData(node: KiteXmlNode, offset: Int, count: Int, data: String) {
        val old = textOf(node)
        val end = minOf(old.length, offset + count)
        changes.replacing(node, offset, end - offset, data.length, old)
        val text = old.replaceRange(offset, end, data)
        when (node) {
            is KiteXmlNode.Text -> node.text = text
            is KiteXmlNode.Comment -> node.text = text
            is KiteXmlNode.Element -> return
        }
        changed()
        if (node is KiteXmlNode.Text) parentOf(node)?.let { listener?.textChanged(it) }
    }

    /** Splits [node] before its code unit [offset], and answers the new node of the text after it (DOM Standard, 4.11, "split a Text node"; #1262). */
    fun splitText(node: KiteXmlNode.Text, offset: Int): KiteXmlNode.Text {
        val rest = KiteXmlNode.Text(node.text.substring(offset))
        val parent = parentOf(node)
        if (parent != null) {
            val next = sibling(node, next = true, elementsOnly = false)
            putAll(parent, listOf(rest), next)
            changes.split(node, rest, offset, parent, indexIn(parent, node))
        }
        replaceData(node, offset, node.text.length - offset, "")
        return rest
    }

    /** Drops the empty text nodes under [top] and joins the others that stand side by side; CDATA sections stay (DOM Standard, 4.4; #1262). */
    fun normalize(top: KiteXmlNode) {
        val texts = ArrayList<KiteXmlNode.Text>()
        // In the order of the tree, by a stack of its own (#955). A template's content is another tree.
        val stack = ArrayList<KiteXmlNode>()
        stack.add(top)
        while (stack.isNotEmpty()) {
            val n = stack.removeAt(stack.lastIndex)
            if (n is KiteXmlNode.Text && n !in cdataSections && n !== top) texts += n
            if (n is KiteXmlNode.Element) for (i in n.children.indices.reversed()) stack.add(n.children[i])
        }
        for (text in texts) {
            // One that joined the text before it, or that a removal took, is gone.
            val parent = parentOf(text) ?: continue
            if (text.text.isEmpty()) { remove(parent, text); continue }
            val at = indexIn(parent, text)
            val rest = ArrayList<KiteXmlNode.Text>()
            for (i in at + 1 until parent.children.size) {
                val n = parent.children[i]
                if (n !is KiteXmlNode.Text || n in cdataSections) break
                rest += n
            }
            if (rest.isEmpty()) continue
            var length = text.text.length
            replaceData(text, length, 0, rest.joinToString("") { it.text })
            for ((i, n) in rest.withIndex()) {
                changes.joining(n, text, length, parent, at + 1 + i)
                length += n.text.length
            }
            for (n in rest) remove(parent, n)
        }
    }

    /** The data of [node] and of the text nodes beside it, CDATA sections too, in order (DOM Standard, 4.11; #1262). */
    fun wholeText(node: KiteXmlNode.Text): String {
        val parent = parentOf(node) ?: return node.text
        val at = indexIn(parent, node)
        var from = at
        while (from > 0 && parent.children[from - 1] is KiteXmlNode.Text) from--
        var to = at
        while (to < parent.children.lastIndex && parent.children[to + 1] is KiteXmlNode.Text) to++
        return (from..to).joinToString("") { (parent.children[it] as KiteXmlNode.Text).text }
    }

    /** The place of [node] among the children of its parent, or 0 with none. */
    fun indexOf(node: KiteXmlNode): Int = parentOf(node)?.let { indexIn(it, node) } ?: 0

    /** An element of the name [localName] in [namespace], with [prefix], whose tag is that name lowercased as the parser's are. */
    fun createElement(localName: String, namespace: String?, prefix: String?): KiteXmlNode.Element =
        KiteXmlNode.Element(localName.lowercase(), emptyMap()).also {
            fragments.add(it)
            names[it] = Name(namespace, prefix, localName)
        }

    /** A document of its own, which no tree holds, as `new Document()` makes one. */
    fun createDocument(): KiteXmlNode.Element = KiteXmlNode.Element(DOCUMENT, emptyMap()).also { documents.add(it) }

    /** A new document type node, which no tree holds yet. */
    fun createDoctype(name: String, publicId: String, systemId: String): KiteXmlNode.Comment =
        KiteXmlNode.Comment("").also { doctypes[it] = XmlReader.Doctype(name, publicId, systemId) }

    /** A new processing instruction of [target] with [data], which no tree holds yet. */
    fun createInstruction(target: String, data: String): KiteXmlNode.Comment = KiteXmlNode.Comment(data).also { instructions[it] = target }

    /** A new CDATA section of [data], which no tree holds yet. */
    fun createCdata(data: String): KiteXmlNode.Text = KiteXmlNode.Text(data).also { cdataSections += it }

    fun createFragment(): KiteXmlNode.Element = KiteXmlNode.Element(FRAGMENT, emptyMap()).also { fragments.add(it) }

    /**
     * Puts [child] into [parent] before [before], or at the end, taking it out of where it was.
     * A fragment gives up its children instead. Answers the DOM's error name for a move that
     * would make no tree, or null.
     */
    fun insert(parent: KiteXmlNode.Element, child: KiteXmlNode, before: KiteXmlNode?): String? {
        hierarchyError(parent, child, before, replacing = null)?.let { return it }
        val next = if (child === before) sibling(child, next = true, elementsOnly = false) else before
        val nodes = takeOut(child)
        val previous = if (next == null) parent.children.lastOrNull() else sibling(next, next = false, elementsOnly = false)
        putAll(parent, nodes, next, log = false)
        changes.children(parent, nodes, emptyList(), previous, next)
        return null
    }

    /** Puts [nodes], which no tree holds, into [parent] before [before], and records them as one change unless not [log]. */
    private fun putAll(parent: KiteXmlNode.Element, nodes: List<KiteXmlNode>, before: KiteXmlNode?, log: Boolean = true) {
        if (nodes.isEmpty()) return
        val previous = if (before == null) parent.children.lastOrNull() else sibling(before, next = false, elementsOnly = false)
        for (n in nodes) {
            if (before == null) {
                append(parent, n)
            } else {
                val at = indexIn(parent, before)
                parent.children.add(at, n)
                link(parent, n)
                changes.inserted(parent, at)
                tellOf(parent, n)
            }
        }
        changed()
        if (log) changes.children(parent, nodes, emptyList(), previous, before)
    }

    /** Takes [child] out of its parent, or its children out of a fragment, for a move, and answers what moves (DOM Standard, 4.2.3 and 4.5, "adopt"). */
    private fun takeOut(child: KiteXmlNode): List<KiteXmlNode> {
        if (child is KiteXmlNode.Element && child.tag == FRAGMENT && child in fragments) {
            val nodes = child.children.toList()
            clearChildren(child)
            changes.children(child, emptyList(), nodes, null, null)
            return nodes
        }
        parentOf(child)?.let { remove(it, child) }
        return listOf(child)
    }

    /** Puts [nodes], which no tree holds, into [parent] in place of all its children (DOM Standard, 4.2.3, "replace all"). */
    private fun replaceAll(parent: KiteXmlNode.Element, nodes: List<KiteXmlNode>, old: List<KiteXmlNode> = parent.children.toList()) {
        clearChildren(parent)
        for (n in nodes) append(parent, n)
        changes.children(parent, nodes, old, null, null)
        changed()
    }

    /** Puts [child], or the children of a fragment, into [parent] in place of all its children, once [insertError] found no error. */
    fun replaceAllWith(parent: KiteXmlNode.Element, child: KiteXmlNode?) {
        val old = parent.children.toList()
        val nodes = when {
            child == null -> emptyList()
            // A child of its own leaves in the one record of the call.
            parentOf(child) === parent -> { detach(child); listOf(child) }
            else -> takeOut(child)
        }
        replaceAll(parent, nodes, old)
    }

    /** Puts [child] into [parent] in place of [old], as `replaceChild` does. Answers the DOM's error name, or null. */
    fun replace(parent: KiteXmlNode.Element, child: KiteXmlNode, old: KiteXmlNode): String? {
        hierarchyError(parent, child, old, replacing = old)?.let { return it }
        var next = sibling(old, next = true, elementsOnly = false)
        if (next === child) next = sibling(child, next = true, elementsOnly = false)
        val previous = sibling(old, next = false, elementsOnly = false)
        // The new node leaves its place first, so one that replaces itself makes two records.
        val nodes = takeOut(child)
        val removed = if (parentOf(old) === parent) listOf(old) else emptyList()
        if (removed.isNotEmpty()) detach(old)
        putAll(parent, nodes, next, log = false)
        changes.children(parent, nodes, removed, previous, next)
        return null
    }

    /** The error of `ensure pre-insert validity` that [insert] can run alone, for [child] into [parent] before [before], or null. */
    fun insertError(parent: KiteXmlNode.Element, child: KiteXmlNode, before: KiteXmlNode?): String? =
        hierarchyError(parent, child, before, replacing = null)

    /**
     * The DOM's error for putting [child] into [parent] before [before], or in place of [replacing]:
     * the checks of "ensure pre-insert validity" and "replace a child" (DOM Standard, 4.2.3). A
     * document holds no text, at most one document type and one element, and the document type
     * comes first.
     */
    private fun hierarchyError(parent: KiteXmlNode.Element, child: KiteXmlNode, before: KiteXmlNode?, replacing: KiteXmlNode?): String? {
        val error = "HierarchyRequestError"
        if (child === root || child in documents || (child is KiteXmlNode.Element && isAncestor(child, parent))) return error
        if (before != null && parentOf(before) !== parent) return "NotFoundError"
        val childKind = kind(child)
        if (kind(parent) != 9) return if (childKind == 10) error else null
        if (childKind == 3 || childKind == 4) return error
        val siblings = parent.children
        val at = if (before == null) siblings.size else indexIn(parent, before)
        val element = when (childKind) {
            1 -> true
            11 -> {
                val fragment = child as KiteXmlNode.Element
                val elements = fragment.children.count { it is KiteXmlNode.Element }
                if (elements > 1 || fragment.children.any { it is KiteXmlNode.Text }) return error
                elements == 1
            }
            else -> false
        }
        if (element) {
            if (siblings.any { it is KiteXmlNode.Element && it !== replacing }) return error
            val after = if (replacing != null) at + 1 else at
            if (siblings.subList(after, siblings.size).any { kind(it) == 10 }) return error
        }
        if (childKind == 10) {
            if (siblings.any { it !== replacing && kind(it) == 10 }) return error
            if (siblings.subList(0, at).any { it is KiteXmlNode.Element }) return error
        }
        return null
    }

    /** Takes [child] out of its parent. Answers the DOM's error name when [parent] is not its parent. */
    fun remove(parent: KiteXmlNode.Element?, child: KiteXmlNode): String? {
        if (parent != null && parentOf(child) !== parent) return "NotFoundError"
        val from = parentOf(child) ?: return null
        val previous = sibling(child, next = false, elementsOnly = false)
        val next = sibling(child, next = true, elementsOnly = false)
        detach(child)
        changes.children(from, emptyList(), listOf(child), previous, next)
        return null
    }

    private fun detach(child: KiteXmlNode) {
        val old = parentOf(child) ?: return
        val at = indexIn(old, child)
        if (at >= 0) {
            changes.removing(child, old, at)
            old.children.removeAt(at)
            optionsChanged(old, child)
        }
        when (child) {
            is KiteXmlNode.Element -> child.parent = null
            is KiteXmlNode.Text, is KiteXmlNode.Comment -> leafParents.remove(child)
        }
        changed()
        tellOf(old, child)
    }

    private fun tellOf(parent: KiteXmlNode.Element, child: KiteXmlNode) {
        when (child) {
            is KiteXmlNode.Element -> listener?.childChanged(parent, child)
            is KiteXmlNode.Text -> listener?.textChanged(parent)
            is KiteXmlNode.Comment -> {}
        }
    }

    private fun clearChildren(el: KiteXmlNode.Element) {
        for (c in el.children.toList()) detach(c)
    }

    private fun append(parent: KiteXmlNode.Element, child: KiteXmlNode) {
        parent.children.add(child)
        link(parent, child)
        tellOf(parent, child)
    }

    private fun link(parent: KiteXmlNode.Element, child: KiteXmlNode) {
        optionsChanged(parent, child)
        when (child) {
            is KiteXmlNode.Element -> {
                child.parent = parent
                fragments.remove(child)
            }
            is KiteXmlNode.Text, is KiteXmlNode.Comment -> leafParents[child] = parent
        }
    }

    private fun isAncestor(candidate: KiteXmlNode.Element, of: KiteXmlNode.Element): Boolean {
        var at: KiteXmlNode.Element? = of
        while (at != null) {
            if (at === candidate) return true
            // A template holds the nodes of its content too (DOM Standard, 4.2.3: host-including inclusive ancestor).
            at = at.parent ?: contentHosts[at]
        }
        return false
    }

    /**
     * Where [other] is against [node], as the bits of `compareDocumentPosition` (DOM Standard, 4.4; #1260).
     * Two nodes of different trees keep one order between them: that of their numbers.
     */
    fun position(node: KiteXmlNode, other: KiteXmlNode): Int {
        if (node === other) return 0
        val a = pathTo(node)
        val b = pathTo(other)
        if (a[0] !== b[0]) return DISCONNECTED or IMPLEMENTATION_SPECIFIC or if (idOf(other) < idOf(node)) PRECEDING else FOLLOWING
        var i = 1
        while (i < a.size && i < b.size && a[i] === b[i]) i++
        if (i == b.size) return CONTAINS or PRECEDING
        if (i == a.size) return CONTAINED_BY or FOLLOWING
        val parent = a[i - 1] as KiteXmlNode.Element
        return if (indexIn(parent, b[i]) < indexIn(parent, a[i])) PRECEDING else FOLLOWING
    }

    /** The nodes from the root of [node]'s tree down to [node]. */
    private fun pathTo(node: KiteXmlNode): List<KiteXmlNode> =
        generateSequence(node) { parentOf(it) }.toMutableList().apply { reverse() }

    /** Whether [a] and [b] are equal, as `isEqualNode` has it: of one kind, with the same names, data, attributes in any order and children (DOM Standard, 4.4). */
    fun equal(a: KiteXmlNode, b: KiteXmlNode): Boolean {
        // A loop and a stack of its own, so a script's depth costs no call stack (#955).
        val pending = ArrayList<Pair<KiteXmlNode, KiteXmlNode>>()
        pending.add(a to b)
        while (pending.isNotEmpty()) {
            val (x, y) = pending.removeAt(pending.lastIndex)
            if (x === y) continue
            if (kind(x) != kind(y)) return false
            if (x is KiteXmlNode.Element && y is KiteXmlNode.Element) {
                if (kind(x) == 1 && !sameElement(x, y)) return false
                if (x.children.size != y.children.size) return false
                for (i in x.children.indices) pending.add(x.children[i] to y.children[i])
            } else {
                if (textOf(x) != textOf(y) || target(x) != target(y)) return false
                val d = doctype(x)
                val e = doctype(y)
                if (d?.name != e?.name || d?.publicId != e?.publicId || d?.systemId != e?.systemId) return false
            }
        }
        return true
    }

    private fun sameElement(a: KiteXmlNode.Element, b: KiteXmlNode.Element): Boolean {
        val x = nameOf(a)
        val y = nameOf(b)
        if (x.namespace != y.namespace || x.prefix != y.prefix || x.localName != y.localName) return false
        val mine = attributes(a)
        val theirs = attributes(b)
        return mine.size == theirs.size &&
            mine.all { m -> theirs.any { it.namespace == m.namespace && it.localName == m.localName && it.value == m.value } }
    }

    /** True when [node] is in the document, not in a fragment or on its own. */
    fun isConnected(node: KiteXmlNode): Boolean {
        var at: KiteXmlNode.Element? = parentOf(node) ?: return node === root
        while (at != null) {
            if (at === root) return true
            at = at.parent
        }
        return false
    }

    /** A copy of [node], with its subtree when [deep], on its own. */
    fun clone(node: KiteXmlNode, deep: Boolean): KiteXmlNode {
        val copy = copyOf(node)
        if (!deep || node !is KiteXmlNode.Element) return copy
        // A stack of its own, so a script's depth costs no call stack (#955). An element joins its parent once it is whole.
        val open = arrayListOf(Copying(node, copy as KiteXmlNode.Element))
        while (true) {
            val at = open.last()
            val own = at.from.children
            val child = own.getOrNull(at.next) ?: contents[at.from]?.children?.getOrNull(at.next - own.size)
            if (child == null) {
                open.removeAt(open.lastIndex)
                place(at.to, open.lastOrNull() ?: return copy)
            } else {
                val made = copyOf(child)
                if (child is KiteXmlNode.Element) open.add(Copying(child, made as KiteXmlNode.Element)) else place(made, at)
            }
        }
    }

    /** The element [to] while [clone] fills it with copies of what [from] holds: its children, then the content of a template. */
    private class Copying(val from: KiteXmlNode.Element, val to: KiteXmlNode.Element) {
        var next = 0
    }

    /** Puts [copy], which is of the next node of [at], where that node was. */
    private fun place(copy: KiteXmlNode, at: Copying) {
        val holder = if (at.next < at.from.children.size) at.to else contentOf(at.to)
        at.next++
        if (holder != null) append(holder, copy)
    }

    /** A copy of [node] without what it holds, on its own. */
    private fun copyOf(node: KiteXmlNode): KiteXmlNode = when (node) {
        is KiteXmlNode.Text -> KiteXmlNode.Text(node.text).also { if (node in cdataSections) cdataSections += it }
        is KiteXmlNode.Comment -> KiteXmlNode.Comment(node.text).also { copy ->
            instructions[node]?.let { instructions[copy] = it }
            doctypes[node]?.let { doctypes[copy] = it }
        }
        is KiteXmlNode.Element -> {
            // A copy of the target is not the target (#550), nor one of the open field the open field.
            val out = KiteXmlNode.Element(if (node === root) FRAGMENT else node.tag, node.attrs - setOf(FormStates.STATE + TARGET_STATE, FormStates.STATE + "end"))
            fragments.add(out)
            if (node !== root) {
                names[out] = nameOf(node)
                attributeLists[out] = attributes(node)
            }
            out
        }
    }

    /**
     * An element like [el] and in its place, but with [value] in [localName], which no list of children
     * holds, so nothing but its caller finds it (#1378). [kept] is one that this made before, to use again.
     */
    fun shadow(el: KiteXmlNode.Element, kept: KiteXmlNode.Element?, localName: String, value: String): KiteXmlNode.Element {
        val out = kept ?: KiteXmlNode.Element(el.tag, el.attrs)
        out.parent = el.parent
        names[out] = nameOf(el)
        val list = attributes(el).filterNot { it.namespace == null && it.localName == localName } + Attribute(null, null, localName, value)
        attributeLists[out] = list
        out.attrs = layoutAttributes(list, el.attrs)
        return out
    }

    /** The first element whose `id` is [id], in tree order. */
    fun byId(id: String): KiteXmlNode.Element? {
        root.walkUnder { c ->
            if (c is KiteXmlNode.Element && attr(c, "id") == id) return c
            true
        }
        return null
    }

    /**
     * The elements under [scope] that [selectors] match, in tree order, or null when the list does
     * not parse. Only the first, when not [all]. The selectors match in the whole tree, and `:scope`
     * is [scope], or the document element when [scope] is a document (DOM Standard, 4.2.6).
     */
    fun query(scope: KiteXmlNode.Element, selectors: String, all: Boolean): List<KiteXmlNode.Element>? {
        val parsed = Selector.parseList(selectors) ?: return null
        val scoping = scope.takeUnless { it.tag.startsWith('#') }
        val out = ArrayList<KiteXmlNode.Element>()
        scope.walkUnder { c ->
            if (c is KiteXmlNode.Element && parsed.any { it.matchesElement(c, selectorTree, scoping) }) {
                out.add(c)
                if (!all) return out
            }
            true
        }
        return out
    }

    /** Whether [selectors] match [el], with [el] as `:scope`, or null when the list does not parse. */
    fun matches(el: KiteXmlNode.Element, selectors: String): Boolean? =
        Selector.parseList(selectors)?.any { it.matchesElement(el, selectorTree, el) }

    /**
     * The nearest of [el] and the elements above it that [selectors] match, with [el] as `:scope`, as a
     * list of none or one, or null when the list does not parse (DOM Standard, 4.9).
     */
    fun closest(el: KiteXmlNode.Element, selectors: String): List<KiteXmlNode.Element>? {
        val parsed = Selector.parseList(selectors) ?: return null
        var e: KiteXmlNode.Element? = el
        while (e != null && !e.tag.startsWith('#')) {
            val at = e
            if (parsed.any { it.matchesElement(at, selectorTree, el) }) return listOf(at)
            e = e.parent
        }
        return emptyList()
    }

    /**
     * The tree as a selector reads it: names with the case and namespace their parse gave them, which an
     * HTML chapter compares ignoring case, as Blink does, and white space text as content, as browsers
     * have `:empty`.
     */
    val selectorTree: SelectorTree = object : SelectorTree {
        private val memo = TreeMemo()
        private var memoVersion = -1

        override fun <T : Any> memo(name: String, el: KiteXmlNode.Element, make: () -> T): T {
            if (memoVersion != version) memo.clear()
            memoVersion = version
            return memo.get(name, el, make)
        }

        override fun localName(el: KiteXmlNode.Element): String = nameOf(el).localName
        override fun namespace(el: KiteXmlNode.Element): String? = nameOf(el).namespace
        override fun namesIgnoreCase(el: KiteXmlNode.Element): Boolean = html
        override val htmlDocument: Boolean get() = html
        override val whitespaceIsEmpty: Boolean get() = false

        override fun sameType(a: KiteXmlNode.Element, b: KiteXmlNode.Element): Boolean {
            val x = nameOf(a)
            val y = nameOf(b)
            return x.localName == y.localName && x.namespace == y.namespace
        }

        /**
         * An HTML document compares a selector's name lowercased with the name of an HTML element's
         * attribute, as HTML has it (4.16.2), and with that of another element's ignoring case, as
         * Blink does; an XML document compares the two as they are.
         */
        override fun attribute(el: KiteXmlNode.Element, namespace: String?, local: String, lower: String, test: (String) -> Boolean): Boolean {
            val ofHtml = html && nameOf(el).namespace == XHTML_NS
            for (a in attributes(el)) {
                if (namespace != null && (a.namespace ?: "") != namespace) continue
                val same = when {
                    !html -> a.localName == local
                    ofHtml -> a.localName == lower
                    else -> asciiLower(a.localName) == lower
                }
                if (same && test(a.value)) return true
            }
            return false
        }

        override fun attr(el: KiteXmlNode.Element, name: String): String? = this@ScriptDom.attr(el, name)
    }

    /** [node] as HTML: its children only, or the element itself too when [outer]. */
    fun html(node: KiteXmlNode, outer: Boolean): String = buildString {
        if (outer || node !is KiteXmlNode.Element) serialize(node, this)
        else for (c in markupChildren(node as KiteXmlNode.Element)) serialize(c, this)
    }

    /** [node] as HTML into [out]. A loop and a stack of its own walk the tree, so a script's depth costs no call stack (#955). */
    private fun serialize(node: KiteXmlNode, out: StringBuilder) {
        // Each entry is the children still to write of an open element, and the element to close after them.
        val stack = ArrayList<Pair<Iterator<KiteXmlNode>, KiteXmlNode.Element?>>()
        stack.add(listOf(node).iterator() to null)
        while (stack.isNotEmpty()) {
            val (it, open) = stack.last()
            if (!it.hasNext()) {
                stack.removeAt(stack.lastIndex)
                if (open != null) out.append("</").append(open.tag).append('>')
                continue
            }
            when (val n = it.next()) {
                is KiteXmlNode.Text -> {
                    val raw = leafParents[n]?.tag in RAW_TEXT
                    out.append(if (raw) n.text else escape(n.text, attribute = false))
                }
                is KiteXmlNode.Comment -> when {
                    // HTML 13.3: an instruction ends at its first >, and a document type gives its name alone.
                    n in instructions -> out.append("<?").append(instructions.getValue(n)).append(' ').append(n.text).append('>')
                    n in doctypes -> out.append("<!DOCTYPE ").append(doctypes.getValue(n).name).append('>')
                    else -> out.append("<!--").append(n.text).append("-->")
                }
                is KiteXmlNode.Element -> {
                    out.append('<').append(n.tag)
                    for (a in attributes(n)) out.append(' ').append(serializedName(a)).append("=\"").append(escape(a.value, attribute = true)).append('"')
                    out.append('>')
                    if (n.tag !in VOID) stack.add(markupChildren(n).toList().iterator() to n)
                }
            }
        }
    }

    /** The name HTML's serializer writes for [a] (13.3): its local name, with the prefix of the namespace HTML knows it in. */
    private fun serializedName(a: Attribute): String = when (a.namespace) {
        null -> a.localName
        XML_NS -> "xml:" + a.localName
        XMLNS_NS -> if (a.localName == "xmlns") "xmlns" else "xmlns:" + a.localName
        XLINK_NS -> "xlink:" + a.localName
        else -> a.qualifiedName
    }

    /** The target of [node] when it is a processing instruction, else null. */
    fun target(node: KiteXmlNode): String? = (node as? KiteXmlNode.Comment)?.let(instructions::get)

    /** The name and ids of [node] when it is a document type, else null. */
    fun doctype(node: KiteXmlNode): XmlReader.Doctype? = (node as? KiteXmlNode.Comment)?.let(doctypes::get)

    /**
     * A new document that holds what [markup] parses to, as `DOMParser` makes one (HTML, 8.5.1): with
     * HTML's parser, or else with the XML parser. A text that is not well-formed XML gives the
     * document that HTML names for it, a `parsererror` element in Mozilla's namespace, and the
     * error comes back beside it.
     */
    fun parseDocument(markup: String, xml: Boolean): Pair<KiteXmlNode.Element, XmlReader.Error?> {
        val doc = createDocument()
        if (!xml) {
            val found = HtmlDoctype.read(markup)
            if (found.quirks) quirksDocuments += doc
            val children = htmlDocument(markup).toMutableList()
            found.doctype?.let { insertDoctype(children, it, found.commentsBefore) }
            for (c in children) append(doc, c)
            fillTemplates(listOf(doc))
            return doc to null
        }
        val parsed = XmlReader.document(markup)
        val error = parsed.error
        if (error == null) {
            take(parsed)
            parsed.declaration?.let { declarations[doc] = it }
            for (c in parsed.nodes) append(doc, c)
            fillTemplates(listOf(doc))
            return doc to null
        }
        val root = KiteXmlNode.Element("parsererror", emptyMap())
        names[root] = Name(PARSER_ERROR_NS, null, "parsererror")
        attributeLists[root] = emptyList()
        append(root, KiteXmlNode.Text("XML Parsing Error: ${error.message}\nLine Number ${error.line}, Column ${error.column}"))
        append(doc, root)
        return doc to error
    }

    /** Takes over the names, attributes and node kinds of [parsed], and the parent of every text node and comment in it. */
    private fun take(parsed: XmlReader.Result) {
        names.putAll(parsed.names)
        attributeLists.putAll(parsed.attributes)
        cdataSections.addAll(parsed.cdata)
        instructions.putAll(parsed.instructions)
        doctypes.putAll(parsed.doctypes)
        for (c in parsed.nodes) registerTexts(c)
        for (el in parsed.names.keys) noteNames(el)
    }

    /** The children of a new HTML document for [markup]: what HTML's parser makes of it, `html`, `head` and `body` included (#547). */
    private fun htmlDocument(markup: String): List<KiteXmlNode> {
        val parsed = HtmlParser.parse(markup, keepComments = true, keepNames = true, html = true).children.toList()
        for (c in parsed) {
            if (c !is KiteXmlNode.Element) continue
            fixParents(c, null)
            recordWritten(c)
            nameTree(c, null, emptyMap(), relayout = true, html = true)
            registerTexts(c)
        }
        return parsed
    }

    /** Sets the parent of [el] and of every element under it, after a move that changed the children lists alone. */
    private fun fixParents(el: KiteXmlNode.Element, parent: KiteXmlNode.Element?) {
        el.parent = parent
        // A loop and a stack of its own, so a script's depth costs no call stack (#955).
        val stack = ArrayList<KiteXmlNode.Element>()
        stack.add(el)
        while (stack.isNotEmpty()) {
            val e = stack.removeAt(stack.lastIndex)
            for (c in e.children) if (c is KiteXmlNode.Element) { c.parent = e; stack.add(c) }
        }
    }

    /**
     * [node] as XML, as `XMLSerializer` gives it (DOM Parsing and Serialization, 3.2.1), with the
     * namespace declarations each element needs to keep its namespace and prefix. Nothing here
     * refuses a node that cannot round-trip, as its "require well-formed" flag would.
     */
    fun xml(node: KiteXmlNode): String = buildString {
        XmlWriter(this).node(node, null, hashMapOf(XML_NS to mutableListOf("xml")))
    }

    /** The children of [el] as XML, as `innerHTML` gives them in an XML document: each as `XMLSerializer` would, in one run of prefixes (#548). */
    fun xmlChildren(el: KiteXmlNode.Element): String = buildString {
        val writer = XmlWriter(this)
        val prefixes = hashMapOf<String?, MutableList<String>>(XML_NS to mutableListOf("xml"))
        for (c in markupChildren(el)) writer.node(c, null, prefixes)
    }

    /** The XML serialization algorithm, over this tree. [prefixes] is its namespace prefix map. */
    private inner class XmlWriter(val out: StringBuilder) {
        var nextPrefix = 1

        /** A node still to write, with the namespace it inherits and the prefix map in force. */
        private inner class Visit(val node: KiteXmlNode, val context: String?, val prefixes: MutableMap<String?, MutableList<String>>)

        /** The end tag of an element whose children have been written. */
        private inner class Close(val qualified: String)

        /** Writes [start] and what is under it. A loop and a stack of its own walk the tree, so a script's depth costs no call stack (#955). */
        fun node(start: KiteXmlNode, context: String?, prefixes: MutableMap<String?, MutableList<String>>) {
            val steps = ArrayList<Any>()
            steps.add(Visit(start, context, prefixes))
            while (steps.isNotEmpty()) {
                val step = steps.removeAt(steps.lastIndex)
                if (step is Close) {
                    out.append("</").append(step.qualified).append('>')
                    continue
                }
                step as Visit
                when (val node = step.node) {
                    is KiteXmlNode.Text -> if (node in cdataSections) out.append("<![CDATA[").append(node.text).append("]]>") else text(node.text)
                    is KiteXmlNode.Comment -> when {
                        node in instructions -> out.append("<?").append(instructions.getValue(node)).append(' ').append(node.text).append("?>")
                        node in doctypes -> doctype(doctypes.getValue(node))
                        else -> out.append("<!--").append(node.text).append("-->")
                    }
                    is KiteXmlNode.Element ->
                        if (node === root || node.tag == FRAGMENT || node in documents) {
                            declarations[node]?.let(out::append)
                            for (i in node.children.indices.reversed()) steps.add(Visit(node.children[i], step.context, step.prefixes))
                        } else {
                            val open = element(node, step.context, step.prefixes) ?: continue
                            steps.add(Close(open.qualified))
                            val inside = markupChildren(node)
                            for (i in inside.indices.reversed()) steps.add(Visit(inside[i], open.inherited, open.prefixes))
                        }
                }
            }
        }

        /** An element whose start tag is written: its name in the end tag, and what its children inherit. */
        private inner class Opened(val qualified: String, val inherited: String?, val prefixes: MutableMap<String?, MutableList<String>>)

        private fun doctype(d: XmlReader.Doctype) {
            out.append("<!DOCTYPE ").append(d.name)
            if (d.publicId.isNotEmpty()) out.append(" PUBLIC \"").append(d.publicId).append('"')
            if (d.systemId.isNotEmpty() && d.publicId.isEmpty()) out.append(" SYSTEM")
            if (d.systemId.isNotEmpty()) out.append(" \"").append(d.systemId).append('"')
            out.append('>')
        }

        /** Writes the start tag of [el], or the whole of it when it has no children, which answers null. */
        private fun element(el: KiteXmlNode.Element, context: String?, outer: MutableMap<String?, MutableList<String>>): Opened? {
            val name = nameOf(el)
            val ns = name.namespace
            val prefixes = HashMap<String?, MutableList<String>>(outer.size + 2).apply { for ((k, v) in outer) put(k, v.toMutableList()) }
            val local = HashMap<String, String>()
            // Record the namespace information: the declarations of the element's own attributes.
            var localDefault: String? = null
            var declaresDefault = false
            for (a in attributes(el)) if (a.namespace == XMLNS_NS) {
                if (a.prefix == null) {
                    declaresDefault = true
                    localDefault = a.value
                } else if (prefixes[a.value.ifEmpty { null }]?.contains(a.localName) != true) {
                    prefixes.getOrPut(a.value.ifEmpty { null }) { ArrayList() } += a.localName
                    local[a.localName] = a.value
                }
            }
            var inherited = context
            var ignoreDefault = false
            val qualified: String
            val declare = StringBuilder()
            if (inherited == ns) {
                if (declaresDefault) ignoreDefault = true
                qualified = if (ns == XML_NS) "xml:" + name.localName else name.localName
            } else {
                val preferred = preferredPrefix(prefixes, ns, name.prefix)
                when {
                    name.prefix == "xmlns" -> qualified = "xmlns:" + name.localName
                    preferred != null -> {
                        qualified = "$preferred:${name.localName}"
                        if (declaresDefault && localDefault != XML_NS) inherited = localDefault?.ifEmpty { null }
                    }
                    name.prefix != null -> {
                        val p = if (name.prefix in local) generatePrefix(prefixes, local, ns) else name.prefix.also { prefixes.getOrPut(ns) { ArrayList() } += it }
                        qualified = "$p:${name.localName}"
                        declare.append(" xmlns:").append(p).append("=\"").append(attributeValue(ns.orEmpty())).append('"')
                        if (declaresDefault) inherited = localDefault?.ifEmpty { null }
                    }
                    !declaresDefault || localDefault?.ifEmpty { null } != ns -> {
                        ignoreDefault = true
                        qualified = name.localName
                        inherited = ns
                        declare.append(" xmlns=\"").append(attributeValue(ns.orEmpty())).append('"')
                    }
                    else -> {
                        qualified = name.localName
                        inherited = ns
                    }
                }
            }
            out.append('<').append(qualified).append(declare)
            for (a in attributes(el)) {
                var prefix: String? = null
                if (a.namespace != null) {
                    prefix = preferredPrefix(prefixes, a.namespace, a.prefix)
                    if (a.namespace == XMLNS_NS) {
                        if (a.value == XML_NS || (a.prefix == null && ignoreDefault) || (a.prefix != null && local[a.localName] != a.value)) continue
                        if (a.prefix == "xmlns") prefix = "xmlns"
                    } else if (prefix == null) {
                        prefix = generatePrefix(prefixes, local, a.namespace)
                        out.append(" xmlns:").append(prefix).append("=\"").append(attributeValue(a.namespace)).append('"')
                    }
                }
                out.append(' ')
                if (prefix != null) out.append(prefix).append(':')
                out.append(a.localName).append("=\"").append(attributeValue(a.value)).append('"')
            }
            if (markupChildren(el).isEmpty() && (ns != XHTML_NS || name.localName in VOID)) {
                out.append(if (ns == XHTML_NS) " />" else "/>")
                return null
            }
            out.append('>')
            return Opened(qualified, inherited, prefixes)
        }

        /** The prefix [prefixes] holds for [ns]: [preferred] when it is one of them, else the last. */
        private fun preferredPrefix(prefixes: Map<String?, List<String>>, ns: String?, preferred: String?): String? {
            val candidates = prefixes[ns] ?: return null
            return candidates.firstOrNull { it == preferred } ?: candidates.lastOrNull()
        }

        private fun generatePrefix(prefixes: MutableMap<String?, MutableList<String>>, local: MutableMap<String, String>, ns: String?): String {
            val prefix = "ns${nextPrefix++}"
            local[prefix] = ns.orEmpty()
            prefixes.getOrPut(ns) { ArrayList() } += prefix
            return prefix
        }

        private fun text(t: String) {
            for (c in t) when (c) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                else -> out.append(c)
            }
        }

        /** An attribute value, its white space other than the space written as references, as browsers do, so that a parse gives it back. */
        private fun attributeValue(v: String): String = buildString(v.length) {
            for (c in v) when (c) {
                '&' -> append("&amp;")
                '"' -> append("&quot;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '\n' -> append("&#10;")
                '\t' -> append("&#9;")
                '\r' -> append("&#13;")
                else -> append(c)
            }
        }
    }

    /**
     * Parses [html] and puts what it holds in place of [el]'s children: as XML when [xml], for an
     * element of an XML document. Answers the DOM's error name for markup that is not well-formed
     * XML, and then changes nothing, or null.
     */
    fun setHtml(el: KiteXmlNode.Element, html: String, xml: Boolean = false): String? {
        val parsed = if (xml) parseXml(html, el).let { (nodes, error) -> error?.let { return it }; nodes } else parse(html, el)
        replaceAll(contentOf(el) ?: el, parsed)
        return null
    }

    /**
     * Parses [html] and puts what it holds at [position] of [el], as `insertAdjacentHTML` names
     * it, as XML when [xml]. Answers the DOM's error name for a position that does not exist or
     * markup that is not well-formed XML, or null.
     */
    fun insertHtml(el: KiteXmlNode.Element, position: String, html: String, xml: Boolean = false): String? {
        val where = position.lowercase()
        val inside = where == "afterbegin" || where == "beforeend"
        if (!inside && where != "beforebegin" && where != "afterend") return "SyntaxError"
        // HTML, 8.5.4: markup beside an element needs a parent that is an element, not a document.
        val parent = el.parent
        if (!inside && (parent == null || parent === root || parent in documents)) return "NoModificationAllowedError"
        val context = if (inside) el else parent
        val parsed = if (xml) parseXml(html, context).let { (nodes, error) -> error?.let { return it }; nodes } else parse(html, context)
        when (where) {
            "beforebegin" -> putAll(parent!!, parsed, el)
            "afterbegin" -> putAll(el, parsed, el.children.firstOrNull())
            "beforeend" -> putAll(el, parsed, null)
            "afterend" -> putAll(parent!!, parsed, sibling(el, next = true, elementsOnly = false))
            else -> return "SyntaxError"
        }
        changed()
        return null
    }

    /**
     * What [html] holds as the content of [el], or of a `body` for null, in a fragment, as XML when [xml], or the
     * DOM's error name (DOM Parsing and Serialization, `createContextualFragment`; #1262).
     */
    fun parseFragment(el: KiteXmlNode.Element?, html: String, xml: Boolean): Pair<KiteXmlNode.Element?, String?> {
        val context = el ?: createElement("body", XHTML_NS, null)
        val nodes = if (xml) parseXml(html, context).let { (nodes, error) -> error?.let { return null to it }; nodes } else parse(html, context)
        val fragment = createFragment()
        for (n in nodes) append(fragment, n)
        return fragment to null
    }

    /**
     * Parses [html] and puts what it holds after [cursor], as `document.write` does while its
     * script runs, and answers the last node it put there, where the next write goes; null when
     * [cursor] is not in a tree.
     */
    fun writeAfter(cursor: KiteXmlNode, html: String): KiteXmlNode? {
        val parent = parentOf(cursor) ?: return null
        var at = cursor
        for (node in parse(html, parent, fragment = false)) {
            val next = parent.children.getOrNull(parent.children.indexOfFirst { it === at } + 1)
            insert(parent, node, next)
            at = node
        }
        return at
    }

    /**
     * The nodes [markup] holds as XML content under [context], with the namespaces in scope there,
     * and else the DOM's error name: `SyntaxError` for markup that is not well-formed, and
     * `NamespaceError` for an attribute in a prefix not declared (#548).
     */
    private fun parseXml(markup: String, context: KiteXmlNode.Element?): Pair<List<KiteXmlNode>, String?> {
        val (prefixes, default) = fragmentScope(context)
        val parsed = XmlReader.fragment(markup, prefixes, default)
        parsed.error?.let { return emptyList<KiteXmlNode>() to if (it.namespace) "NamespaceError" else "SyntaxError" }
        take(parsed)
        for (c in parsed.nodes) if (c is KiteXmlNode.Element) c.parent = null
        fillTemplates(parsed.nodes)
        return parsed.nodes to null
    }

    /**
     * The prefixes and the default namespace that a fragment parsed in [context] starts with, as a
     * browser finds them: from the outermost element down to [context], each element's declarations
     * and then its own name's namespace and prefix (DOM Standard, 4.9, "locate a namespace"). A
     * fragment holds markup as the content of a `body` (HTML, 8.5.5).
     */
    private fun fragmentScope(context: KiteXmlNode.Element?): Pair<Map<String, String>, String?> {
        if (context != null && context.tag == FRAGMENT) return emptyMap<String, String>() to XHTML_NS
        val chain = generateSequence(context) { it.parent }.takeWhile { !it.tag.startsWith('#') }.toList().asReversed()
        val prefixes = HashMap<String, String>()
        var default: String? = null
        for (e in chain) {
            for (a in attributes(e)) if (a.namespace == XMLNS_NS) {
                if (a.prefix == null) default = a.value.ifEmpty { null } else prefixes[a.localName] = a.value
            }
            val name = nameOf(e)
            val ns = name.namespace ?: continue
            if (name.prefix == null) default = ns else prefixes[name.prefix] = ns
        }
        return prefixes to default
    }

    /**
     * The nodes [html] holds, their elements and attributes named as the parser names them under [context].
     * Under an `html` element of an HTML document, the parser starts before the head, so it makes a
     * head and a body (HTML, 13.4), as it does for a document (#547), unless the markup is no [fragment]
     * but more of the document, as `document.write` writes.
     */
    private fun parse(html: String, context: KiteXmlNode.Element?, fragment: Boolean = true): List<KiteXmlNode> {
        val underHtml = fragment && context != null && nameOf(context).let { it.namespace == XHTML_NS && it.localName == "html" }
        val parsed = if (underHtml) {
            val document = HtmlParser.parse("<html>$html", keepComments = true, keepNames = true, html = true)
            // A fragment ignores `</html>`, so a comment after it stays in the html element.
            document.children.flatMap { if (it is KiteXmlNode.Element) it.children else listOf(it) }
        } else {
            val nodes = HtmlParser.parse(html, keepComments = true, keepNames = true).children.toList()
            if (fragment) nodes.flatMap(::insideBody) else nodes
        }
        val scope = if (this.html) emptyMap() else scopeAt(context)
        for (c in parsed) {
            if (c is KiteXmlNode.Element) {
                c.parent = null
                recordWritten(c)
                nameTree(c, if (this.html && leavesForeign(c, context)) null else context, scope, relayout = true)
            }
            registerTexts(c)
        }
        fillTemplates(parsed)
        return parsed
    }

    /**
     * Whether [el], parsed under [context], is an HTML element although [context] is none: every element under
     * one of a namespace that HTML does not know, and under SVG and MathML the ones that end foreign content
     * (HTML, 13.2.6.5).
     */
    private fun leavesForeign(el: KiteXmlNode.Element, context: KiteXmlNode.Element?): Boolean = when (context?.let(::nameOf)?.namespace) {
        XHTML_NS -> false
        SVG_NS, MATHML_NS -> el.tag in ENDS_FOREIGN
        else -> true
    }

    /** [node], or what it holds when it is an `html`, `head` or `body` element, whose tags a fragment ignores (HTML, 13.2.6.4.7). */
    private fun insideBody(node: KiteXmlNode): List<KiteXmlNode> {
        fun ignored(n: KiteXmlNode) = n is KiteXmlNode.Element && n.tag in IGNORED_IN_FRAGMENT
        if (!ignored(node)) return listOf(node)
        val out = ArrayList<KiteXmlNode>()
        (node as KiteXmlNode.Element).walkUnder { n -> ignored(n).also { if (!it) out.add(n) } }
        return out
    }

    /** Records the attributes of [el] and of the elements under it as a parse that keeps their names writes them. */
    private fun recordWritten(el: KiteXmlNode.Element) {
        // A loop and a stack of its own, so a script's depth costs no call stack (#955).
        val stack = ArrayList<KiteXmlNode.Element>()
        stack.add(el)
        while (stack.isNotEmpty()) {
            val e = stack.removeAt(stack.lastIndex)
            written[e] = e.attrs
            for (c in e.children) if (c is KiteXmlNode.Element) stack.add(c)
        }
    }

    /** Records the parent of every text node and comment under [node], which the parser does not keep. */
    private fun registerTexts(node: KiteXmlNode) {
        if (node !is KiteXmlNode.Element) return
        // A loop and a stack of its own, so a script's depth costs no call stack (#955).
        val stack = ArrayList<KiteXmlNode.Element>()
        stack.add(node)
        while (stack.isNotEmpty()) {
            val e = stack.removeAt(stack.lastIndex)
            for (c in e.children) if (c is KiteXmlNode.Element) stack.add(c) else leafParents[c] = e
        }
    }

    /**
     * A copy of the tree for the layout, which from now on owns it, and remembers which element
     * of it is which element here.
     */
    fun snapshot(): KiteXmlNode.Element {
        val from = HashMap<KiteXmlNode.Element, KiteXmlNode.Element>()
        val to = HashMap<KiteXmlNode.Element, KiteXmlNode.Element>()
        val out = copy(root, null, from, to, link = false)
        fromLayout = from
        toLayout = to
        dirty = false
        sheetsLaid()
        return out
    }

    /**
     * A copy of [el] and its subtree under [parent]. [from] maps each new element to its original
     * when [link] makes the copy the live tree, and the other way round when the copy is a
     * snapshot; [to] maps the other direction. A snapshot has no comments, and the live tree has
     * those of [commented], [el] as parsed with them, where its children less its comments are
     * [el]'s, one for one, as two parses of one text give them.
     */
    private fun copy(
        el: KiteXmlNode.Element,
        parent: KiteXmlNode.Element?,
        from: HashMap<KiteXmlNode.Element, KiteXmlNode.Element>,
        to: HashMap<KiteXmlNode.Element, KiteXmlNode.Element>,
        link: Boolean,
        commented: KiteXmlNode.Element? = null,
        depth: Int = 0,
    ): KiteXmlNode.Element {
        val out = KiteXmlNode.Element(el.tag, el.attrs)
        out.parent = parent
        if (link) { from[el] = out; to[out] = el } else { from[out] = el; to[el] = out }
        // Where scripts run, a canvas shows its drawing, not its fallback content, and a form control its value (#1280).
        if (!link) shownFor(el)?.let {
            it.putInto(out)
            return out
        }
        if (link && commented != null) written[out] = commented.attrs
        fun add(child: KiteXmlNode) {
            out.children.add(child)
            if (link && child !is KiteXmlNode.Element) leafParents[child] = out
        }
        // A snapshot is what the layout reads, and the layout recurses once per level, so it obeys the
        // parser's limit: the elements below the last level move up to it, in order, each keeping its
        // text, as HtmlParser moves them. A script could build a tree of any depth, and the snapshot
        // and the layout of a 30,000-level chapter overflowed the stack (#955).
        if (!link && depth >= io.github.yuroyami.kitepdf.epub.HtmlParser.MAX_DEPTH - 1) {
            flattenInto(out, el, from, to)
            return out
        }
        val shape = commented?.children?.takeIf { sameExceptComments(it, el.children) }
        if (shape == null) {
            for (c in el.children) when (c) {
                is KiteXmlNode.Element -> add(copy(c, out, from, to, link, depth = depth + 1))
                is KiteXmlNode.Text -> add(KiteXmlNode.Text(c.text))
                is KiteXmlNode.Comment -> if (link) add(KiteXmlNode.Comment(c.text))
            }
        } else {
            var next = 0
            for (c in shape) when (c) {
                is KiteXmlNode.Comment -> add(KiteXmlNode.Comment(c.text))
                is KiteXmlNode.Element -> add(copy(el.children[next++] as KiteXmlNode.Element, out, from, to, link, c))
                is KiteXmlNode.Text -> add(KiteXmlNode.Text((el.children[next++] as KiteXmlNode.Text).text))
            }
        }
        return out
    }

    /**
     * The subtree below [el] copied into [cap] with no element deeper than it: each element becomes a
     * child of [cap], in document order, and each text goes to the copy of its own parent. A loop and
     * a stack of its own walk the tree, so its depth costs no call stack (#955).
     */
    private fun flattenInto(
        cap: KiteXmlNode.Element,
        el: KiteXmlNode.Element,
        from: HashMap<KiteXmlNode.Element, KiteXmlNode.Element>,
        to: HashMap<KiteXmlNode.Element, KiteXmlNode.Element>,
    ) {
        // Each entry is an original element, its copy, and the index of its next child to visit.
        val stack = ArrayList<Triple<KiteXmlNode.Element, KiteXmlNode.Element, IntArray>>()
        stack.add(Triple(el, cap, intArrayOf(0)))
        while (stack.isNotEmpty()) {
            val (original, copied, next) = stack.last()
            if (next[0] >= original.children.size) { stack.removeAt(stack.lastIndex); continue }
            when (val c = original.children[next[0]++]) {
                is KiteXmlNode.Text -> copied.children.add(KiteXmlNode.Text(c.text))
                is KiteXmlNode.Element -> {
                    val moved = KiteXmlNode.Element(c.tag, c.attrs)
                    moved.parent = cap
                    from[moved] = c; to[c] = moved
                    cap.children.add(moved)
                    val shown = shownFor(c)
                    if (shown != null) {
                        shown.putInto(moved)
                    } else {
                        stack.add(Triple(c, moved, intArrayOf(0)))
                    }
                }
                is KiteXmlNode.Comment -> {}
            }
        }
    }

    /** What a page shows for an element instead of its children: one node, under the state [state] with [value], which marks it for the layout. */
    class Shown(private val state: String, private val value: String, private val content: KiteXmlNode) {
        fun putInto(el: KiteXmlNode.Element) {
            el.attrs = el.attrs + (FormStates.STATE + state to value)
            if (content is KiteXmlNode.Element) content.parent = el
            el.children.add(content)
        }
    }

    /** What a form control shows, or null for an element that shows its own children (#1280). */
    var controlContent: ((KiteXmlNode.Element) -> Shown?)? = null

    private fun shownFor(el: KiteXmlNode.Element): Shown? =
        canvasContent?.invoke(el)?.let { Shown(CANVAS_STATE, "", it) } ?: controlContent?.invoke(el)

    /** Whether [commented] is [plain] with comments among it: the same elements by tag and texts, in order. */
    private fun sameExceptComments(commented: List<KiteXmlNode>, plain: List<KiteXmlNode>): Boolean {
        var next = 0
        for (c in commented) {
            if (c is KiteXmlNode.Comment) continue
            val p = plain.getOrNull(next++) ?: return false
            val same = when (c) {
                is KiteXmlNode.Element -> p is KiteXmlNode.Element && p.tag == c.tag
                is KiteXmlNode.Text -> p is KiteXmlNode.Text && p.text == c.text
                is KiteXmlNode.Comment -> false
            }
            if (!same) return false
        }
        return next == plain.size
    }

    companion object {
        /** The elements whose `name` is a property of the document, and of the window (HTML, 3.1.7 and 7.2.2.3; #1263). */
        private val DOCUMENT_NAMED = setOf("embed", "form", "iframe", "img", "object")
        private val WINDOW_NAMED = setOf("embed", "form", "img", "object")

        /** The most names that get a property, about 30 MB of the memory of a chapter's engine: past them a script finds an element by getElementById. */
        private const val MAX_NAMES = 100_000

        // The bits of compareDocumentPosition (DOM Standard, 4.4).
        private const val DISCONNECTED = 1
        const val PRECEDING = 2
        private const val FOLLOWING = 4
        const val CONTAINS = 8
        const val CONTAINED_BY = 16
        private const val IMPLEMENTATION_SPECIFIC = 32

        /** Up to how many children a look goes through all of them, with no place kept (#1253). */
        private const val SHORT_LIST = 16

        /** The state key that marks a canvas whose drawing a snapshot holds (#501). */
        const val CANVAS_STATE = "canvas"

        /** The state that marks a form control that shows its value, whose value names its look: `field`, `area`, `list`, `button` or `mark` (#1280). */
        const val CONTROL_STATE = "control"

        /** The elements whose tags a fragment ignores (HTML, 13.2.6.4.7). */
        private val IGNORED_IN_FRAGMENT = setOf("html", "head", "body")

        /** The elements whose start tag ends SVG or MathML content (HTML, 13.2.6.5). */
        private val ENDS_FOREIGN = setOf(
            "b", "big", "blockquote", "body", "br", "center", "code", "dd", "div", "dl", "dt", "em", "embed", "h1", "h2", "h3", "h4", "h5",
            "h6", "head", "hr", "i", "img", "li", "listing", "menu", "meta", "nobr", "ol", "p", "pre", "ruby", "s", "small", "span",
            "strong", "strike", "sub", "sup", "table", "tt", "u", "ul", "var",
        )

        const val FRAGMENT = "#document-fragment"
        const val DOCUMENT = "#document"

        const val XHTML_NS = "http://www.w3.org/1999/xhtml"
        const val SVG_NS = "http://www.w3.org/2000/svg"
        const val MATHML_NS = "http://www.w3.org/1998/Math/MathML"
        const val XML_NS = "http://www.w3.org/XML/1998/namespace"
        const val XMLNS_NS = "http://www.w3.org/2000/xmlns/"
        const val XLINK_NS = "http://www.w3.org/1999/xlink"

        /** The namespace of the element that stands for an XML parse error (HTML, 8.5.1). */
        const val PARSER_ERROR_NS = "http://www.mozilla.org/newlayout/xml/parsererror.xml"

        /** The MathML elements whose content is HTML's, its text integration points. */
        private val MATHML_TEXT = setOf("mi", "mo", "mn", "ms", "mtext")

        /** The names of SVG whose case HTML's parser restores, by their lowercased form. */
        private val SVG_TAG_CASE = listOf(
            "altGlyph", "altGlyphDef", "altGlyphItem", "animateColor", "animateMotion", "animateTransform", "clipPath", "feBlend",
            "feColorMatrix", "feComponentTransfer", "feComposite", "feConvolveMatrix", "feDiffuseLighting", "feDisplacementMap",
            "feDistantLight", "feDropShadow", "feFlood", "feFuncA", "feFuncB", "feFuncG", "feFuncR", "feGaussianBlur", "feImage",
            "feMerge", "feMergeNode", "feMorphology", "feOffset", "fePointLight", "feSpecularLighting", "feSpotLight", "feTile",
            "feTurbulence", "foreignObject", "glyphRef", "linearGradient", "radialGradient", "textPath",
        ).associateBy { it.lowercase() }

        /** The names of SVG's attributes whose case HTML's parser restores, by their lowercased form (13.2.6.3). */
        private val SVG_ATTRIBUTE_CASE = listOf(
            "attributeName", "attributeType", "baseFrequency", "baseProfile", "calcMode", "clipPathUnits", "diffuseConstant",
            "edgeMode", "filterUnits", "glyphRef", "gradientTransform", "gradientUnits", "kernelMatrix", "kernelUnitLength",
            "keyPoints", "keySplines", "keyTimes", "lengthAdjust", "limitingConeAngle", "markerHeight", "markerUnits",
            "markerWidth", "maskContentUnits", "maskUnits", "numOctaves", "pathLength", "patternContentUnits", "patternTransform",
            "patternUnits", "pointsAtX", "pointsAtY", "pointsAtZ", "preserveAlpha", "preserveAspectRatio", "primitiveUnits", "refX",
            "refY", "repeatCount", "repeatDur", "requiredExtensions", "requiredFeatures", "specularConstant", "specularExponent",
            "spreadMethod", "startOffset", "stdDeviation", "stitchTiles", "surfaceScale", "systemLanguage", "tableValues", "targetX",
            "targetY", "textLength", "viewBox", "viewTarget", "xChannelSelector", "yChannelSelector", "zoomAndPan",
        ).associateBy { it.lowercase() }

        private val VOID = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr")
        private val RAW_TEXT = setOf("script", "style")

        private fun escape(text: String, attribute: Boolean): String = buildString(text.length) {
            for (c in text) when (c) {
                '&' -> append("&amp;")
                '<' -> if (attribute) append(c) else append("&lt;")
                '>' -> if (attribute) append(c) else append("&gt;")
                '"' -> if (attribute) append("&quot;") else append(c)
                ' ' -> append("&nbsp;")
                else -> append(c)
            }
        }
    }
}
