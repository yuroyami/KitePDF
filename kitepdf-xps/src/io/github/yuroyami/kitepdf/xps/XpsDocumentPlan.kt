package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KiteOutlineItem
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle

/**
 * The pages that go from a document of any format into an XPS one, with their links and the places
 * that links and the outline lead to. [linkTo] gives the top of the page at a position of [taken].
 */
internal class XpsDocumentPlan(
    private val document: KiteDocument, taken: List<Int>, links: (index: Int, page: KitePage) -> List<KiteLink>,
    private val pool: XpsPool, private val linkTo: (Int) -> XpsLink,
) {
    class Page(val page: KitePage, val links: List<XpsPageLink>, val names: Map<String, KiteRectangle>)

    private val source = document.pages
    private val positions = HashMap<Int, Int>()

    /** For each page of the document, the heights that something leads to with their names. */
    private val names = HashMap<Int, LinkedHashMap<Double, String>>()
    private val found: List<List<XpsPageLink>>
    private val outline: List<XpsOutlineItem>
    val pages: List<Page>

    init {
        for (i in taken) require(i in source.indices) { "The document has ${source.size} pages, so there is no page $i" }
        taken.forEachIndexed { at, i -> if (i !in positions) positions[i] = at }
        found = taken.map { i ->
            links(i, source[i]).mapNotNull { link ->
                val address = link.uri
                val target = if (address != null) XpsBuilder.addressOrNull(address) else link.target?.let { targetOf(it, link.targetY) }
                target?.let { XpsPageLink(link.rect, it) }
            }
        }
        // The outline before the pages, because it names places on them.
        outline = items(document.outline)
        val placed = HashSet<Int>()
        pages = taken.mapIndexed { at, i ->
            val page = source[i]
            // A page that is taken twice has its names once.
            val own = if (placed.add(i)) names[i].orEmpty().entries.associate { (y, name) -> name to KiteRectangle(0.0, y, page.displayWidth, y + 1.0) } else emptyMap()
            Page(page, found[at], own)
        }
    }

    fun outline(): List<XpsOutlineItem> = outline

    private fun targetOf(bookmark: KiteBookmark, y: Double?): XpsLink? {
        val index = document.pageIndexOf(document.locate(bookmark)) ?: return null
        val to = positions[index] ?: return null
        val top = (y ?: document.topOf(bookmark))?.takeIf { it > 0.0 && it < source[index].displayHeight } ?: return linkTo(to)
        return XpsLink.Name(names.getOrPut(index) { LinkedHashMap() }.getOrPut(top) { pool.nextName() })
    }

    private fun items(from: List<KiteOutlineItem>): List<XpsOutlineItem> = from.mapNotNull { item ->
        val target = item.target?.let { targetOf(it, null) } ?: item.pageIndex?.let { positions[it] }?.let(linkTo)
        val children = items(item.children)
        if (target == null && children.isEmpty()) null else XpsOutlineItem(item.title, target, children)
    }
}
