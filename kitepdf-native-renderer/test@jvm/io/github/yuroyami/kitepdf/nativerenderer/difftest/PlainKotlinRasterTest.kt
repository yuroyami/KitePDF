package io.github.yuroyami.kitepdf.nativerenderer.difftest

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.font.standardFaceGlyphs
import io.github.yuroyami.kitepdf.core.rasterGeometry
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.toRaster
import io.github.yuroyami.kitepdf.difftest.ImageDiff
import io.github.yuroyami.kitepdf.nativerenderer.AwtCanvas
import java.awt.Color
import java.awt.Rectangle
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The image that common code draws of a page ([toRaster]) next to the one of [AwtCanvas], page by
 * page, for every format (#1387).
 *
 * Two numbers judge a page. The mean error counts every pixel. The worst cell compares the mean
 * colour of each square of [CELL] pixels, which hardly moves when an edge moves by a part of a
 * pixel, and moves a lot when a shape is missing, has another colour or is somewhere else.
 *
 * Both canvases draw text without a font of its own in the bundled faces here, so that a page does
 * not score by the fonts of the machine.
 */
class PlainKotlinRasterTest {

    @Test
    fun drawings_comics_and_xps_pages_are_the_ones_of_awt() {
        // No page here leans on the pixel grid, so both canvases agree to a few levels. The worst are the
        // hairlines of a drawing of a crane, at 0.024.
        check((AnyPages.svg() + AnyPages.cbz() + AnyPages.xps()).asSequence()) { Limit(mean = 0.003, cell = 0.03) }
    }

    @Test
    fun pages_of_the_pdf_corpus_are_close_to_the_ones_of_awt() = check(AnyPages.pdf(perDocument = 2)) { name ->
        when {
            // Dense kanji. AwtCanvas moves each glyph to a whole pixel across the line, as MuPDF does, and
            // the plain canvas draws it where it is, so every stroke of the page differs at its edges.
            name.startsWith("pdf/kusamakura") -> Limit(mean = 0.02, cell = 0.08)
            else -> TEXT_AND_PICTURES
        }
    }

    @Test
    fun pages_of_the_book_corpus_are_close_to_the_ones_of_awt() = check(AnyPages.epub(perDocument = 2)) { TEXT_AND_PICTURES }

    private class Limit(val mean: Double, val cell: Double)

    private class Score(val name: String, val mean: Double, val cell: Double, val limit: Limit) {
        val fails: Boolean get() = mean > limit.mean || cell > limit.cell
        override fun toString(): String = "%s: mean %.4f of %.4f, worst cell %.3f of %.3f".format(name, mean, limit.mean, cell, limit.cell)
    }

    private fun check(pages: Sequence<AnyPages.Named>, limitOf: (String) -> Limit) {
        val scores = pages.map { named ->
            val raster = named.page.toRaster(SCALE)
            val own = BufferedImage(raster.width, raster.height, BufferedImage.TYPE_INT_ARGB)
            own.setRGB(0, 0, raster.width, raster.height, raster.pixels, 0, raster.width)
            val awt = awt(named.page)
            assertEquals(awt.width to awt.height, own.width to own.height, named.name)
            Score(named.name, ImageDiff.compare(own, awt).meanAbsError, worstCell(own, awt), limitOf(named.name))
        }.toList()
        println("[plain-kotlin] ${scores.size} pages, the worst three:")
        scores.sortedByDescending { it.cell / it.limit.cell }.take(3).forEach { println("[plain-kotlin]   $it") }
        val failed = scores.filter { it.fails }
        assertTrue(scores.isNotEmpty() && failed.isEmpty(), "${failed.size} of ${scores.size} pages:\n${failed.joinToString("\n")}")
    }

    private fun awt(page: KitePage): BufferedImage {
        val geometry = page.rasterGeometry(SCALE)
        val image = BufferedImage(geometry.widthPx, geometry.heightPx, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.color = Color.WHITE
            g.fillRect(0, 0, image.width, image.height)
            g.clip = Rectangle(0, 0, image.width, image.height)
            page.renderTo(BundledFaces(AwtCanvas(g)), geometry.deviceCtm)
        } finally {
            g.dispose()
        }
        return image
    }

    /** The largest difference of one channel between the mean colours of the same square of [a] and [b], 0 to 1. */
    private fun worstCell(a: BufferedImage, b: BufferedImage): Double {
        var worst = 0.0
        for (y in 0 until a.height step CELL) for (x in 0 until a.width step CELL) {
            val w = minOf(CELL, a.width - x)
            val h = minOf(CELL, a.height - y)
            val pa = a.getRGB(x, y, w, h, null, 0, w)
            val pb = b.getRGB(x, y, w, h, null, 0, w)
            for (shift in intArrayOf(0, 8, 16)) {
                val sum = pa.indices.sumOf { (pa[it] shr shift and 255) - (pb[it] shr shift and 255) }
                worst = maxOf(worst, abs(sum) / (255.0 * CELL * CELL))
            }
        }
        return worst
    }

    /** Draws a run without outlines in the bundled faces, and leaves out a character that they lack, as [toRaster] does. */
    private class BundledFaces(private val inner: KiteCanvas) : KiteCanvas by inner {
        override fun drawGlyphs(
            glyphs: List<TextGlyph>, fontSize: Double, unitsPerEm: Int, hasOutlines: Boolean, fontSpec: FontSpec,
            textToDevice: KiteMatrix, color: RgbColor, alpha: Double, blendMode: KiteBlendMode,
        ) {
            if (hasOutlines) return inner.drawGlyphs(glyphs, fontSize, unitsPerEm, true, fontSpec, textToDevice, color, alpha, blendMode)
            // The offsets of a glyph count only for its own outlines.
            val outlined = glyphs.map { glyph ->
                (standardFaceGlyphs(listOf(glyph), fontSpec)?.single() ?: glyph.copy(outline = null)).copy(xOffset = 0.0, yOffset = 0.0)
            }
            inner.drawGlyphs(outlined, fontSize, 1000, true, fontSpec, textToDevice, color, alpha, blendMode)
        }
    }

    private companion object {
        const val SCALE = 2.0
        const val CELL = 8

        /**
         * Text scores up to 0.014, because AwtCanvas moves its glyphs onto the pixel grid. The cell is for
         * the pictures. KiteRasterCanvas does not widen a picture to whole pixels yet (#1338), so one whose
         * edge lies inside a pixel, such as the logo on each page of a JOSS paper or on the title page of a
         * Standard Ebooks book, is up to a pixel smaller. The worst is 0.116. With the picture widened as `gridFitImage` does it, the worst is 0.098.
         */
        val TEXT_AND_PICTURES = Limit(mean = 0.016, cell = 0.13)
    }
}
