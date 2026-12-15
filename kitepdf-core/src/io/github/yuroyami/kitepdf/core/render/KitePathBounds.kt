package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitepdf.core.KiteRectangle

/** The box of this path's points under [matrix] as a [KiteRectangle], or null for a path with no finite point. */
public fun KitePath.rectangleBounds(matrix: KiteMatrix = KiteMatrix.IDENTITY): KiteRectangle? = bounds(matrix)
