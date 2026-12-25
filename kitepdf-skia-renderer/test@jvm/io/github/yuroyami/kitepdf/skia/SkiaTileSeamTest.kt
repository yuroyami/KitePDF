package io.github.yuroyami.kitepdf.skia

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.xps.XpsDocument
import org.jetbrains.skia.Surface
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

/** The tiles of an XPS brush are one paint, though Skia smooths the edges of each clip and image (#1365). */
class SkiaTileSeamTest {

    private fun document(brush: String): XpsDocument {
        val ns = "http://schemas.microsoft.com/xps/2005/06"
        val tile = BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB).apply { for (y in 0..7) for (x in 0..7) setRGB(x, y, 0x800000) }
        val parts = listOf(
            "_rels/.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="R1" Type="$ns/fixedrepresentation" Target="/s.fdseq"/></Relationships>""".encodeToByteArray(),
            "s.fdseq" to """<FixedDocumentSequence xmlns="$ns"><DocumentReference Source="/d.fdoc"/></FixedDocumentSequence>""".encodeToByteArray(),
            "d.fdoc" to """<FixedDocument xmlns="$ns"><PageContent Source="/p.fpage"/></FixedDocument>""".encodeToByteArray(),
            "p.fpage" to """<FixedPage xmlns="$ns" Width="220" Height="220"><Path Data="M10,10 L210,10 210,210 10,210 Z"><Path.Fill>$brush</Path.Fill></Path></FixedPage>""".encodeToByteArray(),
            "t.png" to ByteArrayOutputStream().also { ImageIO.write(tile, "png", it) }.toByteArray(),
        )
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip -> for ((name, data) in parts) { zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry() } }
        return XpsDocument.open(bytes.toByteArray())
    }

    @Test
    fun a_flat_pattern_is_flat() {
        val units = """ViewboxUnits="Absolute" ViewportUnits="Absolute" TileMode="Tile" Viewbox="0,0,8,8" Viewport="10,10,20.5,20.5""""
        val brushes = listOf(
            "image" to """<ImageBrush ImageSource="/t.png" $units/>""",
            "visual" to """<VisualBrush $units><VisualBrush.Visual><Path Data="M0,0 L8,0 8,8 0,8 Z" Fill="#FF800000"/></VisualBrush.Visual></VisualBrush>""",
        )
        for ((name, brush) in brushes) for (scale in listOf(1.0, 1.25, 1.5)) {
            val side = (220 * scale).toInt()
            val surface = Surface.makeRasterN32Premul(side, side)
            surface.canvas.clear(-1)
            document(brush).pages.single().renderTo(SkiaCanvas(surface.canvas), KiteMatrix.scaling(scale * 96 / 72, scale * 96 / 72))
            val pixels = surface.makeImageSnapshot().peekPixels() ?: error("no pixels")
            val inside = (12 * scale).toInt()..(208 * scale).toInt()
            for (y in inside) for (x in inside) {
                assertEquals("800000", (pixels.getColor(x, y) and 0xFFFFFF).toString(16), "$name at $scale: ($x, $y)")
            }
        }
    }
}
