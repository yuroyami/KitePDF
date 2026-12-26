package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteRawApi
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Compares the picture at a time with what a browser answers for it. */
@OptIn(KiteRawApi::class)
internal object AnimationChecks {

    /** The SVG of 200 by 100 pixels around [body]. */
    fun image(body: String): SvgImage =
        assertNotNull(SvgImage.parse("""<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="200" height="100">$body</svg>""".encodeToByteArray()))

    /**
     * Checks every case of [cases] and names all that are wrong. A case is a line `# name: reads`,
     * the content of the SVG on the next line, and a line `seconds = answer` for each time, with an
     * empty line after it. A read is `id:kind:name`: `len` for an attribute as a length, `css` for a
     * property, `points`, `ctm` for the matrix to the parent, and `gtm` for a `gradientTransform`.
     * Several reads have their answers between bars. `~` in place of `#` is for a way along a curve,
     * whose length Chromium takes from a coarse polygon and this library to the last digit.
     */
    fun table(cases: String) {
        val wrong = ArrayList<String>()
        for (case in cases.trimIndent().trim().split(Regex("\n\\s*\n"))) {
            val lines = case.lines()
            val name = lines[0].substringBefore(':').drop(2)
            val reads = lines[0].substringAfter(": ").split(' ')
            val tolerance = if (lines[0].startsWith("~")) 0.3 else 0.0011
            for (line in lines.drop(2)) {
                val seconds = line.substringBefore(" = ").toDouble()
                try {
                    read(lines[1], reads, seconds).zip(line.substringAfter(" = ").split(" | ")).forEach { (got, want) -> same(want, got, tolerance) }
                } catch (failure: Throwable) {
                    wrong += "$name at $seconds s: ${failure.message}"
                }
            }
        }
        if (wrong.isNotEmpty()) throw AssertionError(wrong.joinToString("\n"))
    }

    private fun read(body: String, reads: List<String>, seconds: Double): List<String> {
        val image = image(body)
        return reads.map { read ->
            val (id, kind, name) = read.split(':')
            val motion = image.motion
            if (motion == null) readFrom(SvgGeometry(image.root), assertNotNull(image.byId(id)), kind, name)
            else motion.at((seconds * 1000 + 0.5).toLong()) { stage -> readFrom(stage.geometry, assertNotNull(stage.image.byId(id)), kind, name) }
        }
    }

    private fun readFrom(geometry: SvgGeometry, el: io.github.yuroyami.kitepdf.core.xml.KiteXmlNode.Element, kind: String, name: String): String {
        fun text(m: KiteMatrix) = "${m.a} ${m.b} ${m.c} ${m.d} ${m.e} ${m.f}"
        val key = name.lowercase()
        return when (kind) {
            "len" -> { val u = geometry.unitsOf(el); SvgImage.parseLen(el.attrs[key] ?: "0", SvgUnits(u[0]), if (key == "y" || key == "height") u[2] else u[1]).toString() }
            "css" -> (if (key in SvgStyles.PROPERTIES) geometry.styleOf(el, key) else el.attrs[key]) ?: INITIAL.getValue(key)
            "points" -> el.attrs.getValue("points")
            "ctm" -> text(assertNotNull(SvgGeometry.inverse(geometry.imageMatrix(assertNotNull(el.parent)))).concat(geometry.imageMatrix(el)))
            "gtm" -> text(SvgImage.parseTransform(el.attrs.getValue("gradienttransform")))
            else -> error(kind)
        }
    }

    private val INITIAL = mapOf("opacity" to "1", "visibility" to "visible", "display" to "inline", "stroke-dasharray" to "none", "fill" to "rgb(0, 0, 0)", "marker-start" to "none", "overflow" to "hidden")

    private val NUMBER = Regex("-?(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
    private val NAMED = mapOf("red" to "rgb(255, 0, 0)")

    /** The same words, and numbers that differ by no more than a rounding: a colour's by one part of 255. */
    private fun same(want: String, got: String, tolerance: Double) {
        val a = plain(want)
        val b = plain(NAMED[got] ?: got)
        assertEquals(NUMBER.replace(a, "#"), NUMBER.replace(b, "#"), "<$want> and <$got>")
        val near = if (want.startsWith("rgb(")) 1.01 else tolerance
        val x = NUMBER.findAll(a).map { it.value.toDouble() }.toList()
        val y = NUMBER.findAll(b).map { it.value.toDouble() }.toList()
        for (i in x.indices) assertTrue(abs(x[i] - y[i]) <= near, "<$want> and <$got>")
    }

    private fun plain(s: String): String =
        (if (s.startsWith("path(")) s.removePrefix("path(").removeSuffix("\")") else s).replace("\"", "").replace("px", "").replace(",", " ").replace(Regex("\\s+"), " ").trim()
}
