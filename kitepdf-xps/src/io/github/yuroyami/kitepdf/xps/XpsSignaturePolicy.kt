package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureReference
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.core.xml.XmlInfoset

/**
 * What the signing policy of ECMA-388, 17.2.1.1 says about the document in a package: which parts and
 * relationships a signature must cover, which it may, and so which it must not. The rules are read for
 * both flavours alike.
 */
internal class XpsSignaturePolicy(private val parts: OpcParts, private val sequencePart: String) {

    /** A relationship and the part that it starts at, which is empty for the package. */
    class Relation(val source: String, val relationship: OpcRelationship) {
        val key: Pair<String, String> get() = source.lowercase() to relationship.id
    }

    /** Rule 1: the parts that a signature must cover, in the order of the document. */
    val required = LinkedHashSet<String>()

    /** Rule 3: the relationships that it must cover. */
    val requiredRelations = ArrayList<Relation>()

    /** Rule 2: the parts that it may cover. */
    private val optional = HashSet<String>()

    /** Rule 4: the relationships that it must cover when it covers what they lead to. */
    val conditionalRelations = ArrayList<Relation>()

    /** Rule 5: the relationships to the signatures, which it covers together or not at all. */
    val signatureRelations = ArrayList<Relation>()

    /** What the pages use although no relationship says so, so that no signature covers it. */
    val unrelated = LinkedHashSet<String>()

    /** Whether the package says itself that [sequencePart] is the document. */
    var hasStart = false
        private set

    private val requiredKeys = HashSet<String>()

    init {
        relations("") { r, kind ->
            when {
                kind == XpsNames.FIXED -> {
                    requiredRelations += r
                    if (r.relationship.target?.lowercase() == sequencePart.lowercase()) hasStart = true
                }
                r.relationship.type == XpsNames.REL_THUMBNAIL -> require(r)
                XpsNames.isCoreProperties(r.relationship.type) -> allow(r)
                r.relationship.type == OpcNames.REL_ORIGIN -> {
                    allow(r)
                    relations(r.relationship.target ?: return@relations) { s, _ ->
                        if (s.relationship.type == OpcNames.REL_SIGNATURE) {
                            signatureRelations += s
                            relations(s.relationship.target ?: return@relations) { c, _ -> if (c.relationship.type == OpcNames.REL_CERTIFICATE) allow(c) }
                        }
                    }
                }
                else -> ticket(r, kind)
            }
        }
        require(sequencePart)
        relations(sequencePart) { r, kind -> ticket(r, kind) }
        // The same reading as the pages get, so that what is shown and what is signed are the same documents.
        for (document in sources(sequencePart, "documentreference")) {
            if (!require(document)) continue
            relations(document) { r, kind ->
                when (kind) {
                    XpsNames.STRUCTURE, SIGNATURE_DEFINITIONS -> require(r)
                    XpsNames.RESTRICTED_FONT -> requiredRelations += r
                    else -> ticket(r, kind)
                }
            }
            for (page in sources(document, "pagecontent")) {
                if (!require(page)) continue
                relations(page) { r, kind ->
                    when {
                        kind == XpsNames.RESOURCE || kind == XpsNames.FRAGMENTS || r.relationship.type == XpsNames.REL_THUMBNAIL -> require(r)
                        else -> ticket(r, kind)
                    }
                }
                collect(page, unrelated)
            }
        }
        // A font that one page has no relationship to is signed all the same when another page has one.
        unrelated.removeAll { it.lowercase() in requiredKeys }
    }

    private inline fun relations(source: String, use: (Relation, kind: String?) -> Unit) {
        for (r in parts.relationshipsOf(source).all) use(Relation(source, r), kindOf(r.type))
    }

    /** Adds [part] to the ones that must be signed. False when it is among them already. */
    private fun require(part: String): Boolean {
        if (!requiredKeys.add(part.lowercase())) return false
        required += parts.nameOf(part)
        return true
    }

    private fun require(r: Relation) {
        requiredRelations += r
        r.relationship.target?.let(::require)
    }

    private fun allow(r: Relation) {
        conditionalRelations += r
        r.relationship.target?.let { optional += it.lowercase() }
    }

    private fun ticket(r: Relation, kind: String?) {
        if (kind == XpsNames.PRINT_TICKET || kind == DISCARD_CONTROL) allow(r)
    }

    private fun tags(part: String): KiteXmlNode.Element? = parts.read(part)?.let { bytes ->
        runCatching { KiteXml.parse(TextEncoding.decode(bytes)).elements().firstOrNull() }.getOrNull()
    }

    private fun sources(part: String, tag: String): List<String> =
        tags(part)?.elements().orEmpty().filter { it.tag == tag }.mapNotNull { resolvePart(part, it.attrs["source"].orEmpty()) }

    /** The fonts, pictures, colour profiles and dictionaries that the markup of [part] uses, and those that its dictionaries use. */
    private fun collect(part: String, into: LinkedHashSet<String>) {
        val open = arrayListOf(part)
        val seen = hashSetOf(part.lowercase())
        while (open.isNotEmpty()) {
            val from = open.removeAt(open.lastIndex)
            val stack = arrayListOf(tags(from) ?: continue)
            while (stack.isNotEmpty()) {
                val e = stack.removeAt(stack.lastIndex)
                stack += e.elements()
                for ((attribute, name) in ATTRIBUTES) for (uri in urisIn(name, e.attrs[attribute] ?: continue)) {
                    val used = resolvePart(from, uri) ?: continue
                    if (!seen.add(used.lowercase())) continue
                    into += used
                    if (attribute == "source") open += used
                }
            }
        }
    }

