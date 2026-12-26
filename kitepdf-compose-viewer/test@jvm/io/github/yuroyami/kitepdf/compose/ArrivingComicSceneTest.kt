package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.unit.Density
import io.github.yuroyami.kitepdf.cbz.CbzArrival
import io.github.yuroyami.kitepdf.compose.EdtImageComposeScene as ImageComposeScene
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals

/** A comic whose file still arrives: the viewer shows the pages that are there, and holds the one on the screen when an earlier one lands (#1437). */
class ArrivingComicSceneTest {

    private val colours = mapOf(1 to 0xFF0000, 2 to 0x00FF00, 3 to 0x0000FF, 4 to 0xFFFF00)

    /** A comic whose first files are pages 3 and 4, then 1 and 2, with the place where each file ends. */
    private fun comic(): Pair<ByteArray, List<Int>> {
        val out = ByteArrayOutputStream()
        val ends = ArrayList<Int>()
        ZipOutputStream(out).use { zip ->
            for (page in listOf(3, 4, 1, 2)) {
                val image = BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB)
                for (y in 0 until 100) for (x in 0 until 100) image.setRGB(x, y, colours.getValue(page))
                zip.putNextEntry(ZipEntry("$page.png"))
                ImageIO.write(image, "png", zip)
                zip.closeEntry()
                zip.flush()
                ends += out.size()
            }
        }
        return out.toByteArray() to ends
    }

    private fun PixelMap.shows(page: Int): Boolean {
        val want = Color(0xFF000000 or colours.getValue(page).toLong())
        val got = this[width / 2, height / 2]
        return abs(want.red - got.red) + abs(want.green - got.green) + abs(want.blue - got.blue) < 0.05f
    }

    @Test
    fun the_page_on_the_screen_stays_when_earlier_ones_arrive() {
        for (layout in listOf(KiteDocLayout.Paged(), KiteDocLayout.Continuous())) {
            val (bytes, ends) = comic()
            val arrival = CbzArrival()
            // The start of the next header tells that a file is whole.
            arrival.append(bytes, 0, ends[1] + 4)
            val document = arrival.document!!
            assertEquals(2, document.pageCount)
            ImageComposeScene(width = 200, height = 200, density = Density(1f)) {
                KiteDocView(state = rememberKiteDocViewState(document).also { state = it }, modifier = Modifier.fillMaxSize(), layout = layout)
            }.use { scene ->
                val driver = SceneTestDriver(scene)
                driver.pumpUntil { it.shows(3) }.close()
                driver.runOnUi { state.scrollToPage(1) }
                driver.pumpUntil { it.shows(4) }.close()
                arrival.append(bytes, ends[1] + 4, ends[2] - ends[1])
                driver.pumpUntilState { state.knownPageCount == 3 && state.currentPage == 2 }
                driver.pumpUntil { it.shows(4) }.close()
                assertEquals(false, state.isComplete)
                arrival.append(bytes, ends[2] + 4)
                arrival.finish()
                driver.pumpUntilState { state.isComplete && state.currentPage == 3 }
                driver.pumpUntil { it.shows(4) }.close()
                for (page in 1..4) {
                    driver.runOnUi { state.scrollToPage(page - 1) }
                    driver.pumpUntil { it.shows(page) }.close()
                }
            }
        }
    }

    private lateinit var state: KiteDocViewState
}
