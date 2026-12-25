package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.assertTrue

/** The first page of a PDF drawn on the paper of [theme] by [KiteRasterCanvas] at [scale] pixels per point, read in page points. */
internal class RasterPage(
    pdf: ByteArray,
    private val scale: Int = 2,
    hostOutlines: ((String, FontSpec) -> KitePath?)? = null,
    theme: ReaderTheme = ReaderTheme.Light,
) {
    private val height: Int
    val raster: KiteRaster

    init {
        val page = PdfDocument.open(pdf).pages[0]
        height = page.height.toInt() * scale
        val canvas = KiteRasterCanvas(page.width.toInt() * scale, height, hostOutlines)
        canvas.clear(theme.background)
        page.renderTo(theme.wrap(canvas), KiteMatrix(scale.toDouble(), 0.0, 0.0, -scale.toDouble(), 0.0, height.toDouble()))
        raster = canvas.toRaster()
    }

    /** The colour at the point ([x], [y]) of the page, y up, as 0xRRGGBB. */
    fun at(x: Double, y: Double): Int = raster[(x * scale).toInt(), height - 1 - (y * scale).toInt()] and 0xFFFFFF

    fun at(x: Int, y: Int): Int = at(x.toDouble(), y.toDouble())

    /** Fails unless the colour at ([x], [y]) is [expected], each channel within [tolerance]. */
    fun expect(expected: Int, x: Int, y: Int, what: String = "", tolerance: Int = 3) {
        val got = at(x, y)
        val near = listOf(16, 8, 0).all { abs((got shr it and 0xFF) - (expected shr it and 0xFF)) <= tolerance }
        assertTrue(near, "$what at ($x, $y): expected ${hex(expected)}, got ${hex(got)}")
    }

    /** The WCAG 2.2 contrast ratio of the colours at the two points. */
    fun contrast(x1: Int, y1: Int, x2: Int, y2: Int): Double {
        fun luminance(c: Int): Double {
            fun channel(shift: Int) = ((c shr shift and 0xFF) / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
            return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        }
        val (a, b) = luminance(at(x1, y1)) to luminance(at(x2, y2))
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    /** Fails unless the text at the first point has a contrast of 4.5 or more on what is at the second. */
    fun expectReadable(textX: Int, textY: Int, besideX: Int, besideY: Int, what: String) {
        val ratio = contrast(textX, textY, besideX, besideY)
        assertTrue(ratio >= 4.5, "$what: text ${hex(at(textX, textY))} on ${hex(at(besideX, besideY))} has contrast $ratio")
    }

    private fun hex(c: Int) = "#" + c.toString(16).uppercase().padStart(6, '0')
}

/** One page of 100 by 100 points, as [TestPdf.onePage] makes it. */
internal fun smallPage(content: String, resources: String = "", extra: List<Any> = emptyList(), pageEntries: String = "", catalogEntries: String = ""): ByteArray =
    TestPdf.onePage(content, resources, pageEntries, catalogEntries, extra, mediaBox = "0 0 100 100")

/** A form XObject with [content]; [entries] go into its dictionary. */
internal fun form(content: String, entries: String = "", bbox: String = "0 0 100 100"): TestPdf.Stream =
    TestPdf.stream(content, "/Type /XObject /Subtype /Form /BBox [$bbox] $entries")

/** A Type 3 font whose one glyph, `a`, is the procedure in object [proc], in a box of 1000 units. */
internal fun type3Font(proc: Int, resources: String = "/Resources << >>"): String =
    "<< /Type /Font /Subtype /Type3 /FontBBox [0 0 1000 1000] /FontMatrix [0.001 0 0 0.001 0 0] /CharProcs << /a $proc 0 R >> " +
        "/Encoding << /Differences [97 /a] >> /FirstChar 97 /LastChar 97 /Widths [1000] $resources >>"

/** A coloured tiling pattern whose square cell of [size] points draws [content]. */
internal fun tilingPattern(content: String, size: Int, resources: String = ""): TestPdf.Stream = TestPdf.stream(
    content,
    "/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 $size $size] /XStep $size /YStep $size /Resources << $resources >>",
)
