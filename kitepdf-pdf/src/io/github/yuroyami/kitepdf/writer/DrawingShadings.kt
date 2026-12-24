package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.render.GradientStops
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.fewestStops
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Writes shadings as shading dictionaries (ISO 32000-1, 8.7.4.5) in DeviceRGB. The colours of a
 * gradient are sampled out of its function and become as few straight pieces as look the same, because
 * a canvas gets the function and its colour space only as something to ask for colours.
 *
 * `/Background` stays out: `sh` does not paint it (Table 78), and a canvas is given it as a fill.
 */
internal object DrawingShadings {

    /** The dictionary or the stream of [shading], or null when it paints nothing. [shared] makes an object of a part. */
    fun write(shading: KiteShading, gray: Boolean, shared: (PdfObject) -> PdfReference): PdfObject? {
        val color: (RgbColor) -> RgbColor = if (gray) DrawingMasks::grayOf else { c -> c }
        val dict = LinkedHashMap<String, PdfObject>()
        dict["ShadingType"] = PdfInt(0)
        dict["ColorSpace"] = PdfName("DeviceRGB")
        shading.bbox?.normalized()?.let { dict["BBox"] = pdfNumbers(it.left, it.bottom, it.right, it.top) }
        return when (shading) {
            is KiteShading.Axial -> gradient(dict, 2, shading, shading.coords, shading.extendStart, shading.extendEnd, color, shared)
            is KiteShading.Radial -> gradient(dict, 3, shading, shading.coords, shading.extendStart, shading.extendEnd, color, shared)
            is KiteShading.FunctionBased -> {
                if (!shading.domain.all { it.isFinite() } || shading.domain.size < 4) return null
                val m = shading.matrix
                dict["ShadingType"] = PdfInt(1)
                dict["Domain"] = pdfNumbers(*shading.domain)
                dict["Matrix"] = pdfNumbers(m.a, m.b, m.c, m.d, m.e, m.f)
                dict["Function"] = shared(surface(shading, color))
                PdfDictionary(dict)
            }
            is KiteShading.TriangleMesh -> triangles(dict, shading, color, shared)
            is KiteShading.PatchMesh -> patches(dict, shading, color, shared)
            is KiteShading.Unsupported -> null
        }
    }

    private fun gradient(
        dict: LinkedHashMap<String, PdfObject>, type: Int, shading: KiteShading, coords: DoubleArray, extendStart: Boolean, extendEnd: Boolean,
        color: (RgbColor) -> RgbColor, shared: (PdfObject) -> PdfReference,
    ): PdfObject? {
        if (!coords.all { it.isFinite() }) return null
        val stops = shading.fewestStops() ?: return null
        dict["ShadingType"] = PdfInt(type.toLong())
        dict["Coords"] = pdfNumbers(*coords)
        dict["Function"] = along(stops, color, shared)
        if (extendStart || extendEnd) dict["Extend"] = PdfArray(listOf(PdfBoolean(extendStart), PdfBoolean(extendEnd)))
        return PdfDictionary(dict)
    }

    /** Colours from 0 to 1: a straight line, a chain of them (7.10.4), or samples when the chain would be long. */
    private fun along(stops: GradientStops, color: (RgbColor) -> RgbColor, shared: (PdfObject) -> PdfReference): PdfObject {
        val colors = stops.colors.map(color)
        if (colors.size > MOST_PIECES) {
            val table = Array(SAMPLES) { i -> at(stops.offsets, colors, i / (SAMPLES - 1.0)) }
            return shared(samples(table, pdfNumbers(0.0, 1.0)))
        }
        fun line(i: Int): PdfDictionary = PdfDictionary(
            linkedMapOf(
                "FunctionType" to PdfInt(2), "Domain" to pdfNumbers(0.0, 1.0), "C0" to channels(colors[i]), "C1" to channels(colors[i + 1]), "N" to PdfInt(1),
            ),
        )
        if (colors.size == 2) return line(0)
        return shared(
            PdfDictionary(
                linkedMapOf(
                    "FunctionType" to PdfInt(3), "Domain" to pdfNumbers(0.0, 1.0), "Functions" to PdfArray(List(colors.size - 1, ::line)),
                    "Bounds" to pdfNumbers(*stops.offsets.copyOfRange(1, colors.size - 1)),
                    "Encode" to pdfNumbers(*DoubleArray(2 * (colors.size - 1)) { (it % 2).toDouble() }),
                ),
            ),
        )
    }

