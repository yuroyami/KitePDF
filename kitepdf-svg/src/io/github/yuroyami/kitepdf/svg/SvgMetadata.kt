package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteMetadata
import io.github.yuroyami.kitepdf.core.xml.XmlElement

/**
 * What an image says about itself, for [SvgBuilder.metadata] and [SvgEditor.metadata]. The title and the
 * description are its `<title>` and `<desc>`, which browsers and screen readers use. The others are in
 * `<metadata>` as RDF with the terms of Dublin Core, where Inkscape and other editors write them. Null, and
 * an empty list, is for what is not said.
 */
public class SvgMetadata internal constructor() {
    public var title: String? = null
    public var description: String? = null
    /** Who made it. */
    public var creator: String? = null
    /** Who helped. */
    public var contributor: String? = null
    public var publisher: String? = null
    /** Who has which rights to it, such as `CC BY 4.0`. */
    public var rights: String? = null
    /** When it was made, such as `2026-12-24`. */
    public var date: String? = null
    /** The language of its text, as a tag such as `en-GB`. */
    public var language: String? = null
    /** What it was made from. */
    public var source: String? = null
    public var keywords: List<String> = emptyList()
}

/** Reads and writes the `<metadata>` of an image. What it does not know stays as it is. */
internal class SvgMetadataElement(private val svg: SvgElement) {

    /** `cc:Work` as Inkscape writes it, or the `rdf:Description` of others. */
    private fun work(): XmlElement? = svg.xml.child("metadata")?.descendants()
        ?.firstOrNull { (it.localName == "Work" || it.localName == "Description") && it.parent?.localName == "RDF" }

    private fun XmlElement.term(name: String): XmlElement? = elements.firstOrNull { it.localName == name && it.namespace == DC }

    private fun read(work: XmlElement, term: String): String? =
        (work.term(term)?.text ?: work.attribute(DC, term))?.trim()?.ifEmpty { null }

    fun read(): SvgMetadata = SvgMetadata().also { m ->
        val work = work()
        fun term(name: String) = work?.let { read(it, name) }
        m.title = svg.title ?: term("title")
        m.description = svg.description ?: term("description")
        m.creator = term("creator")
        m.contributor = term("contributor")
        m.publisher = term("publisher")
        m.rights = term("rights")
        m.date = term("date")
        m.language = term("language")
        m.source = term("source")
        m.keywords = keywords(work)
    }

    /** What a document of any format says about itself. Everything is what the file has, so a part can be missing. */
    fun document(): KiteMetadata {
        val work = work()
        // One element for each author, one with a list of them, or `cc:Agent` around the name.
        val authors = work?.elements.orEmpty().filter { it.localName == "creator" && it.namespace == DC }.flatMap { creator ->
            creator.descendants().filter { it.localName == "li" }.map { it.text }.toList().ifEmpty { listOf(creator.text) }
        }
        val language = svg.xml["xml:lang"] ?: svg.xml["lang"]
        return KiteMetadata(
            title = svg.title?.trim()?.ifEmpty { null } ?: work?.let { read(it, "title") },
            authors = authors.map { it.trim() }.filter { it.isNotEmpty() },
            language = language?.trim()?.ifEmpty { null } ?: work?.let { read(it, "language") },
        )
    }

    private fun keywords(work: XmlElement?): List<String> {
        val subject = work?.term("subject") ?: return emptyList()
        val items = subject.descendants().filter { it.localName == "li" }.map { it.text.trim() }.filter { it.isNotEmpty() }.toList()
        return items.ifEmpty { listOfNotNull(subject.text.trim().ifEmpty { null }) }
    }

