package io.github.yuroyami.kitepdf.difftest

import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.ConvolveOp
import java.awt.image.Kernel
import kotlin.math.abs

/**
 * Pixel-level comparison between a KitePDF raster and a reference raster
 * (typically MuPDF's `mutool draw` output).
 *
 * Both inputs are first flattened onto an opaque white background so that
 * alpha-vs-no-alpha differences between the two engines don't pollute the
 * score, then the reference is resized to the KitePDF dimensions. Fixed-layout
 * comparisons reject geometry mismatches larger than one rounding pixel by
 * default; reflowable formats such as EPUB can explicitly opt out.
 *
 * The score is a normalized mean-absolute-error over the RGB channels:
 *   0.0  → byte-identical
 *   1.0  → maximally different (e.g. solid black vs solid white)
 * It is the primary ranking key: "show me the worst-rendering pages first."
 */
public object ImageDiff {

    /** The side in pixels of the tiles that [DiffResult.largestTileError] scores, as the PDFium parity check does. */
    const val TILE: Int = 24

    /** Per-channel delta above which a pixel counts toward [DiffResult.diffFraction]. */
    private const val PERCEPTUAL_THRESHOLD = 16

    data class DiffResult(
        val width: Int,
        val height: Int,
        /** Normalized mean absolute error over RGB, 0.0 (identical) .. 1.0 (max). */
        val meanAbsError: Double,
        /** Fraction of pixels whose worst channel delta exceeds [PERCEPTUAL_THRESHOLD]. */
        val diffFraction: Double,
        /** Worst single-channel delta seen, 0..255. */
        val maxChannelDelta: Int,
        /**
         * The largest mean absolute error of one [TILE] by [TILE] tile, 0.0 .. 1.0: a local error,
         * which a small shape that went missing raises whatever its colour, where the page's
         * mean spreads it thin (#775).
         */
        val largestTileError: Double,
        /** Red-on-white heatmap: white = identical, deeper red = larger local error. */
        val heatmap: BufferedImage,
    ) {
        /** Primary ranking key. */
        val score: Double get() = meanAbsError
    }

    fun compare(
        kite: BufferedImage,
        reference: BufferedImage,
        amplify: Int = 6,
        maxDimensionDelta: Int? = 1,
    ): DiffResult {
        val a = flattenOntoWhite(kite)
        if (maxDimensionDelta != null) {
            require(maxDimensionDelta >= 0) { "maxDimensionDelta must be non-negative" }
            require(
                abs(reference.width - a.width) <= maxDimensionDelta &&
                    abs(reference.height - a.height) <= maxDimensionDelta,
            ) {
                "page dimensions differ: KitePDF=${a.width}x${a.height}, " +
                    "reference=${reference.width}x${reference.height}"
            }
        }
        // A size off by one pixel is rounding: compare the pixels both have, unscaled, so a
        // resample cannot blur the whole page (#461). A larger difference, which only
        // reflowable content allows, still scales the reference.
        val rounding = abs(reference.width - a.width) <= 1 && abs(reference.height - a.height) <= 1
        val b = flattenOntoWhite(if (rounding) reference else resizeTo(reference, a.width, a.height))

        val w = minOf(a.width, b.width)
        val h = minOf(a.height, b.height)
        val heatmap = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)

        var sumErr = 0L
        var diffPixels = 0L
        var maxDelta = 0
        val tilesX = (w + TILE - 1) / TILE
        val tilesY = (h + TILE - 1) / TILE
        val tileErr = LongArray(tilesX * tilesY)

        for (y in 0 until h) {
            for (x in 0 until w) {
                val pa = a.getRGB(x, y)
                val pb = b.getRGB(x, y)
                val dr = abs(((pa ushr 16) and 0xFF) - ((pb ushr 16) and 0xFF))
                val dg = abs(((pa ushr 8) and 0xFF) - ((pb ushr 8) and 0xFF))
                val db = abs((pa and 0xFF) - (pb and 0xFF))

                sumErr += (dr + dg + db).toLong()
                tileErr[(y / TILE) * tilesX + x / TILE] += (dr + dg + db).toLong()
                val pixMax = maxOf(dr, dg, db)
                if (pixMax > maxDelta) maxDelta = pixMax
                if (pixMax > PERCEPTUAL_THRESHOLD) diffPixels++

                // White where identical; intensifying red as the local error grows.
                val mean = (dr + dg + db) / 3
                val intensity = (mean * amplify).coerceAtMost(255)
                val gb = 255 - intensity
                heatmap.setRGB(x, y, (255 shl 16) or (gb shl 8) or gb)
            }
        }

        val totalPix = (w.toLong() * h.toLong()).coerceAtLeast(1L)
        val mae = sumErr.toDouble() / (totalPix.toDouble() * 3.0 * 255.0)
        var largestTile = 0.0
        for (ty in 0 until tilesY) for (tx in 0 until tilesX) {
            // An edge tile is smaller, and scores over the pixels it has.
            val pixels = (minOf(TILE, w - tx * TILE) * minOf(TILE, h - ty * TILE)).toDouble()
            largestTile = maxOf(largestTile, tileErr[ty * tilesX + tx] / (pixels * 3.0 * 255.0))
        }
        return DiffResult(
            width = w,
            height = h,
            meanAbsError = mae,
            diffFraction = diffPixels.toDouble() / totalPix.toDouble(),
            maxChannelDelta = maxDelta,
            largestTileError = largestTile,
            heatmap = heatmap,
        )
    }

    /** The mean of 3 by 3 pixels of [image] on white, so that two ways to smooth an edge count for little. */
    fun blurred(image: BufferedImage): BufferedImage =
        ConvolveOp(Kernel(3, 3, FloatArray(9) { 1f / 9 }), ConvolveOp.EDGE_NO_OP, null).filter(flattenOntoWhite(image), null)

    /** Count of pixels that differ from the (white) page background, used for blank-render detection. */
    fun nonBackgroundPixels(img: BufferedImage): Long {
        val rgb = flattenOntoWhite(img)
        var count = 0L
        for (y in 0 until rgb.height) {
            for (x in 0 until rgb.width) {
                val p = rgb.getRGB(x, y)
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                // Anything meaningfully darker/coloured than near-white counts as content.
                if (r < 250 || g < 250 || b < 250) count++
            }
        }
        return count
    }

    private fun flattenOntoWhite(src: BufferedImage): BufferedImage {
        if (src.type == BufferedImage.TYPE_INT_RGB && !src.colorModel.hasAlpha()) return src
        val out = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        try {
            g.color = Color.WHITE
            g.fillRect(0, 0, src.width, src.height)
            g.drawImage(src, 0, 0, null)
        } finally {
            g.dispose()
        }
        return out
    }

    private fun resizeTo(src: BufferedImage, w: Int, h: Int): BufferedImage {
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR,
            )
            g.color = Color.WHITE
            g.fillRect(0, 0, w, h)
            g.drawImage(src, 0, 0, w, h, null)
        } finally {
            g.dispose()
        }
        return out
    }
}
