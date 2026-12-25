package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KiteRectangle

/**
 * The link annotations of this page as links that every format has: those to an address and those to
 * a page of [document] (ISO 32000-1, 12.5.6.5). A destination counts before an action, as in a tap.
 */
internal fun PdfPage.linksIn(document: PdfDocument): List<KiteLink> = annotations.mapNotNull { annotation ->
    if (annotation.subtype != PdfAnnotation.Subtype.Link || annotation.isHidden) return@mapNotNull null
    val place = document.resolveDestination(annotation.rawDestination ?: (annotation.action as? PdfAction.GoTo)?.destination)
    val page = place?.pageIndex
    val uri = annotation.uri
    when {
        page != null -> KiteLink(displayed(annotation.rect), target = KiteBookmark.Page(page), targetY = { document.pages.getOrNull(page)?.let(place::topOn) })
        uri != null -> KiteLink(displayed(annotation.rect), uri = uri)
        else -> null
    }
}

/** [rect] in the page space of this page as the display-space box that it covers, with the smaller y in [KiteRectangle.bottom]. */
private fun PdfPage.displayed(rect: KiteRectangle): KiteRectangle {
    // The page turns in quarters, so two corners say it all.
    val base = pageToDeviceBase()
    val (x0, y0) = base.transformPoint(rect.left, rect.bottom)
    val (x1, y1) = base.transformPoint(rect.right, rect.top)
    return KiteRectangle(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))
}
