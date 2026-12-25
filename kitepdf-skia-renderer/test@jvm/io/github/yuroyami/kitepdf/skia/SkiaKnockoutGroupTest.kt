package io.github.yuroyami.kitepdf.skia

import io.github.yuroyami.kitepdf.KitePDF
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A group nested in a knockout group is one element of it, and replaces the earlier paints of its
 * parent where it draws (ISO 32000-1, 11.4.4 and 11.4.6, #756).
 */
class SkiaKnockoutGroupTest {

    /** A 100 by 100 page that draws a knockout group: a red square, then a half-transparent blue element. */
    private fun page(nested: Boolean): ByteArray {
        val inner = "0 0 1 rg 0 0 100 100 re f"
        val outer = "1 0 0 rg 0 0 100 100 re f /GA gs " + if (nested) "/In Do" else inner
        // A stream is its dictionary and its data.
        val objects: List<Any> = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Resources << /XObject << /Out 5 0 R >> >> /Contents 4 0 R >>",
            "" to "/Out Do",
            ("/Type /XObject /Subtype /Form /BBox [0 0 100 100] /Group << /S /Transparency /I true /K true >> " +
                "/Resources << /ExtGState << /GA << /ca 0.5 >> >> /XObject << /In 6 0 R >> >>") to outer,
            "/Type /XObject /Subtype /Form /BBox [0 0 100 100] /Group << /S /Transparency /I true >>" to inner,
        )
        return pdf(objects)
    }

    private fun pdf(objects: List<Any>): ByteArray {
        val sb = StringBuilder("%PDF-1.7\n")
        val offsets = ArrayList<Int>()
        for ((i, o) in objects.withIndex()) {
            offsets += sb.length
            sb.append("${i + 1} 0 obj\n")
            if (o is Pair<*, *>) {
                val data = o.second as String
                sb.append("<< ${o.first} /Length ${data.length} >>\nstream\n").append(data).append("\nendstream")
            } else {
                sb.append(o)
            }
            sb.append("\nendobj\n")
        }
        val xref = sb.length
        sb.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (o in offsets) sb.append("${o.toString().padStart(10, '0')} 00000 n \n")
        sb.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return sb.toString().encodeToByteArray()
    }

    private fun render(pdf: ByteArray) =
        javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(PdfPageRasterizer.encodeToPng(KitePDF.open(pdf).pages[0], 1.0)))

    private fun centre(nested: Boolean): Triple<Int, Int, Int> {
        val p = render(page(nested)).getRGB(50, 50)
        return Triple((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)
    }

    /** A pattern of very many cells draws from pixels (#1073), and is one element of the group too. */
    @Test
    fun a_fine_hatch_knocks_out_the_paints_before_it() {
        val cell = "/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 1 1] /XStep 1 /YStep 1 /Resources << >>" to "0 0 1 rg 0 0 1 1 re f"
        val resources = "/Resources << /ExtGState << /GA << /ca 0.5 /CA 0.5 >> >> /Pattern << /P 5 0 R >> /XObject << /Out 6 0 R >> >>"
        val group = "/Type /XObject /Subtype /Form /BBox [0 0 100 100] /Group << /S /Transparency /I true /K true >> $resources" to
            "1 0 0 rg 0 0 100 100 re f /GA gs /Pattern cs /P scn 0 0 100 100 re f"
        val pages = mapOf("a group" to "/Out Do", "a stroke over its fill" to "/GA gs 1 0 0 rg /Pattern CS /P SCN 200 w 0 0 100 100 re B")
        for ((name, content) in pages) {
            val file = pdf(listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] $resources /Contents 4 0 R >>",
                "" to content, cell, group,
            ))
            // Half-transparent blue over white.
            val p = render(file).getRGB(50, 50)
            val off = listOf(16 to 0x80, 8 to 0x80, 0 to 0xFF).maxOf { (shift, level) -> kotlin.math.abs((p shr shift and 0xFF) - level) }
            assertTrue(off <= 3, "$name gives ${(p and 0xFFFFFF).toString(16)}")
        }
    }

    /** The group that holds the element starts at its box, away from the corner of the page (#1073). */
    @Test
    fun a_fine_hatch_strokes_every_side_of_a_box_inside_the_page() {
        val cell = "/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 1 1] /XStep 1 /YStep 1 /Resources << >>" to "0 0 1 rg 0 0 1 1 re f"
        val image = render(pdf(listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Contents 4 0 R " +
                "/Resources << /ExtGState << /GA << /ca 0.5 /CA 0.5 >> >> /Pattern << /P 5 0 R >> >> >>",
            "" to "/GA gs 1 0 0 rg /Pattern CS /P SCN 10 w 40 40 50 50 re B", cell,
        )))
        val points = mapOf((40 to 65) to 0x8080FF, (90 to 65) to 0x8080FF, (65 to 40) to 0x8080FF, (65 to 90) to 0x8080FF, (65 to 65) to 0xFF8080, (20 to 20) to 0xFFFFFF)
        for ((at, expected) in points) {
            val got = image.getRGB(at.first, 99 - at.second) and 0xFFFFFF
            val near = listOf(16, 8, 0).all { kotlin.math.abs((got shr it and 0xFF) - (expected shr it and 0xFF)) <= 3 }
            assertTrue(near, "$at: expected ${expected.toString(16)}, got ${got.toString(16)}")
        }
    }

    @Test
    fun a_nested_group_knocks_out_the_paints_before_it() {
        // A plain fill in the knockout group replaces the red: half-transparent blue over white.
        val control = centre(nested = false)
        val (r, g, b) = centre(nested = true)
        assertTrue(g > 100, "the red square shows through the nested group: ($r, $g, $b), the fill gives $control")
        assertTrue(kotlin.math.abs(r - control.first) <= 3 && kotlin.math.abs(g - control.second) <= 3 && kotlin.math.abs(b - control.third) <= 3,
            "the nested group gives ($r, $g, $b), the fill $control")
    }

    /** An orange page on which [paint] runs in [state], with the red to blue gradient /S over [coords] and no /Extend. */
    private fun gradientPage(coords: String, background: String, state: String, paint: String): ByteArray {
        val type = if (coords.split(' ').size == 4) 2 else 3
        return pdf(listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Contents 4 0 R /Resources << /ExtGState << /A << $state >> >> " +
                "/Pattern << /S << /PatternType 2 /Shading << /ShadingType $type /ColorSpace /DeviceRGB /Coords [$coords] $background " +
                "/Function << /FunctionType 2 /Domain [0 1] /C0 [1 0 0] /C1 [0 0 1] /N 1 >> >> >> >> >> >>",
            "" to "1 0.6 0.2 rg 0 0 100 100 re f /A gs $paint",
        ))
    }

    private fun pixels(coords: String, background: String, state: String, paint: String): (Int, Int) -> Int {
        val image = render(gradientPage(coords, background, state, paint))
        return { x, y -> image.getRGB(x, 99 - y) and 0xFFFFFF }
    }

    private fun expect(expected: Int, got: Int, what: String) {
        val near = listOf(16, 8, 0).all { kotlin.math.abs((got shr it and 0xFF) - (expected shr it and 0xFF)) <= 3 }
        assertTrue(near, "$what: expected ${expected.toString(16)}, got ${got.toString(16)}")
    }

    /** The part of a stroke that its gradient does not paint keeps the fill (ISO 32000-1, 11.4.6 and 11.7.4.4, #1072). */
    @Test
    fun a_gradient_stroke_keeps_the_fill_where_it_paints_nothing() {
        for (coords in listOf("50 50 0 50 50 20", "40 0 60 0")) {
            val paint = "0 1 1 rg /Pattern CS /S SCN 40 w 30 30 40 40 re B"
            val half = pixels(coords, "", "/ca 1 /CA 0.5", paint)
            expect(0x00FFFF, half(33, 33), "/CA 0.5, $coords, fill")
            expect(0xFF9933, half(15, 15), "/CA 0.5, $coords, page")
            expect(if (coords.startsWith("50")) 0xFA4D1E else 0xBF4D5A, half(50, 50), "/CA 0.5, $coords, stroke")
            expect(0x009933, pixels(coords, "", "/BM /Multiply", paint)(33, 33), "Multiply, $coords, fill")
        }
    }

    /** A gradient fill keeps its own background (ISO 32000-1, Table 78, #1072). */
    @Test
    fun a_gradient_fill_keeps_its_background_under_a_transparent_stroke() {
        for (coords in listOf("50 50 0 50 50 20", "40 0 60 0")) {
            val at = pixels(coords, "/Background [0 0.7 0]", "/ca 1 /CA 0.5", "/Pattern cs /S scn 0 0 1 RG 4 w 10 10 80 80 re B")
            expect(0x00B300, at(20, 50), "$coords, background")
            expect(0x804D99, at(10, 50), "$coords, stroke")
        }
    }

    /**
     * An image replaces the earlier paints of a knockout group by its own shape, so they stay under its
     * transparent pixels (ISO 32000-1, 11.4.6, #1395).
     */
    @Test
    fun an_image_keeps_the_earlier_paints_under_its_transparent_pixels() {
        // Two pixels, blue and white. A colour key or a soft mask makes the white one transparent.
        val image = "/Type /XObject /Subtype /Image /Width 2 /Height 1 /BitsPerComponent 8 /Filter /ASCIIHexDecode"
        for ((name, mask) in listOf("colour key" to "/Mask [255 255 255 255 255 255]", "soft mask" to "/SMask 7 0 R")) {
            for ((alpha, blue) in listOf("1" to 0x0000FF, "0.5" to 0x804D99)) {
                val image2d = render(pdf(listOf(
                    "<< /Type /Catalog /Pages 2 0 R >>",
                    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Resources << /XObject << /Out 5 0 R >> >> /Contents 4 0 R >>",
                    "" to "1 0.6 0.2 rg 0 0 100 100 re f /Out Do",
                    ("/Type /XObject /Subtype /Form /BBox [0 0 100 100] /Group << /S /Transparency /I true /K true >> " +
                        "/Resources << /ExtGState << /A << /ca $alpha >> >> /XObject << /Im 6 0 R >> >>") to
                        "1 0 0 rg 0 0 100 100 re f /A gs q 100 0 0 100 0 0 cm /Im Do Q",
                    "$image /ColorSpace /DeviceRGB $mask" to "0000FFFFFFFF>",
                    "$image /ColorSpace /DeviceGray" to "FF00>",
                )))
                fun at(x: Int) = image2d.getRGB(x, 50) and 0xFFFFFF
                expect(blue, at(5), "$name, alpha $alpha, opaque pixel")
                expect(0xFF0000, at(95), "$name, alpha $alpha, transparent pixel")
            }
        }
    }
}
