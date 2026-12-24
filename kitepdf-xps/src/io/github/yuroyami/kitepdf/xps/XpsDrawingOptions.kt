package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.font.FontSpec

/**
 * How a drawing becomes the markup of a page, for [XpsBuilder] and for the pages that [XpsEditor] adds.
 *
 * @property pixelsPerPoint how many pixels each point of the page gets where XPS cannot say what a
 *   drawing does, such as a blend mode or a mesh, and the area becomes a picture. 3 is 216 to the inch.
 * @property jpegQuality null keeps every pixel without loss, as PNG. From 1 to 100, the areas that
 *   became pixels and the images of a drawing that are no JPEG yet become JPEG files of that quality,
 *   but for those with transparency, which a JPEG cannot hold. A JPEG keeps its bytes either way.
 * @property hostOutlines the outlines of text whose document embeds no font for it, as
 *   `KiteCanvas.hostGlyphOutline` gives them. Without it such text takes the bundled faces of the
 *   standard 14 fonts, and a character that they lack draws nothing.
 */
public class XpsDrawingOptions(
    public val pixelsPerPoint: Double = 3.0,
    public val jpegQuality: Int? = null,
    public val hostOutlines: ((text: String, spec: FontSpec) -> KitePath?)? = null,
) {
    init {
        require(pixelsPerPoint in 0.5..20.0) { "pixelsPerPoint is $pixelsPerPoint, and it has to be from 0.5 to 20" }
        require(jpegQuality == null || jpegQuality in 1..100) { "jpegQuality is $jpegQuality, and it has to be from 1 to 100" }
    }
}
