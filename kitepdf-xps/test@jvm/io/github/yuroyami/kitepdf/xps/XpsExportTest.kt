package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.cbz.CbzDocument
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.difftest.CanvasScene
import io.github.yuroyami.kitepdf.difftest.CanvasScenes
import io.github.yuroyami.kitepdf.difftest.CorpusSelection
import io.github.yuroyami.kitepdf.difftest.ImageDiff
import io.github.yuroyami.kitepdf.difftest.XpsSchemas
import io.github.yuroyami.kitepdf.svg.SvgDocument
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import org.junit.Assume.assumeTrue
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a page becomes that goes through [XpsCanvas]: drawn, saved, opened again and drawn again. */
class XpsExportTest {
    private val folder = File("build/xps-export").apply { mkdirs() }

    private fun checked(name: String, xps: ByteArray): ByteArray {
        File(folder, name).writeBytes(xps)
        if (XpsSchemas.isThere) assertEquals(emptyList(), XpsSchemas.findings(xps), name)
        return xps
    }

    @Test
    fun every_scene_of_the_canvas_comes_back_the_same() {
        val texts = ArrayList<String>()
        val failures = CanvasScenes.failures(tolerances = SCENES, pictures = File(folder, "scenes")) { scene ->
            val xps = XpsBuilder().page(scene.width, scene.height) {
                canvas { scene.draw(it, KiteMatrix.IDENTITY) }
            }.build()
            val page = XpsDocument.open(checked("scene-${scene.name}.oxps", xps)).pages.single()
            val said = page.textContent().plainText.filterNot { it.isWhitespace() }
            val wanted = scene.text?.filterNot { it.isWhitespace() }.orEmpty()
            if (said != wanted) texts += "${scene.name}: \"$said\", not \"$wanted\""
            page
        }
        assertEquals(emptyList(), failures)
        assertEquals(emptyList(), texts)
    }

    @Test
    fun hundreds_of_clips_in_each_other_come_back_the_same() {
        val clips = CanvasScene("nested-clips", 300.0, 300.0, null) { ctm ->
            for (i in 0 until 300) {
                // Every third clip is the one before it again. The others all cut something off.
                val step = (i - i / 3) * 0.4
                pushClip(XpsPaths.parse("M${step} 0L300 ${step / 3}L${300 - step / 2} 300L0 ${300 - step}z").path, ctm, evenOdd = false)
                if (i % 20 == 0) fillPath(XpsPaths.parse("M0 0H300V300H0z").path, ctm, RgbColor(i / 300.0, 0.4, 1 - i / 300.0), false)
            }
            repeat(300) { popClip() }
            fillPath(XpsPaths.parse("M0 0H20V20H0z").path, ctm, RgbColor.BLACK, false)
        }
        // The display list takes the box of a clip past the 28th, so its own drawing is what the file has to give.
        val scene = CanvasScene(clips.name, clips.width, clips.height, null) { ctm ->
            KiteDisplayList(KiteRectangle(0.0, 0.0, 300.0, 300.0)).also { clips.draw(it, KiteMatrix.IDENTITY) }.drawOn(this, ctm)
        }
        val failures = CanvasScenes.failures(listOf(scene), pictures = File(folder, "scenes")) {
            val xps = XpsBuilder().page(scene.width, scene.height) { canvas { c -> clips.draw(c, KiteMatrix.IDENTITY) } }.build()
            XpsDocument.open(checked("nested-clips.oxps", xps)).pages.single()
        }
        assertEquals(emptyList(), failures)
    }

    /**
     * Each paint that XPS cannot blend becomes a picture, and drawing one draws again all that is under it.
     * A page of a hundred took a minute and a half, so from some point on the rest is one picture (#1412).
     */
    @Test
    fun a_page_of_very_many_blended_paints_ends_in_one_picture() {
        val scene = CanvasScene("blended", 300.0, 300.0, null) { ctm ->
            fun square(x: Double, w: Double) = XpsPaths.parse("M$x ${x}h${w}v${w}h-${w}z").path
            fillPath(square(0.0, 300.0), ctm, RgbColor(0.9, 0.9, 0.4), false)
            for (i in 0 until 80) {
                // Some stand in a clip, and a plain paint comes between two of them, so that they do not go into one picture anyway.
                if (i % 8 == 3) pushClip(square(20.0, 200.0 + i), ctm, evenOdd = false)
                fillPath(square(i.toDouble(), 220.0), ctm, RgbColor(0.97, 0.99, 0.98), false, 1.0, KiteBlendMode.Multiply)
                fillPath(square(i * 3.0, 30.0), ctm, RgbColor(i / 80.0, 0.5, 0.2), false)
                if (i % 8 == 5) popClip()
            }
        }
        var pictures = 0
        val failures = CanvasScenes.failures(listOf(scene), tolerance = 0.03, pictures = File(folder, "scenes")) {
            val xps = XpsBuilder(options = XpsDrawingOptions(pixelsPerPoint = 2.0)).page(300.0, 300.0) { canvas { c -> scene.draw(c, KiteMatrix.IDENTITY) } }.build()
            pictures = ZipReader(checked("blended.oxps", xps)).names.count { it.endsWith(".png") }
            XpsDocument.open(xps).pages.single()
        }
        assertEquals(emptyList(), failures)
        assertTrue(pictures in 5..30, "$pictures pictures")
    }

