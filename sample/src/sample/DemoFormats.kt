package sample

import io.github.yuroyami.kitepdf.cbz.CbzBuilder
import io.github.yuroyami.kitepdf.cbz.CbzPageType
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.toPng
import io.github.yuroyami.kitepdf.document.KiteDoc
import io.github.yuroyami.kitepdf.svg.SvgBuilder
import io.github.yuroyami.kitepdf.svg.SvgDocument
import io.github.yuroyami.kitepdf.svg.SvgPaint
import io.github.yuroyami.kitepdf.svg.SvgScope
import io.github.yuroyami.kitepdf.svg.SvgStroke
import io.github.yuroyami.kitepdf.svg.SvgTextAnchor
import io.github.yuroyami.kitepdf.xps.XpsBuilder

/**
 * One small document for each of the other formats, made with the writer of the format. No file is
 * shipped with the sample.
 */
object DemoFormats {

    /** A kite in the wind: an SVG that moves. */
    val svg: ByteArray by lazy {
        picture("A kite in the wind", "A red kite sways on its line over two green hills.") {
            sky(top = RgbColor(0.36, 0.63, 0.93), bottom = RgbColor(0.93, 0.97, 1.0))
            // What the builder has no call for goes in as markup, such as an animation.
            group {
                cloud(60.0, 60.0)
                raw("""<animateTransform attributeName="transform" type="translate" values="0 0; 40 0; 0 0" dur="14s" repeatCount="indefinite"/>""")
            }
            hills()
            group {
                kite(260.0, 110.0)
                raw("""<animateTransform attributeName="transform" type="rotate" values="-7 90 300; 6 90 300; -7 90 300" keyTimes="0; 0.5; 1" calcMode="spline" keySplines="0.4 0 0.6 1; 0.4 0 0.6 1" dur="5s" repeatCount="indefinite"/>""")
            }
        }
    }

    /** A comic of three pages. KitePDF draws the pages itself: each one is an SVG that becomes a PNG. */
    val comic: ByteArray by lazy {
        CbzBuilder()
            .metadata { title = "The Kite"; series = "KitePDF sample"; number = "1"; language = "en" }
            .page(panel("The Kite", RgbColor(0.36, 0.63, 0.93)) { kite(200.0, 130.0) }, type = CbzPageType.FrontCover, bookmark = "Cover")
            .page(panel("The wind comes up.", RgbColor(0.55, 0.62, 0.72)) { cloud(70.0, 70.0); cloud(230.0, 110.0); kite(150.0, 150.0) }, bookmark = "The wind")
            .page(panel("And off it goes!", RgbColor(0.98, 0.71, 0.42)) { kite(330.0, 60.0) }, bookmark = "The end")
            .build()
    }

    /** The PDF page with many fonts, saved as OpenXPS. */
    val xps: ByteArray by lazy { XpsBuilder().addDocument(KiteDoc.open(DemoPdf.multipleFonts)).build() }

    private fun panel(caption: String, sky: RgbColor, content: SvgScope.() -> Unit): ByteArray {
        val drawing = picture(caption, caption) {
            sky(top = sky, bottom = RgbColor.WHITE)
            hills()
            content()
            rect(20.0, 262.0, 360.0, 28.0, fill = SvgPaint.of(RgbColor.WHITE), stroke = SvgStroke(RgbColor.BLACK, width = 1.5))
            text(caption, x = 200.0, y = 282.0, fontSize = 17.0, fontFamily = "sans-serif", bold = true, anchor = SvgTextAnchor.Middle)
        }
        return SvgDocument.open(drawing).pages.single().toPng(scale = 2.0)
    }

    private fun picture(title: String, description: String, content: SvgScope.() -> Unit): ByteArray =
        SvgBuilder(width = 400.0, height = 300.0).title(title).description(description).draw(content).build()

    private fun SvgScope.sky(top: RgbColor, bottom: RgbColor) {
        val air = linearGradient(0.0, 0.0, 0.0, 300.0) { stop(0.0, top); stop(1.0, bottom) }
        rect(0.0, 0.0, 400.0, 300.0, fill = air)
    }

    private fun SvgScope.hills() {
        path("M0 250Q110 190 230 245T400 225V300H0Z", fill = SvgPaint.of(RgbColor(0.45, 0.71, 0.36)))
        path("M0 280Q140 225 270 275T400 262V300H0Z", fill = SvgPaint.of(RgbColor(0.31, 0.58, 0.29)))
    }

    private fun SvgScope.cloud(x: Double, y: Double) {
        val white = SvgPaint.of(RgbColor.WHITE)
        group(opacity = 0.9) {
            circle(x, y, 18.0, fill = white)
            circle(x + 24.0, y - 8.0, 24.0, fill = white)
            circle(x + 52.0, y, 17.0, fill = white)
            rect(x, y, 52.0, 17.0, fill = white)
        }
    }

    /** A kite with its middle at ([x], [y]), and the line down to a hand at the left. */
    private fun SvgScope.kite(x: Double, y: Double) {
        val spar = SvgStroke(RgbColor(0.35, 0.08, 0.08), width = 1.5)
        line(x, y, 90.0, 300.0, stroke = SvgStroke(RgbColor(0.25, 0.25, 0.25), width = 1.0))
        path("M$x ${y + 48}q-14 16 2 30t-6 32", fill = SvgPaint.None, stroke = SvgStroke(RgbColor(0.85, 0.16, 0.16), width = 3.0))
        polygon(x, y - 42, x + 30, y, x, y + 48, x - 30, y, fill = SvgPaint.of(RgbColor(0.88, 0.2, 0.18)), stroke = spar)
        polygon(x, y - 42, x + 30, y, x, y, fill = SvgPaint.of(RgbColor(0.97, 0.76, 0.2)))
        polygon(x, y + 48, x - 30, y, x, y, fill = SvgPaint.of(RgbColor(0.97, 0.76, 0.2)))
        line(x, y - 42, x, y + 48, stroke = spar)
        line(x - 30, y, x + 30, y, stroke = spar)
    }
}