    /** Whether a signature may cover [part] itself (rules 1 and 2). */
    fun allows(part: String): Boolean = part.lowercase().let { it in requiredKeys || it in optional }

    /**
     * What is wrong with what a signature covers. [covered] are its references to parts, each of which holds.
     */
    fun judge(covered: List<XmlSignatureReference>): Verdict {
        val partsSigned = HashSet<String>()
        val relationsSigned = HashSet<Pair<String, String>>()
        val single = ArrayList<String>()
        for (reference in covered) {
            val name = reference.name ?: continue
            val source = OpcParts.sourceOf(name)
            if (source == null) { partsSigned += name.lowercase(); continue }
            val relationships = parts.relationshipsOf(source)
            val selection = reference.transforms.firstNotNullOfOrNull(OpcSignatureSource::selectionOf)
            // Without the transform the part is signed as a whole, with every relationship in it.
            for (r in selection?.let { (ids, types) -> relationships.selected(ids, types) } ?: relationships.all) relationsSigned += source.lowercase() to r.id
            if (selection != null) for (r in relationships.selected(selection.first, emptySet())) if (r.type == OpcNames.REL_SIGNATURE) single += r.id
        }
        val known = (requiredRelations + conditionalRelations + signatureRelations).mapTo(HashSet()) { it.key }
        val foreignPart = covered.mapNotNull { it.name }.firstOrNull { OpcParts.sourceOf(it) == null && !allows(it) }
        val foreignRelation = relationsSigned.firstOrNull { it !in known }
        val signatures = signatureRelations.count { it.key in relationsSigned }
        val incompliant = when {
            foreignPart != null -> "the signature covers $foreignPart, which the signing policy of XPS does not allow"
            foreignRelation != null -> "the signature covers the relationship ${foreignRelation.second} of ${nameOfSource(foreignRelation.first)}, which the signing policy of XPS does not allow"
            single.isNotEmpty() || signatures != 0 && signatures != signatureRelations.size -> "the signature covers a relationship to a signature by itself, which the signing policy of XPS does not allow"
            else -> null
        }
        val left = required.filter { it.lowercase() !in partsSigned }
        val leftRelation = requiredRelations.firstOrNull { it.key !in relationsSigned }
            ?: conditionalRelations.firstOrNull { it.key !in relationsSigned && it.relationship.target?.lowercase() in partsSigned }
        val broken = when {
            !hasStart -> "no relationship of the package says that ${parts.nameOf(sequencePart)} is the document"
            left.isNotEmpty() -> "the signature does not cover ${left.first()}, which belongs to the document"
            leftRelation != null -> "the signature does not cover the relationship ${leftRelation.relationship.id} of ${nameOfSource(leftRelation.source)}"
            else -> null
        }
        return Verdict(incompliant, broken, left)
    }

    /** What [judge] finds: why the signature breaks a rule about what it must not cover, or one about what it must, or null for neither. */
    class Verdict(val incompliant: String?, val broken: String?, val unsigned: List<String>)

    private fun nameOfSource(source: String) = if (source.isEmpty()) "the package" else parts.nameOf(source)

    /** Every relationships part whose relationships [relations] are, with their types, in the order of the document. */
    fun selections(relations: List<Relation>): Map<String, Set<String>> {
        val out = LinkedHashMap<String, LinkedHashSet<String>>()
        for (r in relations) out.getOrPut(r.source) { LinkedHashSet() } += r.relationship.type
        return out
    }

    /**
     * What in the parts that must be signed comes from markup compatibility and is not understood, or
     * null (M10.12 and M10.15). KitePDF reads no alternate content, so it understands none.
     */
    fun unknownMarkup(): String? {
        for (part in required) {
            if (parts.typeOf(part)?.let { it.startsWith(XpsNames.TYPE_XPS, ignoreCase = true) || it.startsWith("application/oxps-", ignoreCase = true) } != true) continue
            val bytes = parts.read(part) ?: continue
            val text = TextEncoding.decode(bytes)
            if ("markup-compatibility" !in text && !HIDDEN_NAMESPACE.containsMatchIn(text)) continue
            val root = parseXml(bytes, part).root
            for (e in root.descendants()) {
                if (!knows(e.namespace)) return "$part has the element ${e.name} of ${e.namespace.ifEmpty { "no namespace" }}"
                e.attributes.firstOrNull { it.namespace.isNotEmpty() && !knows(it.namespace) && !(it.namespace == OpcNames.MARKUP_COMPATIBILITY && it.name == "Ignorable") }
                    ?.let { return "$part has the attribute ${it.name} of ${it.namespace}" }
            }
        }
        return null
    }

    companion object {
        const val SIGNATURE_DEFINITIONS = "signature-definitions"
        const val DISCARD_CONTROL = "discard-control"

        /** The attributes of the parsed markup that name parts, with the names that [urisIn] takes. */
        private val ATTRIBUTES = listOf(
            "source" to "Source", "imagesource" to "ImageSource", "fonturi" to "FontUri", "fill" to "Fill", "stroke" to "Stroke", "color" to "Color",
        )

        private val HIDDEN_NAMESPACE = Regex("""xmlns[^=>]*=\s*(?:"[^"]*&|'[^']*&)""")

        /** The kind of an XPS relationship [type] without the namespace of its flavour, or null for one that XPS does not define. */
        fun kindOf(type: String): String? = XpsFlavor.entries.firstOrNull { type.startsWith(it.namespace + "/") }?.let { type.substring(it.namespace.length + 1) }

        private fun knows(namespace: String): Boolean = namespace == "http://www.w3.org/XML/1998/namespace" ||
            XpsFlavor.entries.any { namespace == it.namespace || namespace.startsWith(it.namespace + "/") }
    }
}
