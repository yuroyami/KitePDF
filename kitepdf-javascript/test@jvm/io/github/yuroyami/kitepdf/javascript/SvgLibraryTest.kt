package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.nativerenderer.AwtCanvas
import io.github.yuroyami.kitepdf.svg.SvgDocument
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue

/**
 * Charts that D3 and Raphael build in a standalone SVG (#1377).
 *
 * The libraries are not in the repository. `KITEPDF_SVG_LIBRARIES` names a folder with `d3.js`
 * (version 7), `raphael.js`, the two charts `d3-chart.svg` and `raphael-chart.svg`, and in `out`
 * the picture of each from Chromium, as `d3-chart.chromium.png`. The test writes its own beside it.
 */
class SvgLibraryTest {

    private val folder: File? = System.getenv("KITEPDF_SVG_LIBRARIES")?.let(::File)

    private fun picture(page: KitePage): BufferedImage {
        val image = BufferedImage(page.displayWidth.toInt(), page.displayHeight.toInt(), BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = Color.WHITE
        g.fillRect(0, 0, image.width, image.height)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        page.renderTo(AwtCanvas(g), KiteMatrix.IDENTITY)
        g.dispose()
        return image
    }

    /** Runs the chart [name] for two seconds, taps it at the point, and answers what it printed. */
    private fun run(name: String, x: Double, y: Double): List<String> {
        assumeTrue("KITEPDF_SVG_LIBRARIES names no folder with $name.svg", folder != null && File(folder, "$name.svg").isFile)
        val document = SvgDocument.open(File(folder, "$name.svg").readBytes())
        val console = ArrayList<String>()
        var now = 0L
        val runner = SvgScriptRunner(document, onConsole = { _, m -> console += m }, loadScript = { File(folder, it).readBytes() }, clock = { now })
        runner.use { scripts ->
            runBlocking {
                scripts.chapterOpened(0)
                while (scripts.hasTimers && now < 2_000) { now += 16; scripts.pumpTimers(now) }
            }
            assertEquals(emptyList(), scripts.failures.map { it.message })
            val mine = picture(document.pages.single())
            ImageIO.write(mine, "png", File(folder, "out/$name.kitepdf.png"))
            val browser = File(folder, "out/$name.chromium.png")
            if (browser.isFile) {
                val far = difference(mine, ImageIO.read(browser))
                println("$name: mean difference from Chromium $far of 255")
                assertTrue(far < 4.0, "$name is $far of 255 from Chromium's picture")
            }
            runBlocking { scripts.tap(document.pages.single(), x, y) }
            assertEquals(emptyList(), scripts.failures.map { it.message })
        }
        return console
    }

    private fun difference(a: BufferedImage, b: BufferedImage): Double {
        assertEquals(a.width to a.height, b.width to b.height)
        var sum = 0L
        for (py in 0 until a.height) for (px in 0 until a.width) {
            val p = a.getRGB(px, py)
            val q = b.getRGB(px, py)
            for (shift in intArrayOf(0, 8, 16)) sum += abs((p shr shift and 255) - (q shr shift and 255))
        }
        return sum / (3.0 * a.width * a.height)
    }

    @Test
    fun d3_builds_a_chart_with_axes_a_scale_and_a_transition() {
        assertEquals(listOf("path done", "bars 61,153,107,230,194", "clicked Wed 210,170"), run("d3-chart", 260.0, 200.0))
    }

    @Test
    fun raphael_draws_and_animates_a_chart() {
        assertEquals(listOf("bars 55,138,97,207,175 star 369,31,63,57 100 SVG", "star"), run("raphael-chart", 400.0, 60.0))
    }
}
