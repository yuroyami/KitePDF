package io.github.yuroyami.kitepdf.skia

import io.github.yuroyami.kitepdf.KitePDF
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A radial shading between two circles that lie apart: a point takes the colour of the largest value
 * of its circles that the shading paints. A value past an end that does not extend is no candidate, so
 * the smaller one shows (ISO 32000-1, 8.7.4.5.4, #1337).
 */
class SkiaSeparateCirclesTest {

    /** The shading `red at 0 to blue at 1` between the circles [coords] on a white page of 200 by 200 points. */
    private fun page(coords: String, extend: String, state: String = ""): ByteArray {
        val content = "$state /S sh"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Resources << /ExtGState << /A << /ca 0.5 >> >> " +
                "/Shading << /S << /ShadingType 3 /ColorSpace /DeviceRGB /Coords [$coords] /Extend [$extend] " +
                "/Function << /FunctionType 2 /Domain [0 1] /C0 [1 0 0] /C1 [0 0 1] /N 1 >> >> >> >> >>",
            "<< /Length ${content.length} >>\nstream\n$content\nendstream",
        )
        val out = StringBuilder("%PDF-1.7\n")
        val offsets = ArrayList<Int>()
        for ((i, body) in objects.withIndex()) {
            offsets += out.length
            out.append("${i + 1} 0 obj\n$body\nendobj\n")
        }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (o in offsets) out.append("${o.toString().padStart(10, '0')} 00000 n \n")
        out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString().encodeToByteArray()
    }

    /**
     * The colour at the centre of pixel ([x], [y]) of the page, y down, over white: that of the largest s
     * with |p - c(s)| = r(s), a radius of 0 or more and [start] or [end] past the range. Null within a
     * pixel of a place where the choice changes.
     */
    private fun expected(c: DoubleArray, start: Boolean, end: Boolean, x: Int, y: Int): Int? {
        fun at(px: Double, py: Double): Double? {
            val (dx, dy, dr) = Triple(c[3] - c[0], c[4] - c[1], c[5] - c[2])
            val a = dx * dx + dy * dy - dr * dr
            val b = (px - c[0]) * dx + (py - c[1]) * dy + c[2] * dr
            val k = (px - c[0]) * (px - c[0]) + (py - c[1]) * (py - c[1]) - c[2] * c[2]
            val root = b * b - a * k
            if (root < 0) return null
            return listOf((b + sqrt(root)) / a, (b - sqrt(root)) / a).sortedDescending()
                .firstOrNull { c[2] + it * dr >= 0 && (start || it >= 0) && (end || it <= 1) }?.coerceIn(0.0, 1.0)
        }
        val s = at(x + 0.5, 199.5 - y)
        for (ox in -1..1) for (oy in -1..1) {
            val near = at(x + 0.5 + ox, 199.5 - y + oy)
            if ((near == null) != (s == null) || (near != null && abs(near - s!!) > 0.1)) return null
        }
        if (s == null) return 0xFFFFFF
        return ((1 - s) * 255 + 0.5).toInt().shl(16) or (s * 255 + 0.5).toInt()
    }

    private fun check(coords: String, extend: String) {
        val image = render(page(coords, extend))
        val c = coords.split(' ').map { it.toDouble() }.toDoubleArray()
        val (start, end) = extend.split(' ').map { it == "true" }
        var wrong = 0
        var first = ""
        for (y in 0 until 200) for (x in 0 until 200) {
            val want = expected(c, start, end, x, y) ?: continue
            val got = image(x, y)
            if (listOf(16, 8, 0).any { abs((got shr it and 0xFF) - (want shr it and 0xFF)) > 6 }) {
                if (wrong++ == 0) first = "($x, $y) is ${got.toString(16)}, not ${want.toString(16)}"
            }
        }
        assertEquals(0, wrong, "[$coords] [$extend]: $first")
    }

    private val extensions = listOf("false false", "true false", "false true", "true true")

    @Test
    fun a_cylinder_keeps_its_end_circle() {
        for (extend in extensions) check("130 150 20 170 150 20", extend)
    }

    @Test
    fun a_cone_keeps_its_end_circle() {
        for (extend in extensions) {
            check("30 150 5 70 150 25", extend)
            check("70 150 25 30 150 5", extend)
        }
    }

    @Test
    fun a_circle_inside_the_other_draws_as_before() {
        for (extend in extensions) check("80 110 10 100 100 60", extend)
    }

    @Test
    fun the_shading_keeps_its_alpha() {
        // (185, 150) lies on the circle at 0.875 of the cylinder.
        val got = render(page("130 150 20 170 150 20", "false false", "/A gs"))(185, 50)
        assertTrue(abs((got shr 16) - 143) <= 6 && abs((got and 0xFF) - 239) <= 6, "got ${got.toString(16)}")
    }

    private fun render(pdf: ByteArray): (Int, Int) -> Int {
        val image = ImageIO.read(ByteArrayInputStream(PdfPageRasterizer.encodeToPng(KitePDF.open(pdf).pages[0], 1.0)))
        return { x, y -> image.getRGB(x, y) and 0xFFFFFF }
    }
}
