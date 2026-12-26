package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.CivilTime
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.epub.EpubAccessibility
import io.github.yuroyami.kitepdf.epub.EpubContributor
import io.github.yuroyami.kitepdf.epub.EpubIdentifier
import io.github.yuroyami.kitepdf.epub.EpubSeries
import io.github.yuroyami.kitepdf.epub.HtmlParser
import io.github.yuroyami.kitepdf.epub.metadataValue
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * The `metadata` element of the package document [opf], read into an [EpubMetadataEditor] and
 * changed from one, field by field, in the vocabulary of the version that the book has: `meta`
 * elements that refine for EPUB 3 (5.5.4), `opf:` attributes and named `meta` elements for EPUB 2
 * (OPF 2.0.1, 2.2). What a field does not touch keeps its markup.
 */
internal class PackageMetadata(private val opf: XmlDocument) {

    private val pkg: XmlElement get() = opf.root

    val epub3: Boolean = opf.root["version"]?.trim()?.startsWith("2") != true && opf.root["version"]?.trim()?.startsWith("1") != true

    val element: XmlElement = opf.root.child("metadata") ?: element(opf.root.prefix, "metadata").also { made ->
        val first = opf.root.elements.firstOrNull()
        if (first == null) opf.root.append(made, ownLine = true) else opf.root.insertBefore(made, first, ownLine = true)
    }

    /* ── reading ─────────────────────────────────────────────────────── */

    /** Everything that EPUB 1 and 2 may wrap in `dc-metadata` and `x-metadata`, too. */
    private fun all(): List<XmlElement> = element.descendants().toList()

    private fun isMeta(e: XmlElement) = e.localName.equals("meta", ignoreCase = true)

    /** The Dublin Core elements called [name] that hold a value, in package order. */
    private fun dc(name: String): List<XmlElement> =
        all().filter { it.localName.equals(name, ignoreCase = true) && !isMeta(it) && valueOf(it).isNotEmpty() }

    private fun valueOf(e: XmlElement): String = metadataValue(e.text)

    /** The `meta` elements that refine [e] (5.5.4). */
    private fun refinementsOf(e: XmlElement): List<XmlElement> {
        val id = e["id"]?.trim() ?: return emptyList()
        return all().filter { it["refines"]?.trim() == "#$id" }
    }

    private fun refinement(e: XmlElement, property: String): String? =
        refinementsOf(e).firstOrNull { it["property"]?.trim() == property }?.let(::valueOf)?.takeIf { it.isNotEmpty() }

    /** An attribute in the OPF namespace, such as `opf:role`, whatever its prefix. */
    private fun opfAttribute(e: XmlElement, name: String): String? = (e.attribute(OPF, name) ?: e["opf:$name"])?.trim()?.takeIf { it.isNotEmpty() }

    /** The property or name of a `meta` that refines nothing. */
    private fun nameOf(meta: XmlElement): String? =
        (meta["property"]?.takeIf { meta["refines"] == null } ?: meta["name"])?.trim()?.takeIf { it.isNotEmpty() }

    private fun metaValue(meta: XmlElement): String = if (meta["property"] != null) valueOf(meta) else metadataValue(meta["content"].orEmpty())

    /** The `meta` elements of the book itself that carry [name]. */
    private fun metas(name: String): List<XmlElement> = all().filter { isMeta(it) && nameOf(it) == name && metaValue(it).isNotEmpty() }

    private fun meta(name: String): String? = metas(name).firstOrNull()?.let(::metaValue)

    /** The element that holds the unique identifier: the one that the package names, or else the first. */
    fun uniqueIdentifier(): XmlElement? {
        val id = pkg["unique-identifier"]?.trim()
        val all = dc("identifier")
        return all.firstOrNull { id != null && it["id"]?.trim() == id } ?: all.firstOrNull()
    }

    val uniqueId: String? get() = uniqueIdentifier()?.let(::valueOf)

    /** Every identifier, in the order of the package. */
    val allIdentifiers: List<String> get() = dc("identifier").map(::valueOf)

    /** The unique identifier and the others, each with what kind of number it is. */
    fun typedIdentifiers(): List<EpubIdentifier> = dc("identifier").map(::identifierOf)

    private fun titles(): Pair<XmlElement?, XmlElement?> {
        val all = dc("title")
        val main = all.firstOrNull()
        val sub = if (epub3) all.firstOrNull { it !== main && refinement(it, "title-type") == "subtitle" } else all.getOrNull(1)
        return main to sub
    }

    private fun contributorOf(e: XmlElement): EpubContributor {
        val refining = refinementsOf(e)
        fun values(property: String) = refining.filter { it["property"]?.trim() == property }
        return EpubContributor(
            name = valueOf(e),
            roles = values("role").map(::valueOf).filter { it.isNotEmpty() }.ifEmpty { listOfNotNull(opfAttribute(e, "role")) },
            sortName = values("file-as").firstOrNull()?.let(::valueOf) ?: opfAttribute(e, "file-as"),
            language = e["xml:lang"]?.takeIf { it.isNotBlank() },
            rightToLeft = directionOf(e),
            alternateNames = alternatesOf(refining),
        )
    }

