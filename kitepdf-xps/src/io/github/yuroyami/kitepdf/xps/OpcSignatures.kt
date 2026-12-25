package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteSignatureStatus
import io.github.yuroyami.kitepdf.core.crypto.XmlSignature
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureException
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureReference
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureResult
import io.github.yuroyami.kitepdf.core.crypto.XmlSignatureSource
import io.github.yuroyami.kitepdf.core.crypto.XmlSignedContent
import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalForm
import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalizer
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import io.github.yuroyami.kitepdf.core.xml.XmlInfoset
import io.github.yuroyami.kitepdf.core.xml.XmlInfosetException

/** The names of digital signatures in packages (ECMA-376 part 2, 10 and annex E). */
internal object OpcNames {
    const val REL_ORIGIN = XpsNames.REL_SIGNATURES + "origin"
    const val REL_SIGNATURE = XpsNames.REL_SIGNATURES + "signature"
    const val REL_CERTIFICATE = XpsNames.REL_SIGNATURES + "certificate"
    const val TYPE_ORIGIN = XpsNames.TYPE_SIGNATURE + "origin"
    const val TYPE_SIGNATURE = XpsNames.TYPE_SIGNATURE + "xmlsignature+xml"

    /** The namespace of the markup that OPC adds to a signature. */
    const val SIGNATURE_MARKUP = "http://schemas.openxmlformats.org/package/2006/digital-signature"
    const val RELATIONSHIPS_TRANSFORM = "http://schemas.openxmlformats.org/package/2006/RelationshipTransform"
    const val MARKUP_COMPATIBILITY = "http://schemas.openxmlformats.org/markup-compatibility/2006"
    const val PACKAGE_OBJECT = "idPackageObject"
    const val SIGNATURE_TIME = "idSignatureTime"
    const val TYPE_OBJECT = "http://www.w3.org/2000/09/xmldsig#Object"
}

private fun malformed(message: String): Nothing = throw XmlSignatureException(KiteSignatureStatus.Malformed, message)

private fun unsupported(message: String): Nothing = throw XmlSignatureException(KiteSignatureStatus.Unsupported, message)

/** One relationship, with the part that it leads to, or null when it leaves the package. */
internal class OpcRelationship(val id: String, val type: String, val written: String, val mode: String, val target: String?)

/** The relationships of one part, read strictly: what a signature covers must mean one thing. */
internal class OpcRelationships(val all: List<OpcRelationship>) {

    /**
     * The canonical form of the relationships whose Id is in [ids] or whose type is in [types], without
     * regard to the case of ASCII letters (ECMA-376 part 2, 10.6). A canonicalization that follows
     * leaves it as it is.
     */
    fun transformed(ids: Set<String>, types: Set<String>): ByteArray {
        val xml = buildString {
            append("<Relationships xmlns=\"").append(XpsNames.RELATIONSHIPS).append("\">")
            for (r in selected(ids, types).sortedWith { a, b -> XmlCanonicalizer.compareCodePoints(a.id, b.id) }) {
                append("<Relationship Id=\"").append(XmlEscape.attribute(r.id)).append("\" Target=\"").append(XmlEscape.attribute(r.written))
                append("\" TargetMode=\"").append(XmlEscape.attribute(r.mode)).append("\" Type=\"").append(XmlEscape.attribute(r.type)).append("\"/>")
            }
            append("</Relationships>")
        }
        return XmlCanonicalizer.canonicalize(XmlInfoset.parse(xml), XmlCanonicalForm.Xml10)
    }

    fun selected(ids: Set<String>, types: Set<String>): List<OpcRelationship> {
        val smallIds = ids.mapTo(HashSet()) { it.asciiLowercase() }
        val smallTypes = types.mapTo(HashSet()) { it.asciiLowercase() }
        return all.filter { it.id.asciiLowercase() in smallIds || it.type.asciiLowercase() in smallTypes }
    }

