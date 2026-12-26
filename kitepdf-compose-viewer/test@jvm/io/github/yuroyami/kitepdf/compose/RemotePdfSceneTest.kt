package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import io.github.yuroyami.kitepdf.compose.EdtImageComposeScene as ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteRawApi
import java.util.Collections
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A page of a PDF that a network brings is read off the UI thread, and its slot waits as a placeholder (#1058). */
@OptIn(KiteRawApi::class)
class RemotePdfSceneTest {

    /** A source that notes each read of the UI thread, and that fails while [down]. */
    private class Remote(private val bytes: ByteArray) : KiteByteSource {
        val onUiThread: MutableList<Throwable> = Collections.synchronizedList(ArrayList())

        @Volatile
        var down = false
        override val size: Long get() = bytes.size.toLong()

        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (SwingUtilities.isEventDispatchThread()) onUiThread += Throwable("a read at $position")
            if (down) throw IllegalStateException("offline")
            if (position >= bytes.size) return -1
            val n = minOf(length.toLong(), bytes.size - position).toInt()
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
            return n
        }
    }

    /** [pages] pages filled with red, each object 300 KB after the one before, so that a read brings one page object. */
    private fun remote(pages: Int): Remote {
        val filler = " ".repeat(300_000)
        val out = StringBuilder("%PDF-1.7\n")
        val offsets = ArrayList<Int>()
        fun add(body: String) {
            offsets += out.length
            out.append("${offsets.size} 0 obj\n$body\nendobj\n").append(filler)
        }
        add("<< /Type /Catalog /Pages 2 0 R >>")
        add("<< /Type /Pages /Kids [${(0 until pages).joinToString(" ") { "${it + 3} 0 R" }}] /Count $pages >>")
        repeat(pages) { add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] /Contents ${pages + 3} 0 R >>") }
        val fill = "1 0 0 rg 0 0 200 300 re f"
        add("<< /Length ${fill.length} >>\nstream\n$fill\nendstream")
        val xref = out.length
        out.append("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) out.append("${offset.toString().padStart(10, '0')} 00000 n \n")
        out.append("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return Remote(out.toString().encodeToByteArray())
    }

    @Test
    fun the_ui_thread_does_not_read_the_page_objects() {
        for (layout in listOf(KiteDocLayout.Continuous(), KiteDocLayout.Paged())) {
            val source = remote(30)
            val doc = PdfDocument.open(source)
            assertEquals(30, doc.pageCountIn(0))
            lateinit var state: KiteDocViewState
            ImageComposeScene(width = 200, height = 300, density = Density(1f)) {
                state = rememberKiteDocViewState(doc)
                KiteDocView(state = state, layout = layout, modifier = Modifier.fillMaxSize())
            }.use { scene ->
                val driver = SceneTestDriver(scene)
                driver.pumpUntil { it[100, 150] == Color.Red }
                driver.runOnUi { state.scrollToPage(12) }
                driver.pumpUntil { state.currentPage == 12 && it[100, 150] == Color.Red }
                assertEquals(emptyList(), source.onUiThread.map { it.stackTraceToString() }.take(1), "$layout: the UI thread waited for the source")
                assertFalse(doc.isPageRead(25), "$layout: a page far from the reader was read")
            }
        }
    }

    @Test
    fun a_page_shows_its_placeholder_until_the_source_is_back() {
        val source = remote(5)
        val doc = PdfDocument.open(source)
        assertEquals(5, doc.pageCountIn(0))
        source.down = true
        var placeholders = 0
        ImageComposeScene(width = 200, height = 300, density = Density(1f)) {
            KiteDocView(
                state = rememberKiteDocViewState(doc), layout = KiteDocLayout.Paged(), modifier = Modifier.fillMaxSize(),
                chapterPlaceholder = { placeholders++; Box(Modifier.fillMaxSize().padding(1.dp)) },
            )
        }.use { scene ->
            val driver = SceneTestDriver(scene)
            driver.pumpUntil { placeholders > 0 }
            assertFalse(doc.isPageRead(0))
            assertTrue(source.onUiThread.isEmpty())
            source.down = false
            driver.pumpUntil { it[100, 150] == Color.Red }
        }
    }
}
