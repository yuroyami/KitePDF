package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfNull
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfString

/**
 * One item of an outline that [PdfEditor.setOutline] writes (ISO 32000-1, 12.3.3; #921).
 *
 * The item goes to page [pageIndex] (0-based, in the order the editor has the pages), with [top]
 * the height on the page in default user space to scroll to, or to the whole page when [top] is
 * null; or to the named destination [namedDestination]; or nowhere when both are null. [open]
 * says whether its [children] show at first.
 */
public class PdfOutlineItem(
    public val title: String,
    public val pageIndex: Int? = null,
    public val top: Double? = null,
    public val namedDestination: String? = null,
    public val children: List<PdfOutlineItem> = emptyList(),
    public val open: Boolean = true,
) {
    init {
        require(pageIndex == null || namedDestination == null) { "an outline item goes to a page or to a named destination, not both" }
    }
}

/**
 * One range of page labels that [PdfEditor.setPageLabels] writes (ISO 32000-1, 12.4.2, Table 159;
 * #921): from page [firstPage] (0-based) to the next range, each page is labelled [prefix] and
 * then its number in [style], counting from [start]. A null [style] labels with the prefix alone.
 */
public class PdfPageLabel(
    public val firstPage: Int,
    public val style: Style? = Style.Decimal,
    public val prefix: String = "",
    public val start: Int = 1,
) {
    init {
        require(firstPage >= 0) { "a page index is 0 or more, not $firstPage" }
        require(start >= 1) { "a page label counts from 1 or more, not $start" }
    }

    /** The numbering styles of Table 159. */
    public enum class Style(internal val code: String) {
        /** 1, 2, 3 */
        Decimal("D"),

        /** I, II, III */
        UppercaseRoman("R"),

        /** i, ii, iii */
        LowercaseRoman("r"),

        /** A to Z, then AA to ZZ */
        UppercaseLetters("A"),

        /** a to z, then aa to zz */
        LowercaseLetters("a"),
    }
}

/** The objects of an outline of [items], which has at least one (ISO 32000-1, 12.3.3), and the reference to its root. */
internal fun writeOutline(
    items: List<PdfOutlineItem>, allocate: () -> PdfReference, pageAt: (Int) -> PdfReference, emit: (PdfReference, PdfObject) -> Unit,
): PdfReference {
    fun text(s: String) = PdfString(PdfText.encodeTextString(s))
    // The descendants that show when the item is open (Table 153).
    fun shown(item: PdfOutlineItem): Int = item.children.size + item.children.filter { it.open }.sumOf { shown(it) }
    val root = allocate()
    fun write(level: List<PdfOutlineItem>, parent: PdfReference): Pair<PdfReference, PdfReference> {
        val refs = level.map { allocate() }
        for ((i, item) in level.withIndex()) {
            val dict = linkedMapOf<String, PdfObject>("Title" to text(item.title), "Parent" to parent)
            if (i > 0) dict["Prev"] = refs[i - 1]
            if (i < level.lastIndex) dict["Next"] = refs[i + 1]
            if (item.children.isNotEmpty()) {
                val (first, last) = write(item.children, refs[i])
                dict["First"] = first
                dict["Last"] = last
                dict["Count"] = PdfInt(if (item.open) shown(item).toLong() else -shown(item).toLong())
            }
            when {
                item.namedDestination != null -> dict["Dest"] = text(item.namedDestination)
                item.pageIndex != null -> {
                    val page = pageAt(item.pageIndex)
                    dict["Dest"] = PdfArray(if (item.top != null) listOf(page, PdfName("XYZ"), PdfNull, PdfReal(item.top), PdfNull) else listOf(page, PdfName("Fit")))
                }
            }
            emit(refs[i], PdfDictionary(dict))
        }
        return refs.first() to refs.last()
    }
    val (first, last) = write(items, root)
    val count = items.size + items.filter { it.open }.sumOf { shown(it) }
    emit(root, PdfDictionary(linkedMapOf("Type" to PdfName("Outlines"), "First" to first, "Last" to last, "Count" to PdfInt(count.toLong()))))
    return root
}

/** The number tree of [labels], which has at least one range (ISO 32000-1, 12.4.2). */
internal fun pageLabelsOf(labels: List<PdfPageLabel>): PdfDictionary {
    val sorted = labels.sortedBy { it.firstPage }
    require(sorted.first().firstPage == 0) { "the page labels must start at page 0" }
    require(sorted.zipWithNext().all { (a, b) -> a.firstPage < b.firstPage }) { "two page label ranges start at the same page" }
    val nums = sorted.flatMap { label ->
        val dict = linkedMapOf<String, PdfObject>()
        label.style?.let { dict["S"] = PdfName(it.code) }
        if (label.prefix.isNotEmpty()) dict["P"] = PdfString(PdfText.encodeTextString(label.prefix))
        if (label.start != 1) dict["St"] = PdfInt(label.start.toLong())
        listOf(PdfInt(label.firstPage.toLong()), PdfDictionary(dict))
    }
    return PdfDictionary(linkedMapOf("Nums" to PdfArray(nums)))
}
