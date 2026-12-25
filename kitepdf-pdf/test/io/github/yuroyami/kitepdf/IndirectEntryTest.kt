package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/**
 * Any value of a dictionary and any item of an array may be an indirect reference (ISO 32000-1,
 * 7.3.10), so an image, a colour space or a form box draws the same with one (#1075).
 */
class IndirectEntryTest {

    /**
     * Draws [make] twice: with each value that it passes to its argument direct, and with each as a
     * reference. [make] gives the extra objects from 5 on, whose first is the image or the form.
     */
    private fun expectSame(what: String, content: String = "0.9 0.9 0.2 rg 0 0 100 100 re f 0.8 0.1 0.1 rg q 80 0 0 80 10 10 cm /X Do Q", make: ((String) -> String) -> List<Any>) {
        fun draw(indirect: Boolean): IntArray {
            val values = ArrayList<String>()
            val count = make { it }.size
            val objects = make { value ->
                if (!indirect) value else "${5 + count + values.size} 0 R".also { values += value }
            }
            return RasterPage(smallPage(content, "/XObject << /X 5 0 R >>", objects + values)).raster.pixels
        }
        val direct = draw(indirect = false)
        assertTrue(direct.distinct().size > 1, "$what: the control draws something")
        assertContentEquals(direct, draw(indirect = true), what)
    }

    private fun image(entries: String, data: String) = TestPdf.stream("$data>", "/Type /XObject /Subtype /Image /Filter /ASCIIHexDecode $entries")

    /** Four grey levels in a square of two samples a side. */
    private val square = "0055AAFF"

    @Test
    fun the_size_and_the_depth_of_an_image() {
        expectSame("/Width") { r -> listOf(image("/Width ${r("2")} /Height 2 /BitsPerComponent 8 /ColorSpace /DeviceGray", square)) }
        expectSame("/Height") { r -> listOf(image("/Width 2 /Height ${r("2")} /BitsPerComponent 8 /ColorSpace /DeviceGray", square)) }
        expectSame("/BitsPerComponent") { r -> listOf(image("/Width 2 /Height 2 /BitsPerComponent ${r("4")} /ColorSpace /DeviceGray", "05AF")) }
        expectSame("/Interpolate") { r -> listOf(image("/Width 2 /Height 2 /BitsPerComponent 8 /ColorSpace /DeviceGray /Interpolate ${r("true")}", square)) }
        expectSame("/ColorSpace") { r -> listOf(image("/Width 2 /Height 2 /BitsPerComponent 8 /ColorSpace ${r("/DeviceGray")}", square)) }
        expectSame("/Filter") { r ->
            listOf(TestPdf.stream("$square>", "/Type /XObject /Subtype /Image /Filter ${r("/ASCIIHexDecode")} /Width 2 /Height 2 /BitsPerComponent 8 /ColorSpace /DeviceGray"))
        }
    }

    @Test
    fun a_stencil_mask() {
        expectSame("/ImageMask") { r -> listOf(image("/Width 8 /Height 2 /ImageMask ${r("true")} /BitsPerComponent 1", "0F33")) }
        // A stencil takes the fill colour of each use, so the renderer must not keep the first one.
        expectSame("two colours", "0 1 0 rg q 40 0 0 40 5 5 cm /X Do Q 0 0 1 rg q 40 0 0 40 50 50 cm /X Do Q") { r ->
            listOf(image("/Width 8 /Height 2 /ImageMask ${r("true")} /BitsPerComponent 1", "0F33"))
        }
    }

    @Test
    fun decode_and_the_masks() {
        val grey = "/Width 2 /Height 2 /BitsPerComponent 8 /ColorSpace /DeviceGray"
        expectSame("/Decode") { r -> listOf(image("$grey /Decode ${r("[1 0]")}", square)) }
        expectSame("the items of /Decode") { r -> listOf(image("$grey /Decode [${r("1")} ${r("0")}]", square)) }
        expectSame("the items of a colour key") { r -> listOf(image("$grey /Mask [${r("80")} ${r("90")}]", square)) }
        expectSame("a colour key") { r -> listOf(image("$grey /Mask ${r("[80 90]")}", square)) }
        expectSame("a stencil /Mask") { r ->
            listOf(image("$grey /Mask 6 0 R", square), image("/Width ${r("2")} /Height ${r("2")} /ImageMask ${r("true")} /BitsPerComponent ${r("1")} /Decode [${r("1")} ${r("0")}]", "4080"))
        }
        expectSame("an /SMask") { r ->
            listOf(image("$grey /SMask 6 0 R", square), image("/Width ${r("2")} /Height ${r("2")} /ColorSpace /DeviceGray /BitsPerComponent ${r("4")} /Decode [${r("1")} ${r("0")}]", "05AF"))
        }
    }

