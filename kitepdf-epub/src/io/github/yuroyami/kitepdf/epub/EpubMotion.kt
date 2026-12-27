package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteMotion
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.svg.SvgFrame
import io.github.yuroyami.kitepdf.svg.SvgImage
import io.github.yuroyami.kitepdf.svg.SvgMotion

/**
 * The time that a frame of a page shows (#1378): [millis] on the clock of the page, and the motions
 * that taps changed. Every SVG of the page moves on this one clock.
 */
internal class EpubMoment(val millis: Long, private val tapped: Map<SvgImage, SvgMotion>) {

    /** Draws [svg] as it is now. False when it stands still, so the caller draws it as ever. */
    fun render(svg: SvgImage, canvas: KiteCanvas, ctm: KiteMatrix, load: (String) -> ByteArray?, picture: (String) -> KiteImageData?, frame: SvgFrame? = null): Boolean {
        val motion = tapped[svg] ?: svg.motion ?: return false
        if (frame == null) motion.render(canvas, ctm, millis, load, picture) else motion.render(canvas, ctm, millis, load, picture, frame)
        return true
    }
}

/** The motion of the SVGs of one page of a book: those in its text, those that an `img` shows, and the backgrounds (#1378). */
internal class EpubMotion(
    private val page: EpubPage,
    /** The SVGs on the page that move, each once. */
    private val moving: List<SvgImage>,
    /** The time of the scripts of the chapter, or null when none run. */
    private val clock: () -> Long?,
    private val tapped: Map<SvgImage, SvgMotion> = emptyMap(),
) : KiteMotion {

    private val motions: List<SvgMotion> = moving.mapNotNull { tapped[it] ?: it.motion }

    /** Whether this is the motion of the same pictures, so what a tap began goes on. */
    fun isOf(images: List<SvgImage>): Boolean = images.size == moving.size && images.indices.all { images[it] === moving[it] }

    override fun at(millis: Long): KitePage = page.at(EpubMoment(millis, tapped))

    override fun nextChange(millis: Long): Long? = motions.mapNotNull { it.nextChange(millis) }.minOrNull()

    override val durationMillis: Long? by lazy {
        var last = 0L
        for (motion in motions) last = maxOf(last, motion.durationMillis ?: return@lazy null)
        last
    }

    override val currentMillis: Long? get() = clock()

    /** Only an `svg` written in the text hears a tap. One that an `img` shows is a picture (SVG 2, 2.7). */
    override fun tapped(x: Double, y: Double, millis: Long): KiteMotion? {
        for ((svg, x0, y0) in page.svgPointsAt(x, y).asReversed()) {
            val next = (tapped[svg] ?: svg.motion ?: continue).tapped(x0, y0, millis) ?: continue
            return EpubMotion(page, moving, clock, tapped + (svg to next))
        }
        return null
    }
}