    private fun alternatesOf(refining: List<XmlElement>): Map<String, String> =
        refining.filter { it["property"]?.trim() == "alternate-script" }.associate { (it["xml:lang"] ?: "") to valueOf(it) }.filterValues { it.isNotEmpty() }

    private fun directionOf(e: XmlElement): Boolean? = when (e["dir"]?.trim()?.lowercase()) { "rtl" -> true; "ltr" -> false; else -> null }

    private fun identifierOf(e: XmlElement): EpubIdentifier {
        val value = valueOf(e)
        val type = refinement(e, "identifier-type") ?: opfAttribute(e, "scheme")
        val scheme = CODELIST_5[type] ?: type ?: when {
            value.startsWith("urn:isbn:", ignoreCase = true) -> "ISBN"
            value.startsWith("urn:uuid:", ignoreCase = true) -> "UUID"
            value.startsWith("urn:doi:", ignoreCase = true) || value.startsWith("doi:", ignoreCase = true) -> "DOI"
            else -> null
        }
        return EpubIdentifier(value, scheme)
    }

    private fun otherIdentifiers(): List<XmlElement> = uniqueIdentifier().let { unique -> dc("identifier").filter { it !== unique } }

    /** `dc:date` of the publication. An EPUB 2 book can hold dates of other events (OPF 2.0.1, 2.2.7). */
    private fun publishedElement(): XmlElement? {
        val dates = dc("date")
        return dates.firstOrNull { opfAttribute(it, "event")?.lowercase() == "publication" } ?: dates.firstOrNull { opfAttribute(it, "event") == null }
    }

    private fun collection(): XmlElement? = metas("belongs-to-collection").let { all ->
        all.firstOrNull { refinement(it, "collection-type") == "series" } ?: all.firstOrNull { refinement(it, "collection-type") == null }
    }

    private fun series(): EpubSeries? {
        collection()?.let { return EpubSeries(metaValue(it), refinement(it, "group-position")?.toDoubleOrNull()?.takeIf(Double::isFinite)) }
        return meta("calibre:series")?.let { EpubSeries(it, meta("calibre:series_index")?.toDoubleOrNull()?.takeIf(Double::isFinite)) }
    }

    private fun certifier(): XmlElement? = all().firstOrNull { isMeta(it) && (it["property"] ?: it["name"])?.trim() == "a11y:certifiedBy" }

    /** The fields as the package has them. */
    fun read(): EpubMetadataEditor = EpubMetadataEditor().also { out ->
        val (main, sub) = titles()
        if (main != null) {
            out.title = valueOf(main)
            out.titleLanguage = main["xml:lang"]?.takeIf { it.isNotBlank() }
            out.titleRightToLeft = directionOf(main)
            out.titleSortName = refinement(main, "file-as") ?: opfAttribute(main, "file-as") ?: meta("calibre:title_sort")
            out.alternateTitles = alternatesOf(refinementsOf(main))
        }
        out.subtitle = sub?.let(::valueOf)
        out.languages = dc("language").map(::valueOf)
        out.creators = dc("creator").map(::contributorOf)
        out.contributors = dc("contributor").map(::contributorOf)
        out.identifier = uniqueId
        out.identifiers = otherIdentifiers().map(::identifierOf)
        out.publisher = dc("publisher").firstOrNull()?.let(::valueOf)
        out.published = publishedElement()?.let(::valueOf)
        out.description = dc("description").firstOrNull()?.let { plainText(it.text) }?.takeIf { it.isNotEmpty() }
        out.subjects = dc("subject").map(::valueOf)
        out.rights = dc("rights").firstOrNull()?.let(::valueOf)
        out.source = dc("source").firstOrNull()?.let(::valueOf)
        out.series = series()
        out.accessibility = EpubAccessibility(
            accessModes = metas(ACCESS_MODE).map(::metaValue),
            sufficientAccessModes = metas(ACCESS_MODE_SUFFICIENT).map(::metaValue),
            features = metas(FEATURE).map(::metaValue),
            hazards = metas(HAZARD).map(::metaValue),
            summary = meta(SUMMARY),
            conformsTo = metas(CONFORMS_TO).map(::metaValue) +
                all().filter { it.localName == "link" && it["rel"]?.trim() == CONFORMS_TO }.mapNotNull { it["href"]?.trim() },
            certifiedBy = certifier()?.let(::metaValue)?.takeIf { it.isNotEmpty() },
        )
        for (m in all()) if (isMeta(m)) nameOf(m)?.takeIf { it !in OWN_PROPERTIES }?.let { name ->
            metaValue(m).takeIf { it.isNotEmpty() && name !in out.others }?.let { out.others[name] = it }
        }
        out.modified = meta(MODIFIED)?.let(::epochSecondsOf)
        out.modifiedGiven = false
    }

