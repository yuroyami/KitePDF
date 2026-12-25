package io.github.yuroyami.kitepdf.core.render

/**
 * This shading with every colour it paints mapped through [map], a reading theme's colour function
 * (#1068). An axial, radial or function-based shading maps each colour that its function gives, so
 * the theme treats a point of the gradient as it treats a flat fill of that colour. A mesh maps the
 * colours of its corners, or its table when it has a /Function. The answer for the last map is
 * kept, so a page drawn again maps a mesh once.
 */
internal fun KiteShading.recoloured(map: (RgbColor) -> RgbColor): KiteShading {
    recolouring?.let { (last, shading) -> if (last === map) return shading }
    val background = background?.let(map)
    val space = RecolouredSpace(colorSpace, map)
    val mapped = when (this) {
        is KiteShading.Axial -> copy(colorSpace = space, background = background)
        is KiteShading.Radial -> copy(colorSpace = space, background = background)
        is KiteShading.FunctionBased -> withColors(space, background)
        is KiteShading.TriangleMesh -> KiteShading.TriangleMesh(
            space, background, bbox,
            if (colorTable != null) triangles else triangles.map { t -> KiteShading.MeshTriangle(t.x, t.y, t.colors.mapped(map), t.t) },
            colorTable?.mapped(map),
        )
        is KiteShading.PatchMesh -> KiteShading.PatchMesh(
            space, background, bbox,
            if (colorTable != null) patches else patches.map { p -> KiteShading.MeshPatch(p.x, p.y, p.colors.mapped(map), p.t) },
            colorTable?.mapped(map),
        )
        is KiteShading.Unsupported -> this
    }
    recolouring = map to mapped
    return mapped
}

private fun Array<RgbColor>.mapped(map: (RgbColor) -> RgbColor): Array<RgbColor> = Array(size) { map(this[it]) }

private fun KiteShading.MeshColorTable.mapped(map: (RgbColor) -> RgbColor) = KiteShading.MeshColorTable(t0, t1, colors.mapped(map))
