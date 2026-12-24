package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import io.github.yuroyami.kitepdf.core.zip.ZipReader

/** A relationship of a part: its type, the part it leads to when it is in the package, and its element. */
internal class XpsRelation(val type: String, val target: String?, val element: XmlElement)

/**
 * The parts of a package to change, by their names as OPC compares them: without the case of ASCII
 * letters, decoded, and with the pieces of an interleaved part as one (ECMA-376 part 2, 6.2.2.3 and 7.3.4).
 * A part that is written becomes whole, in the place of its first piece.
 */
internal class XpsFiles(private val base: ZipReader) {
    val zip = ZipPackage(base)

    /** For each part, the entries that hold it, in order. */
    private val entries = LinkedHashMap<String, List<String>>()
    private val xml = LinkedHashMap<String, XmlDocument>()
    private val changed = LinkedHashSet<String>()

    init {
        val pieces = HashMap<String, ArrayList<Pair<Int, String>>>()
        for (name in base.names) {
            val piece = PIECE.matchEntire(name)
            if (piece != null) pieces.getOrPut(key(piece.groupValues[1])) { ArrayList() } += (piece.groupValues[2].toIntOrNull() ?: continue) to name
            else if (!name.endsWith("/")) entries[key(name)] = listOf(name)
        }
        for ((part, list) in pieces) if (part !in entries) entries[part] = list.sortedBy { it.first }.map { it.second }
    }

    val parts: Set<String> get() = entries.keys

    operator fun contains(part: String): Boolean = part.asciiLowercase() in entries

    fun read(part: String): ByteArray? {
        val key = part.asciiLowercase()
        if (key in changed) return xml[key]?.toByteArray()
        val names = entries[key] ?: return null
        if (names.size == 1) return zip.read(names[0])
        val chunks = names.map { zip.read(it) ?: return null }
        val out = ByteArray(chunks.sumOf { it.size })
        var at = 0
        for (c in chunks) { c.copyInto(out, at); at += c.size }
        return out
    }

    /** The markup of [part] to read, or null when it has none. Call [touch] after a change of it. */
    fun xml(part: String): XmlDocument? {
        val key = part.asciiLowercase()
        xml[key]?.let { return it }
        return read(part)?.let { runCatching { XmlDocument.parse(it) }.getOrNull() }?.also { xml[key] = it }
    }

    /** Says that the markup that [xml] gave for [part] is another now. */
    fun touch(part: String) { changed += part.asciiLowercase() }

    fun put(part: String, bytes: ByteArray) {
        val key = part.asciiLowercase()
        xml.remove(key); changed.remove(key)
        write(part, bytes)
    }

    fun put(part: String, document: XmlDocument) {
        put(part, document.toByteArray())
        xml[part.asciiLowercase()] = document
    }

    private fun write(part: String, bytes: ByteArray) {
        val key = part.asciiLowercase()
        val names = entries[key]
        when {
            names == null -> { zip.put(part, bytes); entries[key] = listOf(part) }
            names.size == 1 && !PIECE.matches(names[0]) -> zip.put(names[0], bytes)
            else -> {
                val whole = names[0].substringBeforeLast("/[")
                val at = zip.names.indexOf(names[0])
                for (n in names) zip.remove(n)
                zip.put(whole, bytes, index = at)
                entries[key] = listOf(whole)
            }
        }
    }

    fun remove(part: String) {
        val key = part.asciiLowercase()
        xml.remove(key); changed.remove(key)
        for (n in entries.remove(key).orEmpty()) zip.remove(n)
    }

    /** Writes the markup that changed. */
    fun flush() {
        for (key in changed.toList()) xml[key]?.let { write(key, it.toByteArray()) }
        changed.clear()
    }

    /* Relationships. */

    fun relations(part: String): List<XpsRelation> = xml(XpsRelationships.partOf(part))?.root?.childrenNamed("Relationship").orEmpty().map { e ->
        val target = if (e["TargetMode"].equals("External", ignoreCase = true)) null else resolvePart(part, e["Target"].orEmpty())
        XpsRelation(e["Type"].orEmpty(), target, e)
    }

    /** Adds a relationship from [part] to [target], unless it is there. */
    fun relate(part: String, type: String, target: String) {
        val existing = relations(part)
        if (existing.any { it.type == type && it.target.sameAs(target) }) return
        val rels = XpsRelationships.partOf(part)
        val ids = existing.mapTo(HashSet()) { it.element["Id"] }
        var n = existing.size + 1
        while ("R$n" in ids) n++
        val document = xml(rels) ?: XmlDocument.parse(XpsRelationships().toString()).also { put(rels, it); type(rels, XpsNames.TYPE_RELATIONSHIPS) }
        document.root.appendMarkup("<Relationship xmlns=\"${XpsNames.RELATIONSHIPS}\" Type=\"$type\" Target=\"${partUri(target)}\" Id=\"R$n\"/>".let { m ->
            // The declaration is there already in every package that is right.
            if (document.root.namespace == XpsNames.RELATIONSHIPS && document.root.prefix.isEmpty()) m.replace(" xmlns=\"${XpsNames.RELATIONSHIPS}\"", "") else m
        })
        touch(rels)
    }

    /** Takes the relationships of [part] out for which [test] holds. */
    fun unrelate(part: String, test: (XpsRelation) -> Boolean) {
        val gone = relations(part).filter(test)
        if (gone.isEmpty()) return
        val rels = XpsRelationships.partOf(part)
        for (r in gone) r.element.remove(ownLine = true)
        if (relations(part).isEmpty()) remove(rels) else touch(rels)
    }