    /**
     * Random drawings of clips, groups, masks and paints inside each other. Everything stands on whole points and
     * the pixels are as fine as those of the comparison, so that a picture of an area hides no fault.
     */
    @Test
    fun random_drawings_come_back_the_same() {
        val scenes = (0 until 300).map { seed ->
            val drawing = Random(seed).let { random -> List(5) { scribble(random) } }
            CanvasScene("random-$seed", 60.0, 40.0, null) { ctm -> for (part in drawing) part(ctm) }
        }
        val findings = ArrayList<String>()
        val failures = CanvasScenes.failures(scenes, tolerance = 0.03, pictures = File(folder, "scenes")) { scene ->
            val xps = XpsBuilder(options = XpsDrawingOptions(pixelsPerPoint = 2.0)).page(scene.width, scene.height) { canvas { c -> scene.draw(c, KiteMatrix.IDENTITY) } }.build()
            if (XpsSchemas.isThere) XpsSchemas.findings(xps).mapTo(findings) { "${scene.name}: $it" }
            XpsDocument.open(xps).pages.single()
        }
        assertEquals(emptyList(), failures)
        assertEquals(emptyList(), findings)
    }

    /** It is made before it is drawn, because a canvas may draw a mask twice or not at all. */
    private fun scribble(random: Random, depth: Int = 0): KiteCanvas.(KiteMatrix) -> Unit {
        val x = random.nextInt(-5, 45).toDouble()
        val y = random.nextInt(-5, 30).toDouble()
        val w = random.nextInt(1, 50).toDouble()
        val h = random.nextInt(1, 40).toDouble()
        val shape = XpsPaths.parse(if (random.nextBoolean()) "M$x ${y}h${w}v${h}h${-w}z" else "M$x ${y}l$w ${h / 3}l${-w / 2} ${h}z").path
        val alpha = listOf(1.0, 0.7, 0.4).random(random)
        val mode = if (random.nextInt(3) == 0) listOf(KiteBlendMode.Multiply, KiteBlendMode.Screen, KiteBlendMode.Difference).random(random) else KiteBlendMode.Normal
        val color = RgbColor(random.nextDouble(), random.nextDouble(), random.nextDouble())
        val isolated = random.nextBoolean()
        val knockout = random.nextInt(4) == 0
        val page = KiteRectangle(0.0, 0.0, 60.0, 40.0)
        val bbox = if (random.nextInt(4) == 0) KiteRectangle(x, y, x + w, y + h) else page
        val kind = if (random.nextBoolean()) SoftMask.Kind.Alpha else SoftMask.Kind.Luminosity
        val what = if (depth > 5) 0 else random.nextInt(9)
        val inside = if (what < 3) emptyList() else List(random.nextInt(1, 4)) { scribble(random, depth + 1) }
        val mask = if (what == 8) scribble(random, maxOf(depth + 1, 4)) else null
        val again = random.nextInt(1, 3)
        return { ctm ->
            fun content() { for (draw in inside) draw(ctm) }
            when (what) {
                0, 1 -> fillPath(shape, ctm, color, false, alpha, mode)
                2 -> strokePath(shape, ctm, color, 3.0, alpha = alpha, blendMode = mode)
                3, 4, 5 -> repeat(again) { pushClip(shape, ctm, false); content(); popClip() }
                6, 7 -> { beginTransparencyGroup(bbox, ctm, isolated, knockout, alpha, mode); content(); endTransparencyGroup() }
                else -> applySoftMask(kind, page, ctm, render = { content() }) { target -> mask?.invoke(target, ctm) }
            }
        }
    }

