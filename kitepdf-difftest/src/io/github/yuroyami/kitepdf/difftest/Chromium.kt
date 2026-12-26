package io.github.yuroyami.kitepdf.difftest

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Chromium, for what a browser draws. `KITEPDF_CHROMIUM` names the program, and without it the first of
 * Google Chrome and Chromium on the `PATH` serves. A start takes about a second, so [sheet] draws many
 * pictures in one.
 */
public object Chromium {

    private val binary: File? by lazy {
        System.getenv("KITEPDF_CHROMIUM")?.let(::File)?.takeIf { it.canExecute() }
            ?: listOf("google-chrome", "google-chrome-stable", "chromium", "chromium-browser").firstNotNullOfOrNull(Oracles::program)
            ?: File("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome").takeIf { it.canExecute() }
    }

    /** Skips the test when no Chromium is here, or fails it on CI. */
    public fun require(): File = binary.orOracle("Chromium or Google Chrome (KITEPDF_CHROMIUM)")

    /** One picture of a [sheet]: what the body of an HTML page has for it, and its size in CSS pixels. */
    public class Cell(public val html: String, public val width: Int, public val height: Int)

    /** The image [file] in the size of [width] by [height]. */
    public fun image(file: File, width: Int, height: Int): Cell =
        Cell("<img src=\"${file.absoluteFile.toURI()}\" style=\"width:${width}px;height:${height}px;display:block\">", width, height)

    /**
     * The picture of each of [cells] on white, one device pixel for each CSS pixel. [script] runs when all of them
     * are there, and [page] is the HTML file that this writes.
     */
    public fun sheet(cells: List<Cell>, page: File, script: String = ""): List<BufferedImage> {
        var x = 0
        var y = 0
        var row = 0
        val sheetWidth = maxOf(MIN_WIDTH, cells.maxOf { it.width })
        val places = cells.map { cell ->
            if (x + cell.width > sheetWidth) { x = 0; y += row; row = 0 }
            (x to y).also { x += cell.width; row = maxOf(row, cell.height) }
        }
        val height = y + row
        check(height <= MAX_HEIGHT) { "a sheet of $height pixels is higher than Chromium draws" }
        page.absoluteFile.parentFile.mkdirs()
        page.writeText(
            "<!DOCTYPE html><meta charset=\"utf-8\"><style>body{margin:0;background:#fff}div{position:absolute;overflow:hidden}</style>\n" +
                cells.indices.joinToString("\n") { i -> cells[i].run { "<div style=\"left:${places[i].first}px;top:${places[i].second}px;width:${width}px;height:${this.height}px\">$html</div>" } } +
                "\n<script>$script</script>\n",
        )
        val drawn = screenshot(page, sheetWidth, height)
        return cells.indices.map { i -> drawn.getSubimage(places[i].first, places[i].second, cells[i].width, cells[i].height) }
    }

    /** The top left [width] by [height] pixels of [page], which scripts and timers had [millis] of the page's own time to build. */
    @Synchronized
    public fun screenshot(page: File, width: Int, height: Int, millis: Int? = null): BufferedImage {
        val program = require()
        val picture = File(page.absoluteFile.parentFile, page.name + ".chromium.png").apply { delete() }
        // The profile stays in the build folder. It holds symbolic links, so nothing here deletes it.
        val profile = File("build/chromium-profile").absoluteFile.apply { mkdirs() }
        val command = listOfNotNull(
            // The runner of a container has no user namespaces, and the pages are the tests' own.
            program.path, "--headless", "--no-sandbox", "--disable-gpu", "--no-first-run", "--disable-extensions", "--disable-background-networking",
            "--disable-component-update", "--disable-dev-shm-usage", "--user-data-dir=${profile.path}", "--hide-scrollbars", "--force-device-scale-factor=1",
            "--force-color-profile=srgb", "--disable-lcd-text", "--font-render-hinting=none", "--default-background-color=ffffffff",
            // The window has a frame in some versions, so it is higher than what is read of it.
            "--window-size=$width,${height + WINDOW_FRAME}", millis?.let { "--virtual-time-budget=$it" }, "--screenshot=${picture.path}", page.absoluteFile.toURI().toString(),
        )
        val run = Oracles.run(*command.toTypedArray(), timeoutSeconds = 120)
        check(picture.isFile) { "Chromium drew nothing (exit ${run.exitCode}): ${run.errors.takeLast(2000)}" }
        val image = ImageIO.read(picture)
        check(image.width >= width && image.height >= height) { "Chromium drew ${image.width} by ${image.height} pixels, not $width by $height" }
        return image.getSubimage(0, 0, width, height)
    }

    private const val MIN_WIDTH = 4000
    private const val MAX_HEIGHT = 12_000
    private const val WINDOW_FRAME = 200
}
