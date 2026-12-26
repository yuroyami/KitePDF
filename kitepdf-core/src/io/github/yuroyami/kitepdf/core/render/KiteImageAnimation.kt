package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.ColorTarget
import io.github.yuroyami.imagekodec.ImageInfo
import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteFrame
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteWarningKind
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.withLock
import kotlin.concurrent.Volatile
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The frames of an animated GIF, APNG, WebP, AVIF or JPEG XL that a book or a comic shows (#939).
 *
 * [KiteImageData.animation] carries one for an image whose header names more than one frame,
 * which costs a header probe and nothing more: the image itself is still its first frame, and
 * every render draws that frame until a player moves [frameIndex]. A player such as the Compose
 * viewer calls [prepare] off the main thread, then calls [advanceTo] as time passes and draws the
 * page again when a frame changed; [release] drops the frames when the page leaves the screen.
 *
 * [prepare] keeps every frame. An animation whose frames take too much memory for that plays with
 * [decodeAhead] instead, which keeps only the next few (#1453).
 *
 * [loopCount] is the file's: 0 loops forever, n plays the frames n times and stops on the last.
 */
public class KiteImageAnimation internal constructor(
    private val bytes: ByteArray,
    /** How many frames the file names. */
    public val frameCount: Int,
    /** How many times the frames play: 0 for ever. */
    public val loopCount: Long,
    private val applyOrientation: Boolean,
    /** Whether the frames come through the colour the file declares, as the still image does (#1284). */
    private val convertColor: Boolean,
) {
    private val lock = KiteLock()
    private var frames: List<KiteImageData>? = null
    private var delays: IntArray? = null

    /** The size in device pixels of the largest draw since the last [release], 0 before one. */
    private var drawnWidth = 0
    private var drawnHeight = 0

    /**
     * The frames of [decodeAhead] by their number since the start, which goes on counting from loop to
     * loop. The one that shows is the first of them. Null while it does not run.
     */
    private var ahead: HashMap<Long, KiteFrameAhead>? = null

    /** Changes when the frames of [decodeAhead] start again, so that a decode from before adds none. */
    private var aheadRun = 0
    private var aheadFailed = false

    /** Where [advanceTo] is: the frame since the start, when it began to show, and how long it waited for frames in all. */
    private var position = 0L
    private var positionStart = 0L
    private var waited = 0L
    private var ended = false

    /**
     * The frame that a render draws in place of the image, from 0, the first. [advanceTo] sets it, or
     * a player does from [frameAt]; a frame that is not decoded draws as the first.
     */
    @Volatile
    public var frameIndex: Int = 0

    /** True once [prepare] has decoded the frames. */
    public val isPrepared: Boolean get() = lock.withLock { frames != null }

    /** How long each frame shows, in milliseconds, once [prepare] has decoded them; null before. */
    public val frameDelays: IntArray? get() = lock.withLock { delays?.copyOf() }

    /** The RGBA bytes the decoded frames take: four a pixel of each frame. */
    public val frameBytes: Long
        get() = lock.withLock {
            (frames?.sumOf { it.width.toLong() * it.height * 4 } ?: 0L) + (ahead?.values?.sumOf { it.image.width.toLong() * it.image.height * 4 } ?: 0L)
        }

    /**
     * Decodes every frame and its delay, unless they would take more than [maxBytes] of RGBA, which
     * the header's size and frame count tell before a decode. The frames decode at their full size. If
     * those take too much, they decode at the size of the largest draw since the last [release], which
     * [currentFrame] notes, so more of them fit (#1453). Slow: call it off the main thread.
     * Returns true when the frames are ready, false when the file is over the budget or does not
     * decode, and the image then stays its first frame.
     */
    public fun prepare(maxBytes: Long = DEFAULT_MAX_BYTES): Boolean = prepare(maxBytes, null)

    /**
     * [prepare] for a decode that can lose its reader: [cancellationCheck] runs while the file
     * decodes, and throws to stop it. What it throws comes out of this call, and no frames are kept
     * then (#1285).
     */
    public fun prepare(maxBytes: Long, cancellationCheck: (() -> Unit)?): Boolean {
        lock.withLock { if (frames != null) return true }
        cancellationCheck?.invoke()
        val info = runCatching { ImageKodec.probe(bytes) }.getOrNull() ?: return false
        fun fits(size: Pair<Int, Int>) = size.first.toLong() * size.second * 4 <= maxBytes / frameCount
        val size = fullSize(info).takeIf(::fits) ?: drawnSize(info)?.takeIf(::fits) ?: return false
        val decoded = ArrayList<KiteImageData>()
        val times = decode(info, size, cancellationCheck) { decoded += it.toImage() } ?: return false
        if (decoded.size < 2) return false
        cancellationCheck?.invoke()
        lock.withLock {
            if (frames == null) { frames = decoded; delays = times }
        }
        return true
    }

    /**
     * Decodes the frames that come next while a player moves through them with [advanceTo], for an
     * animation that [prepare] refuses for its size (#1453). It keeps at most [maxBytes] of RGBA. The
     * frames decode at the size of the largest draw since the last [release], and smaller when fewer
     * than four of them would fit. The loops go on in the same way, so a file decodes once for each loop.
     *
     * A file decodes from its start only. So when the memory is full, this calls [waitForRoom], which
     * blocks its thread for a moment and returns true to go on. When that is null or returns false,
     * this call ends. The next one decodes again from the start of the loop and drops the frames that
     * it had, so call it again as time passes.
     *
     * Slow: call it off the main thread, one call at a time. [cancellationCheck] is that of [prepare].
     * The result is false when the file cannot play this way, and the image then stays its first
     * frame. It is true when this call has done what it can, and the player goes on.
     */
    public fun decodeAhead(
        maxBytes: Long = DEFAULT_MAX_BYTES,
        cancellationCheck: (() -> Unit)? = null,
        waitForRoom: (() -> Boolean)? = null,
    ): Boolean {
        cancellationCheck?.invoke()
        val run = lock.withLock {
            if (aheadFailed) return false
            if (frames != null) return true
            if (ahead == null) ahead = HashMap()
            aheadRun
        }
        val info = runCatching { ImageKodec.probe(bytes) }.getOrNull()
        val size = info?.let { aheadSize(it, maxBytes) }
        if (info == null || size == null) return failed(run)
        // A frame more would hold memory for nothing when the decode goes on by itself.
        val most = (maxBytes / (size.first.toLong() * size.second * 4)).coerceIn(2, if (waitForRoom != null) AHEAD else Int.MAX_VALUE.toLong())
        var next = lock.withLock { ahead?.keys?.maxOrNull()?.plus(1) ?: position }
        // A new decode of the loop pays only for a good part of the memory.
        if (waitForRoom == null && lock.withLock { next > position && next - position > most / 2 }) return true

        fun hasRoom(frame: Long) = lock.withLock { run != aheadRun || frame < position + most }
        fun waits(frame: Long): Boolean {
            while (!hasRoom(frame)) {
                cancellationCheck?.invoke()
                if (waitForRoom?.invoke() != true) return false
            }
            return lock.withLock { run == aheadRun }
        }
        while (loopCount <= 0 || next < loopCount * frameCount) {
            if (!waits(next)) return true
            var at = next / frameCount * frameCount
            try {
                decode(info, size, cancellationCheck) { frame ->
                    val number = at++
                    if (number == next) {
                        if (!waits(number)) throw MemoryFull()
                        val decoded = KiteFrameAhead(frame.toImage(), frame.delayMillis.coerceAtLeast(MIN_DELAY_MS))
                        lock.withLock { if (run == aheadRun) ahead?.put(number, decoded) }
                        next++
                    }
                } ?: return failed(run)
            } catch (stop: MemoryFull) {
                return true
            }
            // A file with fewer frames than its header names has no loop to go on with.
            if (at % frameCount != 0L) return failed(run)
        }
        return true
    }

    /** Ends [decodeAhead] for good: the image is its first frame. */
    private fun failed(run: Int): Boolean {
        lock.withLock {
            if (run == aheadRun) {
                aheadFailed = true
                ahead = null
                frameIndex = 0
            }
        }
        return false
    }

    /**
     * Decodes the file at [size], gives each frame to [onFrame], and returns the delays, or null when
     * the file does not decode. What [check] and [onFrame] throw comes out of this call.
     */
    private fun decode(info: ImageInfo, size: Pair<Int, Int>, check: (() -> Unit)?, onFrame: (KiteFrame) -> Unit): IntArray? {
        // A throw of the caller is not a broken file, so it must come through where a decode error does not.
        var stopped: Throwable? = null
        fun guarded(block: () -> Unit) {
            try {
                block()
            } catch (stop: Throwable) {
                stopped = stop
                throw stop
            }
        }
        val guardedCheck: (() -> Unit)? = check?.let { { guarded(it) } }
        val target = if (convertColor) ColorTarget.Srgb() else ColorTarget.Source
        val timing = runCatching {
            if (size == fullSize(info)) {
                ImageKodec.decodeAnimationFrames(bytes, applyOrientation, colorTarget = target, cancellationCheck = guardedCheck) { guarded { onFrame(it) } }
            } else {
                ImageKodec.decodeAnimationFrames(
                    bytes, size.first, size.second, applyOrientation, colorTarget = target, cancellationCheck = guardedCheck,
                ) { guarded { onFrame(it) } }
            }
        }
        stopped?.let { throw it }
        return timing.onFailure { kiteWarn(KiteWarningKind.Image) { "an animated image did not decode: ${it.message}" } }.getOrNull()
            ?.let { found -> IntArray(found.frameCount) { found.delaysMillis[it].coerceAtLeast(MIN_DELAY_MS) } }
    }

    private fun KiteFrame.toImage(): KiteImageData = bitmap.toKiteImageData().copy(interpolate = true)

    private fun fullSize(info: ImageInfo): Pair<Int, Int> =
        if (applyOrientation) info.displayWidth to info.displayHeight else info.width to info.height

    /** The size of the largest draw, at most the full size, or null before a draw. */
    private fun drawnSize(info: ImageInfo): Pair<Int, Int>? {
        val (width, height) = fullSize(info)
        return lock.withLock { if (drawnWidth > 0 && drawnHeight > 0) minOf(drawnWidth, width) to minOf(drawnHeight, height) else null }
    }

    /**
     * The size at which [decodeAhead] decodes: [drawnSize], or smaller for four frames in [maxBytes].
     * ImageKodec counts the frames as if all of them stayed in memory, so a long file must fit into its
     * own limit too. Null when no size does.
     */
    private fun aheadSize(info: ImageInfo, maxBytes: Long): Pair<Int, Int>? {
        var (width, height) = drawnSize(info) ?: fullSize(info)
        val scale = sqrt(maxBytes / 16.0 / (width.toDouble() * height))
        if (!(scale > 0.0)) return null
        fun shrink(by: Double) {
            width = (width * by).toInt().coerceAtLeast(1)
            height = (height * by).toInt().coerceAtLeast(1)
        }
        if (scale < 1.0) shrink(scale)
        repeat(MAX_SHRINKS) {
            val fit = runCatching { ImageKodec.framesThatFit(bytes, width, height) }.getOrNull() ?: return null
            if (fit >= frameCount) return width to height
            shrink(0.7)
        }
        kiteWarn(KiteWarningKind.Image) { "an animated image of $frameCount frames is too long to play" }
        return null
    }

    /** Drops the decoded frames, and goes back to the first. */
    public fun release() {
        rewind()
        lock.withLock {
            frames = null
            delays = null
            drawnWidth = 0
            drawnHeight = 0
        }
    }

    /**
     * Goes back to the first frame, for a player that starts again. The frames of [prepare] stay, and
     * those of [decodeAhead] go, so call that again. End a call of it that still runs first.
     */
    public fun rewind() {
        lock.withLock {
            frameIndex = 0
            ahead = null
            aheadRun++
            position = 0
            positionStart = 0
            waited = 0
            ended = false
        }
    }

    /** The frame to draw for [frameIndex], or null to draw the image itself, the first frame. */
    public fun currentFrame(): KiteImageData? {
        val index = frameIndex
        if (index <= 0) return null
        return lock.withLock { frames?.getOrNull(index) ?: ahead?.get(position)?.image?.takeIf { position % frameCount == index.toLong() } }
    }

    /**
     * [currentFrame] for a render that draws the image on the unit square of [imageToDevice]. It notes
     * the size in device pixels, at which a large animation decodes (#1453).
     */
    public fun currentFrame(imageToDevice: KiteMatrix): KiteImageData? {
        val width = ceil(hypot(imageToDevice.a, imageToDevice.b) - ROUNDING)
        val height = ceil(hypot(imageToDevice.c, imageToDevice.d) - ROUNDING)
        if (width in 1.0..MAX_SIDE && height in 1.0..MAX_SIDE) lock.withLock {
            drawnWidth = maxOf(drawnWidth, width.toInt())
            drawnHeight = maxOf(drawnHeight, height.toInt())
        }
        return currentFrame()
    }

    /**
     * Moves [frameIndex] to the frame that shows [elapsedMillis] after the animation started, and
     * returns true when that is another one. Time must not run back, except after [rewind].
     *
     * With the frames of [prepare] this is [frameAt]. With [decodeAhead], a frame that is not decoded
     * yet holds the animation where it is, and it goes on from there, so no frame is lost.
     */
    public fun advanceTo(elapsedMillis: Long): Boolean {
        if (isPrepared) {
            val frame = frameAt(elapsedMillis)
            return (frame != frameIndex).also { frameIndex = frame }
        }
        return lock.withLock {
            val decoded = ahead ?: return false
            val before = position
            while (!ended) {
                val end = positionStart + (decoded[position] ?: break).delayMillis
                val late = elapsedMillis - waited - end
                if (late < 0) break
                if (loopCount > 0 && position + 1 >= loopCount * frameCount) {
                    ended = true
                } else if (position + 1 in decoded) {
                    decoded.remove(position++)
                    positionStart = end
                } else {
                    waited += late
                    break
                }
            }
            // The clock starts with the first frame.
            if (position == 0L && 0L !in decoded) waited = elapsedMillis
            frameIndex = (position % frameCount).toInt()
            position != before
        }
    }

    /**
     * The frame that shows [elapsedMillis] after the animation started, honouring [loopCount]: once
     * the last loop ends, its last frame stays. 0 before [prepare].
     */
    public fun frameAt(elapsedMillis: Long): Int {
        val times = lock.withLock { delays } ?: return 0
        val loop = times.sumOf { it.toLong() }
        if (loop <= 0) return 0
        if (loopCount > 0 && elapsedMillis >= loop * loopCount) return times.lastIndex
        var t = elapsedMillis.coerceAtLeast(0) % loop
        for ((i, d) in times.withIndex()) {
            if (t < d) return i
            t -= d
        }
        return times.lastIndex
    }

    /**
     * Whether the animation has played all its loops at [elapsedMillis]; never for one that loops for
     * ever. With the frames of [decodeAhead], this is whether [advanceTo] has come to the end. An
     * animation that loops a number of times and has no frames, or none yet, counts as finished.
     */
    public fun isFinished(elapsedMillis: Long): Boolean {
        lock.withLock { if (ahead != null) return ended }
        if (loopCount <= 0) return lock.withLock { aheadFailed }
        val times = lock.withLock { delays } ?: return true
        return elapsedMillis >= times.sumOf { it.toLong() } * loopCount
    }

    /** Ends a decode whose frames have no room. */
    private class MemoryFull : RuntimeException()

    /** A frame of [decodeAhead], with its delay. */
    private class KiteFrameAhead(val image: KiteImageData, val delayMillis: Int)

    public companion object {
        /** The RGBA bytes one animation's frames may take by default: 64 MiB. */
        public const val DEFAULT_MAX_BYTES: Long = 64L * 1024 * 1024

        /** The shortest delay a frame keeps, as browsers clamp a delay of 0 (ImageKodec already makes it 100 ms for GIF). */
        private const val MIN_DELAY_MS = 20

        /** The most frames that [decodeAhead] keeps when it can wait for the player. */
        private const val AHEAD = 8L

        /** How often [aheadSize] takes 0.7 of a size: the last one is 1/800 of the first. */
        private const val MAX_SHRINKS = 20

        /** What a product of matrices may add to a whole number of pixels. */
        private const val ROUNDING = 1e-6
        private const val MAX_SIDE = 1e6

        /**
         * The animation of the image file [bytes], or null for a still image: what
         * [KiteImageData.fromEncodedImage] attaches, for a page that knows its image file before it
         * draws. It reads the header only.
         */
        public fun probe(bytes: ByteArray, applyOrientation: Boolean = true): KiteImageAnimation? =
            of(bytes, applyOrientation, convertColor = true)

        internal fun of(bytes: ByteArray, applyOrientation: Boolean, convertColor: Boolean): KiteImageAnimation? {
            val info = runCatching { ImageKodec.probe(bytes) }.getOrNull() ?: return null
            if (info.frameCount < 2) return null
            return KiteImageAnimation(bytes, info.frameCount, info.loopCount, applyOrientation, convertColor)
        }
    }
}
