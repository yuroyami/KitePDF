package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KiteImageInfo
import io.github.yuroyami.kitepdf.core.KiteMediaType
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.render.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.KITE_DEFAULT_MAX_RASTER_PIXELS
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.encodeJpeg
import io.github.yuroyami.kitepdf.core.render.encodePng
import io.github.yuroyami.kitepdf.core.render.toImageFile
import io.github.yuroyami.kitepdf.core.toRaster
import kotlin.math.abs
import kotlin.math.sqrt

/** An image of a whole page, as a file. */
internal class PageImage(val bytes: ByteArray, val mediaType: String, val extension: String)

/** Makes images of pages. */
internal class PageImages(
    private val options: KitePageImageOptions,
    private val jpegQuality: Int?,
    private val hostOutlines: (text: String, spec: FontSpec) -> KitePath?,
    private val cancellation: KiteCancellation?,
    /** Gets what is not as it was asked for. */
    private val onChanged: (String) -> Unit,
) {
    init {
        require(options.dpi.isFinite() && options.dpi > 0.0) { "dpi is ${options.dpi}, and it has to be above 0" }
        options.width?.let { require(it > 0) { "An image of $it pixels in width is none" } }
        options.height?.let { require(it > 0) { "An image of $it pixels in height is none" } }
        jpegQuality?.let { require(it in 1..100) { "jpegQuality is $it, and it has to be from 1 to 100" } }
    }

    fun of(page: KitePage): PageImage {
        if (options.keepOriginals) onlyImageOf(page)?.let { return it }
        val scale = scaleOf(page)
        options.renderer?.let { draw ->
            val bytes = draw(page, scale)
            val type = requireNotNull(KiteMediaType.ofBytes(bytes)) { "The renderer gave no image file" }
            require(type in RENDERED) { "The renderer gave $type. Use PNG, JPEG or WebP" }
            return PageImage(bytes, type, KiteMediaType.extensionOf(type) ?: "png")
        }
        return encode(page.toRaster(scale, hostOutlines = hostOutlines, cancellation = cancellation))
    }

    /** A white page of the size of [page]. */
    fun blank(width: Double, height: Double): PageImage {
        val scale = wanted(width, height).coerceAtMost(most(width, height))
        val w = (width * scale).toInt().coerceAtLeast(1)
        val h = (height * scale).toInt().coerceAtLeast(1)
        return PageImage(KiteRaster(w, h, IntArray(w * h) { -1 }).encodePng(), PNG, "png")
    }

    private fun encode(raster: KiteRaster): PageImage {
        val jpeg = when (options.format) {
            KitePageImageFormat.Png -> false
            KitePageImageFormat.Jpeg -> true
            KitePageImageFormat.Auto -> hasPhotographs(raster)
        }
        return if (jpeg) PageImage(raster.encodeJpeg(jpegQuality ?: PAGE_QUALITY), JPEG, "jpg")
        else PageImage(raster.encodePng(), PNG, "png")
    }

    private fun scaleOf(page: KitePage): Double {
        val width = page.displayWidth * page.pointsPerUnit
        val height = page.displayHeight * page.pointsPerUnit
        val wanted = wanted(width, height)
        val most = most(width, height)
        if (wanted <= most) return wanted
        onChanged("The page is so large that its image has ${(most * 72).toInt()} pixels to the inch in place of ${(wanted * 72).toInt()}")
        return most
    }

    private fun wanted(width: Double, height: Double): Double {
        val across = options.width?.let { it / width }
        val down = options.height?.let { it / height }
        // A little less, because an image is rounded up to whole pixels.
        return when {
            across != null && down != null -> minOf(across, down) * (1 - 1e-9)
            else -> (across ?: down)?.times(1 - 1e-9) ?: (options.dpi / 72.0)
        }
    }

    /** The largest scale that the renderer and a reader of comics take. */
    private fun most(width: Double, height: Double): Double =
        minOf(sqrt(MOST_PIXELS / (width * height)), MOST_SIDE / maxOf(width, height))

    private companion object {
        const val PAGE_QUALITY = 85
        const val MOST_SIDE = 65_000.0
        val MOST_PIXELS = KITE_DEFAULT_MAX_RASTER_PIXELS * 0.98
        val RENDERED = setOf(PNG, JPEG, "image/webp")
    }
}

/** Whether [raster] has so many colours that a JPEG serves it better. The edges of letters give a page of text a few hundred. */
private fun hasPhotographs(raster: KiteRaster): Boolean {
    val step = maxOf(1, raster.pixels.size / 200_000)
    val colours = HashSet<Int>()
    var i = 0
    while (i < raster.pixels.size) {
        colours.add(raster.pixels[i])
        if (colours.size > MANY_COLOURS) return true
        i += step
    }
    return false
}

private const val PNG = "image/png"
private const val JPEG = "image/jpeg"
private const val MANY_COLOURS = 1500

/** The image that is all that [page] draws, upright and over the whole page, or null. */
internal fun onlyImageOf(page: KitePage): PageImage? {
    // A page of text says so without being drawn.
    if (page.drawsHostFontText == true) return null
    val sheet = KiteRectangle(0.0, 0.0, page.displayWidth, page.displayHeight)
    val list = KiteDisplayList(sheet)
    page.renderTo(list, page.displayToDeviceBase())
    val image = single(list.items, sheet) ?: return null
    // A picture without pixels, or one that needs the page to show, goes the usual way.
    val file = image.image.toImageFile() ?: return null
    if (KiteImageInfo.of(file.bytes) == null) return null
    if (file.mediaType != JPEG && image.image.hasTransparency()) return null
    return PageImage(file.bytes, file.mediaType, file.extension)
}

private fun KiteImageData.hasTransparency(): Boolean =
    softMaskAlpha != null || colorKeyMask != null || isImageMask

private fun single(items: List<KiteDisplayList.Item>, sheet: KiteRectangle): KiteDisplayList.Item.Image? = when (val item = items.singleOrNull()) {
    is KiteDisplayList.Item.Image -> item.takeIf {
        val m = it.ctm
        !it.isPainted && it.alpha == 1.0 && it.blendMode == KiteBlendMode.Normal && abs(m.b) < 1e-6 && abs(m.c) < 1e-6 && m.a > 0.0 && m.d < 0.0 &&
            near(m.e, 0.0) && near(m.f, sheet.top) && near(m.e + m.a, sheet.right) && near(m.f + m.d, 0.0)
    }
    is KiteDisplayList.Item.Clip -> if (item.rectangle?.let { covers(it, sheet) } == true) single(item.items, sheet) else null
    else -> null
}

private fun covers(r: KiteRectangle, sheet: KiteRectangle) =
    r.left <= sheet.left + SLACK && r.bottom <= sheet.bottom + SLACK && r.right >= sheet.right - SLACK && r.top >= sheet.top - SLACK

private fun near(a: Double, b: Double) = abs(a - b) <= SLACK

/** A page of a scan is often a part of a point larger than its image. */
private const val SLACK = 0.75
