package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList.Item
import io.github.yuroyami.kitepdf.core.render.KiteMaskTransfer
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import io.github.yuroyami.kitepdf.difftest.CanvasScene
import io.github.yuroyami.kitepdf.difftest.CanvasScenes
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every scene of the canvases that write a file, on a page of a PDF and in a form of one (#1380). */
class PdfCanvasScenesTest {

    private val pictures = System.getProperty("java.io.tmpdir")?.let { File(it, "kitepdf-canvas-scenes") }

    @Test
    fun a_page_looks_as_it_was_drawn() {
        val failures = CanvasScenes.failures(pictures = pictures) { scene ->
            val pdf = PdfBuilder().drawnPage(scene.width, scene.height) { canvas, ctm -> scene.draw(canvas, ctm) }.build()
            PdfDocument.open(pdf).pages.single()
        }
        assertEquals("", failures.joinToString("\n"))
    }

    @Test
    fun a_drawing_on_a_page_looks_as_it_was_drawn() {
        val failures = CanvasScenes.failures(pictures = pictures?.resolve("forms")) { scene ->
            val pdf = PdfBuilder().page(scene.width, scene.height) {
                // The page is an isolated group (ISO 32000-1, 11.4.7), so a blend needs a paper that the page paints.
                setFillGray(1.0).rectangle(0.0, 0.0, scene.width, scene.height).fill()
                drawing(0.0, 0.0, scene.width, scene.height, scene.draw)
            }.build()
            PdfDocument.open(pdf).pages.single()
        }
        assertEquals("", failures.joinToString("\n"))
    }

    @Test
    fun text_as_outlines_looks_the_same() {
        val texts = CanvasScenes.all.filter { it.text != null }
        val failures = CanvasScenes.failures(texts, pictures = pictures?.resolve("outlines")) { scene ->
            val pdf = PdfBuilder().drawingOptions(PdfDrawingOptions(textAsOutlines = true)).drawnPage(scene.width, scene.height) { canvas, ctm -> scene.draw(canvas, ctm) }.build()
            PdfDocument.open(pdf).pages.single()
        }
        assertEquals("", failures.joinToString("\n"))
    }

    @Test
    fun the_text_of_a_scene_can_be_read() {
        for (scene in CanvasScenes.all) {
            val text = scene.text ?: continue
            val pdf = PdfBuilder().drawnPage(scene.width, scene.height) { canvas, ctm -> scene.draw(canvas, ctm) }.build()
            val read = PdfDocument.open(pdf).pages.single().extractText()
            assertEquals(text.filterNot(Char::isWhitespace), read.filterNot(Char::isWhitespace), scene.name)
        }
    }

    private fun box(x: Double, y: Double, w: Double, h: Double) =
        KitePath.Builder().apply { moveTo(x, y); lineTo(x + w, y); lineTo(x + w, y + h); lineTo(x, y + h); close() }.build()

    private fun leaf(x: Double, y: Double, r: Double) =
        KitePath.Builder().apply { moveTo(x - r, y); quadTo(x, y - r, x + r, y); quadTo(x, y + r, x - r, y); close() }.build()

    /** Readers stop at some depth: KitePDF's own opens 15 forms in each other, and others count `q` (ISO 32000-1, Annex C). */
    @Test
    fun three_hundred_clips_and_thirty_groups_in_each_other_look_as_they_were_drawn() {
        val clips = CanvasScene("three-hundred-clips", 120.0, 120.0, null) { ctm ->
            for (i in 0 until 300) {
                // A display list keeps the shapes of 28 clips and takes the box of the others.
                pushClip(if (i % 15 == 0) leaf(60.0, 60.0, 80.0 - i * 0.1) else box(i * 0.05, i * 0.05, 100.0, 100.0), ctm, evenOdd = false)
                if (i % 25 == 0) fillPath(box(0.0, i * 0.4, 120.0, 6.0), ctm, RgbColor(i / 300.0, 0.4, 0.6), evenOdd = false)
            }
            repeat(300) { popClip() }
        }
        val groups = CanvasScene("thirty-groups", 120.0, 120.0, null) { ctm ->
            for (i in 0 until 30) {
                beginTransparencyGroup(KiteRectangle(0.0, 0.0, 120.0, 120.0), ctm, isolated = i % 3 == 0, alpha = 0.95)
                fillPath(leaf(20.0 + i * 3, 60.0, 18.0), ctm, RgbColor(0.8, i / 30.0, 0.1), evenOdd = false)
                fillPath(box(10.0, i * 4.0, 90.0, 5.0), ctm, RgbColor(0.1, 0.3, i / 30.0), evenOdd = false)
            }
            repeat(30) { endTransparencyGroup() }
        }
        val failures = CanvasScenes.failures(listOf(clips, groups), pictures = pictures?.resolve("deep")) { scene ->
            val pdf = PdfBuilder().page(scene.width, scene.height) { drawing(0.0, 0.0, scene.width, scene.height, scene.draw) }.build()
            PdfDocument.open(pdf).pages.single()
        }
        assertEquals("", failures.joinToString("\n"))
    }

    /** A shape that is not a rectangle, with its edges between pixels only where they slope. */
    private fun corner(x: Double, y: Double, w: Double, h: Double) = KitePath.Builder().apply {
        val midX = x + (w / 2).toInt()
        val midY = y + (h / 2).toInt()
        moveTo(x, y); lineTo(x + w, y); lineTo(x + w, midY); lineTo(midX, midY); lineTo(midX, y + h); lineTo(x, y + h); close()
    }.build()

    /**
     * A random drawing of clips, groups, masks and paints inside each other. It is made before it is
     * drawn, because it is drawn twice. The numbers are whole, so that both drawings have the same edges.
     */
    private fun scribble(random: Random, depth: Int = 0): KiteCanvas.(KiteMatrix) -> Unit {
        val x = random.nextInt(-10, 90).toDouble()
        val y = random.nextInt(-10, 90).toDouble()
        val w = random.nextInt(4, 100).toDouble()
        val h = random.nextInt(4, 100).toDouble()
        val shape = if (random.nextBoolean()) box(x, y, w, h) else corner(x, y, w, h)
        val alpha = listOf(1.0, 0.7, 0.4).random(random)
        val mode = if (random.nextInt(3) == 0) listOf(KiteBlendMode.Multiply, KiteBlendMode.Screen, KiteBlendMode.Difference).random(random) else KiteBlendMode.Normal
        val color = RgbColor(random.nextDouble(), random.nextDouble(), random.nextDouble())
        val isolated = random.nextBoolean()
        val knockout = random.nextInt(4) == 0
        val whole = KiteRectangle(0.0, 0.0, 120.0, 120.0)
        val bbox = if (random.nextInt(4) == 0) KiteRectangle(x, y, x + w, y + h) else whole
        val kind = listOf(SoftMask.Kind.Alpha, SoftMask.Kind.Luminosity, SoftMask.Kind.CssLuminance).random(random)
        val transfer = if (random.nextInt(3) == 0) KiteMaskTransfer.of { 1.0 - it * it } else null
        val glyphs = listOf(TextGlyph(0, 1, 1, "a", 500.0, box(0.0, 0.0, 700.0, 700.0), false), TextGlyph(0, 1, 2, "b", 700.0, box(0.0, 0.0, 600.0, 400.0), false))
        val what = if (depth > 5) 0 else random.nextInt(10)
        val inside = if (what < 4) emptyList() else List(random.nextInt(1, 4)) { scribble(random, depth + 1) }
        val mask = if (what != 9) null else scribble(random, maxOf(depth + 1, 4))
        val again = random.nextInt(1, 3)
        return { m ->
            when (what) {
                0, 1 -> fillPath(shape, m, color, evenOdd = false, alpha, mode)
                2 -> strokePath(shape, m, color, 4.0, alpha, mode)
                3 -> drawGlyphs(glyphs, 40.0, 1000, true, FontSpec(KiteFontFamily.Serif, bold = false, italic = false), m.concat(KiteMatrix(1.0, 0.0, 0.0, -1.0, x, y + 30)), color, alpha, mode)
                4, 5, 6 -> repeat(again) { pushClip(shape, m, evenOdd = false); for (draw in inside) draw(m); popClip() }
                7, 8 -> { beginTransparencyGroup(bbox, m, isolated, knockout, alpha, mode); for (draw in inside) draw(m); endTransparencyGroup() }
                else -> applySoftMask(kind, whole, m, transfer, render = { for (draw in inside) draw(m) }) { canvas -> mask!!(canvas, m) }
            }
        }
    }

    /**
     * Whether a group in [items] blends with what is under it, inside and as a whole. The raster canvas draws
     * such a group as if it stood alone, and the reader takes the backdrop out as 11.4.8 says, so the two differ.
     */
    private fun isApproximate(items: List<Item>): Boolean = items.any { item ->
        item is Item.Group && !item.isolated && (item.knockout || item.alpha < 1.0 || item.blendMode != KiteBlendMode.Normal) && DrawingWriter.blends(item.items) ||
            item is Item.Container && isApproximate(item.items) || item is Item.Masked && isApproximate(item.mask.items)
    }

    @Test
    fun random_drawings_look_as_they_were_drawn() {
        val scenes = List(700) { seed ->
            val drawing = Random(seed).let { random -> List(5) { scribble(random) } }
            CanvasScene("random-$seed", 120.0, 120.0, null) { m ->
                fillPath(box(0.0, 0.0, 120.0, 120.0), m, RgbColor.WHITE, evenOdd = false)
                for (part in drawing) part(m)
            }
        }
        val whole = KiteRectangle(0.0, 0.0, 120.0, 120.0)
        val exact = scenes.filterNot { scene -> isApproximate(KiteDisplayList(whole).also { scene.draw(it, KiteMatrix.IDENTITY) }.items) }
        assertTrue(exact.size > 300, "${exact.size} drawings are left")
        val failures = CanvasScenes.failures(exact, tolerance = 0.03, pictures = pictures?.resolve("random")) { scene ->
            PdfDocument.open(PdfBuilder().drawnPage(scene.width, scene.height) { canvas, ctm -> scene.draw(canvas, ctm) }.build()).pages.single()
        }
        assertEquals("", failures.joinToString("\n"))
    }
}
