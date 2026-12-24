package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.writer.FlattenMode
import kotlin.test.Test

/**
 * `/CA` of an annotation applies to the shapes a reader draws itself, and "shall not be used if the
 * annotation has an appearance stream" (ISO 32000-1, 12.5.6.2, Table 170; #1063).
 */
class AnnotationOpacityTest {

    private val gray = "0.9 g 0 0 100 100 re f"

    private fun annotated(entries: String, content: String = gray, vararg extra: Any): ByteArray =
        smallPage(content, pageEntries = "/Annots [<< /Type /Annot /F 4 /Rect [20 20 80 80] $entries >>]", extra = extra.toList())

    private fun appearance(paint: String, resources: String = "") = form(paint, "/Resources << $resources >>", bbox = "0 0 60 60")

    /** Checks the page as it draws and again after its annotations are flattened. */
    private fun expectBoth(pdf: ByteArray, color: Int, x: Int, what: String) {
        RasterPage(pdf).expect(color, x, 50, what)
        val doc = PdfDocument.open(pdf)
        val flat = doc.edit().apply { flatten(doc.pages[0], FlattenMode.Print) }.saveRewritten()
        RasterPage(flat).expect(color, x, 50, "$what, flattened")
    }

    @Test
    fun an_appearance_stream_brings_its_own_opacity() {
        val half = "/ExtGState << /H << /ca 0.5 >> >>"
        val square = "/Subtype /Square /AP << /N 5 0 R >>"
        expectBoth(annotated("$square /CA 0.5", gray, appearance("1 0 0 rg 0 0 60 60 re f")), 0xFF0000, 50, "opaque stream, /CA 0.5")
        expectBoth(annotated("$square /CA 0.5", gray, appearance("/H gs 1 0 0 rg 0 0 60 60 re f", half)), 0xF27373, 50, "half stream, /CA 0.5")
        expectBoth(annotated(square, gray, appearance("/H gs 1 0 0 rg 0 0 60 60 re f", half)), 0xF27373, 50, "half stream")
    }

    @Test
    fun a_multiplied_highlight_stream_multiplies_under_any_ca() {
        val stream = appearance("/M gs 1 1 0 rg 0 0 60 60 re f", "/ExtGState << /M << /BM /Multiply >> >>")
        val content = "0 0.8 1 rg 0 0 50 100 re f 0 0 1 rg 50 0 50 100 re f"
        for (ca in listOf("/CA 0.5", "/CA 1", "")) {
            val pdf = annotated("/Subtype /Highlight /AP << /N 5 0 R >> $ca", content, stream)
            expectBoth(pdf, 0x00CC00, 30, "over cyan, '$ca'")
            expectBoth(pdf, 0x000000, 70, "over blue, '$ca'")
        }
    }

    @Test
    fun a_shape_without_a_stream_takes_ca() {
        fun drawn(entries: String) = RasterPage(annotated("/C [1 0 0] /CA 0.3 $entries"))
        drawn("/Subtype /Highlight").expect(0xE6A1A1, 50, 50, "highlight")
        // The interior and the border overlap, and the annotation is one object to its opacity.
        drawn("/Subtype /Square /IC [1 0 0] /BS << /W 20 >>").let {
            it.expect(0xECA1A1, 50, 50, "square, interior")
            it.expect(0xECA1A1, 25, 50, "square, border")
            it.expect(0xECA1A1, 38, 50, "square, both")
        }
        drawn("/Subtype /Circle /IC [1 0 0]").expect(0xECA1A1, 50, 50, "circle")
        val wide = "/BS << /W 20 >>"
        drawn("/Subtype /Line /L [20 50 80 50] $wide").expect(0xECA1A1, 50, 50, "line")
        drawn("/Subtype /Polygon /Vertices [20 50 80 50 80 80] /IC [1 0 0] $wide").expect(0xECA1A1, 50, 50, "polygon")
        drawn("/Subtype /PolyLine /Vertices [20 50 80 50] $wide").expect(0xECA1A1, 50, 50, "polyline")
        drawn("/Subtype /Ink /InkList [[20 50 80 50] [50 20 50 80]] $wide").expect(0xECA1A1, 50, 50, "ink")
        drawn("/Subtype /StrikeOut").expect(0xECA1A1, 50, 50, "strikeout")
        RasterPage(annotated("/C [1 0 0] /Subtype /Line /L [20 50 80 50] $wide")).expect(0xFF0000, 50, 50, "line without /CA")
    }
}
