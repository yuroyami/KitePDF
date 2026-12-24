package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.math.abs
import kotlin.test.assertTrue

/** The first page of a PDF drawn on white by [KiteRasterCanvas] at [scale] pixels per point, read in page points. */
internal class RasterPage(
    pdf: ByteArray,
    private val scale: Int = 2,
    hostOutlines: ((String, FontSpec) -> KitePath?)? = null,
) {
    private val height: Int
    val raster: KiteRaster

    init {
        val page = PdfDocument.open(pdf).pages[0]
        height = page.height.toInt() * scale
        val canvas = KiteRasterCanvas(page.width.toInt() * scale, height, hostOutlines)
        canvas.clear(RgbColor.WHITE)
        page.renderTo(canvas, KiteMatrix(scale.toDouble(), 0.0, 0.0, -scale.toDouble(), 0.0, height.toDouble()))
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
