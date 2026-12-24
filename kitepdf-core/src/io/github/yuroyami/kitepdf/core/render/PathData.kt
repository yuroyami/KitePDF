package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.toPlainDecimal

/**
 * This path as the text that SVG has in `d` (SVG 2, 9.3) and XPS in `Data` (ECMA-388, 11.2.3): the
 * commands that both know, with absolute coordinates, such as `M0,0H10V5.5C10,8 8,10 5,10Z`. Its
 * points go through [matrix] first. They are rounded to [fractionDigits], and what rounds to the
 * same text counts as the same place, so rounding never leaves a gap between two segments.
 */
@KiteRawApi
public fun KitePath.toPathData(matrix: KiteMatrix = KiteMatrix.IDENTITY, fractionDigits: Int = 3): String {
    val out = StringBuilder(segments.size * 14)
    // The current point and the start of the subpath, as written.
    var x = ""; var y = ""
    var startX = ""; var startY = ""
    fun px(a: Double, b: Double) = matrix.transformX(a, b).toPlainDecimal(fractionDigits)
    fun py(a: Double, b: Double) = matrix.transformY(a, b).toPlainDecimal(fractionDigits)
    fun move(toX: String, toY: String) {
        out.append('M').append(toX).append(',').append(toY)
        x = toX; y = toY; startX = toX; startY = toY
    }
    for (s in segments) when (s) {
        is KitePath.Segment.MoveTo -> move(px(s.x, s.y), py(s.x, s.y))
        is KitePath.Segment.LineTo -> {
            val toX = px(s.x, s.y); val toY = py(s.x, s.y)
            when {
                // A path has to start with a move.
                x.isEmpty() -> move(toX, toY)
                toY == y && toX != x -> out.append('H').append(toX)
                toX == x && toY != y -> out.append('V').append(toY)
                else -> out.append('L').append(toX).append(',').append(toY)
            }
            x = toX; y = toY
        }
        is KitePath.Segment.QuadTo -> {
            if (x.isEmpty()) move(px(s.x1, s.y1), py(s.x1, s.y1))
            x = px(s.x2, s.y2); y = py(s.x2, s.y2)
            out.append('Q').append(px(s.x1, s.y1)).append(',').append(py(s.x1, s.y1)).append(' ').append(x).append(',').append(y)
        }
        is KitePath.Segment.CurveTo -> {
            if (x.isEmpty()) move(px(s.x1, s.y1), py(s.x1, s.y1))
            x = px(s.x3, s.y3); y = py(s.x3, s.y3)
            out.append('C').append(px(s.x1, s.y1)).append(',').append(py(s.x1, s.y1)).append(' ')
                .append(px(s.x2, s.y2)).append(',').append(py(s.x2, s.y2)).append(' ').append(x).append(',').append(y)
        }
        KitePath.Segment.Close -> if (x.isNotEmpty()) {
            out.append('Z')
            x = startX; y = startY
        }
    }
    return out.toString()
}
