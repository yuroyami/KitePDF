package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.CivilTime
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlEscape

/**
 * The core properties of a package (ECMA-376 part 2, 11): what an app shows about a document before
 * it opens it. A property that is null, or a list that is empty, is not in the file.
 */
public class XpsMetadata {
    public var title: String? = null
    public var subject: String? = null

    /** The people who made the document. The package has one line for them, with `; ` between the names. */
    public val authors: MutableList<String> = ArrayList()

    /** The words to find it by. */
    public val keywords: MutableList<String> = ArrayList()
    public var description: String? = null
    public var category: String? = null

    /** The BCP 47 tag of the language, such as `en-GB`. A new page takes it when the page names none of its own. */
    public var language: String? = null
    public var lastModifiedBy: String? = null

    /** The number of times it was saved, or whatever a producer counts here. */
    public var revision: String? = null
    public var version: String? = null
    public var identifier: String? = null

    /** What stage it is in, such as `Draft` or `Final`. */
    public var contentStatus: String? = null

    /** When it was made, in seconds since 1970 UTC. No writer here looks at the clock on its own. */
    public var created: Long? = null

    /** When it was last changed, in seconds since 1970 UTC. */
    public var modified: Long? = null

    /** When it was last printed, in seconds since 1970 UTC. */
    public var lastPrinted: Long? = null

    internal fun texts(): List<Pair<String, String?>> = listOf(
        "category" to category, "contentStatus" to contentStatus, "dcterms:created" to created?.let(::time),
        "dc:creator" to authors.filter { it.isNotBlank() }.joinToString("; ").ifEmpty { null },
        "dc:description" to description, "dc:identifier" to identifier,
        "keywords" to keywords.filter { it.isNotBlank() }.joinToString("; ").ifEmpty { null },
        "dc:language" to language, "lastModifiedBy" to lastModifiedBy, "lastPrinted" to lastPrinted?.let(::time),
        "dcterms:modified" to modified?.let(::time), "revision" to revision, "dc:subject" to subject, "dc:title" to title, "version" to version,
    )

    /** The part of a new package, or null when no property is set. */
    internal fun toXml(): String? {
        val set = texts().filter { it.second != null }
        if (set.isEmpty()) return null
        return buildString {
            append(XML_HEAD).append("<cp:coreProperties xmlns:cp=\"").append(XpsNames.CORE_PROPERTIES).append("\" xmlns:dc=\"").append(DC)
                .append("\" xmlns:dcterms=\"").append(TERMS).append("\" xmlns:xsi=\"").append(XSI).append("\">")
            for ((name, text) in set) {
                val tag = if (':' in name) name else "cp:$name"
                append('<').append(tag)
                if (name.startsWith("dcterms:")) append(" xsi:type=\"dcterms:W3CDTF\"")
                append('>').append(XmlEscape.text(text!!)).append("</").append(tag).append('>')
            }
            append("</cp:coreProperties>")
        }
    }

    /** Puts what differs from [before] into the part [xml], and leaves the rest of it as it is. */
    internal fun writeInto(xml: XmlDocument, before: XpsMetadata) {
        val old = before.texts().toMap()
        for ((name, text) in texts()) {
            if (old[name] == text) continue
            val local = name.substringAfter(':')
            val element = xml.root.child(local)
            when {
                text == null -> element?.remove(ownLine = true)
                element != null -> element.text = text
                else -> {
                    val namespace = when {
                        name.startsWith("dc:") -> DC
                        name.startsWith("dcterms:") -> TERMS
                        else -> XpsNames.CORE_PROPERTIES
                    }
                    // The prefix that the part has for the namespace, or one that the element declares.
                    val prefix = xml.root.attributes.entries.firstOrNull { (k, v) -> v == namespace && (k == "xmlns" || k.startsWith("xmlns:")) }?.key?.removePrefix("xmlns")?.removePrefix(":")
                    val tag = when (prefix) { null -> "k:$local"; "" -> local; else -> "$prefix:$local" }
                    val new = XmlElement(tag, "xmlns:k" to namespace.takeIf { prefix == null })
                    if (namespace == TERMS) {
                        val terms = if (prefix.isNullOrEmpty()) "k" else prefix
                        if (prefix == "") new["xmlns:k"] = TERMS
                        new["xmlns:xsi"] = XSI
                        new["xsi:type"] = "$terms:W3CDTF"
                    }
                    new.text = text
                    xml.root.append(new, ownLine = true)
                }
            }
        }
    }

    internal companion object {
        const val DC = "http://purl.org/dc/elements/1.1/"
        const val TERMS = "http://purl.org/dc/terms/"
        const val XSI = "http://www.w3.org/2001/XMLSchema-instance"

        private fun time(seconds: Long): String = CivilTime.of(seconds).toString()

        fun read(xml: XmlDocument): XpsMetadata = XpsMetadata().apply {
            fun text(name: String): String? = xml.root.child(name)?.text?.trim()?.ifEmpty { null }
            title = text("title"); subject = text("subject"); description = text("description"); category = text("category")
            language = text("language"); lastModifiedBy = text("lastModifiedBy"); revision = text("revision")
            version = text("version"); identifier = text("identifier"); contentStatus = text("contentStatus")
            // One line holds every author. A name can have a comma of its own, as in "Lovelace, Ada".
            text("creator")?.split(';')?.mapNotNullTo(authors) { it.trim().ifEmpty { null } }
            text("keywords")?.split(';')?.mapNotNullTo(keywords) { it.trim().ifEmpty { null } }
            created = text("created")?.let(::seconds); modified = text("modified")?.let(::seconds); lastPrinted = text("lastPrinted")?.let(::seconds)
        }

        private val DATE = Regex("""^(\d{4})(?:-(\d\d)(?:-(\d\d)(?:T(\d\d):(\d\d)(?::(\d\d)(?:\.\d+)?)?(Z|[+-]\d\d:\d\d)?)?)?)?$""")

        /** A W3C-DTF date as seconds since 1970, or null for one that cannot be read. A time without a zone is taken as UTC. */
        fun seconds(text: String): Long? {
            val g = DATE.find(text)?.groupValues ?: return null
            fun part(i: Int, or: Int) = g[i].toIntOrNull() ?: or
            val year = part(1, 0); val month = part(2, 1); val day = part(3, 1)
            if (month !in 1..12 || day !in 1..31) return null
            val y = (if (month <= 2) year - 1 else year).toLong()
            val era = y.floorDiv(400L)
            val dayOfYear = (153 * (month + if (month > 2) -3 else 9) + 2) / 5 + day - 1
            val yearOfEra = y - era * 400
            val days = era * 146_097 + yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear - 719_468
            val zone = g[7]
            val offset = if (zone.length < 6) 0 else (zone.substring(1, 3).toInt() * 60 + zone.substring(4, 6).toInt()) * if (zone[0] == '-') -60 else 60
            return days * 86_400 + part(4, 0) * 3600 + part(5, 0) * 60 + part(6, 0) - offset
        }
    }
}

internal const val XML_HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
