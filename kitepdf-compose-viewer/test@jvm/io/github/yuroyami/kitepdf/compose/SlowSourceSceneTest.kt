package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.cbz.CbzDocument
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.writer.StandardFont
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The viewer reads no byte of a document's source on the UI thread, since a source may be a
 * network that blocks its caller until the bytes arrive (#1062).
 */
class SlowSourceSceneTest {

    /** A source that records each read that the UI thread makes after the open. */
    private class WatchedSource(private val data: ByteArray) : KiteByteSource {
        val onUi: MutableList<Throwable> = Collections.synchronizedList(ArrayList())

        @Volatile
        var opened = false
        override val size: Long get() = data.size.toLong()
        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (opened && SwingUtilities.isEventDispatchThread()) onUi += Throwable("a read of $length bytes at $position on the UI thread")
            if (position >= data.size) return -1
            val n = minOf(length.toLong(), data.size - position).toInt()
            data.copyInto(into, offset, position.toInt(), position.toInt() + n)
            return n
        }
    }

    private fun pdf(): ByteArray = evenPdf(50, 300, 400) { page ->
        text(StandardFont.Helvetica, 24.0, 30.0, 200.0, "page $page")
    }.bytes

    /** Thirty scans of noise, so that no read covers more than one, whose shape changes from page to page. */
    private fun comic(): ByteArray {
        val out = ByteArrayOutputStream()
        val random = java.util.Random(7)
        ZipOutputStream(out).use { zip ->
            for (i in 0 until 30) {
                val image = BufferedImage(300, if (i % 2 == 0) 400 else 300, BufferedImage.TYPE_INT_RGB)
                for (y in 0 until image.height) for (x in 0 until image.width) image.setRGB(x, y, random.nextInt(0x1000000))
                zip.putNextEntry(ZipEntry("page${i.toString().padStart(2, '0')}.png"))
                zip.write(ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private val layouts = listOf(
        KiteDocLayout.Continuous(), KiteDocLayout.Continuous(Orientation.Horizontal), KiteDocLayout.Paged(), KiteDocLayout.Spread(),
    )

    private fun check(name: String, bytes: ByteArray, open: (KiteByteSource) -> KiteDocument) {
        for (layout in layouts) {
            val source = WatchedSource(bytes)
            val document = open(source)
            source.opened = true
            val state = onTestUiThread { KiteDocViewState(document) }
            viewerScene(state, 300, 600, layout = layout) {
                for (step in 1..10) {
                    val target = (if (layout is KiteDocLayout.Spread) 2 else 1) * step
                    driver.runOnUi { state.animateScrollToPage(target) }
                    driver.pumpUntilState { state.currentPage >= target - 1 && state.pageAt(target) != null && target in state.pageGeometry.keys }
                }
                onTestUiThread { state.setZoom(2f) }
                driver.pumpFrames(10)
                drag(Offset(200f, 300f), Offset(100f, 200f))
                driver.pumpFrames(10)
                assertEquals(emptyList(), source.onUi.map { it.stackTraceToString().lines().take(24).joinToString("\n") }.take(2), "$name in $layout read ${source.onUi.size} times on the UI thread")
            }
        }
    }

    @Test
    fun a_pdf_on_a_source_is_never_read_on_the_ui_thread() = check("the PDF", pdf(), PdfDocument::open)

    @Test
    fun a_comic_on_a_source_is_never_read_on_the_ui_thread() = check("the comic", comic(), CbzDocument::open)

    @Test
    fun the_thumbnails_of_a_comic_on_a_source_are_never_read_on_the_ui_thread() {
        val source = WatchedSource(comic())
        val state = KiteDocViewState(CbzDocument.open(source))
        source.opened = true
        viewerSceneOf(state, 300, 700, content = {
            Column {
                KiteDocView(state = state, modifier = Modifier.fillMaxWidth().height(500.dp))
                KiteThumbnailStrip(state)
            }
        }) {
            driver.pumpFrames(30)
            assertEquals(emptyList(), source.onUi.map { it.stackTraceToString() }.take(1))
        }
    }

    @Test
    fun a_page_takes_its_own_shape_once_its_size_is_read() {
        viewerScene(KiteDocViewState(CbzDocument.open(WatchedSource(comic()))), 300, 600, layout = KiteDocLayout.Continuous()) {
            driver.pumpUntilState { state.pageAt(1) != null && 1 in state.pageGeometry.keys }
            val first = placeOf(0)
            val second = placeOf(1)
            assertTrue(abs(first.height - 400f) < 1f && abs(second.height - 300f) < 1f, "$first, $second")
            assertTrue(second.top >= first.bottom - 0.5f, "$first, $second")
        }
    }
}
