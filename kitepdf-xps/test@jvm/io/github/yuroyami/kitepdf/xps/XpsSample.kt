package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteGradientSpread
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.orOracle
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** A document that uses everything that [XpsBuilder] can write. */
internal object XpsSample {
    private val red = RgbColor(0.85, 0.1, 0.1)
    private val blue = RgbColor(0.1, 0.25, 0.8)
    private val green = RgbColor(0.1, 0.6, 0.25)

    fun fontFile(vararg names: String): ByteArray = Oracles.font(*names).orOracle("The font ${names.joinToString(" or ")}").readBytes()

    fun picture(format: String, width: Int = 60, height: Int = 40): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.paint = GradientPaint(0f, 0f, Color(20, 60, 160), width.toFloat(), height.toFloat(), Color(250, 220, 120)); g.fillRect(0, 0, width, height)
        g.paint = Color.RED; g.fillRect(0, 0, width / 4, height / 4); g.dispose()
        return ByteArrayOutputStream().also { check(ImageIO.write(image, format, it)) }.toByteArray()
    }

    const val TICKET: String = """<?xml version="1.0" encoding="UTF-8"?><psf:PrintTicket xmlns:psf="http://schemas.microsoft.com/windows/2003/08/printing/printschemaframework" version="1"/>"""

    /** A turn to the right by [degrees] around ([x], [y]). */
    private fun turned(degrees: Double, x: Double, y: Double): KiteMatrix {
        val a = Math.toRadians(degrees)
        val (s, c) = Math.sin(a) to Math.cos(a)
        return KiteMatrix(c, s, -s, c, x - c * x + s * y, y - s * x - c * y)
    }

    private fun oval(x: Double, y: Double, rx: Double, ry: Double): KitePath =
        XpsPaths.parse("M${x - rx} ${y}A$rx $ry 0 0 1 ${x + rx} ${y}A$rx $ry 0 0 1 ${x - rx} ${y}z").path

    fun build(flavor: XpsFlavor): ByteArray {
        val latin = fontFile("DejaVuSans.ttf", "DroidSansFallbackFull.ttf")
        val serif = fontFile("LiberationSerif-Regular.ttf", "DejaVuSerif.ttf", "DroidSansFallbackFull.ttf")
        val inter = fontFile("Inter-Regular.otf", "NotoSans-Regular.otf")
        val han = fontFile("NotoSansCJK-Regular.ttc")
        return XpsBuilder(flavor)
            .metadata {
                title = "Everything & more"; authors += listOf("Ada", "Lovelace, B."); keywords += "xps"; subject = "A <sample>"; language = "en-GB"
                created = 1_700_000_000; modified = 1_700_000_060; description = "é 漢字"; category = "Test"; revision = "2"
            }
            .thumbnail(picture("png", 32, 32))
            .printTicket(TICKET.encodeToByteArray())
            .page(595.0, 842.0) {
                contentBox = KiteRectangle(36.0, 36.0, 559.0, 806.0)
                bleedBox = KiteRectangle(-9.0, -9.0, 604.0, 851.0)
                name = "Front"
                printTicket = TICKET.encodeToByteArray()
                val font = font(latin)
                block(XpsBlock.Header) { text("Header", 36.0, 24.0, font, 9.0) }
                block(XpsBlock.Section) {
                    block(XpsBlock.Paragraph) {
                        val end = text("AVAST To {braces} & <tags>", 36.0, 70.0, font(serif), 24.0, name = "Title")
                        path("M36 76L${36 + end} 76", stroke = XpsStroke(red, 1.0))
                    }
                    text("{leading brace, ﬁne: é ü ß 😀", 36.0, 100.0, font, 12.0, style = XpsStyleSimulation.Bold)
                    text("Italic by simulation", 300.0, 100.0, font, 12.0, style = XpsStyleSimulation.Italic)
                    text("שלום (world) 123 עולם", 36.0, 125.0, font, 14.0)
                    text("Kerned To Ty AV in CFF", 300.0, 125.0, font(inter), 14.0, XpsBrush.Solid(blue))
                    block(XpsBlock.List) { for (i in 0..1) block(XpsBlock.ListItem) { text("Item $i", 50.0, 150.0 + 16 * i, font, 11.0) } }
                    block(XpsBlock.Table) {
                        for (r in 0..1) block(XpsBlock.TableRow) { for (c in 0..1) block(XpsBlock.TableCell) { text("r$r c$c", 300.0 + 60 * c, 150.0 + 16 * r, font, 11.0) } }
                    }
                    block(XpsBlock.Figure) { image(picture("png"), 36.0, 190.0, 120.0, 80.0, description = "A gradient", name = "Picture", longDescription = "From blue to yellow, with a red corner.") }
                }
                image(picture("jpg"), 170.0, 190.0, 120.0, 80.0)
                image(picture("tif"), 304.0, 190.0, 120.0, 80.0)
                path("F1 M440 190h80v80h-80zM460 210h40v40h-40z", fill = XpsBrush.Solid(green, 0.5), stroke = XpsStroke(XpsBrush.Solid(blue), 3.0, dashes = listOf(6.0, 3.0, 2.0), dashCap = XpsLineCap.Round))
                rectangle(36.0, 290.0, 100.0, 60.0, XpsBrush.LinearGradient(36.0, 290.0, 66.0, 290.0, listOf(XpsGradientStop(0.0, red), XpsGradientStop(1.0, blue, 0.4)), KiteGradientSpread.Reflect))
                rectangle(150.0, 290.0, 100.0, 60.0, XpsBrush.RadialGradient(200.0, 320.0, 50.0, 30.0, listOf(XpsGradientStop(0.0, RgbColor.WHITE), XpsGradientStop(1.0, green)), focusX = 180.0, focusY = 310.0))
                rectangle(264.0, 290.0, 100.0, 60.0, XpsBrush.Image(XpsImage.of(picture("png")), KiteRectangle(264.0, 290.0, 294.0, 310.0), tile = XpsTileMode.FlipXY))
                rectangle(378.0, 290.0, 100.0, 60.0, XpsBrush.Visual(KiteRectangle(0.0, 0.0, 20.0, 20.0), KiteRectangle(378.0, 290.0, 398.0, 310.0), XpsTileMode.Tile, transform = turned(15.0, 428.0, 320.0)) {
                    path("M0 0L20 20M20 0L0 20", stroke = XpsStroke(red, 1.5))
                    text("x", 7.0, 13.0, font, 10.0)
                })
                val shared = shared(XpsBrush.LinearGradient(36.0, 370.0, 236.0, 370.0, listOf(XpsGradientStop(0.0, blue), XpsGradientStop(1.0, red))))
                rectangle(36.0, 370.0, 90.0, 40.0, shared); rectangle(146.0, 370.0, 90.0, 40.0, shared)
                group(opacity = 0.5, clip = oval(300.0, 400.0, 45.0, 30.0)) {
                    rectangle(250.0, 370.0, 60.0, 60.0, XpsBrush.Solid(red)); rectangle(290.0, 370.0, 60.0, 60.0, XpsBrush.Solid(blue))
                }
                group(mask = XpsBrush.LinearGradient(370.0, 0.0, 470.0, 0.0, listOf(XpsGradientStop(0.0, RgbColor.BLACK), XpsGradientStop(1.0, RgbColor.BLACK, 0.0)))) {
                    rectangle(370.0, 370.0, 100.0, 60.0, XpsBrush.Solid(green))
                }
                group(transform = turned(90.0, 520.0, 380.0)) {
                    val cjk = font(han)
                    glyphs("日本語".map { XpsGlyph(cjk.glyphOf(it.code), "$it", 1000.0) }, 520.0, 380.0, cjk, 20.0, sideways = true)
                }
                link("https://example.org/a b?q=é&x=1") { text("A link", 36.0, 450.0, font, 12.0, XpsBrush.Solid(blue)) }
                link(XpsLink.Page(1)) { text("To page two", 100.0, 450.0, font, 12.0, XpsBrush.Solid(blue)) }
                link(XpsLink.Name("Second")) { text("To a place there", 200.0, 450.0, font, 12.0, XpsBrush.Solid(blue)) }
                path("M36 480L80 520L124 480", stroke = XpsStroke(red, 10.0, cap = XpsLineCap.Round, join = XpsLineJoin.Round))
                path("M150 520L170 480L190 520", stroke = XpsStroke(red, 8.0, cap = XpsLineCap.Square, join = XpsLineJoin.Bevel))
                path("M220 520L240 480L260 520", stroke = XpsStroke(red, 8.0, cap = XpsLineCap.Triangle, miterLimit = 1.0))
                canvas(KiteRectangle(300.0, 470.0, 400.0, 530.0)) { c ->
                    c.fillPath(oval(350.0, 500.0, 40.0, 25.0), KiteMatrix.IDENTITY, green, false)
                }
            }
            .page(400.0, 300.0) {
                language = "fr"
                val font = font(latin)
                text("Deuxième page", 40.0, 60.0, font, 20.0)
                path("M40 200h100v50h-100z", fill = XpsBrush.Solid(red), name = "Second")
                link(XpsLink.Name("Title")) { text("Back", 40.0, 280.0, font, 12.0) }
            }
            .newDocument(TICKET.encodeToByteArray())
            .page(200.0, 200.0) { text("Another document", 10.0, 100.0, font(latin), 12.0) }
            .outline(
                listOf(
                    XpsOutlineItem("Front <page>", XpsLink.Page(0), listOf(XpsOutlineItem("Title", XpsLink.Name("Title")), XpsOutlineItem("Picture", XpsLink.Name("Picture")))),
                    XpsOutlineItem("Part without a target", null, listOf(XpsOutlineItem("Second", XpsLink.Name("Second")))),
                    XpsOutlineItem("Last", XpsLink.Page(2)),
                ),
            )
            .build()
    }
}