    private fun at(offsets: DoubleArray, colors: List<RgbColor>, t: Double): RgbColor {
        var i = 0
        while (i < offsets.size - 2 && offsets[i + 1] < t) i++
        val f = ((t - offsets[i]) / (offsets[i + 1] - offsets[i])).coerceIn(0.0, 1.0)
        return mix(colors[i], colors[i + 1], f)
    }

    private fun mix(a: RgbColor, b: RgbColor, f: Double) = RgbColor(a.r + (b.r - a.r) * f, a.g + (b.g - a.g) * f, a.b + (b.b - a.b) * f)

    /** A sampled function of one value (7.10.2) that goes through [table]. */
    private fun samples(table: Array<RgbColor>, domain: PdfArray): PdfObject {
        val out = ByteArrayBuilder(table.size * 6)
        for (c in table) level16(out, c)
        return sampled(domain, PdfArray(listOf(PdfInt(table.size.toLong()))), out.toByteArray())
    }

    private fun sampled(domain: PdfArray, size: PdfArray, data: ByteArray): PdfObject = PdfStreams.flate(
        data,
        linkedMapOf("FunctionType" to PdfInt(0), "Domain" to domain, "Range" to pdfNumbers(0.0, 1.0, 0.0, 1.0, 0.0, 1.0), "Size" to size, "BitsPerSample" to PdfInt(16)),
    )

    /** The colours of a function of two values on a grid, fine enough that a colour between its lines is nearly the one in the middle. */
    private fun surface(shading: KiteShading.FunctionBased, color: (RgbColor) -> RgbColor): PdfObject {
        val (x0, x1, y0, y1) = shading.domain
        fun colorAt(u: Double, v: Double) = shading.colorAt(x0 + (x1 - x0) * u, y0 + (y1 - y0) * v)
        var worst = 0.0
        val step = 1.0 / (COARSE - 1)
        for (j in 0 until COARSE - 1 step 4) for (i in 0 until COARSE - 1 step 4) {
            val mean = mix(mix(colorAt(i * step, j * step), colorAt((i + 1) * step, j * step), 0.5), mix(colorAt(i * step, (j + 1) * step), colorAt((i + 1) * step, (j + 1) * step), 0.5), 0.5)
            val real = colorAt((i + 0.5) * step, (j + 0.5) * step)
            worst = maxOf(worst, abs(mean.r - real.r), abs(mean.g - real.g), abs(mean.b - real.b))
        }
        val n = if (worst > 1.0 / 255) FINE else COARSE
        val out = ByteArrayBuilder(n * n * 6)
        // The first value runs fastest (7.10.2).
        for (j in 0 until n) for (i in 0 until n) level16(out, color(colorAt(i / (n - 1.0), j / (n - 1.0))))
        return sampled(pdfNumbers(*shading.domain), pdfNumbers(n.toDouble(), n.toDouble()), out.toByteArray())
    }

    /* Meshes (8.7.4.5.5 to 8.7.4.5.8). Each corner is a flag, two coordinates of 32 bits, and a colour or a parameter of 16 bits a component. */

    private class Mesh(xs: Sequence<Double>, ys: Sequence<Double>, val table: KiteShading.MeshColorTable?, val color: (RgbColor) -> RgbColor) {
        val x0 = xs.min(); val x1 = xs.max(); val y0 = ys.min(); val y1 = ys.max()
        val out = ByteArrayBuilder(1024)

        val isFinite: Boolean get() = (x0 + x1 + y0 + y1).isFinite()

        fun point(x: Double, y: Double) { level32(x, x0, x1); level32(y, y0, y1) }

        private fun level32(v: Double, low: Double, high: Double) {
            val level = if (high > low) ((v - low) / (high - low) * 4294967295.0).toLong().coerceIn(0L, 4294967295L) else 0L
            out.appendU32BE(level.toInt())
        }

