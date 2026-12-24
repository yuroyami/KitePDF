package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KiteMotion
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.runCancellableDecodes

/** One page of the image, drawn by [draw]. */
internal inline fun SvgImage.drawPage(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation?, crossinline draw: () -> Unit) {
    canvas.beginPage(width, height, deviceCtm)
    // An image decode reads the cancellation too, so one large embedded image cannot hold the render (#905).
    runCancellableDecodes(cancellation) { draw() }
    canvas.endPage()
}

/** The motion of a standalone SVG (#1378). */
internal class SvgPageMotion(
    private val image: SvgImage,
    private val version: Int,
    private val moves: SvgMotion,
    /** The clock of the document's scripts, when they run. */
    private val clock: (() -> Long)?,
) : KiteMotion {
    override fun at(millis: Long): KitePage = Frame(millis)
    override fun nextChange(millis: Long): Long? = moves.nextChange(millis)
    override val durationMillis: Long? get() = moves.durationMillis
    override val currentMillis: Long? get() = clock?.invoke()
    override fun tapped(x: Double, y: Double, millis: Long): KiteMotion? =
        moves.tapped(x, y, millis)?.let { SvgPageMotion(image, version, it, clock) }

    /** The page at one time. It is the page of the document in everything but what it draws. */
    private inner class Frame(private val millis: Long) : KitePage {
        override val contentVersion: Int get() = version
        override val displayWidth: Double get() = image.width
        override val displayHeight: Double get() = image.height
        override fun displayToDeviceBase(): KiteMatrix = KiteMatrix.IDENTITY
        override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix): Unit = render(canvas, deviceCtm, null)
        override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation): Unit = render(canvas, deviceCtm, cancellation)

        private fun render(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation?) =
            image.drawPage(canvas, deviceCtm, cancellation) { moves.render(canvas, deviceCtm, millis, stop = cancellation) }

        private val seen: SvgDocument.Shown by lazy {
            moves.at(millis) { stage -> SvgDocument.Shown(stage.image, version, null).also { it.linkPass } }
        }

        override fun textContent(): KiteStructuredText = seen.text
        override val hyperlinks: List<KiteLink> get() = seen.hyperlinks
    }
}
