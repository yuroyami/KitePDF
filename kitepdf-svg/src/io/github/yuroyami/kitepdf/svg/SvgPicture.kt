package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.render.KiteImageData

/** The picture of an `<image>` or an `<feImage>`: a [bitmap], or another SVG (SVG 2, 12.3; #1356). */
internal class SvgPicture private constructor(val bitmap: KiteImageData?, val svg: SvgImage?) {
    constructor(bitmap: KiteImageData) : this(bitmap, null)

    val width: Double get() = svg?.width ?: bitmap?.width?.toDouble() ?: 0.0
    val height: Double get() = svg?.height ?: bitmap?.height?.toDouble() ?: 0.0

    companion object {
        /** The picture in the file [bytes], or null for a format nothing here reads. */
        fun of(bytes: ByteArray): SvgPicture? = KiteImageData.fromEncodedImage(bytes)?.let { SvgPicture(it, null) }
            ?: if (SvgImage.isSvg(bytes)) SvgImage.parse(bytes)?.let { SvgPicture(null, it) } else null
    }
}