        fun paint(c: RgbColor, t: Double?) {
            if (table != null && t != null) out.appendU16BE((((t - table.t0) / (table.t1 - table.t0)).coerceIn(0.0, 1.0) * 65535).roundToInt()) else level16(out, color(c))
        }

        fun stream(dict: LinkedHashMap<String, PdfObject>, type: Int, shared: (PdfObject) -> PdfReference): PdfObject {
            dict["ShadingType"] = PdfInt(type.toLong())
            dict["BitsPerCoordinate"] = PdfInt(32)
            dict["BitsPerComponent"] = PdfInt(16)
            dict["BitsPerFlag"] = PdfInt(8)
            val space = doubleArrayOf(x0, x1, y0, y1)
            if (table != null) {
                val domain = doubleArrayOf(table.t0, table.t1)
                dict["Decode"] = pdfNumbers(*space, *domain)
                dict["Function"] = shared(samples(Array(table.colors.size) { color(table.colors[it]) }, pdfNumbers(*domain)))
            } else {
                dict["Decode"] = pdfNumbers(*space, 0.0, 1.0, 0.0, 1.0, 0.0, 1.0)
            }
            return PdfStreams.flate(out.toByteArray(), dict)
        }
    }

    /** The table of a mesh, when every corner has the parameter for it and it holds more than one colour. */
    private fun usable(table: KiteShading.MeshColorTable?, hasT: Boolean) = table?.takeIf { hasT && it.colors.size > 1 && it.t1 > it.t0 }

    private fun triangles(dict: LinkedHashMap<String, PdfObject>, shading: KiteShading.TriangleMesh, color: (RgbColor) -> RgbColor, shared: (PdfObject) -> PdfReference): PdfObject? {
        val all = shading.triangles.filter { t -> t.x.all { it.isFinite() } && t.y.all { it.isFinite() } }
        if (all.isEmpty()) return null
        val mesh = Mesh(all.asSequence().flatMap { it.x.asSequence() }, all.asSequence().flatMap { it.y.asSequence() }, usable(shading.colorTable, all.all { it.t != null }), color)
        if (!mesh.isFinite) return null
        for (t in all) for (i in 0 until 3) {
            mesh.out.append(0)
            mesh.point(t.x[i], t.y[i])
            mesh.paint(t.colors[i], t.t?.get(i))
        }
        return mesh.stream(dict, 4, shared)
    }

    private fun patches(dict: LinkedHashMap<String, PdfObject>, shading: KiteShading.PatchMesh, color: (RgbColor) -> RgbColor, shared: (PdfObject) -> PdfReference): PdfObject? {
        val all = shading.patches.filter { p -> p.x.all { it.isFinite() } && p.y.all { it.isFinite() } }
        if (all.isEmpty()) return null
        val mesh = Mesh(all.asSequence().flatMap { it.x.asSequence() }, all.asSequence().flatMap { it.y.asSequence() }, usable(shading.colorTable, all.all { it.t != null }), color)
        if (!mesh.isFinite) return null
        for (p in all) {
            mesh.out.append(0)
            for (at in TENSOR_ORDER) mesh.point(p.x[at], p.y[at])
            for (i in 0 until 4) mesh.paint(p.colors[i], p.t?.get(i))
        }
        return mesh.stream(dict, 7, shared)
    }

    /** Where the points of a tensor-product patch are in [KiteShading.MeshPatch], in the order of the stream: around the edge, then the inner four (8.7.4.5.8). */
    private val TENSOR_ORDER = intArrayOf(0, 1, 2, 3, 7, 11, 15, 14, 13, 12, 8, 4, 5, 6, 10, 9)

    private fun channels(c: RgbColor) = pdfNumbers(c.r.coerceIn(0.0, 1.0).rounded(5), c.g.coerceIn(0.0, 1.0).rounded(5), c.b.coerceIn(0.0, 1.0).rounded(5))

    private fun level16(out: ByteArrayBuilder, c: RgbColor) {
        for (v in doubleArrayOf(c.r, c.g, c.b)) out.appendU16BE((v.coerceIn(0.0, 1.0) * 65535).roundToInt())
    }

    private const val MOST_PIECES = 48
    private const val SAMPLES = 1025
    private const val COARSE = 65
    private const val FINE = 257
}
