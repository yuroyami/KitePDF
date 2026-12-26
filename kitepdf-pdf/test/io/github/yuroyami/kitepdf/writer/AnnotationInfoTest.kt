package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PdfAnnotation
import io.github.yuroyami.kitepdf.PdfDate
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Who made an annotation, how it looks, and what it points to (ISO 32000-1, 12.5; #1103, #1104). */
class AnnotationInfoTest {

    private fun blank(pages: Int = 1): PdfDocument =
        PdfDocument.open(PdfBuilder().apply { repeat(pages) { page(width = 300.0 + it, height = 400.0) {} } }.build())

    private val rect = KiteRectangle(100.0, 100.0, 160.0, 150.0)
    private val date = PdfDate(2024, 5, 6, 7, 8, 9, 'Z', 0, 0)
    private val white = RgbColor(1.0, 1.0, 1.0)

    private fun draw(doc: PdfDocument, page: Int = 0): List<RecordingCanvas.Call> =
        RecordingCanvas().also { doc.pages[page].renderTo(it, KiteMatrix.IDENTITY) }.calls

    @Test
    fun the_author_dates_name_opacity_and_answer_read_back() {
        val doc = blank()
        val editor = doc.edit()
        val quad = listOf(50.0, 320.0, 150.0, 320.0, 50.0, 300.0, 150.0, 300.0)
        val first = editor.addAnnotation(
            doc.pages[0], PdfNewAnnotation.Highlight(quad, contents = "Check this"),
            PdfAnnotationInfo(author = "Žofie", modified = date, name = "note-1", opacity = 0.5),
        )
        editor.addAnnotation(doc.pages[0], PdfNewAnnotation.Square(rect, interiorColor = white), PdfAnnotationInfo(replyTo = first, opacity = 0.25))
        val saved = PdfDocument.open(editor.saveRewritten())
        val (highlight, square) = saved.pages[0].annotations
        assertEquals("Žofie", highlight.info.author)
        assertEquals(date, highlight.info.modified)
        assertEquals(date, highlight.info.created)
        assertEquals("note-1", highlight.info.name)
        assertEquals(0.5, highlight.info.opacity)
        assertNull(highlight.info.replyTo)
        // The current time when the caller gives none.
        assertTrue(assertNotNull(square.info.modified).year >= 2024)
        assertNull(square.info.author)
        assertEquals("note-1", PdfAnnotation.parse(saved.resolve(square.info.replyTo!!) as io.github.yuroyami.kitepdf.core.parser.PdfDictionary, saved).info.name)
        // Each is drawn once, at its own opacity.
        val groups = draw(saved).filterIsInstance<RecordingCanvas.Call.PushGroup>()
        assertEquals(listOf(0.5, 0.25), groups.map { it.alpha })
        assertFailsWith<IllegalArgumentException> { PdfAnnotationInfo(opacity = 1.5) }
    }

    @Test
    fun an_annotation_changes_in_place() {
        val doc = blank()
        val editor = doc.edit()
        val refs = List(3) { editor.addAnnotation(doc.pages[0], PdfNewAnnotation.Square(rect, contents = "$it"), PdfAnnotationInfo(author = "A$it", modified = date, name = "n$it", opacity = 0.5)) }
        editor.updateAnnotation(refs[1], PdfNewAnnotation.FreeText(KiteRectangle(10.0, 10.0, 90.0, 40.0), "changed"))
        editor.updateAnnotation(refs[2], PdfNewAnnotation.Square(rect, contents = "2b"), PdfAnnotationInfo(author = "B", opacity = 1.0))
        val saved = PdfDocument.open(editor.saveIncremental())
        val annots = saved.pages[0].annotations
        assertEquals(refs, (saved.pages[0].dictionary.getArray("Annots", saved))!!.map { it as PdfReference })
        assertEquals(listOf("0", "changed", "2b"), annots.map { it.contents })
        assertEquals(PdfAnnotation.Subtype.FreeText, annots[1].subtype)
        assertEquals(listOf("A0", "A1", "B"), annots.map { it.info.author })
        assertEquals(listOf(0.5, 0.5, 1.0), annots.map { it.info.opacity })
        assertEquals(listOf("n0", "n1", "n2"), annots.map { it.info.name })
        assertEquals(date, annots[1].info.created)
        assertTrue(annots[1].info.modified != date)
        assertNull(annots[1].raw["IC"])
        assertEquals("P" to true, "P" to ("P" in annots[1].raw))
    }

    @Test
    fun a_link_follows_its_page() {
        val doc = blank(4)
        val editor = doc.edit()
        editor.addAnnotation(doc.pages[0], PdfNewAnnotation.PageLink(rect, pageIndex = 2, top = 300.0))
        editor.insertPageAt(0, editor.graftPage(blank(), 0))
        val saved = PdfDocument.open(editor.saveRewritten())
        val target = saved.resolveDestination(saved.pages[1].annotations.single().rawDestination)
        assertEquals(3, target?.pageIndex)
        assertEquals(io.github.yuroyami.kitepdf.PdfDestination.ViewFit.XYZ(null, 300.0, null), target?.view)
        assertFailsWith<IllegalArgumentException> { editor.addAnnotation(doc.pages[0], PdfNewAnnotation.PageLink(rect, 9)) }
    }

    @Test
    fun the_builder_writes_links() {
        val bytes = PdfBuilder()
            .page { text(StandardFont.Helvetica, 12.0, 72.0, 700.0, "Contents"); link(rect, 1); link(rect, "https://example.org/") }
            .page { annotate(PdfNewAnnotation.Stamp(rect, "Approved"), PdfAnnotationInfo(author = "Me")) }
            .build()
        val doc = PdfDocument.open(bytes)
        val (page, web) = doc.pages[0].annotations
        assertEquals(1, doc.resolveDestination(page.rawDestination)?.pageIndex)
        assertEquals("https://example.org/", web.uri)
        assertEquals("Me", doc.pages[1].annotations.single().info.author)
        val stamped = PdfDocument.open(doc.edit().apply { stampPage(doc.pages[1]) { link(rect, 0) } }.saveRewritten())
        assertEquals(2, stamped.pages[1].annotations.size)
    }

    @Test
    fun the_new_types_read_back_and_draw() {
        val doc = blank()
        val editor = doc.edit()
        val shape = listOf(20.0, 20.0, 60.0, 80.0, 100.0, 20.0)
        editor.addAnnotation(doc.pages[0], PdfNewAnnotation.Polygon(shape, interiorColor = white, contents = "polygon"))
        editor.addAnnotation(doc.pages[0], PdfNewAnnotation.PolyLine(shape, width = 2.0))
        editor.addAnnotation(doc.pages[0], PdfNewAnnotation.Stamp(rect, "Approved"))
        editor.addAnnotation(doc.pages[0], PdfNewAnnotation.FileAttachment(rect, "ünit.txt", "hello".encodeToByteArray(), "text/plain", contents = "the file"))
        val saved = PdfDocument.open(editor.saveRewritten())
        val (polygon, line, stamp, file) = saved.pages[0].annotations
        assertEquals(listOf(PdfAnnotation.Subtype.Polygon, PdfAnnotation.Subtype.PolyLine, PdfAnnotation.Subtype.Stamp, PdfAnnotation.Subtype.FileAttachment), listOf(polygon, line, stamp, file).map { it.subtype })
        assertEquals(shape, polygon.vertices)
        assertEquals(2.0, line.borderWidth)
        assertTrue("APPROVED" in FilterChain.decode(stamp.appearanceStream!!).decodeToString())
        assertEquals("ünit.txt", file.attachment?.filename)
        assertEquals("text/plain", file.attachment?.mimeType)
        assertContentEquals("hello".encodeToByteArray(), file.attachment?.bytes)
        val strokes = draw(saved).filterIsInstance<RecordingCanvas.Call.Stroke>()
        assertTrue(strokes.any { it.lineWidth == 2.0 }, "$strokes")
    }

    @Test
    fun free_text_has_a_border_and_no_background_unless_asked() {
        val red = RgbColor(1.0, 0.0, 0.0)
        fun look(annotation: PdfNewAnnotation): Pair<PdfAnnotation, String> {
            val doc = blank()
            val saved = PdfDocument.open(doc.edit().apply { addAnnotation(doc.pages[0], annotation) }.saveRewritten())
            return saved.pages[0].annotations.single().let { it to FilterChain.decode(it.appearanceStream!!).decodeToString() }
        }
        val (plain, plainLook) = look(PdfNewAnnotation.FreeText(rect, "text"))
        assertNull(plain.color)
        assertTrue(" f\n" !in plainLook && "0 0 0 RG 1 w" in plainLook, plainLook)
        val (_, bordered) = look(PdfNewAnnotation.FreeText(rect, "text", color = red))
        assertTrue("1 0 0 RG 1 w" in bordered && "1 0 0 rg" !in bordered && "BT 0 0 0 rg" in bordered, bordered)
        val (filled, filledLook) = look(PdfNewAnnotation.FreeText(rect, "text", background = red))
        assertEquals(red, filled.color)
        assertTrue("1 0 0 rg 0 0 60 50 re f" in filledLook && "0 0 0 RG" in filledLook, filledLook)
    }

    @Test
    fun free_text_shows_the_page_inside_its_border() {
        fun pixels(annotation: PdfNewAnnotation): List<Int> {
            val doc = blank()
            val saved = PdfDocument.open(doc.edit().apply { addAnnotation(doc.pages[0], annotation) }.saveRewritten())
            val canvas = KiteRasterCanvas(300, 400)
            canvas.clear(RgbColor.WHITE)
            saved.pages[0].renderTo(canvas, KiteMatrix.IDENTITY)
            val raster = canvas.toRaster()
            return (102 until 158).flatMap { x -> (102 until 148).map { y -> raster[x, y] and 0xFFFFFF } } + (raster[100, 125] and 0xFFFFFF)
        }
        val red = RgbColor(1.0, 0.0, 0.0)
        val plain = pixels(PdfNewAnnotation.FreeText(rect, "MMMM"))
        assertTrue(plain.count { it == 0xFFFFFF } > plain.size / 2, "the page shows through")
        assertTrue(plain.any { it and 0xFF < 0x40 }, "the text is black")
        val bordered = pixels(PdfNewAnnotation.FreeText(rect, "MMMM", color = red, borderWidth = 2.0))
        assertEquals(0xFF0000, bordered.last(), "the border")
        assertTrue(bordered.dropLast(1).none { it == 0xFF0000 }, "no red inside")
    }
}
