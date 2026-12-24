package io.github.yuroyami.kitepdf.render

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PdfAnnotation
import io.github.yuroyami.kitepdf.PdfAnnotation.Subtype
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.missingAsNull
import kotlin.math.abs

/**
 * Where the appearance of an annotation goes on its page (ISO 32000-1, 12.5.5, algorithm 8.1).
 * The renderer, [io.github.yuroyami.kitepdf.writer.PdfEditor.flatten], the redaction and the hit
 * tests all take the place from here, so they agree on it.
 */
internal object AppearancePlacement {

    /**
     * The matrix from the space of [appearance], after its own `/Matrix`, to the page.
     *
     * The transformed appearance box, the upright box around the `/BBox` corners under `/Matrix`,
     * maps onto the `/Rect` of [annotation]. With [noZoom] it keeps its own size with the
     * upper-left corner of the rectangle fixed (12.5.3, Table 165), which is exact at 72 dpi, as
     * MuPDF does it (#63). With NoRotate it also stays upright on a page that shows turned by
     * [rotation] degrees, about the same corner (#1080).
     */
    fun matrix(appearance: PdfStream, annotation: PdfAnnotation, noZoom: Boolean, rotation: Int, refs: IndirectResolver): KiteMatrix {
        val rect = annotation.rect
        val box = transformedBox(appearance.dict, rect, refs)
        val mapping = if (noZoom) {
            KiteMatrix(1.0, 0.0, 0.0, 1.0, rect.left - box.left, rect.top - box.top)
        } else {
            val sx = if (box.width != 0.0) rect.width / box.width else 1.0
            val sy = if (box.height != 0.0) rect.height / box.height else 1.0
            KiteMatrix(sx, 0.0, 0.0, sy, rect.left - box.left * sx, rect.bottom - box.bottom * sy)
        }
        return if (annotation.isNoRotate) upright(rect, rotation).concat(mapping) else mapping
    }

    /**
     * The area of the page that [annotation] draws in: its `/Rect`, unless NoZoom or NoRotate puts
     * an appearance somewhere else. A mark that the renderer draws from the annotation's own
     * geometry, such as a highlight without an appearance stream, stays where that geometry is.
     */
    fun area(annotation: PdfAnnotation, rotation: Int, refs: IndirectResolver): KiteRectangle {
        val rect = annotation.rect
        val appearance = annotation.appearanceStream
        if (!annotation.isNoZoom && !(annotation.isNoRotate && rotation != 0)) return rect
        if (appearance == null && annotation.subtype !in SYNTHESIZED) return rect
        // An appearance that the renderer makes is as large as the /Rect, so NoZoom changes nothing for it.
        val box = if (annotation.isNoZoom && appearance != null) transformedBox(appearance.dict, rect, refs) else rect
        val placed = KiteRectangle(rect.left, rect.top - box.height, rect.left + box.width, rect.top)
        if (!annotation.isNoRotate) return placed
        val turn = upright(rect, rotation)
        val (x0, y0) = turn.transformPoint(placed.left, placed.bottom)
        val (x1, y1) = turn.transformPoint(placed.right, placed.top)
        return KiteRectangle(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))
    }

    /**
     * A turn to the left by [rotation], a multiple of 90, about the upper-left corner of [rect]. The
     * page shows turned to the right by as much (7.7.3.3, `/Rotate`), so what turns this way stands upright.
     */
    private fun upright(rect: KiteRectangle, rotation: Int): KiteMatrix {
        val (cos, sin) = when (rotation) {
            90 -> 0.0 to 1.0
            180 -> -1.0 to 0.0
            270 -> 0.0 to -1.0
            else -> return KiteMatrix.IDENTITY
        }
        val x = rect.left
        val y = rect.top
        return KiteMatrix(cos, sin, -sin, cos, x - cos * x + sin * y, y - sin * x - cos * y)
    }

    /** The upright box around the `/BBox` corners under `/Matrix`. A missing `/BBox` is as large as [rect]. */
    private fun transformedBox(form: PdfDictionary, rect: KiteRectangle, refs: IndirectResolver): KiteRectangle {
        val b = numbers(form, "BBox", 4, refs) ?: doubleArrayOf(0.0, 0.0, abs(rect.width), abs(rect.height))
        val m = numbers(form, "Matrix", 6, refs)?.let { KiteMatrix(it[0], it[1], it[2], it[3], it[4], it[5]) } ?: KiteMatrix.IDENTITY
        val corners = listOf(m.transformPoint(b[0], b[1]), m.transformPoint(b[2], b[1]), m.transformPoint(b[2], b[3]), m.transformPoint(b[0], b[3]))
        return KiteRectangle(corners.minOf { it.first }, corners.minOf { it.second }, corners.maxOf { it.first }, corners.maxOf { it.second })
    }

    /** The first [count] numbers of the array under [key], each read through a reference; one that is no number is 0. */
    private fun numbers(dict: PdfDictionary, key: String, count: Int, refs: IndirectResolver): DoubleArray? {
        val array = missingAsNull { dict.getArray(key, refs) } ?: return null
        return DoubleArray(count) { i ->
            when (val v = missingAsNull { array.getOrNull(i)?.resolve(refs) }) {
                is PdfInt -> v.value.toDouble()
                is PdfReal -> v.value
                else -> 0.0
            }
        }
    }

    /** The subtypes that get an appearance form as large as their `/Rect` when they bring none. */
    private val SYNTHESIZED = setOf(Subtype.Widget, Subtype.Text, Subtype.FileAttachment, Subtype.Caret, Subtype.Stamp, Subtype.FreeText)
}
