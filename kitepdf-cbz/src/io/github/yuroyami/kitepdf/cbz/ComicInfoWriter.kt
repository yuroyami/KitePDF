package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import io.github.yuroyami.kitepdf.core.xml.XmlNode
import io.github.yuroyami.kitepdf.core.xml.XmlRaw
import io.github.yuroyami.kitepdf.core.xml.XmlText

/** A page as `ComicInfo.xml` needs to know it. */
internal class InfoPage(
    /** The index of the page in the comic that is edited, or -1 for a page that is new there. */
    val origin: Int,
    /** The record that the page has in the comic it was taken from. */
    val record: XmlElement?,
    /** The attributes to set, by their names in the schema. Null takes one out. */
    val changes: Map<String, String?>,
    /** Whether the image is not the one of [origin], so that its measures are written again. */
    val newImage: Boolean,
    val measures: () -> ImageMeasures?,
) {
    /** Whether a record says more than the image itself does. */
    val saysMore: Boolean
        get() = changes.values.any { it != null } || record?.attributes?.keys.orEmpty().any { name -> MEASURED.none { it.equals(name, ignoreCase = true) } }

    private companion object {
        val MEASURED = listOf(PAGE_IMAGE, PAGE_SIZE, PAGE_WIDTH, PAGE_HEIGHT)
    }
}

/** Writes the changes of an editor, or all that a builder knows, into `ComicInfo.xml`. */
internal object ComicInfoWriter {

    /** The tree of a `ComicInfo.xml`, or null for something else and for markup without an element. */
    fun parse(bytes: ByteArray): XmlDocument? =
        runCatching { XmlDocument.parse(bytes) }.getOrNull()?.takeIf { it.root.localName.equals("ComicInfo", ignoreCase = true) }

    /** The `Page` records of [doc] by the page they are about. */
    fun recordsOf(doc: XmlDocument): Map<Int, List<XmlElement>> =
        pagesOf(doc.root)?.let(::records).orEmpty().groupBy { imageOf(it) ?: -1 }

    /**
     * The new file, or null when the one that is there can stay. [before] and [after] are the
     * fields by lowercase name, and [pagesChanged] says that a page came, went, moved or has
     * another image. A comic without the file gets one only when there is something to say that
     * the images do not.
     */
    fun write(
        original: ByteArray?, before: Map<String, String>, after: Map<String, String>, pages: List<InfoPage>, pagesChanged: Boolean,
        always: Boolean = false,
    ): ByteArray? {
        val changed = ComicFields.ORDER.filter { it != "PageCount" && before[it.lowercase()] != after[it.lowercase()] }
        val existing = original?.let(::parse)
        val recordsChanged = pages.any { it.changes.isNotEmpty() }
        if (existing != null) {
            if (changed.isEmpty() && !pagesChanged && !recordsChanged) return null
        } else if (!always && changed.isEmpty() && pages.none { it.saysMore }) return null

        // PageCount is always there, and gives what is added next a line to copy the indentation of.
        val doc = existing
            ?: XmlDocument.parse("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<ComicInfo>\n  <PageCount>${pages.size}</PageCount>\n</ComicInfo>\n")
        val root = doc.root
        for (name in changed) setField(root, name, after[name.lowercase()])
        if (existing != null && pagesChanged) setField(root, "PageCount", pages.size.toString())

        val list = pagesOf(root)
        if (list != null) update(list, pages, pagesChanged)
        else if (existing == null || pages.any { it.saysMore }) {
            val created = XmlElement(qualified(root, "Pages"))
            insert(root, created, "Pages")
            var last: XmlElement? = null
            for ((i, page) in pages.withIndex()) {
                val record = newRecord(root, page, i)
                if (last == null) created.append(record, ownLine = true) else created.insertAfter(record, last, ownLine = true)
                last = record
            }
        }
        return if (KiteXml.wellFormednessErrors(doc.toString().removePrefix("\uFEFF"), 1).isEmpty()) doc.toByteArray() else rebuilt(doc)
    }

    private fun pagesOf(root: XmlElement): XmlElement? = root.elements.firstOrNull { it.localName.equals("Pages", ignoreCase = true) }

    private fun records(list: XmlElement): List<XmlElement> = list.elements.filter { it.localName.equals("Page", ignoreCase = true) }

    private fun imageOf(record: XmlElement): Int? = attributeOf(record, PAGE_IMAGE)?.trim()?.toIntOrNull()

    /** The value of an attribute in any letter case, as the reader reads it. */
    fun attributeOf(record: XmlElement, name: String): String? = record.attributes.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun setAttribute(record: XmlElement, name: String, value: String?) {
        val written = record.attributes.keys.firstOrNull { it.equals(name, ignoreCase = true) }
        if (written != null) record[written] = value else if (value != null) record[name] = value
    }

    /** A child of the root is in the same namespace as the root, so it takes the same prefix. */
    private fun qualified(root: XmlElement, name: String): String = if (root.prefix.isEmpty()) name else "${root.prefix}:$name"

    private fun setField(root: XmlElement, name: String, value: String?) {
        val all = root.elements.filter { it.localName.equals(name, ignoreCase = true) }
        // The schema allows one of each, and the reader takes the last, so no second one may stay behind.
        for (extra in all.drop(if (value == null) 0 else 1)) extra.remove(ownLine = true)
        if (value == null) return
        val existing = all.firstOrNull()
        if (existing != null) {
            existing.text = value
            for (nil in existing.attributes.keys.filter { it.endsWith(":nil") }) existing[nil] = null
        } else {
            val e = XmlElement(qualified(root, name))
            e.text = value
            insert(root, e, name)
        }
    }

