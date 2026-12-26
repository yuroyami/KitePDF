package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.render.KiteFunction
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.sampleStops
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FunctionShadingTest {

    private val noResolver = IndirectResolver { _: PdfReference -> null }

    @Test
    fun type2_function_interpolates_linearly() {
        val fn = KiteFunction.Type2(
            domain = doubleArrayOf(0.0, 1.0),
            range = null,
            c0 = doubleArrayOf(0.0, 0.0, 0.0),
            c1 = doubleArrayOf(1.0, 1.0, 1.0),
            n = 1.0,
        )
        // Midpoint → midpoint of colour line
        val mid = fn.evaluate(doubleArrayOf(0.5))
        assertEquals(0.5, mid[0], 1e-9)
        assertEquals(0.5, mid[1], 1e-9)
        assertEquals(0.5, mid[2], 1e-9)

        val zero = fn.evaluate(doubleArrayOf(0.0))
        assertEquals(0.0, zero[0])
        val one = fn.evaluate(doubleArrayOf(1.0))
        assertEquals(1.0, one[0])
    }

    @Test
    fun type2_function_with_n_squared_biases_to_c0() {
        val fn = KiteFunction.Type2(
            domain = doubleArrayOf(0.0, 1.0),
            range = null,
            c0 = doubleArrayOf(0.0),
            c1 = doubleArrayOf(1.0),
            n = 2.0,
        )
        // n=2 → output = x^2. At x=0.5 the result is 0.25, not 0.5.
        assertEquals(0.25, fn.evaluate(doubleArrayOf(0.5))[0], 1e-9)
    }

    @Test
    fun type3_stitching_dispatches_to_correct_subfunction() {
        val left = KiteFunction.Type2(
            domain = doubleArrayOf(0.0, 1.0), range = null,
            c0 = doubleArrayOf(0.0), c1 = doubleArrayOf(1.0), n = 1.0,
        )
        val right = KiteFunction.Type2(
            domain = doubleArrayOf(0.0, 1.0), range = null,
            c0 = doubleArrayOf(1.0), c1 = doubleArrayOf(0.0), n = 1.0,
        )
        // Domain 0..1 split at 0.5; left subfunction in [0, 0.5], right in [0.5, 1].
        // Encode maps the whole domain into each subfunction's [0, 1].
        val stitched = KiteFunction.Type3(
            domain = doubleArrayOf(0.0, 1.0), range = null,
            functions = listOf(left, right),
            bounds = doubleArrayOf(0.5),
            encode = doubleArrayOf(0.0, 1.0, 0.0, 1.0),
        )
        // x=0.25 routes to left → left(0.5) = 0.5
        assertEquals(0.5, stitched.evaluate(doubleArrayOf(0.25))[0], 1e-9)
        // x=0.75 routes to right → right(0.5) = 0.5
        assertEquals(0.5, stitched.evaluate(doubleArrayOf(0.75))[0], 1e-9)
        // x=0.1 routes to left → left(0.2) = 0.2
        assertEquals(0.2, stitched.evaluate(doubleArrayOf(0.1))[0], 1e-9)
    }

    @Test
    fun function_input_is_clamped_to_domain() {
        val fn = KiteFunction.Type2(
            domain = doubleArrayOf(0.0, 1.0), range = null,
            c0 = doubleArrayOf(0.0), c1 = doubleArrayOf(1.0), n = 1.0,
        )
        assertEquals(0.0, fn.evaluate(doubleArrayOf(-0.5))[0])  // clamped to 0
        assertEquals(1.0, fn.evaluate(doubleArrayOf(2.0))[0])   // clamped to 1
    }

    @Test
    fun function_output_is_clamped_to_range() {
        val fn = KiteFunction.Type2(
            domain = doubleArrayOf(0.0, 1.0),
            range = doubleArrayOf(0.2, 0.8),
            c0 = doubleArrayOf(0.0), c1 = doubleArrayOf(1.0), n = 1.0,
        )
        // f(0) = 0, but range floor is 0.2.
        assertEquals(0.2, fn.evaluate(doubleArrayOf(0.0))[0])
        // f(1) = 1, but range ceiling is 0.8.
        assertEquals(0.8, fn.evaluate(doubleArrayOf(1.0))[0])
    }

    @Test
    fun parses_type2_function_dict() {
        val dict = PdfDictionary(
            mapOf(
                "FunctionType" to PdfInt(2),
                "Domain" to PdfArray(listOf(PdfReal(0.0), PdfReal(1.0))),
                "C0" to PdfArray(listOf(PdfReal(0.0), PdfReal(0.0), PdfReal(0.5))),
                "C1" to PdfArray(listOf(PdfReal(1.0), PdfReal(0.5), PdfReal(0.0))),
                "N" to PdfReal(1.0),
            ),
        )
        val fn = KiteFunction.parse(dict, noResolver)
        assertTrue(fn is KiteFunction.Type2)
        assertEquals(3, fn.outputCount)
        assertEquals(0.5, fn.evaluate(doubleArrayOf(1.0))[1], 1e-9)
    }

    @Test
    fun axial_shading_samples_endpoint_colors() {
        val axial = KiteShading.parse(
            shadingDict(
                shadingType = 2,
                coords = listOf(0.0, 0.0, 100.0, 0.0),
                c0 = listOf(1.0, 0.0, 0.0),
                c1 = listOf(0.0, 0.0, 1.0),
            ),
            noResolver,
        )
        assertTrue(axial is KiteShading.Axial)
        val stops = axial.sampleStops(2)
        assertNotNull(stops)
        // First stop = red, last stop = blue.
        assertEquals(1.0, stops.colors.first().r, 1e-9)
        assertEquals(0.0, stops.colors.first().b, 1e-9)
        assertEquals(0.0, stops.colors.last().r, 1e-9)
        assertEquals(1.0, stops.colors.last().b, 1e-9)
    }

    @Test
    fun radial_shading_samples_endpoint_colors() {
        val radial = KiteShading.parse(
            shadingDict(
                shadingType = 3,
                coords = listOf(50.0, 50.0, 0.0, 50.0, 50.0, 50.0),
                c0 = listOf(1.0, 1.0, 1.0),
                c1 = listOf(0.0, 0.0, 0.0),
            ),
            noResolver,
        )
        assertTrue(radial is KiteShading.Radial)
        val stops = radial.sampleStops()
        assertNotNull(stops)
        // White at centre (t=0), black at edge (t=1).
        assertEquals(1.0, stops.colors.first().r, 1e-9)
        assertEquals(0.0, stops.colors.last().r, 1e-9)
        assertEquals(256, stops.colors.size)
    }

    @Test
    fun unsupported_shading_type_returns_unsupported() {
        val sh = KiteShading.parse(
            shadingDict(shadingType = 4, coords = listOf()),
            noResolver,
        )
        assertTrue(sh is KiteShading.Unsupported)
        assertEquals(4, sh.type)
    }

    @Test
    fun number_array_returned_for_known_colorspace() {
        // Ensure DeviceRGB colourspace gets picked up from the dict.
        val sh = KiteShading.parse(
            shadingDict(
                shadingType = 2,
                coords = listOf(0.0, 0.0, 1.0, 0.0),
                c0 = listOf(0.0, 0.0, 0.0),
                c1 = listOf(1.0, 1.0, 1.0),
                colorSpace = PdfName("DeviceRGB"),
            ),
            noResolver,
        )
        assertTrue(sh is KiteShading.Axial)
        assertEquals(3, sh.colorSpace.componentCount)
    }

    @Test
    fun a_many_band_stitching_function_keeps_every_band() {
        // 48 flat bands alternating red and blue; 32 stops skip some, 256 keep all (#153).
        val bands = (0 until 48).map { i ->
            val c = if (i % 2 == 0) listOf(1.0, 0.0, 0.0) else listOf(0.0, 0.0, 1.0)
            PdfDictionary(mapOf(
                "FunctionType" to PdfInt(2), "Domain" to PdfArray(listOf(PdfReal(0.0), PdfReal(1.0))),
                "C0" to PdfArray(c.map { PdfReal(it) }), "C1" to PdfArray(c.map { PdfReal(it) }), "N" to PdfReal(1.0),
            ))
        }
        val stitch = PdfDictionary(mapOf(
            "FunctionType" to PdfInt(3), "Domain" to PdfArray(listOf(PdfReal(0.0), PdfReal(1.0))),
            "Functions" to PdfArray(bands),
            "Bounds" to PdfArray((1 until 48).map { PdfReal(it / 48.0) }),
            "Encode" to PdfArray((0 until 48).flatMap { listOf(PdfReal(0.0), PdfReal(1.0)) }),
        ))
        val axial = KiteShading.parse(
            PdfDictionary(mapOf(
                "ShadingType" to PdfInt(2), "ColorSpace" to PdfName("DeviceRGB"),
                "Coords" to PdfArray(listOf(PdfReal(0.0), PdfReal(0.0), PdfReal(480.0), PdfReal(0.0))),
                "Function" to stitch,
            )),
            noResolver,
        )
        val stops = assertNotNull(assertNotNull(axial).sampleStops())
        assertEquals(47, stops.colors.toList().zipWithNext().count { (a, b) -> a != b }, "every band boundary survives")
    }

    @Test
    fun type4_vertex_records_are_padded_to_whole_bytes() {
        // 2-bit flag, 8-bit x and y, one 4-bit grey: 22 bits, padded to 24 (#157).
        val stream = PdfStream(
            dict = PdfDictionary(mapOf(
                "ShadingType" to PdfInt(4), "ColorSpace" to PdfName("DeviceGray"),
                "BitsPerCoordinate" to PdfInt(8), "BitsPerComponent" to PdfInt(4), "BitsPerFlag" to PdfInt(2),
                "Decode" to PdfArray(listOf(0, 255, 0, 255, 0, 1).map { PdfInt(it.toLong()) }),
                "Length" to PdfInt(9),
            )),
            rawBytes = byteArrayOf(0x02, 0x85.toByte(), 0x3C, 0x32, 0x07, 0xA0.toByte(), 0x19, 0x3E, 0x80.toByte()),
        )
        val mesh = KiteShading.parse(stream, noResolver) as KiteShading.TriangleMesh
        val t = mesh.triangles.single()
        assertEquals(listOf(10.0, 200.0, 100.0), t.x.toList())
        assertEquals(listOf(20.0, 30.0, 250.0), t.y.toList())
    }

    /* ─── Helper ──────────────────────────────────────────────────────────── */

    private fun shadingDict(
        shadingType: Int,
        coords: List<Double>,
        c0: List<Double> = listOf(0.0, 0.0, 0.0),
        c1: List<Double> = listOf(1.0, 1.0, 1.0),
        colorSpace: PdfObject = PdfName("DeviceRGB"),
    ): PdfDictionary {
        val func = PdfDictionary(
            mapOf(
                "FunctionType" to PdfInt(2),
                "Domain" to PdfArray(listOf(PdfReal(0.0), PdfReal(1.0))),
                "C0" to PdfArray(c0.map { PdfReal(it) }),
                "C1" to PdfArray(c1.map { PdfReal(it) }),
                "N" to PdfReal(1.0),
            ),
        )
        return PdfDictionary(
            mapOf(
                "ShadingType" to PdfInt(shadingType.toLong()),
                "ColorSpace" to colorSpace,
                "Coords" to PdfArray(coords.map { PdfReal(it) }),
                "Function" to func,
            ),
        )
    }

    /** Each point has the colour of the function there, so a sharp shape stays sharp at every scale (ISO 32000-1, 8.7.4.5.2, #1331). */
    @Test
    fun a_disc_in_a_function_shading_has_a_round_edge() {
        val program = "{ .5 sub dup mul exch .5 sub dup mul add .16 lt { 1 0 0 } { 1 1 1 } ifelse }"
        val pdf = smallPage(
            "/S sh",
            "/Shading << /S << /ShadingType 1 /ColorSpace /DeviceRGB /Matrix [100 0 0 100 0 0] /Function 5 0 R >> >>",
            listOf(TestPdf.stream(program, "/FunctionType 4 /Domain [0 1 0 1] /Range [0 1 0 1 0 1]")),
        )
        for (scale in listOf(1, 4)) {
            val raster = RasterPage(pdf, scale).raster
            var wrong = 0
            for (y in 0 until raster.height) for (x in 0 until raster.width) {
                // How far the centre of the pixel is from the edge of the disc, in pixels.
                val distance = kotlin.math.hypot(x + 0.5 - 50.0 * scale, y + 0.5 - 50.0 * scale) - 40.0 * scale
                if (kotlin.math.abs(distance) < 0.75) continue
                if (raster[x, y] and 0xFFFFFF != if (distance < 0) 0xFF0000 else 0xFFFFFF) wrong++
            }
            assertEquals(0, wrong, "wrong pixels at a scale of $scale")
        }
    }
}