    /* ── writing ─────────────────────────────────────────────────────── */

    /**
     * Writes what differs between [was], which [read] gave, and [now]. For a [fresh] book, the order
     * of several creators and of a title with a subtitle is written out too (`display-seq`, D.3.4).
     *
     * @throws IllegalArgumentException when a field that a book must have is taken out, or holds
     *   what EPUB does not allow. With [lenient], what the book says goes in as it is.
     */
    fun apply(was: EpubMetadataEditor, now: EpubMetadataEditor, fresh: Boolean = false, lenient: Boolean = false) {
        if (!lenient) check(was, now)
        if (was.identifier != now.identifier) now.identifier?.let { setIdentifier(metadataValue(it)) }
        applyTitles(was, now, fresh)
        applyPlain("language", was.languages, now.languages)
        applyContributors("creator", was.creators, now.creators, fresh)
        applyContributors("contributor", was.contributors, now.contributors, fresh = false)
        applyIdentifiers(was.identifiers, now.identifiers, lenient)
        if (was.publisher != now.publisher) setSingle("publisher", dc("publisher").firstOrNull(), now.publisher)
        if (was.published != now.published) setSingle("date", publishedElement(), now.published)?.let { made ->
            if (!epub3 && opfAttribute(made, "event") == null) setOpfAttribute(made, "event", "publication")
        }
        if (was.description != now.description) setSingle("description", dc("description").firstOrNull(), now.description)
        applyPlain("subject", was.subjects, now.subjects)
        if (was.rights != now.rights) setSingle("rights", dc("rights").firstOrNull(), now.rights)
        if (was.source != now.source) setSingle("source", dc("source").firstOrNull(), now.source)
        if (was.series != now.series) applySeries(now.series)
        applyAccessibility(was.accessibility, now.accessibility)
        for ((name, url) in now.prefixes) declarePrefix(name, url)
        for (name in was.others.keys + now.others.keys) if (was.others[name] != now.others[name]) setMeta(name, now.others[name])
    }

    private fun check(was: EpubMetadataEditor, now: EpubMetadataEditor) {
        fun blank(v: String?) = v == null || metadataValue(v).isEmpty()
        if (was.title != now.title) require(!blank(now.title)) { "A book needs a title" }
        if (was.languages != now.languages) {
            require(now.languages.isNotEmpty()) { "A book needs a language" }
            for (l in now.languages) require(isLanguageTag(l)) { "'$l' is not a language tag, such as en or pt-BR" }
        }
        if (was.identifier != now.identifier) require(!blank(now.identifier)) { "A book needs an identifier" }
        now.identifier?.let { if (it != was.identifier) checkUuid(it) }
        for (c in now.creators + now.contributors) require(!blank(c.name)) { "A creator or contributor needs a name" }
        for (l in listOfNotNull(now.titleLanguage) + (now.creators + now.contributors).flatMap { listOfNotNull(it.language) + it.alternateNames.keys } + now.alternateTitles.keys) {
            require(l.isEmpty() || isLanguageTag(l)) { "'$l' is not a language tag, such as en or pt-BR" }
        }
        now.published?.let { if (it != was.published) require(DATE.matches(it.trim())) { "'$it' is not a date, such as 2026, 2026-12 or 2026-12-24" } }
    }

    /** Writes `dcterms:modified` (5.5.6), which EPUB 2 does not have. */
    fun setModified(epochSeconds: Long) {
        if (!epub3) return
        val time = CivilTime.of(epochSeconds)
        require(time.year in 0..9999) { "The time of the change is out of range" }
        val existing = metas(MODIFIED)
        for (extra in existing.drop(1)) extra.remove(ownLine = true)
        val meta = existing.firstOrNull()
        if (meta == null || meta["property"] == null) setMeta(MODIFIED, time.toString()) else meta.text = time.toString()
    }

    /* ── what the editor sets besides the fields ─────────────────────── */

    /** Sets a `meta` of the book itself, whatever it says, or takes it out. */
    fun setBookMeta(name: String, value: String?) = setMeta(name, value)

    fun bookMeta(name: String): String? = meta(name)

    /** The value that the `meta` [property] gives the element with [id], such as the duration of an overlay. */
    fun refined(id: String, property: String): String? = refiningId(id, property)?.let(::valueOf)

    fun setRefined(id: String, property: String, value: String?) {
        val existing = refiningId(id, property)
        when {
            value == null -> existing?.remove(ownLine = true)
            existing != null -> if (valueOf(existing) != value) existing.text = value
            else -> add(metaElement("refines" to "#$id", "property" to property).also { it.text = value })
        }
    }

    private fun refiningId(id: String, property: String): XmlElement? =
        all().firstOrNull { it["refines"]?.trim() == "#$id" && it["property"]?.trim() == property }

    /** Takes out everything that refines the element with [id], which goes. */
    fun forget(id: String) {
        for (e in all()) if (e["refines"]?.trim() == "#$id") e.remove(ownLine = true)
    }

