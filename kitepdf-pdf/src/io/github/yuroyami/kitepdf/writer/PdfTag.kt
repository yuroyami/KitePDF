package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfNull
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfString

/** The standard structure types that [ContentStreamBuilder.tagged] writes (ISO 32000-1, 14.8.4). */
public enum class PdfTag {
    // Grouping elements, which hold other elements (14.8.4.2).
    Document, Part, Sect, Div, BlockQuote, Caption, TOC, TOCI,

    // Paragraphs and headings (14.8.4.3.2).
    P, H1, H2, H3, H4, H5, H6,

    /** A list, of [LI] items, each a [Lbl] with the bullet or the number and an [LBody] (14.8.4.3.3). */
    L, LI, Lbl, LBody,

    /** A table, of [TR] rows, or of [THead], [TBody] and [TFoot] groups of them; a row holds [TH] and [TD] cells (14.8.4.3.4). */
    Table, THead, TBody, TFoot, TR, TH, TD,

    // Elements inside a line (14.8.4.4).
    Span, Quote, Note, Reference, Code,

    /** The text of a link together with its annotation, which `link` adds inside. */
    Link,

    // Illustrations, which take an alternative text (14.8.4.5).
    Figure, Formula, Form,
}

/**
 * What an element says beyond its tag (ISO 32000-1, 14.8.5): for a [PdfTag.TH] the cells it is the
 * head of, by default those of its [Scope.Column], for a cell the rows and columns it spans, and for a
 * [PdfTag.Figure] or a table its [bounds] on the page.
 */
public class PdfTagAttributes(
    public val scope: Scope? = null,
    public val rowSpan: Int = 1,
    public val columnSpan: Int = 1,
    public val bounds: KiteRectangle? = null,
) {
    init {
        require(rowSpan >= 1 && columnSpan >= 1) { "A cell spans one row and one column or more, not $rowSpan and $columnSpan" }
    }

    /** The cells that a header cell stands for. */
    public enum class Scope { Row, Column, Both }
}

/** An element that [ContentStreamBuilder.tagged] made. [ContentStreamBuilder.continued] draws more of it, on a later page too. */
public class PdfTaggedElement internal constructor(
    public val tag: PdfTag,
    internal val alt: String?,
    internal val actualText: String?,
    internal val language: String?,
    internal val attributes: PdfTagAttributes?,
) {
    internal val kids = ArrayList<StructureKid>()
}

/** What a [PdfTaggedElement] holds, in reading order. */
internal sealed class StructureKid {
    class Element(val element: PdfTaggedElement) : StructureKid()

    /** The marked-content sequence [id] of the page that [page] drew. */
    class Content(val page: ContentStreamBuilder, val id: Int) : StructureKid()

    /** The annotation at [index] of the ones [page] added. */
    class Annotation(val page: ContentStreamBuilder, val index: Int) : StructureKid()
}

/** Writes the elements of [pages], null for a page without any, as the structure tree of a document (ISO 32000-1, 14.7.2; #1112). */
internal class StructureWriter(private val pages: List<ContentStreamBuilder?>) {

    private val roots = pages.filterNotNull().distinct().flatMap { it.structure }
    private val indexOf = HashMap<ContentStreamBuilder, Int>().apply { for ((i, page) in pages.withIndex()) if (page != null) getOrPut(page) { i } }

    val isEmpty: Boolean get() = roots.isEmpty()

