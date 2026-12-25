package io.github.yuroyami.kitepdf.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ParentDataModifierNode
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.math.roundToInt

/**
 * What the `pageOverlay` of [KiteDocView] draws in: one page, in the page's own frame. The frame
 * moves and scales with the page, so an element placed on a rectangle of the page stays on that
 * rectangle at any zoom, and grows with the page (#30).
 *
 * An element with neither [displayRect] nor [pageRect] sits at the top-left corner of the page,
 * measured to fit inside the page.
 */
@Stable
public interface KitePageOverlayScope {
    /** The index of the page, as [KiteDocViewState.currentPage] and [KitePageHit.pageIndex] count it. */
    public val pageIndex: Int

    /** The page under the overlay. */
    public val page: KitePage

    /**
     * True while the page is at least partly in the viewport, as [KiteDocViewState.visiblePages]
     * counts it. A pager composes [KiteDocLayout.Paged.offscreenPages] pages on each side of the
     * one on screen, so an element that plays or moves waits for this before it starts, and
     * stops when it turns false (#709). It is snapshot state, so a composition that reads it
     * recomposes when it changes. True by default.
     */
    public val isOnScreen: Boolean get() = true

    /**
     * Sizes the element to [rect] and places it there. [rect] is in the display space of the
     * page: the space of [KiteDocViewState.hitTestDisplay], of search hits, and of the links and
     * media elements of an EPUB page.
     */
    public fun Modifier.displayRect(rect: KiteRectangle): Modifier

    /**
     * Sizes the element to [rect] and places it there. [rect] is in the page's own space: the
     * space of [KiteDocViewState.hitTest] and of the rectangle of a PDF annotation.
     */
    public fun Modifier.pageRect(rect: KiteRectangle): Modifier

    /**
     * Follows a link that an element of the overlay opens, such as a link in a web view over an
     * embedded document (#41), as a tap on a link of the page does: the `onLinkTap` of
     * [KiteDocView] sees it first, and when that does not take it, a link inside the document
     * moves the view to its target. [href] is a link as the page gives its own: on an EPUB page,
     * a zip path with a fragment, as `EpubLink.href` is, or an address with a scheme. [rect] is
     * the area of the link in display space. Call it on the main thread.
     *
     * Returns true when the host or the viewer took the link. The default takes none.
     */
    public fun followLink(href: String, rect: KiteRectangle): Boolean = false
}

/** The `pageOverlay` of the viewer that composes the page. */
internal val LocalKitePageOverlay = compositionLocalOf<(@Composable KitePageOverlayScope.() -> Unit)?> { null }

/** Whether the page of an index is in the viewport, which [KitePageOverlayScope.isOnScreen] reads. */
internal val LocalOverlayOnScreen = staticCompositionLocalOf<(Int) -> Boolean> { { true } }

/** Follows a link that an overlay element opens: a page index, an href and its area on the page. */
internal val LocalOverlayLinks = staticCompositionLocalOf<(Int, String, KiteRectangle) -> Boolean> { { _, _, _ -> false } }

/**
 * [rect], in the page space of this page, as the display-space rectangle it covers, with the
 * smaller y in [KiteRectangle.bottom].
 */
internal fun KitePage.pageToDisplay(rect: KiteRectangle): KiteRectangle {
    val base = displayToDeviceBase()
    val corners = listOf(
        base.transformPoint(rect.left, rect.bottom),
        base.transformPoint(rect.right, rect.top),
        base.transformPoint(rect.left, rect.top),
        base.transformPoint(rect.right, rect.bottom),
    )
    return KiteRectangle(
        corners.minOf { it.first }, corners.minOf { it.second },
        corners.maxOf { it.first }, corners.maxOf { it.second },
    )
}

/** Lays [content] out over [page], each element on the rectangle it asks for. */
@Composable
internal fun PageOverlay(
    page: KitePage,
    pageIndex: Int,
    content: @Composable KitePageOverlayScope.() -> Unit,
    modifier: Modifier,
) {
    val links = LocalOverlayLinks.current
    val onScreen = LocalOverlayOnScreen.current
    val scope = remember(page, pageIndex, links, onScreen) { PageOverlayScope(pageIndex, page, links, onScreen) }
    Layout(content = { scope.content() }, modifier = modifier) { measurables, constraints ->
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else 0
        val sx = if (page.displayWidth > 0.0) width / page.displayWidth else 0.0
        val sy = if (page.displayHeight > 0.0) height / page.displayHeight else 0.0
        // An edge rounds on its own, so two rectangles that share an edge share it on screen. An
        // edge far off the page stops one page away, so a broken rectangle still fits a layout.
        fun edge(value: Double, scale: Double, side: Int): Int =
            (value * scale).takeIf { it.isFinite() }?.coerceIn(-side.toDouble(), 2.0 * side)?.roundToInt() ?: 0
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placed = measurables.map { measurable ->
            val rect = (measurable.parentData as? OverlayRectNode)?.rect
                ?: return@map measurable.measure(loose) to IntOffset.Zero
            val left = edge(rect.left, sx, width)
            val top = edge(rect.bottom, sy, height)
            val right = edge(rect.right, sx, width)
            val bottom = edge(rect.top, sy, height)
            measurable.measure(Constraints.fixed((right - left).coerceAtLeast(0), (bottom - top).coerceAtLeast(0))) to
                IntOffset(left, top)
        }
        layout(width, height) {
            // A page does not mirror in a right-to-left layout, so its overlay does not either.
            for ((placeable, at) in placed) placeable.place(at)
        }
    }
}

private class PageOverlayScope(
    override val pageIndex: Int,
    override val page: KitePage,
    private val links: (Int, String, KiteRectangle) -> Boolean,
    private val onScreen: (Int) -> Boolean,
) : KitePageOverlayScope {
    // It changes only when the page comes on screen or leaves, so a frame of a pan recomposes no overlay.
    private val shown by derivedStateOf { onScreen(pageIndex) }
    override val isOnScreen: Boolean get() = shown

    override fun Modifier.displayRect(rect: KiteRectangle): Modifier = this then OverlayRectElement(rect.normalized())

    override fun Modifier.pageRect(rect: KiteRectangle): Modifier = this then OverlayRectElement(page.pageToDisplay(rect))

    override fun followLink(href: String, rect: KiteRectangle): Boolean = links(pageIndex, href, rect.normalized())
}

/** The display-space rectangle an overlay element asks for, with the smaller y in [KiteRectangle.bottom]. */
private class OverlayRectNode(var rect: KiteRectangle) : Modifier.Node(), ParentDataModifierNode {
    override fun Density.modifyParentData(parentData: Any?): Any = this@OverlayRectNode
}

private class OverlayRectElement(val rect: KiteRectangle) : ModifierNodeElement<OverlayRectNode>() {
    override fun create(): OverlayRectNode = OverlayRectNode(rect)

    override fun update(node: OverlayRectNode) {
        node.rect = rect
    }

    override fun equals(other: Any?): Boolean = other is OverlayRectElement && other.rect == rect

    override fun hashCode(): Int = rect.hashCode()
}
