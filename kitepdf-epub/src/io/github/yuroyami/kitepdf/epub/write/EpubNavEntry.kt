package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.epub.TocEntry

/**
 * One entry of a table of contents or of a page list, to write into a book with
 * [EpubBuilder.tableOfContents] or [EpubEditor.tableOfContents].
 *
 * @property label the text of the entry.
 * @property href the file that it goes to, with `#` and an id for a place inside it, or null for a
 *   heading over its [children]. In a builder it is the name that the chapter has there, such as
 *   `chapter2.xhtml#part`, and in an editor its zip path, as [EpubEditor.chapterPath] gives it.
 * @property children the entries under this one.
 */
public class EpubNavEntry(
    public val label: String,
    public val href: String?,
    public val children: List<EpubNavEntry> = emptyList(),
) {
    /** An entry like [entry] of a book that is open. */
    public constructor(entry: TocEntry) : this(
        entry.label, entry.href?.let { it + (entry.fragment?.let { f -> "#$f" } ?: "") }, entry.children.map { EpubNavEntry(it) },
    )

    /** This entry with other values. */
    public fun copy(label: String = this.label, href: String? = this.href, children: List<EpubNavEntry> = this.children): EpubNavEntry =
        EpubNavEntry(label, href, children)

    override fun equals(other: Any?): Boolean = other is EpubNavEntry && label == other.label && href == other.href && children == other.children
    override fun hashCode(): Int = label.hashCode() * 31 + (href?.hashCode() ?: 0)
    override fun toString(): String = "$label -> $href" + if (children.isEmpty()) "" else " $children"
}
