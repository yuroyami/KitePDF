package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The edge flags of a mesh (ISO 32000-1, 8.7.4.5.5 and Table 82): only the low 2 bits count, and a
 * flag that names no edge starts a new triangle, so one bad flag does not take the mesh away (#1081).
 */
class MeshEdgeFlagTest {

    private val refs = IndirectResolver { null }

    private fun mesh(type: Int, bytes: ByteArray): KiteShading? {
        fun int(v: Int) = PdfInt(v.toLong())
        val dict = PdfDictionary(
            linkedMapOf(
                "ShadingType" to int(type), "ColorSpace" to PdfName("DeviceGray"),
                "BitsPerCoordinate" to int(8), "BitsPerComponent" to int(8), "BitsPerFlag" to int(8),
                "Decode" to PdfArray(listOf(int(0), int(255), int(0), int(255), int(0), int(1))),
            ),
        )
        return KiteShading.parse(PdfStream(dict, bytes), refs)
    }

    /** A type 4 mesh whose vertex number i has the i-th of [flags] and stands at (i, 2 i). */
    private fun triangles(vararg flags: Int): List<KiteShading.MeshTriangle> {
        val bytes = ByteArray(flags.size * 4)
        for ((i, flag) in flags.withIndex()) {
            bytes[4 * i] = flag.toByte()
            bytes[4 * i + 1] = i.toByte()
            bytes[4 * i + 2] = (2 * i).toByte()
        }
        return assertIs<KiteShading.TriangleMesh>(mesh(4, bytes)).triangles
    }

    private fun List<KiteShading.MeshTriangle>.vertices() = map { t -> t.x.map { it.toInt() } }

    @Test
    fun only_the_low_two_bits_of_a_flag_count() {
        val expected = listOf(listOf(0, 1, 2), listOf(1, 2, 3), listOf(1, 3, 4))
        assertEquals(expected, triangles(0, 0, 0, 1, 2).vertices(), "control")
        assertEquals(expected, triangles(0, 0, 0, 5, 6).vertices())
        assertEquals(triangles(*IntArray(15)).vertices(), triangles(*IntArray(15) { 64 }).vertices())
    }

    @Test
    fun a_flag_of_three_starts_a_new_triangle() {
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4, 5)), triangles(0, 0, 0, 3, 0, 0).vertices())
        val five = IntArray(15).also { it[12] = 3 }
        assertEquals(triangles(*IntArray(15)).vertices(), triangles(*five).vertices())
    }

    @Test
    fun a_first_vertex_that_continues_nothing_starts_a_triangle() {
        for (flag in 1..2) {
            val flags = IntArray(15).also { it[0] = flag }
            assertEquals(triangles(*IntArray(15)).vertices(), triangles(*flags).vertices(), "flag $flag")
        }
    }

    @Test
    fun a_patch_flag_counts_its_low_two_bits_too() {
        // 12 points and 4 colours, then a patch that shares an edge: 8 points and 2 colours.
        fun stream(first: Int, second: Int) = byteArrayOf(first.toByte()) + ByteArray(28) { (it * 7).toByte() } +
            byteArrayOf(second.toByte()) + ByteArray(18) { (it * 11).toByte() }
        val plain = assertIs<KiteShading.PatchMesh>(mesh(6, stream(0, 1))).patches
        val high = assertIs<KiteShading.PatchMesh>(mesh(6, stream(64, 65))).patches
        assertEquals(2, plain.size, "control")
        assertEquals(2, high.size)
        for ((a, b) in plain.zip(high)) {
            assertContentEquals(a.x, b.x)
            assertContentEquals(a.y, b.y)
        }
    }
}