    /** Puts [e] where the sequence of the schema has [name]. */
    private fun insert(root: XmlElement, e: XmlElement, name: String) {
        val rank = ComicFields.ORDER.indexOf(name)
        fun rankOf(x: XmlElement) = ComicFields.ORDER.indexOfFirst { it.equals(x.localName, ignoreCase = true) }
        val before = root.elements.lastOrNull { rankOf(it) in 0 until rank }
        val after = root.elements.firstOrNull { rankOf(it) > rank }
        when {
            before != null -> root.insertAfter(e, before, ownLine = true)
            after != null -> root.insertBefore(e, after, ownLine = true)
            else -> root.append(e, ownLine = true)
        }
    }

    private fun newRecord(root: XmlElement, page: InfoPage, index: Int): XmlElement {
        val record = page.record?.copy()?.also {
            it.name = qualified(root, "Page")
            it["xmlns"] = null
        } ?: XmlElement(qualified(root, "Page"))
        setAttribute(record, PAGE_IMAGE, index.toString())
        for (name in listOf(PAGE_TYPE, PAGE_DOUBLE)) if (name in page.changes) setAttribute(record, name, page.changes[name])
        measure(record, page.measures())
        for (name in listOf(PAGE_KEY, PAGE_BOOKMARK)) if (name in page.changes) setAttribute(record, name, page.changes[name])
        return record
    }

    private fun measure(record: XmlElement, m: ImageMeasures?) {
        setAttribute(record, PAGE_SIZE, m?.size?.toString())
        setAttribute(record, PAGE_WIDTH, m?.width?.toString())
        setAttribute(record, PAGE_HEIGHT, m?.height?.toString())
    }

    /** Brings the records in [list] in line with [pages]. A page that had no record gets one when it is new or has something to say. */
    private fun update(list: XmlElement, pages: List<InfoPage>, pagesChanged: Boolean) {
        val root = list.parent ?: list
        val byImage = records(list).groupBy { imageOf(it) ?: -1 }
        if (pagesChanged) {
            val kept = pages.mapTo(HashSet()) { it.origin }
            // A record past the last page goes too, or it would be about the first page that is added.
            for ((image, gone) in byImage) if (image >= 0 && image !in kept) for (r in gone) r.remove(ownLine = true)
            for ((i, page) in pages.withIndex()) {
                if (page.origin < 0) continue
                for (r in byImage[page.origin].orEmpty()) if (i != page.origin) setAttribute(r, PAGE_IMAGE, i.toString())
            }
            sort(list)
        }
        var last: XmlElement? = null
        for ((i, page) in pages.withIndex()) {
            val own = if (page.origin < 0) null else byImage[page.origin]
            if (own != null) {
                for ((name, value) in page.changes) setAttribute(own.first(), name, value)
                if (page.newImage) for (r in own) measure(r, page.measures())
                last = own.last()
            } else if (page.origin < 0 || page.saysMore) {
                val record = newRecord(root, page, i)
                val first = if (last == null) records(list).firstOrNull() else null
                when {
                    last != null -> list.insertAfter(record, last, ownLine = true)
                    first != null -> list.insertBefore(record, first, ownLine = true)
                    else -> list.append(record, ownLine = true)
                }
                last = record
            }
        }
    }

    /** Puts the records in page order. White space, comments and anything else keep their places. */
    private fun sort(list: XmlElement) {
        val records = records(list).filter { (imageOf(it) ?: -1) >= 0 }
        val sorted = records.sortedBy { imageOf(it) }
        if (records.indices.all { records[it] === sorted[it] }) return
        val places = records.map { r -> XmlText("").also { list.insertBefore(it, r) } }
        for (r in records) r.remove()
        for ((i, place) in places.withIndex()) {
            list.insertBefore(sorted[i], place)
            place.remove()
        }
    }

    /**
     * What can be read of a damaged file, written well formed. The tree writes damage back where
     * nobody touched it, and a file that KitePDF writes must open in every program.
     */
    private fun rebuilt(doc: XmlDocument): ByteArray {
        val out = StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        for (n in doc.nodes) if (n is XmlRaw && n.isComment) out.append(comment(n)).append('\n')
        val root = clean(doc.root, 0) ?: XmlElement("ComicInfo")
        return out.append(root.markup).append('\n').toString().encodeToByteArray()
    }

    private fun comment(n: XmlRaw): String = XmlRaw.comment(n.markup.removePrefix("<!--").removeSuffix("-->")).markup

    private fun clean(e: XmlElement, depth: Int): XmlElement? {
        val name = if (e.prefix.isNotEmpty() && e.namespace == null) e.localName else e.name
        if (depth > MAX_DEPTH || !XmlEscape.isName(name)) return null
        val out = XmlElement(name)
        for ((key, value) in e.attributes) {
            val prefix = key.substringBefore(':', "")
            if (XmlEscape.isName(key) && (prefix.isEmpty() || prefix == "xmlns" || e.namespaceOf(prefix) != null)) out[key] = value
        }
        for (child in e.children) {
            val node: XmlNode? = when (child) {
                is XmlElement -> clean(child, depth + 1)
                is XmlText -> XmlText(child.text)
                is XmlRaw -> if (child.isComment) XmlRaw.comment(child.markup.removePrefix("<!--").removeSuffix("-->")) else null
            }
            if (node != null) out.append(node)
        }
        return out
    }

    /** ComicInfo is three levels deep. Damage that nests further is not worth the stack. */
    private const val MAX_DEPTH = 100
}