    companion object {
        /** The relationships in [bytes], the relationships part of [source]. */
        fun parse(bytes: ByteArray, source: String): OpcRelationships {
            val part = XpsRelationships.partOf(source)
            val root = parseXml(bytes, part).root
            if (!root.isNamed(XpsNames.RELATIONSHIPS, "Relationships")) malformed("$part holds no relationships")
            val ids = HashSet<String>()
            return OpcRelationships(root.elements.map { e ->
                // 10.6, step 1 processes markup compatibility here. No writer known uses it in this part, so KitePDF does not.
                if (!e.isNamed(XpsNames.RELATIONSHIPS, "Relationship") || root.attributes.isNotEmpty() || e.attributes.any { it.namespace.isNotEmpty() || it.name !in ATTRIBUTES }) {
                    unsupported("$part has markup beside its relationships, which KitePDF does not read")
                }
                val id = e.attribute("Id") ?: malformed("a relationship of $part has no Id")
                if (!ids.add(id)) malformed("two relationships of $part have the Id $id")
                val mode = e.attribute("TargetMode") ?: "Internal"
                val target = e.attribute("Target").orEmpty()
                OpcRelationship(id, e.attribute("Type").orEmpty(), target, mode, if (mode.equals("External", ignoreCase = true)) null else resolvePart(source, target))
            })
        }

        private val ATTRIBUTES = setOf("Id", "Type", "Target", "TargetMode")
    }
}

internal fun parseXml(bytes: ByteArray, part: String): XmlInfoset = try {
    XmlInfoset.parse(bytes)
} catch (e: XmlInfosetException) {
    throw XmlSignatureException(if (e.unsupported) KiteSignatureStatus.Unsupported else KiteSignatureStatus.Malformed, "$part: ${e.message}")
}

/**
 * The parts of a package as a signature names them. [read] is the function that the pages are read
 * with, so that what is checked is what is shown.
 */
internal class OpcParts(names: Collection<String>, val read: (part: String) -> ByteArray?) {
    /** Each part by its name without case, as it is written. */
    private val written = LinkedHashMap<String, String>()

    /** Why no name in the package can be trusted to mean one part, or null (ECMA-376 part 2, 6.2.2.3 and 7.3.4). */
    val problem: String?

    init {
        var doubled: String? = null
        val pieces = HashSet<String>()
        val whole = HashSet<String>()
        for (name in names) {
            if (name.endsWith("/")) continue
            val piece = PIECE.matchEntire(name)
            val base = piece?.groupValues?.get(1) ?: name
            val part = resolvePart("", base) ?: base
            val key = part.lowercase()
            val fresh = if (piece != null) pieces.add(key + "/" + piece.groupValues[2].trimStart('0')) && key !in whole
            else whole.add(key) && key !in written
            if (!fresh) doubled = part
            if (key !in written) written[key] = part
        }
        problem = doubled?.let { "the package holds the part $it twice" }
    }

    operator fun contains(part: String): Boolean = part.lowercase() in written

    /** [part] as the package writes its name. */
    fun nameOf(part: String): String = written[part.lowercase()] ?: part

    private val types: Pair<Map<String, String>, Map<String, String>> by lazy {
        val root = parseXml(read(CONTENT_TYPES) ?: malformed("the package has no $CONTENT_TYPES"), CONTENT_TYPES).root
        val overrides = HashMap<String, String>()
        val defaults = HashMap<String, String>()
        for (e in root.elements) {
            val type = e.attribute("ContentType").orEmpty()
            val previous = if (e.isNamed(XpsNames.TYPES, "Override")) {
                val part = resolvePart("", e.attribute("PartName").orEmpty()) ?: continue
                overrides.put(part.lowercase(), type)
            } else {
                defaults.put(e.attribute("Extension").orEmpty().lowercase(), type)
            }
            if (previous != null && !previous.equals(type, ignoreCase = true)) malformed("the package gives a part two types")
        }
        overrides to defaults
    }

    /** The media type of [part] (ECMA-376 part 2, 7.2.3), or null. */
    fun typeOf(part: String): String? = types.first[part.lowercase()] ?: types.second[part.substringAfterLast('/').substringAfterLast('.', "").lowercase()]

    private val relationships = HashMap<String, OpcRelationships>()

