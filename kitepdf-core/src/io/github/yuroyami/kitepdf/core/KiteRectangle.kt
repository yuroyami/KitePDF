package io.github.yuroyami.kitepdf.core

/** PDF rectangle: [left, bottom, right, top] in user-space units. */
public data class KiteRectangle(val left: Double, val bottom: Double, val right: Double, val top: Double) {
    public val width: Double get() = right - left
    public val height: Double get() = top - bottom

    /**
     * The same rectangle with its corners sorted, so `left <= right` and `bottom <= top`.
     *
     * ISO 32000-1 §7.9.5 defines a rectangle array as **two diagonally opposite corners in any
     * order**, and requires the consumer to normalise. Plenty of producers write `[x2 y2 x1 y1]`.
     * Read positionally, that yields an inside-out box: `width` and `height` go negative, so a
     * synthesized border paints nothing, and a containment test of the form
     * `y < bottom || y > top` can never be satisfied by any point at all.
     *
     * That was not theoretical. Link annotations built straight from `/Rect` meant every link on
     * such a page was both invisible and untappable, from this one omission.
     */
    public fun normalized(): KiteRectangle = KiteRectangle(
        left = minOf(left, right),
        bottom = minOf(bottom, top),
        right = maxOf(left, right),
        top = maxOf(bottom, top),
    )

    /** The smallest rectangle that holds this one and [other], both with their corners sorted. */
    public fun union(other: KiteRectangle): KiteRectangle = KiteRectangle(
        left = minOf(left, right, other.left, other.right),
        bottom = minOf(bottom, top, other.bottom, other.top),
        right = maxOf(left, right, other.left, other.right),
        top = maxOf(bottom, top, other.bottom, other.top),
    )

    /** Holds factories that other packages add, such as `fromPdfArray` in the parser package. */
    public companion object
}
