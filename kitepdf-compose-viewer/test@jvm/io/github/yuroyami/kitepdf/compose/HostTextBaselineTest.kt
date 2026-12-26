package io.github.yuroyami.kitepdf.compose

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.paragraph.FontCollection
import org.jetbrains.skia.paragraph.HeightMode
import org.jetbrains.skia.paragraph.Paragraph
import org.jetbrains.skia.paragraph.ParagraphBuilder
import org.jetbrains.skia.paragraph.ParagraphStyle
import org.jetbrains.skia.paragraph.TextStyle
import org.jetbrains.skia.paragraph.TypefaceFontProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Fails unless [actual] holds the pixels of [expected], [width] to a row, at most one row up or down. Compose
 * puts a line on the baseline of its line metrics, which is up to a pixel away from where the text paints, and
 * [hostTextLine] on the baseline of the document (#1328).
 */
internal fun assertSamePixelsWithinARow(expected: IntArray, actual: IntArray, width: Int, message: String) {
    val rows = expected.toList().chunked(width)
    val blank = List(width) { -1 }
    val got = actual.toList().chunked(width)
    if (listOf(rows, rows.drop(1) + listOf(blank), listOf(blank) + rows.dropLast(1)).none { it == got }) fail("$message: other pixels, also one row up or down")
}

/** Host text stands on the baseline of the document, whatever the line gap of its face (#1328). */
class HostTextBaselineTest {

    /** A face whose `A` is a square of [side] units on the baseline, 1000 to the em, with [lineGap] units between lines. */
    private fun squareFace(lineGap: Int, side: Int = 600): ByteArray {
        fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
        fun u32(v: Int) = u16(v ushr 16) + u16(v)
        // Format 4 with one segment, A to glyph 1, and the segment that ends the table.
        val segments = u16(4) + u16(32) + u16(0) + u16(4) + u16(4) + u16(1) + u16(0) +
            u16(0x41) + u16(0xFFFF) + u16(0) + u16(0x41) + u16(0xFFFF) + u16(-64) + u16(1) + u16(0) + u16(0)
        val glyph = u16(1) + u16(0) + u16(0) + u16(side) + u16(side) + u16(3) + u16(0) + byteArrayOf(1, 1, 1, 1) +
            u16(0) + u16(side) + u16(0) + u16(-side) + u16(0) + u16(0) + u16(side) + u16(0)
        val tables = listOf(
            "cmap" to u16(0) + u16(1) + u16(3) + u16(1) + u32(12) + segments,
            "glyf" to glyph,
            // The magic number, 1000 units to the em, the box of the glyphs and short offsets.
            "head" to u32(0x00010000) + u32(0) + u32(0) + u32(0x5F0F3CF5) + u16(0) + u16(1000) + ByteArray(16) +
                u16(0) + u16(0) + u16(side) + u16(side) + u16(0) + u16(8) + u16(2) + u16(0) + u16(0),
            "hhea" to u32(0x00010000) + u16(880) + u16(-120) + u16(lineGap) + u16(700) + ByteArray(22) + u16(2),
            "hmtx" to u16(500) + u16(0) + u16(700) + u16(0),
            "loca" to u16(0) + u16(0) + u16(glyph.size / 2),
            "maxp" to u32(0x00010000) + u16(2) + u16(4) + u16(1) + ByteArray(22),
        )
        var offset = 12 + tables.size * 16
        var directory = u32(0x00010000) + u16(tables.size) + u16(64) + u16(2) + u16(48)
        var bodies = ByteArray(0)
        for ((tag, body) in tables) {
            directory += tag.encodeToByteArray() + u32(0) + u32(offset) + u32(body.size)
            val padded = body + ByteArray(-body.size and 3)
            bodies += padded
            offset += padded.size
        }
        return directory + bodies
    }

    /** `A` at [size] pixels to the em, as the canvas lays host text out. */
    private fun paragraph(lineGap: Int, size: Float = 100f): Paragraph {
        val face = assertNotNull(FontMgr.default.makeFromData(Data.makeFromBytes(squareFace(lineGap))), "Skia reads the face")
        val fonts = FontCollection().setAssetFontManager(TypefaceFontProvider().apply { registerTypeface(face, "Square") })
        val style = ParagraphStyle().apply { heightMode = HeightMode.DISABLE_ALL }
        val text = TextStyle().setFontFamilies(arrayOf("Square")).setFontSize(size).setColor(0xFF000000.toInt())
        return ParagraphBuilder(style, fonts).pushStyle(text).addText("A").build().layout(Float.POSITIVE_INFINITY)
    }

    /** The first and the last row of ink of [paragraph] on a baseline 150 rows down. */
    private fun inkRows(paragraph: Paragraph): Pair<Int?, Int?> {
        ensureComposeBackend()
        val bitmap = ImageBitmap(100, 200)
        CanvasDrawScope().drawOnTestUiThread(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(100f, 200f)) {
            drawRect(Color.White, size = size)
            translate(10f, 150f) { SkiaHostTextLine(paragraph).draw(this) }
        }
        val pixels = bitmap.toPixelMap()
        val rows = (0 until 200).filter { pixels[14, it].red < 0.5f }
        return rows.firstOrNull() to rows.lastOrNull()
    }

    @Test
    fun host_text_stands_on_its_baseline() {
        for (lineGap in listOf(0, 30, 90, 200, 500, 1000)) {
            val (first, last) = inkRows(paragraph(lineGap))
            assertEquals(149, last, "the last row of ink with a line gap of $lineGap")
            // macOS draws letters a little bolder, so there the square of 60 rows has one more at its top.
            assertTrue(first == 90 || first == 89 && "Mac" in System.getProperty("os.name"), "the first row of ink with a line gap of $lineGap is $first")
        }
    }

    @Test
    fun host_text_stands_on_its_baseline_at_every_size() {
        // The ascent of these sizes is not a whole number of pixels, and rounds up for some and down for others.
        for (size in listOf(15.2f, 23.3f, 30f, 40.4f, 41.7f, 55.5f, 72.9f)) {
            assertEquals(149, inkRows(paragraph(0, size)).second, "the last row of ink at $size")
        }
    }
}
