package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList.Item
import io.github.yuroyami.kitepdf.core.render.KiteMaskTransfer
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.PaintedBox
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import io.github.yuroyami.kitepdf.core.render.paintBox
import io.github.yuroyami.kitepdf.core.render.toImageData

/**
 * Writes soft masks (ISO 32000-1, 11.6.5.2). A PDF weighs the colours of a luminosity mask as 0.30,
 * 0.59 and 0.11, and CSS weighs them in another way. A grey is the same for both, so the paints of a
 * CSS mask go in as greys of their CSS luminance. That is right as long as every paint covers what is
 * under it. With an image or another blend mode in the mask, its pixels become grey instead.
 */
internal object DrawingMasks {

    fun write(pool: DrawingPool, mask: KiteDisplayList.Mask, digits: Int, bounds: KiteRectangle): PdfDictionary {
        val gray = mask.kind == SoftMask.Kind.CssLuminance
        // The box of the mask does not cut it: a mask with a light backdrop lets things show around its box.
        // Where a transfer function turns black into something, the form covers the page: Poppler takes the
        // mask as black outside of it, whatever the function says.
        val box = (if (mask.transfer?.let { it[0] != 0 } == true) bounds else shownBox(mask.items)?.cutTo(bounds)) ?: KiteRectangle(bounds.left, bounds.bottom, bounds.left, bounds.bottom)
        val pixels = if (gray && needsPixels(mask.items)) inGray(pool, mask, box) else null
        val form = pool.form(box, isolated = true, knockout = false, digits, gray = gray && pixels == null, logicalText = false) { writer ->
            // What blends in a mask of colours blends with black. Some readers put that black there at the end only.
            if (pixels == null && mask.kind.readsColor && DrawingWriter.blends(mask.items)) writer.paper(RgbColor.BLACK)
            if (pixels != null) writer.image(pixels.raster.toImageData(), pixels.ctm, painted = true) else writer.items(mask.items)
        }
        val dict = LinkedHashMap<String, PdfObject>()
        dict["Type"] = PdfName("Mask")
        dict["S"] = PdfName(if (mask.kind.readsColor) "Luminosity" else "Alpha")
        dict["G"] = form
        mask.transfer?.let(::transfer)?.let { dict["TR"] = pool.shared(it) }
        return PdfDictionary(dict)
    }

    /** The function of [t], or null when it changes nothing. */
    private fun transfer(t: KiteMaskTransfer): PdfObject? {
        if ((0..255).all { t[it] == it }) return null
        if (t.isNearlyLinear) {
            return PdfDictionary(
                linkedMapOf(
                    "FunctionType" to PdfInt(2), "Domain" to pdfNumbers(0.0, 1.0), "Range" to pdfNumbers(0.0, 1.0),
                    "C0" to pdfNumbers(t.offset.rounded(4)), "C1" to pdfNumbers((t.offset + t.slope).rounded(4)), "N" to PdfInt(1),
                ),
            )
        }
        return PdfStreams.flate(
            t.toByteArray(),
            linkedMapOf(
                "FunctionType" to PdfInt(0), "Domain" to pdfNumbers(0.0, 1.0), "Range" to pdfNumbers(0.0, 1.0),
                "Size" to PdfArray(listOf(PdfInt(256))), "BitsPerSample" to PdfInt(8),
            ),
        )
    }

    fun grayOf(c: RgbColor): RgbColor {
        val kind = SoftMask.Kind.CssLuminance
        return RgbColor.gray((kind.red * c.r + kind.green * c.g + kind.blue * c.b).coerceIn(0.0, 1.0))
    }

    private fun needsPixels(items: List<Item>): Boolean = items.any { item ->
        when (item) {
            is Item.Image -> true
            is Item.Fill -> item.blendMode != KiteBlendMode.Normal
            is Item.Stroke -> item.blendMode != KiteBlendMode.Normal
            is Item.Shade -> item.blendMode != KiteBlendMode.Normal
            is Item.Glyphs -> item.blendMode != KiteBlendMode.Normal
            is Item.Group -> item.blendMode != KiteBlendMode.Normal || needsPixels(item.items)
            is Item.Container -> needsPixels(item.items)
        }
    }

    private fun inGray(pool: DrawingPool, mask: KiteDisplayList.Mask, box: KiteRectangle): PaintedBox? {
        val options = pool.options
        val painted = paintBox(box, options.pixelsPerPoint, hostOutlines = options.hostOutlines) { canvas, toPixels ->
            canvas.fillPath(rectangle(box), toPixels, RgbColor.BLACK, evenOdd = false)
            for (item in mask.items) item.drawOn(canvas, toPixels)
        } ?: return null
        val raster = painted.raster
        return PaintedBox(
            KiteRaster(raster.width, raster.height, IntArray(raster.pixels.size) { i ->
                val p = raster.pixels[i]
                val level = mask.kind.levelOf(p ushr 16 and 0xFF, p ushr 8 and 0xFF, p and 0xFF)
                (0xFF shl 24) or (level * 0x010101)
            }),
            painted.ctm,
        )
    }
}

internal fun rectangle(r: KiteRectangle): KitePath = KitePath.Builder().apply {
    moveTo(r.left, r.bottom); lineTo(r.right, r.bottom); lineTo(r.right, r.top); lineTo(r.left, r.top); close()
}.build()

/** The box around [r] under [m], or null when it is not made of numbers. */
internal fun boxUnder(r: KiteRectangle, m: KiteMatrix): KiteRectangle? {
    val xs = doubleArrayOf(m.transformX(r.left, r.bottom), m.transformX(r.right, r.bottom), m.transformX(r.left, r.top), m.transformX(r.right, r.top))
    val ys = doubleArrayOf(m.transformY(r.left, r.bottom), m.transformY(r.right, r.bottom), m.transformY(r.left, r.top), m.transformY(r.right, r.top))
    return if ((xs.sum() + ys.sum()).isFinite()) KiteRectangle(xs.min(), ys.min(), xs.max(), ys.max()) else null
}

/** The box around everything that [items] paint, or null when they paint nothing. */
internal fun shownBox(items: List<Item>): KiteRectangle? =
    items.mapNotNull { it.box }.reduceOrNull { a, b -> KiteRectangle(minOf(a.left, b.left), minOf(a.bottom, b.bottom), maxOf(a.right, b.right), maxOf(a.top, b.top)) }

/** The part of the box inside [clip], or null when there is none. */
internal fun KiteRectangle.cutTo(clip: KiteRectangle): KiteRectangle? {
    val cut = KiteRectangle(maxOf(left, clip.left), maxOf(bottom, clip.bottom), minOf(right, clip.right), minOf(top, clip.top))
    return cut.takeIf { it.right > it.left && it.top > it.bottom }
}