    /** The relationships of [part], which are none when it has no relationships part. The empty name is the package. */
    fun relationshipsOf(part: String): OpcRelationships = relationships.getOrPut(part.lowercase()) {
        val rels = XpsRelationships.partOf(part)
        if (rels !in this) OpcRelationships(emptyList())
        else OpcRelationships.parse(read(rels) ?: malformed("$rels cannot be read"), part)
    }

    companion object {
        private val PIECE = Regex("""(.+)/\[(\d+)\](?:\.last)?\.piece""", RegexOption.IGNORE_CASE)

        /** The part whose relationships [rels] holds, or null when that is no relationships part. */
        fun sourceOf(rels: String): String? {
            val file = rels.substringAfterLast('/')
            val folder = rels.substringBeforeLast('/', "")
            if (!file.endsWith(".rels", ignoreCase = true) || !folder.substringAfterLast('/').equals("_rels", ignoreCase = true)) return null
            val base = folder.substringBeforeLast('/', "")
            return (if (base.isEmpty()) "" else "$base/") + file.dropLast(5)
        }
    }
}

/** The references of a signature in a package (ECMA-376 part 2, 10.5.7.3). */
internal class OpcSignatureSource(private val parts: OpcParts) : XmlSignatureSource {
    override fun resolve(uri: String): XmlSignedContent {
        if (!uri.startsWith('/') || uri.startsWith("//")) unsupported("the signature covers $uri, which is outside the package")
        val path = uri.substringBefore('?')
        val query = uri.substringAfter('?', "")
        if ('#' in uri || path.split('/').drop(1).any { it.isEmpty() || it == "." || it == ".." }) malformed("the signature covers $uri, which is no name of a part")
        val part = resolvePart("", path) ?: malformed("the signature covers $uri, which is no name of a part")
        if (!query.startsWith("ContentType=")) malformed("the signature names $part without its type")
        // The letter in front keeps the type from being read as an address. The rest is decoded as a name is.
        val type = resolvePart("", "x" + query.removePrefix("ContentType="))?.drop(1) ?: malformed("the signature names $part with a type that does not read")
        if (part !in parts) return XmlSignedContent.Missing(part)
        val name = parts.nameOf(part)
        val actual = parts.typeOf(part)
        val changed = if (actual.equals(type, ignoreCase = true)) null else "the type of $name changed after signing"
        return XmlSignedContent.Found(name, problem = changed) { parts.read(part) }
    }

    override fun transform(transform: XmlInfoset.Element, content: XmlSignedContent.Found, bytes: ByteArray): ByteArray? {
        val (ids, types) = selectionOf(transform) ?: return null
        val source = OpcParts.sourceOf(content.name) ?: malformed("the relationships transform is used on ${content.name}")
        return OpcRelationships.parse(bytes, source).transformed(ids, types)
    }

    companion object {
        /** The Ids and the types that a relationships transform selects, or null for another transform. */
        fun selectionOf(transform: XmlInfoset.Element): Pair<Set<String>, Set<String>>? {
            if (transform.attribute("Algorithm") != OpcNames.RELATIONSHIPS_TRANSFORM) return null
            val ids = HashSet<String>()
            val types = HashSet<String>()
            for (e in transform.elements) when {
                e.isNamed(OpcNames.SIGNATURE_MARKUP, "RelationshipReference") -> ids += e.attribute("SourceId") ?: malformed("a RelationshipReference has no SourceId")
                e.isNamed(OpcNames.SIGNATURE_MARKUP, "RelationshipsGroupReference") -> types += e.attribute("SourceType") ?: malformed("a RelationshipsGroupReference has no SourceType")
                else -> unsupported("the relationships transform holds a ${e.name}")
            }
            return ids to types
        }
    }
}

/** The signature part [part] of a package, with what OPC says about its markup (ECMA-376 part 2, 10.5). */
internal class OpcSignature(val part: String, document: XmlInfoset) {
    val xml: XmlSignature = XmlSignature(document, document.root)
    private val packageObject: XmlInfoset.Element

    /** The references that the signature makes to parts, whether they hold or not. */
    val references: List<XmlInfoset.Element>

