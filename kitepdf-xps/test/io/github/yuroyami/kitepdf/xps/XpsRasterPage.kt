package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor

/** A page of [content] on white paper, with [scale] pixels to an XPS unit. */
internal fun rasterPage(
    content: String, resources: List<Pair<String, ByteArray>> = emptyList(), width: Int = 192, height: Int = 96, scale: Double = 1.0,
): KiteRaster {
    val page = XpsDocument.open(XpsFixtures.packageBytes(content, resources, width = width, height = height)).pages.single()
    val canvas = KiteRasterCanvas((width * scale).toInt(), (height * scale).toInt())
    canvas.clear(RgbColor.WHITE)
    page.renderTo(canvas, KiteMatrix.scaling(scale * 96 / 72, scale * 96 / 72))
    return canvas.toRaster()
}

internal fun KiteRaster.rgb(x: Int, y: Int): Int = this[x, y] and 0xFFFFFF
