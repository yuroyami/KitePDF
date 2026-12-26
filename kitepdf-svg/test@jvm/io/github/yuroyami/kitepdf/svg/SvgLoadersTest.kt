package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.difftest.CanvasScenes
import io.github.yuroyami.kitepdf.difftest.Chromium
import io.github.yuroyami.kitepdf.difftest.ImageDiff
import io.github.yuroyami.kitepdf.difftest.orOracle
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The spinners, bouncing bars and drawing lines of two usual collections beside Chromium's pictures of the same
 * moments (#1378, #1429): [SVG-Loaders](https://github.com/SamHerbert/SVG-Loaders), which moves by SMIL, and the
 * CSS half of [svg-spinners](https://github.com/n3r4zzurr0/svg-spinners). Both have the MIT license. They are not
 * in the repository: `KITEPDF_SVG_LOADERS` names a folder with some of their files.
 */
class SvgLoadersTest {

    private val out = File("build/svg-loaders")

    private class Loader(val name: String, val svg: String)

    private fun loaders(): List<Loader> = System.getenv("KITEPDF_SVG_LOADERS")?.let(::File)?.listFiles()?.filter { it.extension == "svg" }?.sortedBy { it.name }
        ?.takeIf { it.isNotEmpty() }.orOracle("The folder with animated loaders (KITEPDF_SVG_LOADERS)")
        // Most of them are white, for a dark page.
        .map { Loader(it.nameWithoutExtension, it.readText().replace("#fff", "#000", ignoreCase = true)) }

    private fun ours(loader: Loader, millis: Long): BufferedImage {
        val page = SvgDocument.open(loader.svg.encodeToByteArray()).pages.single()
        val scale = SIDE / maxOf(page.displayWidth, page.displayHeight)
        return CanvasScenes.drawn(checkNotNull(page.motion) { "${loader.name} does not move" }.at(millis), scale)
    }

    /** Chromium's pictures of each loader at the time that stands beside it, in the size of ours. */
    private fun chromium(shots: List<Triple<Loader, Long, BufferedImage>>): List<BufferedImage> {
        val cells = shots.map { (loader, millis, image) ->
            Chromium.Cell("<section data-at=\"$millis\">${loader.svg}</section>", image.width, image.height)
        }
        // An inline SVG takes its size from the style, and both kinds of animation stop at the time of the cell.
        val script = """
            for (const cell of document.querySelectorAll("section")) {
              const svg = cell.querySelector("svg"), at = Number(cell.dataset.at), box = cell.parentNode.style;
              svg.style.cssText = "display:block;width:" + box.width + ";height:" + box.height;
              svg.pauseAnimations();
              svg.setCurrentTime(at / 1000);
              for (const animation of svg.getAnimations({ subtree: true })) { animation.pause(); animation.currentTime = at; }
            }"""
        return Chromium.sheet(cells, File(out, "loaders.html"), script)
    }

    private fun failures(shots: List<Triple<Loader, Long, BufferedImage>>): List<String> = shots.zip(chromium(shots)).mapNotNull { (shot, theirs) ->
        val (loader, millis, ours) = shot
        val worst = ImageDiff.compare(ImageDiff.blurred(ours), ImageDiff.blurred(theirs)).largestTileError
        if (worst <= LIMIT) return@mapNotNull null
        ImageIO.write(ours, "png", File(out, "${loader.name}-$millis.kitepdf.png"))
        ImageIO.write(theirs, "png", File(out, "${loader.name}-$millis.chromium.png"))
        "${loader.name} at $millis ms: ${"%.3f".format(worst)}"
    }

    @Test
    fun the_usual_loaders_look_as_in_chromium_at_the_same_time() {
        Chromium.require()
        val loaders = loaders()
        assertTrue(loaders.any { "<animate" in it.svg } && loaders.any { "@keyframes" in it.svg }, "both kinds of animation are there")
        assertEquals(emptyList(), failures(loaders.flatMap { loader -> TIMES.map { Triple(loader, it, ours(loader, it)) } }))
    }

    /** The comparison sees a loader that runs late, so a pass of the test above says something. */
    @Test
    fun a_loader_that_runs_late_is_found() {
        Chromium.require()
        val loaders = loaders()
        // Some move slowly for a while, so each is looked at in every moment.
        val late = failures(loaders.flatMap { loader -> TIMES.map { Triple(loader, it, ours(loader, it + 300)) } })
        assertEquals(emptyList(), loaders.map { it.name }.filter { name -> late.none { it.startsWith("$name at ") } }, "these are not found")
    }

    private companion object {
        /** The longer side of a picture, in pixels. */
        const val SIDE = 120.0
        val TIMES = listOf(130L, 700L, 1_650L)
        const val LIMIT = 0.04
    }
}