    @Test
    fun colour_spaces() {
        fun colours(space: String, data: String, bits: Int = 8) = image("/Width 2 /Height 2 /BitsPerComponent $bits /ColorSpace $space", data)
        expectSame("hival of /Indexed") { r -> listOf(colours("[/Indexed /DeviceRGB ${r("3")} <FF0000 00FF00 0000FF 000000>]", "10B0", 2)) }
        expectSame("the name of a space") { r -> listOf(colours("[${r("/Indexed")} /DeviceRGB 3 <FF0000 00FF00 0000FF 000000>]", "10B0", 2)) }
        // The profile is not valid, so /N picks the device space.
        expectSame("/N of 1") { r -> listOf(colours("[/ICCBased 6 0 R]", square), TestPdf.stream("x", "/N ${r("1")}")) }
        expectSame("/N of 4") { r -> listOf(colours("[/ICCBased 6 0 R]", "FF000000" + "00FF0000" + "0000FF00" + "000000FF"), TestPdf.stream("x", "/N ${r("4")}")) }
        val rgb = "808080" + "FF0000" + "00FF00" + "2040FF"
        expectSame("/CalRGB") { r ->
            listOf(colours("[/CalRGB << /WhitePoint [${r("0.9505")} 1 ${r("1.089")}] /Gamma [${r("2.2")} ${r("2.2")} ${r("2.2")}] /Matrix [${r("0.4124")} 0.2126 0.0193 0.3576 0.7152 0.1192 0.1805 0.0722 ${r("0.9505")}] >>]", rgb))
        }
        expectSame("/CalGray") { r -> listOf(colours("[/CalGray << /WhitePoint ${r("[0.9505 1 1.089]")} /Gamma ${r("2.2")} >>]", square)) }
        expectSame("/Lab") { r -> listOf(colours("[/Lab << /WhitePoint [${r("0.9505")} 1 ${r("1.089")}] /Range [${r("-50")} ${r("50")} ${r("-50")} ${r("50")}] >>]", rgb)) }
        expectSame("the names of /DeviceN") { r ->
            listOf(colours("[/DeviceN [${r("/Orange")} ${r("/Green")}] /DeviceRGB 6 0 R]", "00FF" + "FF00" + "8080" + "FFFF"), TestPdf.stream("{ 0.5 }", "/FunctionType 4 /Domain [0 1 0 1] /Range [0 1 0 1 0 1]"))
        }
    }

    @Test
    fun the_box_and_the_matrix_of_a_form() {
        val paint = "1 0 0 rg 0 0 100 100 re f 0 0 1 rg 10 10 20 20 re f"
        fun box(r: (String) -> String) = "/BBox [${r("5")} ${r("5")} ${r("60")} ${r("70")}] /Matrix [${r("0.5")} 0 0 ${r("0.8")} ${r("10")} ${r("20")}]"
        val entries = "/Type /XObject /Subtype /Form"
        expectSame("a form", "/X Do") { r -> listOf(TestPdf.stream(paint, "$entries ${box(r)}")) }
        expectSame("a soft mask", "0 1 0 rg 0 0 100 100 re f /X Do") { r ->
            listOf(
                TestPdf.stream("/G gs $paint", "$entries /BBox [0 0 100 100] /Resources << /ExtGState << /G << /SMask << /S /Alpha /G 6 0 R >> >> >> >>"),
                TestPdf.stream(paint, "$entries ${box(r)} /Group << /S /Transparency /CS /DeviceGray >>"),
            )
        }
    }

    @Test
    fun the_box_and_the_matrix_of_an_appearance() {
        fun draw(b: String, extra: List<Any>) = RasterPage(
            smallPage(
                "", extra = listOf<Any>(TestPdf.stream("1 0 0 rg 0 0 100 100 re f 0 0 1 rg 10 10 20 20 re f", "/Type /XObject /Subtype /Form /BBox [0 0 $b 40] /Matrix [1 0 0 1 $b 0]")) + extra,
                pageEntries = "/Annots [<< /Type /Annot /Subtype /Stamp /Rect [10 10 90 60] /F 4 /AP << /N 5 0 R >> >>]",
            ),
        ).raster.pixels
        assertContentEquals(draw("60", emptyList()), draw("6 0 R", listOf("60")))
    }
}