    /** Writes the cover image for readers of EPUB 2: `<meta name="cover">` with the id of its item. */
    fun setCoverId(id: String?) = setMeta("cover", id, named = true)

    private fun setIdentifier(value: String) {
        val e = uniqueIdentifier() ?: addDc("identifier", value)
        if (valueOf(e) != value) e.text = value
        // The type said what the old value was. A UUID and an ISBN say it themselves.
        for (r in refinementsOf(e)) if (r["property"]?.trim() == "identifier-type") r.remove(ownLine = true)
        val scheme = opfAttributeName(e, "scheme")
        if (scheme != null) e[scheme] = if (value.startsWith("urn:uuid:", ignoreCase = true)) "UUID" else if (value.startsWith("urn:isbn:", ignoreCase = true)) "ISBN" else null
        pkg["unique-identifier"].let { if (it == null || it.trim() != e["id"]?.trim()) pkg["unique-identifier"] = ensureId(e, "pub-id") }
    }

    private fun applyTitles(was: EpubMetadataEditor, now: EpubMetadataEditor, fresh: Boolean) {
        val (main, sub) = titles()
        val title = main ?: now.title?.let { addDc("title", metadataValue(it), "title") } ?: return
        if (was.title != now.title && valueOf(title) != metadataValue(now.title!!)) title.text = metadataValue(now.title!!)
        if (was.titleLanguage != now.titleLanguage) title["xml:lang"] = now.titleLanguage
        if (was.titleRightToLeft != now.titleRightToLeft) setDirection(title, now.titleRightToLeft)
        if (was.titleSortName != now.titleSortName) {
            if (epub3) refine(title, "file-as", now.titleSortName, id = "title")
            if (!epub3 || metas("calibre:title_sort").isNotEmpty()) setMeta("calibre:title_sort", now.titleSortName)
        }
        if (epub3 && was.alternateTitles != now.alternateTitles) refineAlternates(title, now.alternateTitles, "title")
        if (was.subtitle != now.subtitle) {
            val value = now.subtitle?.let(::metadataValue)?.takeIf { it.isNotEmpty() }
            if (value == null) sub?.let(::removeWithRefinements)
            else if (sub != null) sub.text = value
            else {
                val made = dcElement("title", value)
                insertAfterGroup(made, title)
                if (epub3) {
                    refine(title, "title-type", refinement(title, "title-type") ?: "main", id = "title")
                    if (fresh) refine(title, "display-seq", "1", id = "title")
                    refine(made, "title-type", "subtitle", id = "subtitle")
                    if (fresh) refine(made, "display-seq", "2", id = "subtitle")
                }
            }
        }
    }

    private fun applyPlain(name: String, was: List<String>, now: List<String>) {
        val wanted = now.map(::metadataValue).filter { it.isNotEmpty() }
        if (was == wanted) return
        applyList(dc(name), was, wanted, { dcElement(name, it) }, { e, _, v -> e.text = v })
    }

    private fun applyContributors(name: String, was: List<EpubContributor>, now: List<EpubContributor>, fresh: Boolean) {
        if (was == now) return
        fun write(e: XmlElement, old: EpubContributor?, new: EpubContributor) {
            if (old?.language != new.language) e["xml:lang"] = new.language
            if (old?.rightToLeft != new.rightToLeft) setDirection(e, new.rightToLeft)
            if (epub3) {
                if (old?.roles.orEmpty() != new.roles) refineAll(e, "role", new.roles, "marc:relators", name)
                if (old?.sortName != new.sortName) refine(e, "file-as", new.sortName, id = name)
                if (old?.alternateNames.orEmpty() != new.alternateNames) refineAlternates(e, new.alternateNames, name)
                // What an older tool wrote as attributes, which EPUB 3 does not allow, is now in the refinements.
                if (old != null) for (a in listOf("role", "file-as")) opfAttributeName(e, a)?.let { attribute -> if (refinement(e, a) != null || (if (a == "role") new.roles.isEmpty() else new.sortName == null)) e[attribute] = null }
            } else {
                if (old?.role != new.role) setOpfAttribute(e, "role", new.role)
                if (old?.sortName != new.sortName) setOpfAttribute(e, "file-as", new.sortName)
            }
        }
        val elements = applyList(dc(name), was, now, { dcElement(name, metadataValue(it.name)) }, { e, old, new ->
            if (old != null && old.name != new.name) e.text = metadataValue(new.name)
            write(e, old, new)
        })
        if (epub3 && elements.size > 1 && (fresh || elements.any { refinement(it, "display-seq") != null })) {
            elements.forEachIndexed { i, e -> if (refinement(e, "display-seq") != "${i + 1}") refine(e, "display-seq", "${i + 1}", id = name) }
        }
    }

