package io.github.yuroyami.kitepdf.core

/**
 * A size of paper, in points. The names stand for the usual sheets, upright:
 *
 * ```kotlin
 * KitePaperSize.A5
 * KitePaperSize.Letter.landscape()
 * KitePaperSize(400.0, 600.0)
 * KitePaperSize.millimeters(100.0, 150.0)
 * ```
 */
public data class KitePaperSize(public val width: Double, public val height: Double) {
    init {
        require(width.isFinite() && height.isFinite() && width > 0.0 && height > 0.0) { "a sheet of $width by $height points is not possible: both have to be above 0" }
    }

    /** The same sheet lying on its long side. */
    public fun landscape(): KitePaperSize = if (width >= height) this else KitePaperSize(height, width)

    /** The same sheet standing on its short side. */
    public fun portrait(): KitePaperSize = if (height >= width) this else KitePaperSize(height, width)

    public companion object {
        /** 297 by 420 mm (ISO 216). */
        public val A3: KitePaperSize = millimeters(297.0, 420.0)

        /** 210 by 297 mm (ISO 216). */
        public val A4: KitePaperSize = millimeters(210.0, 297.0)

        /** 148 by 210 mm (ISO 216), a large paperback. */
        public val A5: KitePaperSize = millimeters(148.0, 210.0)

        /** 105 by 148 mm (ISO 216), a small paperback. */
        public val A6: KitePaperSize = millimeters(105.0, 148.0)

        /** 176 by 250 mm (ISO 216). */
        public val B5: KitePaperSize = millimeters(176.0, 250.0)

        /** 182 by 257 mm, the B5 of Japan (JIS P 0138), as magazines there have it. */
        public val JisB5: KitePaperSize = millimeters(182.0, 257.0)

        /** 8.5 by 11 inches. */
        public val Letter: KitePaperSize = KitePaperSize(612.0, 792.0)

        /** 8.5 by 14 inches. */
        public val Legal: KitePaperSize = KitePaperSize(612.0, 1008.0)

        /** 11 by 17 inches. */
        public val Tabloid: KitePaperSize = KitePaperSize(792.0, 1224.0)

        /** A sheet of [width] by [height] millimetres. */
        public fun millimeters(width: Double, height: Double): KitePaperSize = KitePaperSize(width * 72.0 / 25.4, height * 72.0 / 25.4)
    }
}