    /** [pageRefs] are the pages in the document of [editor], and [annotations] the annotations that each one added. */
    fun write(editor: PdfEditor, pageRefs: List<PdfReference>, annotations: List<List<PdfReference>>, showTitle: Boolean) {
        if (isEmpty) return
        val root = editor.allocateReference()
        // The element that each sequence and each annotation belongs to, for the parent tree (14.7.4.4).
        val sequences = pages.map { arrayOfNulls<PdfReference>(it?.sequences ?: 0) }
        val annotated = ArrayList<PdfReference>()
        val notes = ArrayList<PdfObject>()

        fun write(element: PdfTaggedElement, parent: PdfReference): PdfReference {
            val ref = editor.allocateReference()
            val kids = ArrayList<PdfObject>()
            // A sequence on the element's own page is its number alone (14.7.4.2), the form that MuPDF looks for.
            val own = element.kids.firstNotNullOfOrNull { kid -> (kid as? StructureKid.Content)?.let { indexOf[it.page] } }
            for (kid in element.kids) when (kid) {
                is StructureKid.Element -> kids += write(kid.element, ref)
                is StructureKid.Content -> {
                    val page = indexOf[kid.page] ?: continue // a page that was drawn and never added
                    sequences[page][kid.id] = ref
                    val id = PdfInt(kid.id.toLong())
                    kids += if (page == own) id else PdfDictionary(linkedMapOf("Type" to PdfName("MCR"), "Pg" to pageRefs[page], "MCID" to id))
                }
                is StructureKid.Annotation -> {
                    val page = indexOf[kid.page] ?: continue
                    val annotation = annotations[page][kid.index]
                    kids += PdfDictionary(linkedMapOf("Type" to PdfName("OBJR"), "Pg" to pageRefs[page], "Obj" to annotation))
                    joinAnnotation(editor, annotation, (pages.size + annotated.size).toLong(), element)
                    annotated += ref
                }
            }
            val dict = linkedMapOf<String, PdfObject>("Type" to PdfName("StructElem"), "S" to PdfName(element.tag.name), "P" to parent)
            if (own != null) dict["Pg"] = pageRefs[own]
            if (kids.isNotEmpty()) dict["K"] = PdfArray(kids)
            element.alt?.let { dict["Alt"] = PdfString(PdfText.encodeTextString(it)) }
            element.actualText?.let { dict["ActualText"] = PdfString(PdfText.encodeTextString(it)) }
            element.language?.let { dict["Lang"] = PdfString(PdfText.encodeTextString(it)) }
            // PDF/UA-1, 7.9 asks for a unique /ID on every note, and 14.7.2 for a name tree of the ids there are.
            if (element.tag == PdfTag.Note) {
                val id = PdfString(PdfText.encodeTextString("note" + (notes.size / 2 + 1).toString().padStart(8, '0')))
                dict["ID"] = id
                notes += id
                notes += ref
            }
            attributesOf(element).takeIf { it.isNotEmpty() }?.let { dict["A"] = it.singleOrNull() ?: PdfArray(it) }
            editor.updateObject(ref, PdfDictionary(dict))
            return ref
        }

        // One Document element holds the others, as ISO 32000-2, 14.8.4.3 asks for and PDF 1.7 allows.
        val whole = roots.singleOrNull()?.takeIf { it.tag == PdfTag.Document }
            ?: PdfTaggedElement(PdfTag.Document, null, null, null, null).also { all -> roots.mapTo(all.kids) { StructureKid.Element(it) } }
        val top = write(whole, root)

        val parents = ArrayList<PdfObject>()
        for ((i, owners) in sequences.withIndex()) {
            if (owners.isEmpty() && annotations[i].isEmpty()) continue
            val page = LinkedHashMap((editor.effectiveObject(pageRefs[i].objectNumber) as PdfDictionary).map)
            if (owners.isNotEmpty()) {
                parents += PdfInt(i.toLong())
                parents += editor.addObject(PdfArray(owners.map { it ?: PdfNull }))
                page["StructParents"] = PdfInt(i.toLong())
            }
            // The keyboard goes through the annotations in the order of the structure (12.5.1, Table 30).
            if (annotations[i].isNotEmpty()) page["Tabs"] = PdfName("S")
            editor.updateObject(pageRefs[i], PdfDictionary(page))
        }
        for ((k, owner) in annotated.withIndex()) {
            parents += PdfInt((pages.size + k).toLong())
            parents += owner
        }
        val tree = linkedMapOf(
            "Type" to PdfName("StructTreeRoot"),
            "K" to top,
            "ParentTree" to editor.addObject(PdfDictionary(linkedMapOf("Nums" to PdfArray(parents)))),
            "ParentTreeNextKey" to PdfInt((pages.size + annotated.size).toLong()),
        )
        if (notes.isNotEmpty()) tree["IDTree"] = editor.addObject(PdfDictionary(linkedMapOf("Names" to PdfArray(notes))))
        editor.updateObject(root, PdfDictionary(tree))
        editor.setCatalogEntry("StructTreeRoot", root)
        editor.setCatalogEntry("MarkInfo", PdfDictionary(linkedMapOf("Marked" to io.github.yuroyami.kitepdf.core.parser.PdfBoolean(true))))
        // A window shows the title and not the name of the file, as PDF/UA-1, 7.1 asks for.
        if (showTitle) editor.changeCatalogDict("ViewerPreferences") { it["DisplayDocTitle"] = io.github.yuroyami.kitepdf.core.parser.PdfBoolean(true) }
    }

    /** Gives [annotation] its key into the parent tree, and a link the words that a reader says for it (PDF/UA-1, 7.18.5). */
    private fun joinAnnotation(editor: PdfEditor, annotation: PdfReference, key: Long, element: PdfTaggedElement) {
        val dict = LinkedHashMap((editor.effectiveObject(annotation.objectNumber) as PdfDictionary).map)
        dict["StructParent"] = PdfInt(key)
        if ((dict["Contents"] as? PdfString)?.asText().isNullOrEmpty()) {
            val uri = (dict["A"] as? PdfDictionary)?.get("URI")
            (element.alt?.let { PdfString(PdfText.encodeTextString(it)) } ?: uri)?.let { dict["Contents"] = it }
        }
        editor.updateObject(annotation, PdfDictionary(dict))
    }

    /** The attribute objects of [element], one for each owner (14.7.5.1). */
    private fun attributesOf(element: PdfTaggedElement): List<PdfObject> {
        val attributes = element.attributes ?: if (element.tag == PdfTag.TH) PdfTagAttributes() else return emptyList()
        val table = linkedMapOf<String, PdfObject>("O" to PdfName("Table"))
        (attributes.scope ?: PdfTagAttributes.Scope.Column.takeIf { element.tag == PdfTag.TH })?.let { table["Scope"] = PdfName(it.name) }
        if (attributes.rowSpan > 1) table["RowSpan"] = PdfInt(attributes.rowSpan.toLong())
        if (attributes.columnSpan > 1) table["ColSpan"] = PdfInt(attributes.columnSpan.toLong())
        return buildList {
            if (table.size > 1) add(PdfDictionary(table))
            attributes.bounds?.normalized()?.let { b ->
                add(PdfDictionary(linkedMapOf("O" to PdfName("Layout"), "BBox" to PdfArray(listOf(b.left, b.bottom, b.right, b.top).map { PdfReal(it) }))))
            }
        }
    }
}