    private fun applyIdentifiers(was: List<EpubIdentifier>, wanted: List<EpubIdentifier>, lenient: Boolean) {
        val now = if (lenient) wanted.filter { metadataValue(it.value).isNotEmpty() } else wanted
        if (was == now) return
        if (!lenient) for (i in now) { require(metadataValue(i.value).isNotEmpty()) { "An identifier needs a value" }; if (i !in was) checkUuid(i.value) }
        applyList(otherIdentifiers(), was, now, { dcElement("identifier", metadataValue(it.value)) }, { e, old, new ->
            if (old != null && old.value != new.value) e.text = metadataValue(new.value)
            if (old?.scheme != new.scheme) {
                if (!epub3) { setOpfAttribute(e, "scheme", new.scheme); return@applyList }
                val digits = new.value.filter { it.isDigit() || it == 'X' || it == 'x' }
                val code = when (new.scheme?.uppercase()) {
                    "ISBN" -> if (digits.length == 10) "02" else "15"
                    "DOI" -> "06"
                    else -> null
                }
                refine(e, "identifier-type", code ?: new.scheme, if (code != null) "onix:codelist5" else null, "identifier")
            }
        }, first = uniqueIdentifier())
    }

    private fun applySeries(series: EpubSeries?) {
        val name = series?.name?.let(::metadataValue)?.takeIf { it.isNotEmpty() }
        val position = series?.position?.takeIf { name != null }?.let { require(it.isFinite() && it >= 0) { "The position in a series is a number from 0 up" }; it.toPlainDecimal() }
        if (epub3) {
            val e = collection()
            when {
                name == null -> e?.let(::removeWithRefinements)
                else -> {
                    val meta = e ?: metaElement("property" to "belongs-to-collection").also { it.text = name; add(it) }
                    if (metaValue(meta) != name) meta.text = name
                    refine(meta, "collection-type", "series", id = "series")
                    refine(meta, "group-position", position, id = "series")
                }
            }
        }
        if (!epub3 || metas("calibre:series").isNotEmpty()) {
            setMeta("calibre:series", name, named = true)
            setMeta("calibre:series_index", position, named = true)
        }
    }

    private fun applyAccessibility(was: EpubAccessibility, now: EpubAccessibility) {
        fun list(name: String, old: List<String>, new: List<String>) {
            if (old == new) return
            applyList(metas(name), old, new.map(::metadataValue).filter { it.isNotEmpty() }, { v -> newMeta(name, v) }, { e, _, v -> setMetaValue(e, v) })
        }
        list(ACCESS_MODE, was.accessModes, now.accessModes)
        list(ACCESS_MODE_SUFFICIENT, was.sufficientAccessModes, now.sufficientAccessModes)
        list(FEATURE, was.features, now.features)
        list(HAZARD, was.hazards, now.hazards)
        if (was.summary != now.summary) setMeta(SUMMARY, now.summary)
        if (was.conformsTo != now.conformsTo) {
            // A link names a standard by its URL. It is replaced as a whole, since it is no meta.
            val metas = metas(CONFORMS_TO)
            for (link in all()) if (link.localName == "link" && link["rel"]?.trim() == CONFORMS_TO && link["href"]?.trim() !in now.conformsTo) removeWithRefinements(link)
            val links = all().filter { it.localName == "link" && it["rel"]?.trim() == CONFORMS_TO }.mapNotNull { it["href"]?.trim() }
            applyList(metas, metas.map(::metaValue), now.conformsTo.map(::metadataValue).filter { it.isNotEmpty() && it !in links }, { v -> newMeta(CONFORMS_TO, v) }, { e, _, v -> setMetaValue(e, v) })
        }
        if (was.certifiedBy != now.certifiedBy) {
            val e = certifier()
            val value = now.certifiedBy?.let(::metadataValue)?.takeIf { it.isNotEmpty() }
            when {
                value == null -> e?.let(::removeWithRefinements)
                e != null -> setMetaValue(e, value)
                else -> {
                    val statement = metas(CONFORMS_TO).firstOrNull()
                    if (epub3 && statement != null) refine(statement, "a11y:certifiedBy", value, id = "conformance") else add(newMeta("a11y:certifiedBy", value))
                }
            }
        }
    }

    /* ── elements ────────────────────────────────────────────────────── */

