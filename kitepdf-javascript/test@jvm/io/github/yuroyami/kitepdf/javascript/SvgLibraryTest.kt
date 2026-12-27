package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.difftest.Chromium
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.orOracle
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

/**
 * Charts that D3 and Raphael build in a standalone SVG (#1377), beside what Chromium makes of them (#1429).
 *
 * The libraries are not in the repository. `KITEPDF_SVG_LIBRARIES` names a folder with `d3.js` of
 * [D3 7](https://registry.npmjs.org/d3/-/d3-7.9.0.tgz) (ISC license) and `raphael.js` of
 * [Raphael 2.3](https://registry.npmjs.org/raphael/-/raphael-2.3.0.tgz) (MIT license). The charts are test
 * resources, and `build/svg-libraries` keeps the pictures.
 */
class SvgLibraryTest {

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

    /** Runs the chart [name] with [library] for two seconds, taps it at the point, and answers what it printed. */
    private fun run(name: String, library: String, x: Double, y: Double): List<String> {
        val libraries = Oracles.folder("KITEPDF_SVG_LIBRARIES", library).orOracle("The folder with $library (KITEPDF_SVG_LIBRARIES)")
        Chromium.require()
        val folder = File("build/svg-libraries").apply { mkdirs() }
        // Chromium takes the library from beside the chart.
        File(libraries, library).copyTo(File(folder, library), overwrite = true)
        val chart = File(folder, "$name.svg").apply { writeBytes(checkNotNull(SvgLibraryTest::class.java.getResource("/svg-libraries/$name.svg")).readBytes()) }
        val document = SvgDocument.open(chart.readBytes())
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
            ImageIO.write(mine, "png", File(folder, "$name.kitepdf.png"))
            val far = difference(mine, Chromium.screenshot(standing(chart), mine.width, mine.height))
            println("$name: mean difference from Chromium $far of 255")
            assertTrue(far < 1.0, "$name is $far of 255 from Chromium's picture")
            runBlocking { scripts.tap(document.pages.single(), x, y) }
            assertEquals(emptyList(), scripts.failures.map { it.message })
        }
        return console
    }

    /**
     * A copy of [chart] with a clock of its own, which runs to the end of the animations before the document is there.
     * Under a virtual time budget Chromium took about one picture in six before the bars had grown.
     */
    private fun standing(chart: File): File {
        val clock = """
            (function () {
              var now = 0, next = 1, waiting = new Map(), D = Date;
              Date = class extends D { constructor() { arguments.length ? super(...arguments) : super(now); } static now() { return now; } };
              performance.now = function () { return now; };
              function wait(run, ms) { waiting.set(next, [now + ms, run]); return next++; }
              function drop(id) { waiting.delete(id); }
              setTimeout = function (run, ms) { return wait(run, ms || 0); };
              requestAnimationFrame = function (run) { return wait(function () { run(now); }, 16); };
              clearTimeout = cancelAnimationFrame = drop;
              window.runToTheEnd = function () {
                while (waiting.size && now < 5000) {
                  now += 16;
                  Array.from(waiting).forEach(function (w) { if (w[1][0] <= now && waiting.delete(w[0])) w[1][1](); });
                }
              };
            })();
        """.trimIndent()
        val text = chart.readText()
        val body = text.indexOf('>', text.indexOf("<svg")) + 1
        return File(chart.parentFile, "${chart.nameWithoutExtension}.standing.svg").apply {
            writeText(text.substring(0, body) + "<script><![CDATA[$clock]]></script>" + text.substring(body).replaceAfterLast("</script>", "<script>runToTheEnd()</script></svg>"))
        }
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
        assertEquals(listOf("path done", "bars 61,153,107,230,194", "clicked Wed 210,170"), run("d3-chart", "d3.js", 260.0, 200.0))
    }

    @Test
    fun raphael_draws_and_animates_a_chart() {
        assertEquals(listOf("bars 55,138,97,207,175 star 369,31,63,57 100 SVG", "star"), run("raphael-chart", "raphael.js", 400.0, 60.0))
    }
}
