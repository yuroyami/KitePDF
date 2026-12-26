package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A picture on a line of text: its size, its room and its place (CSS 2.1, 8, 10.2, 10.4, 10.7 and 10.8.1; #1203, #1211). */
class InlinePictureTest {

    private val image = """<img src="pic.png" %s/>"""
    private val svg = """<svg viewBox="0 0 400 300" width="400" height="300" %s><rect width="9" height="9"/></svg>"""

    private val images = mapOf("pic.png" to checkNotNull(KiteImageData.fromEncodedImage(bmp(400, 300))))

    private fun laid(body: String, mode: String = "horizontal-tb") = layoutOf(body, width = 304.0, mode = mode, images = images)

    private fun line(body: String, mode: String = "horizontal-tb") = laid(body, mode).textLines().single()

    private fun assertSize(w: Double, h: Double, body: String, mode: String = "horizontal-tb") {
        val root = laid(body, mode)
        val (width, height) = root.textLines().flatMap { it.images }.firstOrNull()?.let { it.width to it.height }
            ?: root.all().filterIsInstance<ImageBox>().single().let { it.drawWidth to it.drawHeight }
        assertEquals(w, width, 0.1, "$mode $body")
        assertEquals(h, height, 0.1, "$mode $body")
    }

    @Test
    fun the_sizes_of_the_book() {
        for (mode in listOf("horizontal-tb", "vertical-rl")) for (tag in listOf(image, svg)) {
            fun p(style: String) = "<p>a" + tag.replace("%s", "style=\"$style\"") + "</p>"
            assertSize(50.0, 37.5, p("max-width:50pt"), mode)
            assertSize(66.7, 50.0, p("max-height:50pt"), mode)
            assertSize(400.0 / 3, 100.0, p("height:100pt;width:auto"), mode)
        }
        for (tag in listOf(image, svg)) {
            assertSize(76.0, 57.0, """<div style="width:50%">a""" + tag.replace("%s", "style=\"width:50%;height:auto\"") + "</div>")
        }
    }

    @Test
    fun an_automatic_size_beats_the_attribute() {
        val attrs = """width="400" height="300""""
        for (more in listOf("", "display:block;", "float:left;")) {
            assertPicture(152.0, 114.0, """$attrs style="${more}width:50%;height:auto"""")
            assertPicture(160.0, 120.0, """$attrs style="${more}height:120pt;width:auto"""")
        }
        assertPicture(75.0, 150.0, """width="100" height="200"""")
        assertPicture(152.0, 114.0, """width="50%"""")
        assertPicture(75.0, 56.25, """width="100px"""")
    }

    private fun assertPicture(w: Double, h: Double, attrs: String) = assertSize(w, h, "<div>a" + image.replace("%s", attrs) + "</div>")

    @Test
    fun margins_and_borders_take_room_on_the_line() {
        for (tag in listOf(image, svg)) {
            fun styled(style: String) = line("<p>word" + tag.replace("%s", "style=\"height:10pt;width:auto;$style\"") + "next</p>")
            val bare = styled("")
            val roomy = styled("margin:0 20pt")
            assertEquals(bare.images[0].x + 20.0, roomy.images[0].x, 0.01)
            assertEquals(bare.right + 40.0, roomy.right, 0.01)
            val framed = styled("border:2pt solid;padding:3pt;margin-top:4pt")
            assertEquals(bare.images[0].x + 5.0, framed.images[0].x, 0.01)
            assertEquals(5.0, framed.images[0].rise, 0.01)
            assertEquals(24.0, framed.ascent, 0.01)
        }
    }

    @Test
    fun the_vertical_align_of_a_picture() {
        fun rise(align: String) = line("<p>word" + image.replace("%s", "style=\"height:30pt;vertical-align:$align\"") + " next</p>").let { it.images[0].rise to it }
        assertEquals(3.0 - 15.0, rise("middle").first, 0.01)
        assertEquals(9.6 - 30.0, rise("text-top").first, 0.01)
        assertEquals(-2.4, rise("text-bottom").first, 0.01)
        assertEquals(6.0, rise("6pt").first, 0.01)
        assertEquals(-3.36, rise("-20%").first, 0.01)
        assertEquals(12.0 * 0.33, rise("super").first, 0.01)
        rise("top").let { (up, line) -> assertEquals(line.ascent - 30.0, up, 0.01) }
        rise("bottom").let { (up, line) -> assertEquals(line.ascent - line.height, up, 0.01) }
        assertEquals(30.0, rise("middle").second.height, 0.01)
        for (align in listOf("text-top", "text-bottom")) {
            val line = line("<div style=\"font-size:0\">" + image.replace("%s", "style=\"height:30pt;vertical-align:$align\"") + "</div>")
            assertEquals(if (align == "text-top") -30.0 else 0.0, line.images[0].rise, 0.01)
            assertEquals(30.0, line.height, 0.01)
        }
    }

    @Test
    fun a_vertical_line_moves_its_picture_across() {
        fun picture(style: String) = line("<p>あ" + image.replace("%s", "style=\"height:30pt;$style\"") + "い</p>", "vertical-rl").images[0]
        // The middle of the picture, 40 points wide, stands on the middle of the column, 0.38 em over the baseline of the 12 point text.
        val middle = 0.38 * 12.0 - 20.0
        assertEquals(middle, picture("").rise, 0.01)
        assertEquals(picture("").x + 20.0, picture("margin-top:20pt").x, 0.01)
        assertEquals(middle + 4.0, picture("vertical-align:4pt").rise, 0.01)
    }

    private fun book(body: String, css: String = "") = EpubDocument.open(
        EpubFixtures.epub("<style>$css</style>$body", listOf("OEBPS/pic.bmp" to bmp(400, 300))),
    ).pages[0]

    @Test
    fun a_border_and_a_background_are_painted() {
        for (mode in listOf("horizontal-tb", "vertical-rl", "vertical-lr")) for (tag in listOf(image, svg)) {
            val style = "style=\"width:40pt;height:30pt;padding:5pt;background:#ff0000;border:1pt solid #0000ff\""
            val canvas = RecordingCanvas()
            book("<p>あ" + tag.replace("pic.png", "pic.bmp").replace("%s", style) + "</p>", "html{writing-mode:$mode}").renderTo(canvas, KiteMatrix.IDENTITY)
            val fills = canvas.calls.filterIsInstance<RecordingCanvas.Call.Fill>()
            fun box(path: KitePath, m: KiteMatrix): List<Double> {
                val points = path.segments.mapNotNull { seg ->
                    when (seg) {
                        is KitePath.Segment.MoveTo -> m.transformX(seg.x, seg.y) to m.transformY(seg.x, seg.y)
                        is KitePath.Segment.LineTo -> m.transformX(seg.x, seg.y) to m.transformY(seg.x, seg.y)
                        else -> null
                    }
                }
                return listOf(points.minOf { it.first }, points.minOf { it.second }, points.maxOf { it.first }, points.maxOf { it.second })
            }
            val red = fills.single { it.color == RgbColor(1.0, 0.0, 0.0) }.let { box(it.path, it.ctm) }
            assertEquals(52.0, red[2] - red[0], 0.05, mode)
            assertEquals(42.0, red[3] - red[1], 0.05, mode)
            assertEquals(4, fills.count { it.color == RgbColor(0.0, 0.0, 1.0) }, mode)
            if (tag == image) {
                val unit = KitePath.Builder().apply { rectangle(0.0, 0.0, 1.0, 1.0) }.build()
                val im = box(unit, canvas.calls.filterIsInstance<RecordingCanvas.Call.Image>().single().ctm)
                for (side in 0..3) assertEquals(red[side] + if (side < 2) 6.0 else -6.0, im[side], 0.05, "$mode side $side")
            }
        }
    }

    // ---- the alt text of a picture that does not show (#1215) ----

    private fun textOf(attrs: String) = book("<p>a<img $attrs/>b</p>").textContent().plainText.replace(Regex("\\s+"), " ").trim()

    @Test
    fun the_alt_text_stands_for_a_picture_that_does_not_show() {
        assertEquals("aThe alt textb", textOf("""src="nope.png" alt="The alt text""""))
        assertEquals("aThe alt textb", textOf("""src="chapter1.xhtml" alt="The alt text""""), "a file that does not decode")
        assertEquals("ab", textOf("""src="nope.png" alt="""""))
        assertEquals("ab", textOf("""src="nope.png""""))
        assertEquals("aremoteb", textOf("""src="https://example.com/a.png" alt="remote""""))
        assertEquals("a b", textOf("""src="pic.bmp" alt="shown""""), "the room of a picture that shows reads as a space, and its alt text is not in the page")
        assertEquals("a block b", textOf("""src="nope.png" alt="block" style="display:block""""))
    }

    @Test
    fun a_size_keeps_a_box_around_the_alt_text() {
        val body = """<p>a<img src="nope.png" alt="alt" width="80" height="40"/>b</p>"""
        val line = laid(body).textLines().first { it.blocks.isNotEmpty() }
        assertEquals(60.0, line.blocks.single().borderBoxWidth, 0.01)
        assertEquals(30.0, line.blocks.single().borderBoxHeight, 0.01)
        assertTrue("alt" in book(body).textContent().plainText)
    }
}