    /**
     * Turns [elements], which hold [was], into ones that hold [now]. An element whose value stays
     * keeps its markup, one whose place has a new value is changed, and the rest come and go.
     */
    private fun <T> applyList(
        elements: List<XmlElement>, was: List<T>, now: List<T>, make: (T) -> XmlElement, write: (XmlElement, T?, T) -> Unit, first: XmlElement? = null,
    ): List<XmlElement> {
        val used = BooleanArray(elements.size)
        val match = IntArray(now.size) { -1 }
        for (j in now.indices) {
            val i = if (j < was.size && !used[j] && was[j] == now[j]) j else was.indices.firstOrNull { !used[it] && was[it] == now[j] } ?: continue
            used[i] = true
            match[j] = i
        }
        for (j in now.indices) if (match[j] < 0 && j < elements.size && !used[j]) { used[j] = true; match[j] = j }
        for (i in elements.indices) if (!used[i]) removeWithRefinements(elements[i])
        val out = ArrayList<XmlElement>(now.size)
        // Where a new element goes when none comes before it: in front of the first one that stays.
        for (j in now.indices) {
            val previous = out.lastOrNull() ?: first
            val i = match[j]
            val e: XmlElement
            if (i >= 0) {
                e = elements[i]
                if (previous != null && previous.parent === e.parent && indexOf(e) < indexOf(previous)) moveGroupAfter(e, previous)
                if (was.getOrNull(i) != now[j]) write(e, was.getOrNull(i), now[j])
            } else {
                e = make(now[j])
                val next = (j + 1 until now.size).firstOrNull { match[it] >= 0 }?.let { elements[match[it]] }
                when {
                    previous != null -> insertAfterGroup(e, previous)
                    next != null -> next.parent!!.insertBefore(e, next, ownLine = true)
                    else -> add(e)
                }
                write(e, null, now[j])
            }
            out.add(e)
        }
        return out
    }

    private fun indexOf(e: XmlElement): Int = e.parent?.children?.indexOfFirst { it === e } ?: -1

    /** The last element of the group that [e] starts: itself and what refines it right after it. */
    private fun groupEnd(e: XmlElement): XmlElement {
        val refining = refinementsOf(e).filter { it.parent === e.parent }
        return refining.maxByOrNull(::indexOf)?.takeIf { indexOf(it) > indexOf(e) } ?: e
    }

    private fun insertAfterGroup(e: XmlElement, after: XmlElement) {
        val end = groupEnd(after)
        end.parent!!.insertAfter(e, end, ownLine = true)
    }

    private fun moveGroupAfter(e: XmlElement, after: XmlElement) {
        val group = listOf(e) + refinementsOf(e).filter { it.parent === e.parent }
        for (g in group) g.remove(ownLine = true)
        var end = groupEnd(after)
        for (g in group) { end.parent!!.insertAfter(g, end, ownLine = true); end = g }
    }

    private fun removeWithRefinements(e: XmlElement) {
        // What refines it, and what refines that. A damaged package can lead back to where it started.
        val group = linkedSetOf(e)
        val queue = arrayListOf(e)
        while (queue.isNotEmpty()) for (r in refinementsOf(queue.removeAt(queue.lastIndex))) if (group.add(r)) queue += r
        for (g in group.toList().asReversed()) g.remove(ownLine = true)
    }

    private fun setSingle(name: String, existing: XmlElement?, value: String?): XmlElement? {
        val text = value?.let(::metadataValue)?.takeIf { it.isNotEmpty() }
        if (text == null) { existing?.let(::removeWithRefinements); return null }
        if (existing != null) { existing.text = text; return existing }
        return addDc(name, text)
    }

    /** Adds [e] after the last element of its kind, or at the end. */
    private fun add(e: XmlElement) {
        val home = all().lastOrNull { it.name == e.name && !isMeta(e) }
        if (home != null) insertAfterGroup(e, home) else element.append(e, ownLine = true)
    }

    private fun addDc(name: String, value: String, id: String? = null): XmlElement = dcElement(name, value).also { add(it) }

    private fun dcElement(name: String, value: String): XmlElement {
        val sample = all().firstOrNull { it.namespace == DC }
        var prefix = sample?.prefix ?: "dc"
        if (sample == null && element.namespaceOf("dc") != DC) element["xmlns:dc"] = DC
        if (sample != null && sample.namespaceOf(prefix) != element.namespaceOf(prefix)) { prefix = "dc"; element["xmlns:dc"] = DC }
        return element(prefix, name).also { it.text = value }
    }

    private fun element(prefix: String, name: String, vararg attributes: Pair<String, String?>) =
        XmlElement(if (prefix.isEmpty()) name else "$prefix:$name", *attributes)

    private fun metaElement(vararg attributes: Pair<String, String?>) = element(element.prefix, "meta", *attributes)

    private fun newMeta(name: String, value: String, named: Boolean = !epub3): XmlElement =
        if (named) metaElement("name" to name, "content" to value) else metaElement("property" to name).also { it.text = value }

    private fun setMetaValue(meta: XmlElement, value: String) {
        if (meta["property"] != null) meta.text = value else meta["content"] = value
    }

    private fun setMeta(name: String, value: String?, named: Boolean = !epub3 || ':' !in name && name !in PLAIN_PROPERTIES) {
        val text = value?.let(::metadataValue)?.takeIf { it.isNotEmpty() }
        val existing = metas(name)
        if (text == null) { existing.forEach(::removeWithRefinements); return }
        if (existing.isNotEmpty()) { setMetaValue(existing[0], text); return }
        if (!named) requirePrefix(name)
        add(newMeta(name, text, named))
    }

    private fun setDirection(e: XmlElement, rightToLeft: Boolean?) {
        if (epub3) e["dir"] = when (rightToLeft) { true -> "rtl"; false -> "ltr"; null -> null }
    }

