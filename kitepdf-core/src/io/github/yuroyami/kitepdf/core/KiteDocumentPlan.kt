package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import kotlin.coroutines.cancellation.CancellationException

/**
 * The pages that go from a document of any format into another file, with where their links and the
 * outline lead there. Every writer that takes a whole document uses it, so that a link means the same
 * in each of them.
 *
 * Pages have a position here, counted from 0 in the order they were asked for, and links and outline
 * entries lead to positions. What leads to a page that was not asked for is left out.
 *
 * A reflowable book lays out no more chapters than the pages need. Read the [page] and its [links]
 * together, one page after the other, because a book can drop the layout of an earlier chapter.
 *
 * @param pages the indices of the pages in [document], or null for all of them. A page can come twice,
 *   and then links lead to the first copy.
 * @param cancellation ends the work with a [CancellationException] between two pages and inside a page.
 * @param change what goes into the file in place of a page, such as the page with a number under it.
 * @param onFailure gets a page that cannot be drawn, which then becomes an empty page. Null lets the
 *   exception out.
 * @param onDone runs after each page, with how many are done.
 * @param onLoss gets what does not go along although its page does, such as a link: the position of the
 *   page, a sentence for a person, and the exception behind it, if there is one. Null lets the exception out.
 */
@KiteRawApi
public class KiteDocumentPlan(
    public val document: KiteDocument,
    pages: List<Int>? = null,
    private val cancellation: KiteCancellation? = null,
    private val change: ((position: Int, page: KitePage) -> KitePage)? = null,
    private val onFailure: ((position: Int, failure: Exception) -> Unit)? = null,
    private val onDone: ((done: Int) -> Unit)? = null,
    private val onLoss: ((position: Int, what: String, failure: Exception?) -> Unit)? = null,
) {

    /** A place in the new file: a page, and the height on it in display space, or null for its top. */
    @KiteRawApi
    public class Place(public val position: Int, public val top: Double?)

    /** An area of a page that leads to an address or to a [place]. One of the two is there. */
    @KiteRawApi
    public class Link(public val rect: KiteRectangle, public val uri: String?, public val place: Place?)

    /** An entry of the outline. One without a [place] has children that have one. */
    @KiteRawApi
    public class Entry(public val title: String, public val place: Place?, public val children: List<Entry>)

    /** The index in [document] of the page at each position. */
    public val indices: List<Int>

    private val locations: List<KiteLocation>
    private val positions = HashMap<KiteLocation, Int>()

    /** How many pages of [document] the chapters hold that the plan had to lay out, and how many chapters those are. */
    private val chapters: Int
    private val starts = ArrayList<Int>()

    init {
        pages?.forEach { require(it >= 0) { "Pages are counted from 0, so there is no page $it" } }
        val last = pages?.maxOrNull() ?: if (pages == null) Int.MAX_VALUE else -1
        var known = 0
        var chapter = 0
        while (chapter < document.chapterCount && known <= last) {
            checkCancelled()
            starts += known
            known += document.pageCountIn(chapter++)
        }
        chapters = chapter
        if (pages != null) require(last < known) { "The document has $known pages, so there is no page $last" }
        indices = pages?.toList() ?: List(known) { it }
        locations = indices.map(::locationOf)
        locations.forEachIndexed { at, location -> if (location !in positions) positions[location] = at }
    }

    /** How many pages the new file gets. */
    public val size: Int get() = indices.size

    /** The position of the page that is being drawn, or -1 before the first. */
    public var current: Int = -1
        private set

    /** The page at [position], as it goes into the file. */
    public fun page(position: Int): KitePage {
        val page = document.page(locations[position]).let { change?.invoke(position, it) ?: it }
        return if (cancellation == null) page else CancellablePage(page, cancellation)
    }

    /**
     * Draws the page at [position] with [draw] and gives what that gives, or null when it failed. The
     * writer then adds an empty page of the same size.
     */
    public fun <T : Any> take(position: Int, draw: (KitePage) -> T): T? {
        checkCancelled()
        current = position
        val result = try {
            draw(page(position))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            (onFailure ?: throw failure)(position, failure)
            null
        }
        onDone?.invoke(position + 1)
        return result
    }

    /** The size on paper of the page at [position], or the one that [sizeOf] gives it. */
    public fun sizeAt(position: Int, sizeOf: ((KitePage) -> KitePaperSize)? = null): KitePaperSize {
        val page = document.page(locations[position])
        return sizeOf?.invoke(page) ?: KitePaperSize(page.displayWidth * page.pointsPerUnit, page.displayHeight * page.pointsPerUnit)
    }

    private fun checkCancelled() {
        if (cancellation?.isCancelled() == true) throw CancellationException("The work on the document was cancelled")
    }

    /** A page that ends its drawing with an exception once it is cancelled, so that no half of a page goes into a file. */
    private class CancellablePage(private val page: KitePage, private val cancellation: KiteCancellation) : KitePage by page {
        override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) = renderTo(canvas, deviceCtm, cancellation)

        override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation) {
            runCancellableDecodes(cancellation) { page.renderTo(canvas, deviceCtm, cancellation) }
            if (cancellation.isCancelled()) throw CancellationException("The work on the document was cancelled")
        }
    }

    /** The chapter of [document] that the page at [position] is in. */
    public fun chapterOf(position: Int): Int = locations[position].chapter

    /**
     * The links of the page at [position] that lead to an address or to a page of the plan. One that cannot
     * be read is left out and told to `onLoss`, so that it does not cost its page.
     */
    public fun links(position: Int): List<Link> {
        fun <T> read(what: String, block: () -> T): T? = try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            lose(position, "$what cannot be read: ${failure.message ?: failure::class.simpleName}", failure)
            null
        }
        return read("The links of the page") { document.page(locations[position]).hyperlinks }.orEmpty().mapNotNull { link ->
            read("A link of the page") {
                val uri = link.uri
                if (uri != null) return@read Link(link.rect, uri, null)
                val target = link.target ?: link.href?.let(document::bookmarkOf) ?: return@read null
                placeOf(target) { link.targetY }?.let { Link(link.rect, null, it) }
            }
        }
    }

    /** Tells that something of the page at [position] does not go along: [what] is a sentence for a person. Without `onLoss` a [failure] goes out. */
    public fun lose(position: Int, what: String, failure: Exception? = null) {
        val tell = onLoss
        if (tell != null) tell(position, what, failure) else if (failure != null) throw failure
    }

    /** The outline of [document], without the entries that lead nowhere in the plan and have no children that do. */
    public val outline: List<Entry> by lazy { entries(document.outline, 0) }

    private fun entries(from: List<KiteOutlineItem>, depth: Int): List<Entry> = if (depth > MOST_LEVELS) emptyList() else from.mapNotNull { item ->
        val target = item.target
        val index = item.pageIndex
        val place = when {
            target != null -> placeOf(target) { item.targetY }
            index != null -> if (index in 0 until knownPages) placeAt(locationOf(index)) { item.targetY } else null
            else -> null
        }
        val children = entries(item.children, depth + 1)
        if (place == null && children.isEmpty()) null else Entry(item.title, place, children)
    }

    private val knownPages: Int get() = if (chapters == 0) 0 else starts.last() + document.pageCountIn(chapters - 1)

    /** Where [bookmark] is in the new file, or null when it is on no page of the plan. Only chapters that are laid out are asked. */
    private fun placeOf(bookmark: KiteBookmark, top: () -> Double?): Place? {
        if (bookmark is KiteBookmark.Page) return if (bookmark.pageIndex in 0 until knownPages) placeAt(locationOf(bookmark.pageIndex), top) else null
        if (bookmark.chapter >= chapters) return null
        return placeAt(document.locate(bookmark)) { top() ?: document.topOf(bookmark) }
    }

    private fun placeAt(location: KiteLocation, top: () -> Double?): Place? {
        val position = positions[location] ?: return null
        val height = document.page(location).displayHeight
        return Place(position, top()?.takeIf { it > 0.0 && it < height })
    }

    private fun locationOf(index: Int): KiteLocation {
        val at = starts.binarySearch(index)
        // Of chapters that start at one index, all but the last are empty.
        var chapter = if (at >= 0) at else -at - 2
        while (chapter + 1 < starts.size && starts[chapter + 1] == index) chapter++
        return KiteLocation(chapter, index - starts[chapter])
    }

    @KiteRawApi
    public companion object {
        private const val MOST_LEVELS = 64
        private val REFUSED = Regex("[\\u0000-\\u0020\"<>\\\\^`{|}\\u007F]")
        private val UNSAFE = listOf("javascript:", "vbscript:", "data:")
        private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:.")

        /**
         * The address that somebody meant with [uri], for a format that takes only whole ones: `www.example.org`
         * gets its scheme, a line break goes, as in every browser (URL Standard, 4.4), and a character that no
         * address has, such as a space or a quote, is written as `%20` or `%22` (RFC 3986, 2; RFC 3987, 2.2).
         * Null for one that has no scheme and does not begin with `www.`, and for one that runs a script or
         * holds a document of its own, which a file from elsewhere must not bring into a new one.
         */
        public fun addressOf(uri: String): String? {
            val clean = uri.trim { it <= ' ' }.filterNot { it == '\t' || it == '\n' || it == '\r' }.replace(REFUSED) { "%" + it.value[0].code.toString(16).uppercase().padStart(2, '0') }
            if (UNSAFE.any { clean.startsWith(it, ignoreCase = true) }) return null
            return if (SCHEME.containsMatchIn(clean)) clean else if (clean.startsWith("www.", ignoreCase = true) && clean.length > 4) "http://$clean" else null
        }
    }
}
