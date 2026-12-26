package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.render.KiteBitmapCache
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The tiles of a zoomed page convert each image once, and only the images they show (#1049, #1300). */
class TileImageTest {

    /** A page of 300 by 400 points with twelve photos of 100 by 100 points, three in a row, each a JPEG of its own. */
    private fun photos(): PdfDocument {
        val out = ByteArrayOutputStream()
        val offsets = ArrayList<Int>()
        fun add(dict: String, data: ByteArray? = null) {
            offsets += out.size()
            out.write("${offsets.size} 0 obj\n".encodeToByteArray())
            if (data == null) out.write("<< $dict >>".encodeToByteArray()) else {
                out.write("<< $dict /Length ${data.size} >>\nstream\n".encodeToByteArray()); out.write(data); out.write("\nendstream".encodeToByteArray())
            }
            out.write("\nendobj\n".encodeToByteArray())
        }
        add("/Type /Catalog /Pages 2 0 R")
        add("/Type /Pages /Kids [3 0 R] /Count 1")
        add("/Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] /Contents 4 0 R /Resources << /XObject << ${(0 until 12).joinToString(" ") { "/P$it ${5 + it} 0 R" }} >> >>")
        add("", (0 until 12).joinToString(" ") { "q 100 0 0 100 ${it % 3 * 100} ${300 - it / 3 * 100} cm /P$it Do Q" }.encodeToByteArray())
        for (i in 0 until 12) {
            val photo = BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB)
            for (x in 0 until 64) for (y in 0 until 64) photo.setRGB(x, y, (i * 20 + 10) * 0x010101)
            val jpeg = ByteArrayOutputStream().also { check(ImageIO.write(photo, "jpg", it)) }.toByteArray()
            add("/Type /XObject /Subtype /Image /Width 64 /Height 64 /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode", jpeg)
        }
        val xref = out.size()
        out.write("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n".encodeToByteArray())
        for (o in offsets) out.write("${o.toString().padStart(10, '0')} 00000 n \n".encodeToByteArray())
        out.write("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n".encodeToByteArray())
        return PdfDocument.open(out.toByteArray())
    }

    @Test
    fun a_photo_over_several_tiles_converts_once_and_one_out_of_view_never() = runBlocking {
        val density = Density(1f)
        val rasterizer = KitePageRasterizer(density, LayoutDirection.Ltr, TextMeasurer(testFontFamilyResolver(), density, LayoutDirection.Ltr))
        val page = photos().pages[0]
        val full = IntSize(3000, 4000)
        val canvases = ArrayList<ComposeCanvas>()
        suspend fun tile(region: IntRect, images: KiteBitmapCache<ImageBitmap>?) = rasterizer.rasterizeCachedOrNull(
            null, page, full.width, full.height, Color.White, 1f, null, 0, canvasDecorator = { it.also { canvas -> canvases += canvas as ComposeCanvas } }, region = region, images = images,
        )!!.bitmap

        // The first tile meets the first photo and three beside it: 1,024 pixels, where a photo takes 1,000.
        tile(IntRect(0, 0, 1024, 1024), null)
        assertEquals(4, canvases.single().convertedImages)

        // A view of 200 by 150 points shows nine photos, and each converts once for all its tiles.
        val tiles = tilesOver(Rect(50f, 50f, 250f, 200f), 10f, 10f, full)
        assertEquals(6, tiles.size)
        canvases.clear()
        val shared = KiteBitmapCache<ImageBitmap>()
        val drawn = tiles.map { it to tile(it, shared) }
        assertEquals(9, canvases.sumOf { it.convertedImages }, "nine photos in view")
        // The pixels are those of a tile that shares nothing.
        for ((region, bitmap) in drawn) {
            val shares = bitmap.toPixelMap()
            val alone = tile(region, null).toPixelMap()
            for (x in 0 until shares.width step 97) for (y in 0 until shares.height step 97) assertEquals(alone[x, y], shares[x, y], "$region at $x, $y")
        }
    }

    @Test
    fun the_viewer_decodes_a_large_image_once_for_all_tiles_of_a_view() = forBothEffectOrders { queued ->
        // Flate and masked images decode in the document. A budget of one byte makes this one too large for its cache.
        val document = checker()
        document.imageCacheBudgetBytes = 1
        val state = KiteDocViewState(document)
        val canvases = CopyOnWriteArrayList<ComposeCanvas>()
        // The image each draw got, by the canvas: a decode makes one of its own.
        val images = CopyOnWriteArrayList<Pair<ComposeCanvas, KiteImageData>>()
        val decorator: KiteCanvasDecorator = { inner ->
            canvases += inner as ComposeCanvas
            object : KiteCanvas by inner {
                override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double) {
                    images += inner to image
                    inner.drawImage(image, ctm, alpha)
                }
            }
        }
        val (scene, driver) = drivenScene(300, 300, queued) {
            KiteDocView(
                state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.SinglePage(0),
                renderSpec = KiteRenderSpec.Rasterized(maxBitmapLongSide = 128, canvasDecorator = decorator),
            )
        }
        scene.use {
            driver.pumpUntil { pixels -> (100 until 200).any { pixels[it, 150].red < 0.9f } }
            // Zoom 6 rasters in the bucket of 6.7, 2,018 pixels a side, so the middle of the page lies where four tiles meet.
            onTestUiThread { state.setZoom(6f) }
            // On a slow machine the page before the zoom gets a tile too, of 300 pixels a side and with a decode of its own.
            fun tiles() = canvases.filter { canvas -> canvas.clipDeviceBounds()!!.let { it.right - it.left > 300 || it.top - it.bottom > 300 } }
            // A row of the checker is one black and one white pixel, which only a tile shows. A tile further out can still be on its way to its image.
            driver.pumpUntil { pixels -> tiles().let { all -> all.size >= 4 && all.all { tile -> images.any { it.first === tile } } } && (100 until 200).let { row -> row.any { pixels[it, 150].red < 0.2f } && row.any { pixels[it, 150].red > 0.8f } } }
            val ofTiles = tiles().map { tile -> images.first { it.first === tile }.second }
            assertTrue(ofTiles.all { it === ofTiles.first() }, "each of ${ofTiles.size} tiles decoded the image again")
            assertEquals(1, tiles().sumOf { it.convertedImages })
        }
    }

    /** A page of 100 by 100 points with one checker of 64 by 64 pixels over all of it. */
    private fun checker(): PdfDocument {
        val hex = (0 until 64).joinToString("") { row -> if (row % 2 == 0) "AA".repeat(8) else "55".repeat(8) } + ">"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Contents 4 0 R /Resources << /XObject << /Im1 5 0 R >> >> >>",
            "<< /Length 28 >>\nstream\n100 0 0 100 0 0 cm /Im1 Do  \nendstream",
            "<< /Type /XObject /Subtype /Image /Width 64 /Height 64 /ColorSpace /DeviceGray /BitsPerComponent 1 /Filter /ASCIIHexDecode /Length ${hex.length} >>\nstream\n$hex\nendstream",
        )
        val sb = StringBuilder("%PDF-1.7\n")
        val offsets = objects.mapIndexed { i, body -> sb.length.also { sb.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = sb.length
        sb.append("xref\n0 6\n0000000000 65535 f \n")
        for (o in offsets) sb.append("${o.toString().padStart(10, '0')} 00000 n \n")
        sb.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return PdfDocument.open(sb.toString().encodeToByteArray())
    }
}