    /** Writes what differs between [before] and [after]. */
    fun write(before: SvgMetadata, after: SvgMetadata) {
        if (after.title != before.title) {
            svg.title = after.title
            work()?.takeIf { it.term("title") != null }?.let { set(it, "title", after.title) }
        }
        if (after.description != before.description) {
            svg.description = after.description
            work()?.takeIf { it.term("description") != null }?.let { set(it, "description", after.description) }
        }
        fun term(name: String, was: String?, now: String?) {
            if (was != now) (work() ?: if (now == null) return else make()).let { set(it, name, now) }
        }
        // The order in which Inkscape has them.
        term("date", before.date, after.date)
        term("creator", before.creator, after.creator)
        term("rights", before.rights, after.rights)
        term("publisher", before.publisher, after.publisher)
        term("contributor", before.contributor, after.contributor)
        term("source", before.source, after.source)
        term("language", before.language, after.language)
        if (after.keywords != before.keywords && (work() != null || after.keywords.isNotEmpty())) {
            val work = work() ?: make()
            work.term("subject")?.remove(ownLine = true)
            if (after.keywords.isNotEmpty()) {
                val bag = XmlElement(name(work, RDF, "rdf", "Bag"))
                for (word in after.keywords) bag.append(XmlElement(name(work, RDF, "rdf", "li")).also { it.text = word })
                work.append(XmlElement(name(work, DC, "dc", "subject")).also { it.append(bag) }, ownLine = true)
            }
        }
    }

    private fun set(work: XmlElement, term: String, value: String?) {
        val there = work.term(term)
        if (value == null) {
            there?.remove(ownLine = true)
            work.attributes.keys.firstOrNull { it.substringAfter(':') == term && ':' in it && work.namespaceOf(it.substringBefore(':')) == DC }?.let { work[it] = null }
            return
        }
        if (there != null) {
            // The name of a person is one level down, in an agent of its own.
            (there.descendants().lastOrNull { it.localName == "title" && it.namespace == DC } ?: there).text = value
            return
        }
        val title = name(work, DC, "dc", term)
        val element = XmlElement(title)
        if (term in PEOPLE) {
            element.append(XmlElement(name(work, CC, "cc", "Agent")).also { agent ->
                agent.append(XmlElement(name(work, DC, "dc", "title")).also { it.text = value })
            })
        } else {
            element.text = value
        }
        work.append(element, ownLine = true)
    }

    /** [local] with the prefix that stands for [namespace] at [at], which gets [usual] when it has none. */
    private fun name(at: XmlElement, namespace: String, usual: String, local: String): String {
        var e: XmlElement? = at
        while (e != null) {
            for ((key, value) in e.attributes) {
                if (value == namespace && key.startsWith("xmlns:")) key.substring(6).let { if (at.namespaceOf(it) == namespace) return "$it:$local" }
            }
            e = e.parent
        }
        var prefix = usual
        while (at.namespaceOf(prefix) != null) prefix += "1"
        at["xmlns:$prefix"] = namespace
        return "$prefix:$local"
    }

    private fun make(): XmlElement {
        val home = svg.xml.child("metadata") ?: XmlElement(svg.prefixed("metadata")).also { m ->
            val before = svg.xml.child("desc") ?: svg.xml.child("title")
            val first = svg.xml.elements.firstOrNull()
            when {
                before != null -> svg.xml.insertAfter(m, before, ownLine = true)
                first != null -> svg.xml.insertBefore(m, first, ownLine = true)
                else -> svg.xml.append(m)
            }
        }
        val rdf = home.appendMarkup(
            "<rdf:RDF xmlns:rdf=\"$RDF\" xmlns:cc=\"$CC\" xmlns:dc=\"$DC\"><cc:Work rdf:about=\"\"><dc:format>image/svg+xml</dc:format>" +
                "<dc:type rdf:resource=\"http://purl.org/dc/dcmitype/StillImage\"/></cc:Work></rdf:RDF>",
        )
        return (rdf.single() as XmlElement).elements.single()
    }

    private companion object {
        const val DC = "http://purl.org/dc/elements/1.1/"
        const val RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
        const val CC = "http://creativecommons.org/ns#"
        val PEOPLE = setOf("creator", "contributor", "publisher", "rights")
    }
}
