package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A book page that wraps its picture in an SVG reads and decodes it once, as an `<img>` does (#1298). */
@OptIn(ExperimentalEncodingApi::class)
class SvgPictureCacheTest {

    /** A 16 by 8 picture. */
    private val jpeg = Base64.decode("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDABQODxIPDRQSEBIXFRQYHjIhHhwcHj0sLiQySUBMS0dARkVQWnNiUFVtVkVGZIhlbXd7gYKBTmCNl4x9lnN+gXz/2wBDARUXFx4aHjshITt8U0ZTfHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHz/wAARCAAIABADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDKooorzz7A/9k=")

    private class CountingSource(private val bytes: ByteArray) : KiteByteSource {
        var reads = 0
        override val size: Long get() = bytes.size.toLong()

        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            reads++
            val n = minOf(length.toLong(), bytes.size - position).toInt()
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
            return n
        }
    }

    private fun drawnThreeTimes(body: String, vararg files: Pair<String, ByteArray>) {
        val source = CountingSource(EpubFixtures.epub(body, listOf("OEBPS/page.jpg" to jpeg) + files))
        val page = EpubDocument.open(source, EpubSettings()).pages.first()
        val canvas = RecordingCanvas()
        page.renderTo(canvas)
        val reads = source.reads
        repeat(2) { page.renderTo(canvas) }
        assertEquals(reads, source.reads, "no later draw reads the book")
        val images = canvas.calls.filterIsInstance<RecordingCanvas.Call.Image>().map { it.image }
        assertEquals(3, images.size, body)
        assertTrue(images.all { it.width == 16 && it.height == 8 })
        // One decode makes one picture, which each draw hands to the canvas.
        for (image in images) assertSame(images[0], image, body)
    }

    @Test
    fun an_inline_svg_around_a_jpeg_reads_and_decodes_it_once() =
        drawnThreeTimes("""<svg width="60" height="40" viewBox="0 0 60 40"><image href="page.jpg" width="60" height="40"/></svg>""")

    @Test
    fun an_svg_file_around_a_jpeg_reads_and_decodes_it_once() = drawnThreeTimes(
        """<img src="page.svg"/>""",
        "OEBPS/page.svg" to """<svg xmlns="http://www.w3.org/2000/svg" width="60" height="40"><image href="page.jpg" width="60" height="40"/></svg>""".encodeToByteArray(),
    )

    /** The document keeps the pictures of all its SVGs, so two that show one file share its decode. */
    @Test
    fun two_svgs_of_a_page_share_a_picture() {
        val svg = """<svg width="60" height="40"><image href="page.jpg" width="60" height="40"/></svg>"""
        val canvas = RecordingCanvas()
        EpubDocument.open(EpubFixtures.epub(svg + svg, listOf("OEBPS/page.jpg" to jpeg)), EpubSettings()).pages.first().renderTo(canvas)
        val images = canvas.calls.filterIsInstance<RecordingCanvas.Call.Image>().map { it.image }
        assertEquals(2, images.size)
        assertSame(images[0], images[1])
    }

    /** A page lists the moving pictures of its SVGs before it draws, since a viewer asks for them only then. */
    @Test
    fun a_page_lists_the_animation_of_an_svg() {
        val gif = "R0lGODlhCAAIAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQECgAAACwAAAAACAAIAAAIDwABCBxIsKDBgwgTKkwYEAAh+QQFCgABACwAAAAACAAIAIEAyAAAAAAAAAAAAAAIDwABCBxIsKDBgwgTKkwYEAA7"
        val inline = """<svg width="8" height="8"><image href="data:image/gif;base64,$gif" width="8" height="8"/></svg>"""
        val named = """<svg xmlns="http://www.w3.org/2000/svg" width="8" height="8"><image href="a.gif" width="8" height="8"/></svg>"""
        val files = listOf("OEBPS/a.gif" to Base64.decode(gif), "OEBPS/a.svg" to named.encodeToByteArray())
        for (body in listOf(inline, "<p>text $inline</p>", named, """<img src="a.svg"/>""")) {
            val page = EpubDocument.open(EpubFixtures.epub(body, files), EpubSettings()).pages.first()
            val animation = page.animations.single()
            assertEquals(2, animation.frameCount, body)
            repeat(2) { page.renderTo(RecordingCanvas()) }
            assertSame(animation, page.animations.single(), body)
        }
    }
}
