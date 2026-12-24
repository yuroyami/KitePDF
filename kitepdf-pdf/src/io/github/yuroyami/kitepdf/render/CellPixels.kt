package io.github.yuroyami.kitepdf.render

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import kotlin.math.floor
import kotlin.math.hypot

/**
 * One period of a tiling pattern as pixels, [width] by [height] of them, which repeats without end
 * in both directions (ISO 32000-1, 8.7.3.1). It is the top left corner of [raster].
 *
 * [average] gives the mean colour of any box of the lattice in constant time, however many cells
 * the box covers, from sums over the pixels left of and above each one (a summed-area table).
 */
internal class CellPixels(raster: KiteRaster, private val width: Int, private val height: Int) {

    private val columns = width + 1

    /** For alpha and each colour times alpha, the sum of the pixels left of column x and above row y at `y * columns + x`. */
    private val sums = Array(4) { DoubleArray(columns * (height + 1)) }

    init {
        val row = DoubleArray(4)
        for (y in 0 until height) {
            row.fill(0.0)
            for (x in 0 until width) {
                val p = raster[x, y]
                val a = (p ushr 24) / 255.0
                row[0] += a
                row[1] += a * (p ushr 16 and 0xFF)
                row[2] += a * (p ushr 8 and 0xFF)
                row[3] += a * (p and 0xFF)
                for (c in 0..3) sums[c][(y + 1) * columns + x + 1] = sums[c][y * columns + x + 1] + row[c]
            }
        }
    }

    /**
     * A raster of [outWidth] by [outHeight] pixels, each the mean of what it covers of the lattice.
     * [toCell] maps the pixels of the raster to the pixels of the cell. A turned pixel is taken as an
     * upright box of its area. Null when [toCell] is not finite.
     */
    fun tile(outWidth: Int, outHeight: Int, toCell: KiteMatrix): KiteRaster? {
        val halfWidth = hypot(toCell.a, toCell.c) / 2
        val halfHeight = hypot(toCell.b, toCell.d) / 2
        if (!(halfWidth > 0.0 && halfHeight > 0.0 && halfWidth.isFinite() && halfHeight.isFinite())) return null
        val out = KiteRaster(outWidth, outHeight)
        if (toCell.b == 0.0 && toCell.c == 0.0) {
            tileUpright(out, toCell, halfWidth, halfHeight)
        } else {
            for (y in 0 until outHeight) for (x in 0 until outWidth) {
                val u = toCell.transformX(x + 0.5, y + 0.5)
                val v = toCell.transformY(x + 0.5, y + 0.5)
                val area = 4 * halfWidth * halfHeight
                out.pixels[y * outWidth + x] = color { c ->
                    (sum(c, u + halfWidth, v + halfHeight) - sum(c, u - halfWidth, v + halfHeight) -
                        sum(c, u + halfWidth, v - halfHeight) + sum(c, u - halfWidth, v - halfHeight)) / area
                }
            }
        }
        return out
    }

    /** [tile] for a map without a turn: the rows of the cell under one row of [out] add up once for all its pixels. */
    private fun tileUpright(out: KiteRaster, toCell: KiteMatrix, halfWidth: Double, halfHeight: Double) {
        val area = 4 * halfWidth * halfHeight
        val rows = Array(4) { DoubleArray(columns) }
        for (y in 0 until out.height) {
            val v = toCell.d * (y + 0.5) + toCell.f
            for (c in 0..3) for (x in 0..width) rows[c][x] = column(c, x, v + halfHeight) - column(c, x, v - halfHeight)
            for (x in 0 until out.width) {
                val u = toCell.a * (x + 0.5) + toCell.e
                out.pixels[y * out.width + x] = color { c -> (along(rows[c], u + halfWidth) - along(rows[c], u - halfWidth)) / area }
            }
        }
    }

    /** The sum of channel [c] over the lattice from the origin to ([u], [v]). */
    private fun sum(c: Int, u: Double, v: Double): Double {
        val periods = floor(u / width)
        val rest = (u - periods * width).coerceIn(0.0, width.toDouble())
        val x = floor(rest).toInt().coerceAtMost(width - 1)
        val left = column(c, x, v)
        return periods * column(c, width, v) + left + (rest - x) * (column(c, x + 1, v) - left)
    }

    /** The sum of channel [c] over columns 0 until [x] of the lattice, from row 0 to [v]. */
    private fun column(c: Int, x: Int, v: Double): Double {
        val table = sums[c]
        val periods = floor(v / height)
        val rest = (v - periods * height).coerceIn(0.0, height.toDouble())
        val y = floor(rest).toInt().coerceAtMost(height - 1)
        val above = table[y * columns + x]
        return periods * table[height * columns + x] + above + (rest - y) * (table[(y + 1) * columns + x] - above)
    }

    /** [line], which holds the sums left of each column, taken from column 0 to [u] of the lattice. */
    private fun along(line: DoubleArray, u: Double): Double {
        val periods = floor(u / width)
        val rest = (u - periods * width).coerceIn(0.0, width.toDouble())
        val x = floor(rest).toInt().coerceAtMost(width - 1)
        return periods * line[width] + line[x] + (rest - x) * (line[x + 1] - line[x])
    }

    /** The straight colour of the means [mean] gives: alpha as channel 0, and each colour times alpha. */
    private inline fun color(mean: (Int) -> Double): Int {
        val a = mean(0)
        val alpha = (a * 255 + 0.5).toInt().coerceIn(0, 255)
        if (alpha == 0) return 0
        val r = (mean(1) / a + 0.5).toInt().coerceIn(0, 255)
        val g = (mean(2) / a + 0.5).toInt().coerceIn(0, 255)
        val b = (mean(3) / a + 0.5).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (r shl 16) or (g shl 8) or b
    }
}
