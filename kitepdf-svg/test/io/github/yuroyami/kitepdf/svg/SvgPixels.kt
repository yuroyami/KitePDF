package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.math.abs
import kotlin.test.assertTrue

/** Draws [body] in a 100 by 100 `<svg>` with [attrs] over white, one pixel for each user unit. */
internal fun drawSvg(body: String, attrs: String = "", load: ((String) -> ByteArray?)? = null): KiteRaster {
    val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100" $attrs>$body</svg>"""
    val canvas = KiteRasterCanvas(100, 100)
    canvas.clear(RgbColor.WHITE)
    SvgImage.parse(svg.encodeToByteArray())!!.render(canvas, KiteMatrix.IDENTITY, load)
    return canvas.toRaster()
}

/** Fails unless the pixel at ([x], [y]) is [rgb], written `0xRRGGBB`, within [tolerance] on each channel. */
internal fun KiteRaster.assertPixel(rgb: Int, x: Int, y: Int, what: String = "", tolerance: Int = 6) {
    val p = this[x, y]
    val near = listOf(16, 8, 0).all { abs((p shr it and 0xFF) - (rgb shr it and 0xFF)) <= tolerance }
    fun hex(v: Int) = (v and 0xFFFFFF).toString(16).padStart(6, '0')
    assertTrue(near, "$what at ($x, $y): expected ${hex(rgb)}, got ${hex(p)}")
}
