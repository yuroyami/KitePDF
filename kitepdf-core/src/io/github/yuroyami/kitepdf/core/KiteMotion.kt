package io.github.yuroyami.kitepdf.core

/**
 * How a page moves with time, as a page with an animated SVG does (#1378). [KitePage.motion] gives
 * it, and is null for a page that stands still.
 *
 * Time runs in milliseconds from the moment the document opened, and only the caller keeps it: a
 * viewer asks for the time of each frame, and an export asks for the times it wants. [at] answers
 * with a page like any other, so whatever takes a page takes a frame:
 *
 * ```kotlin
 * val page = SvgDocument.open(bytes).pages.single()
 * val motion = page.motion ?: return          // the picture stands still
 * val length = motion.durationMillis ?: 4_000 // one that never ends: four seconds of it
 * for (millis in 0L..length step 40) {
 *     val frame = motion.at(millis)
 *     val image = KiteImageRenderer.render(frame, 512, 512)
 *     save(image, "frame-$millis.png")
 * }
 * ```
 *
 * A motion never changes, and neither does a page that it gave, so several threads may draw
 * several times at once.
 */
public interface KiteMotion {

    /**
     * The page as it looks at [millis]. It has the size and the revision of the page it belongs to.
     * A viewer that keeps bitmaps by page must keep them by that page, not by this one, which is
     * another one for each call.
     */
    public fun at(millis: Long): KitePage

    /**
     * When the page looks different next after [millis], or null when it never does again by itself.
     * While something moves smoothly that is the next millisecond, so a player asks for the time of
     * its next frame when the answer is behind that.
     */
    public fun nextChange(millis: Long): Long?

    /** When the last change is, or null when the page moves for ever. */
    public val durationMillis: Long?

    /**
     * The time that the page has now, when its document keeps a clock of its own, as one whose
     * scripts run does. Null when the caller says the time.
     */
    public val currentMillis: Long? get() = null

    /**
     * The motion after a tap at ([x], [y]), in the display space of the page, at [millis]: an
     * animation may wait for a click on a shape, or for a link to it. Null when the tap moves nothing.
     */
    public fun tapped(x: Double, y: Double, millis: Long): KiteMotion? = null
}
