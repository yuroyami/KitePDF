package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.drawUnpaintedText
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList

/**
 * A canvas that writes to a page of an XPS document. [XpsBuilder.addPage] draws a page of any
 * document on one, and [XpsPageScope.canvas] gives one to an app that draws by itself. Its device
 * space is points of the page, from the top left with y down.
 *
 * It keeps what is drawn until the page is done, and then writes paths, gradients, pictures and
 * text. Text is in fonts that the document embeds, made of the outlines that were drawn, so it can be
 * searched and copied, and no reader needs a font of the original.
 *
 * XPS has no blend modes, no knockout groups and no meshes of colour. Where a page has one, the area
 * that it covers becomes a picture of what the page shows there, at the resolution of the builder.
 * The text under such a picture is still there for a search.
 */
public class XpsCanvas private constructor(
    private val scope: XpsPageScope,
    private val bounds: KiteRectangle,
    private val list: KiteDisplayList,
) : KiteCanvas by list {

    internal constructor(scope: XpsPageScope, bounds: KiteRectangle) :
        this(scope, bounds.normalized(), KiteDisplayList(bounds.normalized(), scope.draft.pool.pixelsPerPoint, scope.draft.pool.hostOutlines))

    /** Adds the text that [page] has and did not draw here, where [place] says that the page stands. */
    internal fun unpaintedTextOf(page: KitePage, place: KiteMatrix): Unit = page.drawUnpaintedText(list, list, place)

    internal fun finish(out: XpsMarkup) {
        val page = KiteRectangle(0.0, 0.0, scope.width, scope.height)
        val whole = bounds.left <= page.left && bounds.bottom <= page.bottom && bounds.right >= page.right && bounds.top >= page.top
        val markup = XpsMarkup()
        XpsListWriter(scope.draft, list, bounds).write(markup)
        if (markup.isEmpty) return
        // The page cuts what leaves it by itself.
        if (whole) out.add(markup) else out.add("<Canvas Clip=\"").add(rectangleData(bounds)).add("\">").add(markup).add("</Canvas>")
    }
}