    /** The time that the signer states, in seconds since 1970 in UTC, or null when it does not read. */
    val time: Long?

    init {
        if (document.hasDoctype) malformed("$part has a document type declaration, which no part of a package has")
        packageObject = xml.objects.filter { it.attribute("Id") == OpcNames.PACKAGE_OBJECT }.singleOrNull()
            ?: malformed("the signature has no single object ${OpcNames.PACKAGE_OBJECT}")
        val inside = packageObject.elements
        if (inside.size != 2 || !inside[0].isNamed(XmlSignature.NAMESPACE, "Manifest") || !inside[1].isNamed(XmlSignature.NAMESPACE, "SignatureProperties")) {
            malformed("the object ${OpcNames.PACKAGE_OBJECT} does not hold a Manifest and SignatureProperties")
        }
        references = inside[0].elements
        val stated = inside[1].elements(XmlSignature.NAMESPACE, "SignatureProperty").filter { it.attribute("Id") == OpcNames.SIGNATURE_TIME }.singleOrNull()
            ?: malformed("the signature states no single time")
        time = stated.elements(OpcNames.SIGNATURE_MARKUP, "SignatureTime").singleOrNull()
            ?.elements(OpcNames.SIGNATURE_MARKUP, "Value")?.singleOrNull()?.text?.trim()?.let(XpsMetadata::seconds)
    }

    /** Checks the signature by XML Signature and by OPC, without the signing policy of a format. */
    fun verify(parts: OpcParts): XmlSignatureResult {
        parts.problem?.let { malformed(it) }
        val certificates = parts.relationshipsOf(part).all.filter { it.type == OpcNames.REL_CERTIFICATE }.mapNotNull { r -> r.target?.let(parts.read) }
        val result = xml.verify(OpcSignatureSource(parts), certificates)
        if (result.references.isNotEmpty() && result.references.count { it.manifest == null && it.element === packageObject } != 1) {
            malformed("the signature does not cover its own list of parts")
        }
        return result
    }

    /** The references of [result] to parts that the signature covers by its own list. */
    fun covered(result: XmlSignatureResult): List<XmlSignatureReference> =
        result.references.filter { it.manifest?.parent === packageObject && it.name != null }
}

/** The markup of the package object of a signature (ECMA-376 part 2, 10.5.12.2), in the namespace of XML signatures. */
internal fun packageObjectMarkup(references: List<String>, signatureId: String, time: String): String = buildString {
    append("<Manifest>")
    references.forEach(::append)
    append("</Manifest><SignatureProperties><SignatureProperty Id=\"").append(OpcNames.SIGNATURE_TIME).append("\" Target=\"#").append(XmlEscape.attribute(signatureId))
    append("\"><SignatureTime xmlns=\"").append(OpcNames.SIGNATURE_MARKUP).append("\"><Format>YYYY-MM-DDThh:mm:ssTZD</Format><Value>").append(time)
    append("</Value></SignatureTime></SignatureProperty></SignatureProperties>")
}

/** A reference to [part] of [type], with the relationships of [relationshipTypes] selected when it is a relationships part. */
internal fun partReferenceMarkup(part: String, type: String, digestAlgorithm: String, digest: String, relationshipTypes: Collection<String>?): String = buildString {
    append("<Reference URI=\"").append(XmlEscape.attribute(partUri(part) + "?ContentType=" + escapeUri(type, keep = "/+=;"))).append("\">")
    if (relationshipTypes != null) {
        append("<Transforms><Transform Algorithm=\"").append(OpcNames.RELATIONSHIPS_TRANSFORM).append("\">")
        for (t in relationshipTypes) {
            append("<RelationshipsGroupReference xmlns=\"").append(OpcNames.SIGNATURE_MARKUP).append("\" SourceType=\"").append(XmlEscape.attribute(t)).append("\"/>")
        }
        append("</Transform><Transform Algorithm=\"").append(XmlCanonicalForm.Xml10.uri).append("\"/></Transforms>")
    }
    append("<DigestMethod Algorithm=\"").append(digestAlgorithm).append("\"/><DigestValue>").append(digest).append("</DigestValue></Reference>")
}