    private fun opfAttributeName(e: XmlElement, name: String): String? = e.attributes.keys.firstOrNull {
        ':' in it && it.substringAfter(':') == name && (e.namespaceOf(it.substringBefore(':')) == OPF || it.substringBefore(':') == "opf")
    }

    private fun setOpfAttribute(e: XmlElement, name: String, value: String?) {
        val existing = opfAttributeName(e, name)
        if (existing != null || value.isNullOrBlank()) { if (existing != null) e[existing] = value; return }
        if (e.namespaceOf("opf") != OPF) element["xmlns:opf"] = OPF
        e["opf:$name"] = value
    }

    /** Sets, adds or takes out the one `meta` that says [property] of [e]. */
    private fun refine(e: XmlElement, property: String, value: String?, scheme: String? = null, id: String) {
        val text = value?.let(::metadataValue)?.takeIf { it.isNotEmpty() }
        val existing = refinementsOf(e).firstOrNull { it["property"]?.trim() == property }
        if (text == null) { existing?.let(::removeWithRefinements); return }
        if (existing != null) {
            if (valueOf(existing) != text) { existing.text = text; if (existing["scheme"] != scheme) existing["scheme"] = scheme }
            return
        }
        addRefinement(e, property, text, scheme, id)
    }

    private fun addRefinement(e: XmlElement, property: String, text: String, scheme: String?, id: String, language: String? = null) {
        val meta = metaElement("refines" to "#${ensureId(e, id)}", "property" to property, "scheme" to scheme, "xml:lang" to language?.takeIf { it.isNotEmpty() })
        meta.text = text
        insertAfterGroup(meta, e)
    }

    private fun refineAll(e: XmlElement, property: String, values: List<String>, scheme: String?, id: String) {
        val wanted = values.map(::metadataValue).filter { it.isNotEmpty() }
        val existing = refinementsOf(e).filter { it["property"]?.trim() == property }
        for (r in existing) if (valueOf(r) !in wanted) removeWithRefinements(r)
        val have = existing.map(::valueOf)
        for (v in wanted) if (v !in have) addRefinement(e, property, v, scheme, id)
    }

    private fun refineAlternates(e: XmlElement, names: Map<String, String>, id: String) {
        for (r in refinementsOf(e)) if (r["property"]?.trim() == "alternate-script" && names[r["xml:lang"] ?: ""] != valueOf(r)) removeWithRefinements(r)
        val have = alternatesOf(refinementsOf(e))
        for ((language, name) in names) if (language !in have) addRefinement(e, "alternate-script", metadataValue(name), null, id, language)
    }

    /** The id of [e], or a new one that starts with [wanted] and that nothing in the package has. */
    private fun ensureId(e: XmlElement, wanted: String): String {
        e["id"]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val taken = opf.elements().mapNotNull { it["id"]?.trim() }.toHashSet()
        var id = wanted
        var n = 2
        while (id in taken) id = "$wanted-${n++}"
        e["id"] = id
        return id
    }

    private fun declaredPrefixes(): Map<String, String> =
        PREFIX.findAll(pkg["prefix"].orEmpty()).associate { it.groupValues[1] to it.groupValues[2] }

    fun declarePrefix(name: String, url: String) {
        if (!epub3 || name in RESERVED_PREFIXES) return
        val have = declaredPrefixes()[name]
        if (have == url) return
        require(have == null) { "The prefix $name stands for $have in this book" }
        pkg["prefix"] = (pkg["prefix"]?.trim()?.let { "$it " } ?: "") + "$name: $url"
    }

    private fun requirePrefix(property: String) {
        val prefix = property.substringBefore(':', "")
        require(prefix.isEmpty() || prefix in RESERVED_PREFIXES || prefix in declaredPrefixes()) {
            "The prefix of $property is not declared. Call prefix(\"$prefix\", url) first"
        }
    }

    private fun checkUuid(value: String) = require(isUuidOrOther(value)) { "'$value' says that it is a UUID and is none" }

