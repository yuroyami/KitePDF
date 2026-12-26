package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.NoopCanvas
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * A pattern cell or a soft mask group that paints with itself, and a pattern fill over a lattice of
 * more cells than an Int can count, end and leave the rest of the page drawn (#971, #972, #973).
 */
class PaintRecursionTest {

    private fun stream(dict: String, body: String) = "<< $dict /Length ${body.length} >>\nstream\n$body\nendstream"

    /** A 200 by 200 page with [resources] and [content]; [extra] are objects 5 onwards. */
    private fun pdf(resources: String, content: String, vararg extra: String): ByteArray {
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << $resources >> /Contents 4 0 R >>",
            stream("", content),
        ) + extra
        val sb = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { i, body -> sb.length.also { sb.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = sb.length
        sb.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (off in offsets) sb.append("${off.toString().padStart(10, '0')} 00000 n \n")
        sb.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return sb.toString().encodeToByteArray()
    }

    private fun render(bytes: ByteArray): KiteRaster {
        val canvas = KiteRasterCanvas(200, 200)
        canvas.clear(RgbColor.WHITE)
        PdfDocument.open(bytes).pages[0].renderTo(canvas, KiteMatrix.IDENTITY)
        return canvas.toRaster()
    }

    /** The blue square from (10, 10) to (30, 30) that each content stream paints last. */
    private fun KiteRaster.blueAt20(): Boolean {
        val p = this[20, 20]
        return (p and 0xFF) > 200 && ((p shr 16) and 0xFF) < 60
    }

    private fun quickly(what: String, body: () -> Unit) {
        val start = TimeSource.Monotonic.markNow()
        body()
        assertTrue(start.elapsedNow().inWholeSeconds < 20, "$what took ${start.elapsedNow()}")
    }

    @Test
    fun aPatternWhoseCellPaintsWithItselfEnds() {
        val file = pdf(
            "/Pattern << /P1 5 0 R >>",
            "/Pattern cs /P1 scn 0 0 200 200 re f 0 0 1 rg 10 10 20 20 re f",
            stream(
                "/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 20 20] /XStep 20 /YStep 20 /Resources << /Pattern << /P1 5 0 R >> >>",
                "/Pattern cs /P1 scn 0 0 10 10 re f",
            ),
        )
        quickly("render") { assertTrue(render(file).blueAt20(), "the blue square after the fill draws") }
        quickly("recording") { PdfDocument.open(file).pages[0].renderTo(RecordingCanvas(), KiteMatrix.IDENTITY) }
    }

    /** The cells have one content and one box, and only their resources tell them apart (#1402). */
    @Test
    fun aTileInsideATileOfTheSameContentPaints() {
        val cell = "/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 20 20] /XStep 20 /YStep 20 /Resources"
        val body = "/Pattern cs /P1 scn 0 0 20 20 re f"
        val file = pdf(
            "/Pattern << /P1 5 0 R >>",
            "/Pattern cs /P1 scn 0 0 200 200 re f",
            stream("$cell << /Pattern << /P1 6 0 R >> >>", body),
            stream("$cell << /Pattern << /P1 7 0 R >> >>", body),
            stream("$cell << >>", "1 0 0 rg 0 0 20 20 re f"),
        )
        assertTrue(isRed(render(file)[110, 110]), "the innermost cell paints")
    }

    @Test
    fun aMaskGroupThatSetsItsOwnMaskEnds() {
        val file = pdf(
            "/ExtGState << /G1 5 0 R >>",
            "q /G1 gs 0 0 200 200 re f Q 0 0 1 rg 10 10 20 20 re f",
            "<< /Type /ExtGState /SMask << /S /Luminosity /G 6 0 R >> >>",
            stream(
                "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Group << /S /Transparency /CS /DeviceGray >> /Resources << /ExtGState << /G1 5 0 R >> >>",
                "/G1 gs 1 g 0 0 200 200 re f",
            ),
        )
        quickly("render") { assertTrue(render(file).blueAt20(), "the blue square after the masked fill draws") }
    }

    @Test
    fun aLatticePastAnIntOfCellsEnds() {
        val n = "-1" + "0".repeat(300) + ".0"
        val big = "2147483645.5"
        val file = pdf(
            "/Pattern << /P0 5 0 R >>",
            "/Pattern cs /P0 scn $n $n m $big $n l $big $big l $n $big l h f 0 0 1 rg 10 10 20 20 re f",
            stream(
                "/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 1 1] /XStep 1 /YStep 1 /Resources << >>",
                "0 0 1 rg 0 0 1 1 re f",
            ),
        )
        quickly("render") { assertTrue(render(file).blueAt20(), "the blue square after the fill draws") }
        quickly("recording") { PdfDocument.open(file).pages[0].renderTo(RecordingCanvas(), KiteMatrix.IDENTITY) }
    }

    private fun isRed(p: Int) = ((p shr 16) and 0xFF) > 200 && ((p shr 8) and 0xFF) < 60

    @Test
    fun aFineHatchOverThePagePaints() {
        // A 2 point cell over the page needed 10,000 cells, past a limit of 20,000 only with a fill
        // that ran far off the page, where the fill painted nothing (#769).
        val file = pdf(
            "/Pattern << /P0 5 0 R >>",
            "/Pattern cs /P0 scn -5000 -5000 10200 10200 re f",
            stream("/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 2 2] /XStep 2 /YStep 2 /Resources << >>", "1 0 0 rg 0 0 2 2 re f"),
        )
        quickly("render") { assertTrue(isRed(render(file)[100, 100]), "the hatch paints") }
    }

    @Test
    fun aNegativeStepPaintsTheSameLattice() {
        // Cells were placed at the mirror image of the ones the fill needs (#771).
        for (steps in listOf("/XStep -10 /YStep 10", "/XStep 10 /YStep -10", "/XStep -10 /YStep -10")) {
            val file = pdf(
                "/Pattern << /P0 5 0 R >>",
                "/Pattern cs /P0 scn 40 40 40 40 re f",
                stream("/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 10 10] $steps /Resources << >>", "1 0 0 rg 0 0 10 10 re f"),
            )
            assertTrue(isRed(render(file)[60, 140]) || isRed(render(file)[60, 60]), steps)
        }
    }

    /** Forms that each draw the next twice double at every level, so each draw spends more of the budget the deeper it is. */
    @Test
    fun formsThatDoubleAtEachLevelEndSoon() {
        val levels = 26
        val forms = (0 until levels).map { i ->
            if (i == levels - 1) {
                stream("/Type /XObject /Subtype /Form /BBox [0 0 200 200]", "BT /F 9 Tf (x) Tj ET 0 0 1 rg 10 10 20 20 re f")
            } else {
                stream("/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Resources << /XObject << /N ${6 + i} 0 R >> >>", "/N Do 1 0 0 1 ${1 shl i} 0 cm /N Do")
            }
        }
        val file = pdf("/XObject << /N 5 0 R >>", "/N Do", *forms.toTypedArray())
        var clips = 0
        val counting = object : KiteCanvas by NoopCanvas {
            override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) { clips++ }
        }
        PdfDocument.open(file).pages[0].renderTo(counting, KiteMatrix.IDENTITY)
        assertTrue(clips in 1000..20_000, "$clips forms drew")
        val text = PdfDocument.open(file).pages[0].extractText()
        assertTrue(text.length in 1000..40_000, "${text.length} characters")
        assertTrue(render(file).blueAt20(), "the forms draw")
    }

    /** A plot stamps one marker form for each point, side by side, and all of them draw. */
    @Test
    fun manyMarkersOnOneLevelAllDraw() {
        val marker = stream("/Type /XObject /Subtype /Form /BBox [0 0 5 5]", "0 0 5 5 re f")
        val file = pdf("/XObject << /M 5 0 R >>", "/M Do\n".repeat(300_000), marker)
        var fills = 0
        val counting = object : KiteCanvas by NoopCanvas {
            override fun fillPath(path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean, alpha: Double, blendMode: KiteBlendMode) { fills++ }
        }
        PdfDocument.open(file).pages[0].renderTo(counting, KiteMatrix.IDENTITY)
        assertTrue(fills == 300_000, "$fills markers drew")
    }

    /** A plot sits a few forms deep, as a figure in a figure of an imported page, and its bars and labels come after the markers. */
    @Test
    fun whatFollowsManyMarkersDeepDownDrawsAndReads() {
        for (depth in listOf(3, 6)) {
            val marker = stream("/Type /XObject /Subtype /Form /BBox [0 0 5 5]", "0 0 5 5 re f")
            val plot = stream(
                "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Resources << /XObject << /M 5 0 R >> >>",
                "/M Do\n".repeat(300_000) + "0 0 1 rg 10 10 20 20 re f BT /F 9 Tf (legend) Tj ET",
            )
            // The page draws the last form, each form draws the one before it, and the plot draws the markers.
            val figures = (0 until depth - 2).map { i ->
                stream("/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Resources << /XObject << /N ${6 + i} 0 R >> >>", "/N Do")
            }
            val file = pdf("/XObject << /N ${4 + depth} 0 R >>", "/N Do", marker, plot, *figures.toTypedArray())
            var bars = 0
            val counting = object : KiteCanvas by NoopCanvas {
                override fun fillPath(path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean, alpha: Double, blendMode: KiteBlendMode) {
                    if (color.b == 1.0) bars++
                }
            }
            val page = PdfDocument.open(file).pages[0]
            page.renderTo(counting, KiteMatrix.IDENTITY)
            assertTrue(bars == 1, "the bar after the markers at depth $depth")
            assertTrue("legend" in page.extractText(), "the text after the markers at depth $depth")
        }
    }
}
