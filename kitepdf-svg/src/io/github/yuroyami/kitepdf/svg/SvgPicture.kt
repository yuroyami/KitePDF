package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteImageIdentity

/** The picture of an `<image>` or an `<feImage>`: a [bitmap], or another SVG (SVG 2, 12.3; #1356). */
internal class SvgPicture private constructor(
    val bitmap: KiteImageData?, val svg: SvgImage?,
    /** What it holds in memory, for the budget of the cache that keeps it. */
    val bytes: Long,
) {
    constructor(bitmap: KiteImageData) : this(bitmap, null, bitmap.retainedBytes())

    fun withIdentity(identity: KiteImageIdentity): SvgPicture = if (bitmap == null) this else SvgPicture(bitmap.withIdentity(identity), null, bytes)

    val width: Double get() = svg?.width ?: bitmap?.width?.toDouble() ?: 0.0
    val height: Double get() = svg?.height ?: bitmap?.height?.toDouble() ?: 0.0

    companion object {
        /** What the element tree of an SVG takes for each byte of its file, as an orientation. */
        private const val TREE_BYTES = 8L

        /** The picture in the file [bytes], or null for a format nothing here reads and for one without a pixel, which leaves what is under it. A warning about it gives its [name]. */
        fun of(bytes: ByteArray, name: String? = null): SvgPicture? = KiteImageData.fromEncodedImage(bytes, applyOrientation = true, convertColor = true, name)
            ?.takeIf { it.kind == KiteImageData.Kind.RAW }?.let { SvgPicture(it) }
            ?: if (SvgImage.isSvg(bytes)) SvgImage.parse(bytes)?.let { SvgPicture(null, it, bytes.size * TREE_BYTES) } else null
    }
}