    /* Content types (ECMA-376 part 2, 7.2.3). */

    fun typeOf(part: String): String? {
        val types = xml(CONTENT_TYPES)?.root ?: return null
        return types.childrenNamed("Override").firstOrNull { resolvePart("", it["PartName"].orEmpty()).sameAs(part) }?.get("ContentType")
            ?: types.childrenNamed("Default").firstOrNull { it["Extension"].equals(part.substringAfterLast('.'), ignoreCase = true) }?.get("ContentType")
    }

    /** Says that [part] is of [type], as a default for its extension when the package has none. */
    fun type(part: String, type: String) {
        if (typeOf(part).equals(type, ignoreCase = true)) return
        val document = xml(CONTENT_TYPES) ?: XmlDocument.parse("$XML_HEAD<Types xmlns=\"${XpsNames.TYPES}\"></Types>").also { put(CONTENT_TYPES, it) }
        val root = document.root
        val namespace = if (root.namespace == XpsNames.TYPES && root.prefix.isEmpty()) "" else " xmlns=\"${XpsNames.TYPES}\""
        val extension = part.substringAfterLast('/').substringAfterLast('.', "")
        val own = root.childrenNamed("Override").firstOrNull { resolvePart("", it["PartName"].orEmpty()).sameAs(part) }
        when {
            own != null -> own["ContentType"] = type
            extension.isEmpty() || extension == "xml" || root.childrenNamed("Default").any { it["Extension"].equals(extension, ignoreCase = true) } ->
                root.appendMarkup("<Override$namespace PartName=\"${partUri(part)}\" ContentType=\"$type\"/>")
            else -> root.appendMarkup("<Default$namespace Extension=\"$extension\" ContentType=\"$type\"/>")
        }
        touch(CONTENT_TYPES)
    }

    /** Takes out the types of parts that are not there any more, and those for which [test] holds. */
    fun pruneTypes(removed: Set<String>, test: (String) -> Boolean = { false }) {
        val root = xml(CONTENT_TYPES)?.root ?: return
        for (e in root.elements) {
            val part = e["PartName"]?.let { resolvePart("", it) }?.asciiLowercase()
            if (part in removed || e["ContentType"]?.let(test) == true) { e.remove(ownLine = true); touch(CONTENT_TYPES) }
        }
    }

    /* What a part needs. */

    /** The parts that [part] leads to, through its relationships and its markup. */
    fun references(part: String): Set<String> {
        val out = LinkedHashSet<String>()
        for (r in relations(part)) r.target?.let { out += it.asciiLowercase() }
        val type = typeOf(part).orEmpty()
        if (!type.startsWith(XpsNames.TYPE_XPS) && MARKUP.none { part.endsWith(it, ignoreCase = true) }) return out
        val text = read(part)?.let { TextEncoding.decode(it) } ?: return out
        for (m in REFERENCE.findAll(text)) {
            val value = m.groupValues[2].ifEmpty { m.groupValues[3] }.let { v -> if ('&' in v) XmlDocument.parse("<a b=${if ('"' in v) "'$v'" else "\"$v\""}/>").root["b"].orEmpty() else v }
            for (uri in urisIn(m.groupValues[1], value)) resolvePart(part, uri)?.let { out += it.asciiLowercase() }
        }
        return out
    }

    /** Everything that can be reached from [roots], with the relationship parts, and the roots themselves. */
    fun closure(roots: Collection<String>): Set<String> {
        val seen = LinkedHashSet<String>()
        val open = ArrayDeque(roots.map { it.asciiLowercase() })
        while (open.isNotEmpty()) {
            val part = open.removeFirst()
            if (!seen.add(part)) continue
            open += references(part)
        }
        return seen
    }

    private companion object {
        // JavaScript refuses a closing bracket without its backslash.
        val PIECE = Regex("""(.+)/\[(\d+)\](?:\.last)?\.piece""", RegexOption.IGNORE_CASE)
        val MARKUP = listOf(".fdseq", ".fdoc", ".fpage", ".dict")
        val REFERENCE = Regex("""[\s:](Source|ImageSource|FontUri|Fill|Stroke|Color)\s*=\s*(?:"([^"]*)"|'([^']*)')""")

        fun key(name: String): String = (resolvePart("", name) ?: name).asciiLowercase()
    }
}

/** [this] with the ASCII letters small, which is all that OPC folds. */
internal fun String.asciiLowercase(): String =
    if (none { it in 'A'..'Z' }) this else buildString(length) { for (c in this@asciiLowercase) append(if (c in 'A'..'Z') c + 32 else c) }

internal fun String?.sameAs(part: String): Boolean = this != null && asciiLowercase() == part.asciiLowercase()

/** The parts that the attribute [name] of XPS markup refers to: a font, an image, a dictionary, or a colour profile. */
internal fun urisIn(name: String, value: String): List<String> = when (name) {
    "Source" -> listOf(value)
    "FontUri" -> listOf(value.substringBefore('#'))
    "ImageSource" -> if (value.startsWith("{ColorConvertedBitmap")) value.removeSurrounding("{", "}").split(' ').drop(1).filter { it.isNotEmpty() } else listOf(value)
    "Fill", "Stroke", "Color" -> if (value.trimStart().startsWith("ContextColor")) value.trim().split(Regex("\\s+")).drop(1).take(1) else emptyList()
    else -> emptyList()
}

/** The attribute with each reference as [map] gives it. */
internal fun mapUris(name: String, value: String, map: (String) -> String?): String {
    var out = value
    for (uri in urisIn(name, value)) map(uri)?.let { out = out.replaceFirst(uri, it) }
    return out
}