    companion object {
        const val DC = "http://purl.org/dc/elements/1.1/"
        const val OPF = "http://www.idpf.org/2007/opf"
        const val MODIFIED = "dcterms:modified"
        private const val ACCESS_MODE = "schema:accessMode"
        private const val ACCESS_MODE_SUFFICIENT = "schema:accessModeSufficient"
        private const val FEATURE = "schema:accessibilityFeature"
        private const val HAZARD = "schema:accessibilityHazard"
        private const val SUMMARY = "schema:accessibilitySummary"
        private const val CONFORMS_TO = "dcterms:conformsTo"

        /** The properties that have a field in [EpubMetadataEditor], or a call in the editor. */
        val OWN_PROPERTIES: Set<String> = setOf(
            MODIFIED, ACCESS_MODE, ACCESS_MODE_SUFFICIENT, FEATURE, HAZARD, SUMMARY, CONFORMS_TO, "a11y:certifiedBy",
            "belongs-to-collection", "calibre:series", "calibre:series_index", "calibre:title_sort", "cover",
            "media:duration", "media:active-class", "media:playback-active-class", "media:narrator",
            "rendition:layout", "rendition:orientation", "rendition:spread", "rendition:flow", "primary-writing-mode",
        )

        /** The properties without a prefix that EPUB 3 defines for a book itself (D.3). */
        private val PLAIN_PROPERTIES = setOf("belongs-to-collection")

        /** EPUB 3.3, D.2.1: the prefixes that need no declaration in a package document. */
        private val RESERVED_PREFIXES = setOf("a11y", "dcterms", "marc", "media", "onix", "rendition", "schema", "xsd", "msv", "prism")

        /** ONIX code list 5, the codes whose schemes an app names by a word. */
        private val CODELIST_5 = mapOf("02" to "ISBN", "15" to "ISBN", "06" to "DOI")

        private val PREFIX = Regex("""(\S+?):\s+(\S+)""")
        private val DATE = Regex("""\d{4}(-(0[1-9]|1[0-2])(-(0[1-9]|[12]\d|3[01])(T\d\d:\d\d(:\d\d(\.\d+)?)?(Z|[+-]\d\d:\d\d))?)?)?""")
        private val UUID = Regex("""[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}""")

        private const val UUID_URN = "urn:uuid:"

        private fun isUuidOrOther(value: String): Boolean = value.trim().let { !it.startsWith(UUID_URN, ignoreCase = true) || UUID.matches(it.substring(UUID_URN.length)) }

        /** [value] without the claim to be a UUID when it is none. One that only stands in braces loses those. */
        fun repairedIdentifier(value: String): String {
            if (isUuidOrOther(value)) return value
            val rest = value.trim().substring(UUID_URN.length).trim()
            val bare = rest.trim('{', '}').trim()
            return if (UUID.matches(bare)) UUID_URN + bare else rest
        }

        /** Whether [value] is a date that [EpubMetadataEditor.published] takes. */
        fun isDate(value: String): Boolean = DATE.matches(value)

        /** Whether [tag] has the form of a BCP 47 language tag. */
        fun isLanguageTag(tag: String): Boolean {
            val parts = tag.split('-')
            val first = parts[0]
            return (first.length in 2..8 || first.length == 1 && first[0] in "xXiI") && first.all { it in 'a'..'z' || it in 'A'..'Z' } &&
                (1 until parts.size).all { i -> parts[i].length in 1..8 && parts[i].all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }
        }

        /** Seconds since 1970 of a W3C date and time with a zone, or null for another form. */
        fun epochSecondsOf(value: String): Long? {
            val m = TIME.matchEntire(value.trim()) ?: return null
            val (year, month, day) = listOf(1, 2, 3).map { m.groupValues[it].ifEmpty { "1" }.toInt() }
            if (month !in 1..12 || day !in 1..31) return null
            // Howard Hinnant's civil-to-days, the other way round from CivilTime.of.
            val y = if (month <= 2) year - 1 else year
            val era = (if (y >= 0) y else y - 399) / 400
            val yearOfEra = y - era * 400
            val dayOfYear = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
            val days = era * 146_097L + yearOfEra * 365L + yearOfEra / 4 - yearOfEra / 100 + dayOfYear - 719_468L
            fun part(i: Int) = m.groupValues[i].ifEmpty { "0" }.toInt()
            val zone = if (m.groupValues[7].isEmpty()) 0 else (part(8) * 3600 + part(9) * 60) * (if (m.groupValues[7] == "-") -1 else 1)
            return days * 86_400L + part(4) * 3600 + part(5) * 60 + part(6) - zone
        }

        private val TIME = Regex("""(\d{4})(?:-(\d\d)(?:-(\d\d)(?:T(\d\d):(\d\d)(?::(\d\d)(?:\.\d+)?)?(?:Z|([+-])(\d\d):(\d\d))?)?)?)?""")

        private val BLOCKS = setOf("p", "div", "br", "li", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "tr", "hr", "section")

        /**
         * [text] without the HTML that shops write into a description, its blocks on lines of their
         * own. Text without markup only has its white space folded.
         */
        fun plainText(text: String): String {
            if (!TAG.containsMatchIn(text)) return metadataValue(text)
            val out = StringBuilder()
            fun walk(e: KiteXmlNode.Element) {
                if (e.tag == "script" || e.tag == "style") return
                val block = e.tag in BLOCKS
                if (block) out.append('\n')
                for (c in e.children) when (c) {
                    is KiteXmlNode.Text -> out.append(c.text.replace('\n', ' '))
                    is KiteXmlNode.Element -> walk(c)
                    is KiteXmlNode.Comment -> {}
                }
                if (block) out.append('\n')
            }
            walk(HtmlParser.parse(text, html = false))
            return out.lineSequence().map(::metadataValue).filter { it.isNotEmpty() }.joinToString("\n")
        }

        private val TAG = Regex("""</?[a-zA-Z][^<>]*>""")
    }
}