    private fun compare(name: String, page: KitePage, tile: Double, text: Double = 0.99) {
        for (flavor in XpsFlavor.entries) {
            val xps = checked("$name.${flavor.extension}", XpsBuilder(flavor).metadata { title = name }.addPage(page).build())
            val again = XpsDocument.open(xps).pages.single()
            if (flavor == XpsFlavor.Microsoft) continue
            File(folder, "$name-before.txt").writeText(page.textContent()?.plainText.orEmpty()); File(folder, "$name-after.txt").writeText(again.textContent().plainText)
            val before = CanvasScenes.drawn(page, 2.0 * page.pointsPerUnit)
            val after = CanvasScenes.drawn(again)
            ImageIO.write(before, "png", File(folder, "$name-before.png")); ImageIO.write(after, "png", File(folder, "$name-after.png"))
            val diff = ImageDiff.compare(after, before)
            fun words(p: KitePage) = p.textContent()?.plainText.orEmpty().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val want = words(page)
            val left = words(again).groupingBy { it }.eachCount().toMutableMap()
            val kept = want.count { w -> (left[w] ?: 0).let { n -> if (n > 0) { left[w] = n - 1; true } else false } }
            val share = if (want.isEmpty()) 1.0 else kept.toDouble() / want.size
            println("xps export $name: ${xps.size} bytes, mean %.4f, worst tile %.4f, words %.4f of ${want.size}".format(diff.meanAbsError, diff.largestTileError, share))
            results += "$name: worst tile %.4f of %.4f, words %.4f of %.4f".format(diff.largestTileError, tile, share, text).takeIf { diff.largestTileError > tile || share < text } ?: continue
        }
    }

    private val results = ArrayList<String>()

    @Test
    fun pages_of_the_pdf_corpus_come_back_the_same() {
        val root = CorpusSelection.repoCorpus("pdf")
        assumeTrue("The PDF corpus is not there", root != null && root.isDirectory)
        for ((file, index) in PAGES) {
            val pdf = PdfDocument.open(File(root, "$file.pdf").readBytes())
            compare("$file-$index", pdf.pages[index], TILES[file] ?: 0.03, WORDS[file] ?: 0.99)
        }
        assertEquals(emptyList(), results)
    }

    @Test
    fun a_comic_page_and_a_drawing_come_back_the_same() {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { it.putNextEntry(ZipEntry("1.jpg")); it.write(XpsSample.picture("jpg", 300, 400)); it.closeEntry() }
        val comic = CbzDocument.open(zip.toByteArray())
        compare("comic", comic.pages.single(), 0.02)
        // The scan goes over with its bytes, not decoded and packed again.
        val xps = XpsBuilder().addPage(comic.pages.single()).build()
        assertTrue(xps.size < XpsSample.picture("jpg", 300, 400).size + 4000)
        val svg = SvgDocument.open(
            """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="120" viewBox="0 0 200 120"><defs>
            <linearGradient id="a"><stop offset="0" stop-color="#c00"/><stop offset="1" stop-color="#00c"/></linearGradient>
            <filter id="b"><feGaussianBlur stdDeviation="3"/></filter></defs>
            <rect x="10" y="10" width="80" height="50" rx="12" fill="url(#a)" stroke="#080" stroke-width="3" stroke-dasharray="8 4"/>
            <circle cx="150" cy="40" r="25" fill="#fa0" filter="url(#b)"/><g opacity=".5"><circle cx="50" cy="85" r="20"/><circle cx="70" cy="85" r="20" fill="#0a0"/></g>
            <text x="110" y="100" font-size="16" font-family="serif">Drawing</text></svg>""".encodeToByteArray(),
        )
        compare("drawing", svg.pages.single(), 0.03)
        assertEquals(emptyList(), results)
    }

    private companion object {
        val SCENES = mapOf(
            // Both are pictures of their area, whose edge falls on other pixels than that of the scene.
            "radial-cone" to 0.025, "mesh-shadings" to 0.025,
        )
        val TILES = emptyMap<String, Double>()

        /**
         * The share of the words that the text of the saved page has as well. The reader makes each `Glyphs`
         * element a piece of text of its own, so a word in two colours or two fonts, as `(` and a blue
         * `2020` after it, comes back as two.
         */
        val WORDS = mapOf(
            "public-joss-10076" to 0.94, "public-joss-10314" to 0.97, "public-joss-ogre-relativity" to 0.97, "public-joss-10812" to 0.84,
            // The producer sets the letters and their dots out of order, on two lines each.
            "public-wikimedia-editing-arabic-wikipedia" to 0.8,
            // Each character down the page is an element of its own.
            "kusamakura-embedded-vertical" to 0.44, "public-pdfa-vertical-text" to 0.33,
            // Two words that touch in the page, "Widget" and "A".
            "public-verapdf-ua1-form" to 0.84,
            // The text under the scan is invisible, and a canvas never gets it.
            "public-pdfa-actualtext-ocr" to 0.2,
        )
        val PAGES = listOf(
            "public-joss-10076" to 0, "public-joss-10314" to 1, "public-joss-ogre-relativity" to 2, "public-wikimedia-editing-arabic-wikipedia" to 1,
            "kusamakura-embedded-vertical" to 0, "public-pdfa-colorburn" to 0, "public-verapdf-device-cmyk" to 0, "public-pdfa-vertical-text" to 0,
            "public-verapdf-ua1-form" to 0, "kitepdf-jbig2-arithmetic-halftone" to 0, "public-pdfa-actualtext-ocr" to 0, "public-joss-10812" to 3,
        )
    }
}
