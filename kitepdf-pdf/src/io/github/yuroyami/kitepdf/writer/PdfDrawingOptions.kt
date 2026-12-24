package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.font.FontSpec

/**
 * How a page or a drawing goes into a PDF, for [PdfBuilder.drawingOptions] and
 * [PdfEditor.drawingOptions]. The defaults keep text as text and images as they are.
 */
public class PdfDrawingOptions(
    /** True to write the shapes of the letters in place of text. The page looks the same, and nobody can search or copy it. */
    public val textAsOutlines: Boolean = false,
    /**
     * How many pixels each point of the page gets where something has to become pixels, such as the
     * blur of an SVG filter. PDF can say nearly everything else, so few pages have such a part.
     */
    public val pixelsPerPoint: Double = 3.0,
    /**
     * The JPEG quality from 1 to 100 of the parts that became pixels, or null to store them without
     * loss. The JPEG images of a page are never encoded again.
     */
    public val jpegQuality: Int? = null,
    /**
     * The outline of a text in a font of the host, in 1000 units to the em with y up, for a page that
     * names a font and does not carry it. Null, or a result of null, takes the bundled faces of the
     * standard 14 fonts.
     */
    public val hostOutlines: ((text: String, spec: FontSpec) -> KitePath?)? = null,
    /** Gets one message for each thing that the PDF cannot show as the page does, such as a letter that no font has. */
    public val onWarning: ((String) -> Unit)? = null,
) {
    init {
        require(pixelsPerPoint > 0.0 && pixelsPerPoint <= 100.0) { "pixelsPerPoint must be above 0 and at most 100, got $pixelsPerPoint" }
        require(jpegQuality == null || jpegQuality in 1..100) { "jpegQuality must be from 1 to 100, got $jpegQuality" }
    }
}
